package com.cpcm.cr.service;

import com.cpcm.cr.util.GitCli;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 将修复结果提交并推送到对应 Git 仓库。
 *
 * <p>只有"复核通过 + 复扫通过"后才会调用；提交信息写明来自哪次扫描与修复会话，便于追溯。
 * 凭据同样走临时 git-credentials 文件，不出现在命令行与日志里。
 */
@Slf4j
@Service
public class GitPublisher {

    @Value("${cpcm.git.timeout-minutes:15}")
    private int gitTimeoutMinutes;

    @Value("${cpcm.data-dir:./data}")
    private String dataDir;

    /** 推送结果。 */
    public static final class PushResult {
        public final boolean ok;
        public final String message;
        public final String commit;
        PushResult(boolean ok, String message, String commit) {
            this.ok = ok; this.message = message; this.commit = commit;
        }
    }

    /**
     * 按类别分批提交后统一推送（add by ydlixd 20261210）。
     *
     * <p>需求：修复/审计结果按问题类别分别提交，便于在仓库历史里按类回看与回滚。
     * 实现：对每个类别单独 {@code git add -- <该类别下的文件>} + commit，全部提交完成后只推送一次，
     * 避免多次推送带来的冲突窗口与网络开销；空类别（该类别文件都没有变更）自动跳过。
     *
     * @param groups 类别分组（类别名、该类别涉及的文件相对路径、提交说明）
     */
    public PushResult commitAndPushGroups(Path repoDir, String branch, String remoteUrl,
                                          String username, String password, List<CommitGroup> groups) {
        if (repoDir == null || !Files.isDirectory(repoDir.resolve(".git"))) {
            return new PushResult(false, "修复工作区不是 Git 仓库，无法推送", null);
        }
        if (groups == null || groups.isEmpty()) {
            return new PushResult(false, "没有可提交的修改", null);
        }
        try {
            List<String> committed = new ArrayList<>();
            int fileCount = 0;
            for (CommitGroup g : groups) {
                if (g.paths() == null || g.paths().isEmpty()) continue;
                List<String> add = new ArrayList<>(List.of("git", "add", "--"));
                add.addAll(g.paths());
                GitCli.Result addResult = GitCli.run(add, repoDir, gitTimeoutMinutes, null);
                if (addResult.code != 0) {
                    return new PushResult(false, "暂存失败（" + g.category() + "）："
                            + GitCli.mask(addResult.out, password), null);
                }
                GitCli.Result staged = GitCli.run(List.of("git", "diff", "--cached", "--name-only"),
                        repoDir, gitTimeoutMinutes, null);
                if (staged.code == 0 && staged.out.trim().isEmpty()) {
                    continue;      // 该类别没有实际变更（内容与仓库一致）
                }
                List<String> commit = new ArrayList<>(List.of("git"));
                commit.add("-c");
                commit.add("user.name=码盾（CodeGuard）");
                commit.add("-c");
                commit.add("user.email=codeguard@localhost");
                commit.add("commit");
                commit.add("-m");
                commit.add(g.message());
                GitCli.Result c = GitCli.run(commit, repoDir, gitTimeoutMinutes, null);
                if (c.code != 0) {
                    return new PushResult(false, "提交失败（" + g.category() + "）："
                            + GitCli.mask(c.out, password), null);
                }
                GitCli.Result head = GitCli.run(List.of("git", "rev-parse", "--short", "HEAD"),
                        repoDir, gitTimeoutMinutes, null);
                String sha = head.code == 0 ? head.out.trim() : "";
                committed.add(g.category() + "(" + sha + ")");
                fileCount += g.paths().size();
            }
            if (committed.isEmpty()) {
                return new PushResult(true, "修复后代码与仓库现状一致，无需提交", null);
            }
            String target = (branch == null || branch.isBlank()) ? "HEAD" : branch;
            PushResult push = push(repoDir, target, remoteUrl, username, password);
            if (!push.ok) return push;
            String sha = push.commit == null ? "" : push.commit;
            return new PushResult(true, "已按类别提交 " + committed.size() + " 次（" + String.join("、", committed)
                    + "），共 " + fileCount + " 个文件推送到 " + target
                    + (sha.isBlank() ? "" : "（HEAD " + sha + "）"), sha);
        } catch (Exception e) {
            // add by ydlixd 20261208 修复 EXC-03：异常消息会写入会话并回传前端，其中常带本机绝对路径
            // （D:\...\data\work\...）与命令输出，属于内部信息泄露。
            // 新行为：对外只给通用文案 + 追踪码；详细堆栈只进服务端日志。返回结构（ok/message/commit）不变。
            String trace = traceId();
            log.error("Git 分组提交/推送异常 traceId={}", trace, e);
            return new PushResult(false, "推送异常，请稍后重试或联系管理员（追踪码 " + trace + "）", null);
        }
    }

    /** 类别分组：类别名、该类别涉及的文件、提交说明。 */
    public record CommitGroup(String category, List<String> paths, String message) { }

    /** 只做推送（凭据走后临时文件，用完删除）。 */
    private PushResult push(Path repoDir, String target, String remoteUrl, String username, String password) {
        List<String> cmd = new ArrayList<>();
        Path cred = null;
        boolean hasCred = username != null && !username.isBlank();
        try {
            cmd.add("git");
            if (hasCred) {
                cred = GitCli.credentialFile(dataDir, remoteUrl, username, password);
                cmd.add("-c");
                cmd.add("credential.helper=store --file=" + cred.toAbsolutePath().toString().replace('\\', '/'));
            }
            cmd.add("push");
            cmd.add("origin");
            cmd.add("HEAD:" + target);
            GitCli.Result res = GitCli.run(cmd, repoDir, gitTimeoutMinutes, Map.of("GIT_TERMINAL_PROMPT", "0"));
            if (res.code != 0) {
                return new PushResult(false, "推送失败：" + GitCli.mask(res.out, password), null);
            }
            GitCli.Result head = GitCli.run(List.of("git", "rev-parse", "--short", "HEAD"),
                    repoDir, gitTimeoutMinutes, null);
            return new PushResult(true, "已推送到 " + target,
                    head.code == 0 ? head.out.trim() : "");
        } catch (Exception e) {
            // add by ydlixd 20261210 修复 EXC-03：异常消息（含本机绝对路径与命令输出）原来直接拼进推送结果回传前端。
            // 新行为：与分组推送/提交一致，对外只给通用文案 + 追踪码，详细堆栈只进服务端日志；返回结构不变。
            String trace = traceId();
            log.error("Git 推送异常 traceId={}", trace, e);
            return new PushResult(false, "推送异常，请稍后重试或联系管理员（追踪码 " + trace + "）", null);
        } finally {
            if (cred != null) {
                try {
                    Files.deleteIfExists(cred);
                } catch (Exception e) {
                    log.warn("临时 git 凭据文件删除失败，请手工清理：{}（{}）", cred, e.getMessage());
                }
            }
        }
    }

    public PushResult commitAndPush(Path repoDir, String branch, String remoteUrl,
                                    String username, String password, String commitMessage) {
        if (repoDir == null || !Files.isDirectory(repoDir.resolve(".git"))) {
            return new PushResult(false, "修复工作区不是 Git 仓库，无法推送", null);
        }
        try {
            // 提交身份：优先沿用仓库已有配置，缺失时用可追溯的默认身份
            GitCli.run(List.of("git", "add", "-A"), repoDir, gitTimeoutMinutes, null);
            GitCli.Result status = GitCli.run(List.of("git", "status", "--porcelain"), repoDir, gitTimeoutMinutes, null);
            if (status.code == 0 && status.out.trim().isEmpty()) {
                return new PushResult(true, "修复后代码与仓库现状一致，无需提交", null);
            }
            List<String> commit = new ArrayList<>(List.of("git"));
            commit.add("-c");
            commit.add("user.name=码盾（CodeGuard）");
            commit.add("-c");
            commit.add("user.email=codeguard@localhost");
            commit.add("commit");
            commit.add("-m");
            commit.add(commitMessage);
            GitCli.Result c = GitCli.run(commit, repoDir, gitTimeoutMinutes, null);
            if (c.code != 0) {
                return new PushResult(false, "提交失败：" + GitCli.mask(c.out, password), null);
            }
            GitCli.Result head = GitCli.run(List.of("git", "rev-parse", "--short", "HEAD"),
                    repoDir, gitTimeoutMinutes, null);
            String sha = head.code == 0 ? head.out.trim() : "";

            String target = (branch == null || branch.isBlank()) ? "HEAD" : branch;
            List<String> cmd = new ArrayList<>();
            Path cred = null;
            boolean hasCred = username != null && !username.isBlank();
            cmd.add("git");
            if (hasCred) {
                cred = GitCli.credentialFile(dataDir, remoteUrl, username, password);
                cmd.add("-c");
                // 必须用正斜杠：git 执行 credential helper 时会按 shell 规则吃掉反斜杠，导致凭据文件被写到别处
                cmd.add("credential.helper=store --file=" + cred.toAbsolutePath().toString().replace('\\', '/'));
            }
            cmd.add("push");
            cmd.add("origin");
            cmd.add("HEAD:" + target);
            GitCli.Result push = GitCli.run(cmd, repoDir, gitTimeoutMinutes, Map.of("GIT_TERMINAL_PROMPT", "0"));
            if (cred != null) {
                try {
                    Files.deleteIfExists(cred);
                } catch (Exception e) {
                    // add by ydlixd 20261208 修复 P1-3（二次审计终版）：凭据文件含明文口令，
                    // 删除失败必须留痕（原实现静默），否则口令可能长期留在 data/tmp。
                    log.warn("临时 git 凭据文件删除失败，请手工清理：{}（{}）", cred, e.getMessage());
                }
            }
            if (push.code != 0) {
                return new PushResult(false, "推送失败：" + GitCli.mask(push.out, password), sha);
            }
            return new PushResult(true, "已推送到 " + target + "（提交 " + sha + "）", sha);
        } catch (Exception e) {
            // add by ydlixd 20261208 修复 EXC-03：与分组推送一致，异常细节只进日志，对外给通用文案 + 追踪码。
            String trace = traceId();
            log.error("Git 提交/推送异常 traceId={}", trace, e);
            return new PushResult(false, "推送异常，请稍后重试或联系管理员（追踪码 " + trace + "）", null);
        }
    }

    /** 追踪码：仅用于前端展示与在服务端日志里定位同一次失败（add by ydlixd 20261208）。 */
    private static String traceId() {
        return java.util.UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }
}
