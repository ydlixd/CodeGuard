package com.cpcm.cr.service;

import com.cpcm.cr.common.BizException;
import com.cpcm.cr.config.AppPaths;
import com.cpcm.cr.entity.Repo;
import com.cpcm.cr.util.GitCli;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Git 仓库本地缓存、分支/提交查询与预热。
 *
 * <p>扫描时「分支」是必选项，并按需叠加「提交人 / 提交日期 / SHA1」筛选，这需要先知道仓库里有哪些
 * 分支与提交。这里为每个仓库维护一份裸仓库缓存（{@code data/gitcache/<repoId>.git}）：
 * <ul>
 *   <li>首次访问克隆为裸仓库（含全部分支），之后按 TTL 增量 {@code fetch}；</li>
 *   <li>列出分支、按分支+作者/时间过滤列出提交（界面选择用）；</li>
 *   <li>扫描时从缓存本地克隆再切到指定分支/提交，比每次远程浅克隆更快也更稳；</li>
 *   <li>支持后台预热：进入仓库列表时先把冷仓库克隆好，首次选分支不再干等。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GitCacheService {

    private final AppPaths paths;
    private final RepoService repoService;

    @Value("${cpcm.git.timeout-minutes:15}")
    private int gitTimeoutMinutes;

    /** 同一仓库的缓存刷新最短间隔（秒），避免频繁 fetch。 */
    @Value("${cpcm.git.cache-ttl-seconds:300}")
    private int cacheTtlSeconds;

    /**
     * 用户主动「查询提交」时触发的刷新超时（分钟，add by ydlixd 20261215）。
     *
     * <p>查询是交互动作，不能让用户等满 {@code cpcm.git.timeout-minutes}（默认 15 分钟）；
     * 超时后按「本地缓存 + 明确告警」返回，用户至少知道结果可能不是最新。
     */
    @Value("${cpcm.git.refresh-timeout-minutes:3}")
    private int refreshTimeoutMinutes;

    private final Map<Long, Long> lastFetch = new ConcurrentHashMap<>();
    /** 最近一次增量拉取的失败原因（成功后清空）：供查询接口把「结果不是最新」明示给用户。 */
    private final Map<Long, String> lastFetchError = new ConcurrentHashMap<>();
    private final Map<Long, Object> locks = new ConcurrentHashMap<>();
    /** 预热状态：COLD / RUNNING / READY / FAILED */
    private final Map<Long, Map<String, Object>> preheatState = new ConcurrentHashMap<>();

    public static final class Commit {
        public final String sha, shortSha, author, email, date, subject;
        Commit(String sha, String shortSha, String author, String email, String date, String subject) {
            this.sha = sha; this.shortSha = shortSha; this.author = author;
            this.email = email; this.date = date; this.subject = subject;
        }
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("sha", sha);
            m.put("shortSha", shortSha);
            m.put("author", author);
            m.put("email", email);
            m.put("date", date);
            m.put("subject", subject);
            return m;
        }
    }

    /**
     * 一页提交 + 总数（add by ydlixd 20261215）。
     *
     * <p>新增分页后，「查询提交」不再固定只返回最近 50 条：默认每页 10 条、可翻页、
     * 返回精确总数，前端可以「跨页勾选、最终一次性提交所有已选提交」。
     */
    public static final class CommitPage {
        public final List<Commit> commits;
        /** 符合条件的提交总数；-1 表示无法统计（此时前端按「还有下一页」判断）。 */
        public final int total;
        public final int page, size;
        /** 缓存刷新失败时的告警文案（null 表示缓存已是最新）；前端需要显式提示，避免用户以为看到的是最新。 */
        public final String warning;

        CommitPage(List<Commit> commits, int total, int page, int size, String warning) {
            this.commits = commits;
            this.total = total;
            this.page = page;
            this.size = size;
            this.warning = warning;
        }

        public Map<String, Object> toMap() {
            List<Map<String, Object>> rows = new ArrayList<>(commits.size());
            for (Commit c : commits) rows.add(c.toMap());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("commits", rows);
            m.put("total", total);
            m.put("page", page);
            m.put("size", size);
            m.put("pages", total < 0 ? -1 : (total == 0 ? 0 : (total + size - 1) / size));
            m.put("hasMore", total < 0 ? commits.size() >= size : (long) page * size < total);
            m.put("warning", warning == null ? "" : warning);
            return m;
        }
    }

    // ------------------------------------------------------------------
    // 缓存状态与预热
    // ------------------------------------------------------------------

    /** 缓存状态：READY（已就绪）/ RUNNING（预热中）/ FAILED / COLD（未缓存）。 */
    public Map<String, Object> status(Long repoId) {
        Path dir = cacheDir(repoId);
        boolean ready = Files.isDirectory(dir.resolve("objects"));
        Map<String, Object> st = preheatState.get(repoId);
        Map<String, Object> out = new LinkedHashMap<>();
        String state;
        if (ready) state = "READY";
        else if (st != null && "RUNNING".equals(st.get("state"))) state = "RUNNING";
        else if (st != null && "FAILED".equals(st.get("state"))) state = "FAILED";
        else state = "COLD";
        out.put("state", state);
        out.put("message", st == null ? "" : String.valueOf(st.getOrDefault("message", "")));
        out.put("updatedAt", st == null ? "" : String.valueOf(st.getOrDefault("updatedAt", "")));
        return out;
    }

    /** 后台预热单个仓库（已就绪或正在预热则直接跳过）。 */
    @Async
    public void preheatAsync(Long repoId) {
        preheat(repoId, true);
    }

    /** 预热：ensure() 建立/刷新裸仓库缓存；失败只记录状态，不影响其它功能。 */
    public Map<String, Object> preheat(Long repoId, boolean quiet) {
        Repo repo = repoService.getRaw(repoId);
        if (repo == null) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("state", "FAILED");
            m.put("message", "仓库不存在");
            return m;
        }
        if (!Boolean.TRUE.equals(repo.getEnabled())) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("state", "SKIPPED");
            m.put("message", "仓库已停用");
            return m;
        }
        Map<String, Object> st = preheatState.computeIfAbsent(repoId, k -> new ConcurrentHashMap<>());
        synchronized (st) {
            if ("RUNNING".equals(st.get("state"))) return st;
            if (Files.isDirectory(cacheDir(repoId).resolve("objects"))) {
                st.put("state", "READY");
                st.put("message", "缓存已就绪");
                st.put("updatedAt", com.cpcm.cr.util.TimeUtil.now());
                return st;
            }
            st.put("state", "RUNNING");
            st.put("message", "正在克隆仓库缓存…");
            st.put("updatedAt", com.cpcm.cr.util.TimeUtil.now());
        }
        try {
            ensure(repo);
            st.put("state", "READY");
            st.put("message", "缓存已就绪");
            log.info("仓库 {} 缓存预热完成", repoId);
        } catch (Exception e) {
            st.put("state", "FAILED");
            // add by ydlixd 20261222 修复 SEC-19（R-01c）：该状态会被接口直接回传前端，
            // 对外只给固定文案 + 仓库号，异常详情（本地路径 / 凭据提示等）仅落日志。
            st.put("message", "缓存预热失败，请查看服务日志（仓库 " + repoId + "）");
            // add by ydlixd 20261222 末尾补 e 走 varargs 重载，否则 SLF4J 不打印堆栈
            log.warn("仓库 {} 缓存预热失败：{}", repoId, e.getMessage(), e);
        } finally {
            st.put("updatedAt", com.cpcm.cr.util.TimeUtil.now());
        }
        return st;
    }

    public void invalidate(Long repoId) {
        lastFetch.remove(repoId);
        preheatState.remove(repoId);
    }

    // ------------------------------------------------------------------
    // 分支
    // ------------------------------------------------------------------

    /** 列出仓库分支（裸仓库的 refs/heads 即全部分支）。 */
    public List<String> listBranches(Repo repo) {
        Path dir = ensure(repo);
        GitCli.Result r = GitCli.run(List.of("git", "--git-dir=" + dir, "for-each-ref",
                "--format=%(refname:short)", "refs/heads"), null, gitTimeoutMinutes, null);
        List<String> out = new ArrayList<>();
        if (r.code != 0) return out;
        for (String line : r.out.split("\n")) {
            // add by ydlixd 20261210 命名规范：原名 b 改为 branchName（YY-NAME-02）
            String branchName = line.trim();
            if (branchName.isEmpty() || "HEAD".equals(branchName)) continue;
            if (!out.contains(branchName)) out.add(branchName);
        }
        return out;
    }

    /** 校验分支存在；空值抛异常（分支为必选项）。 */
    public String requireBranch(Repo repo, String branch) {
        if (branch == null || branch.isBlank()) {
            throw new BizException("请先选择要扫描的分支");
        }
        String target = branch.trim();
        List<String> branches = listBranches(repo);
        for (String b : branches) if (b.equals(target)) return target;
        throw new BizException("仓库中不存在分支：" + target
                + (branches.isEmpty() ? "" : "（可选分支：" + String.join("、", branches) + "）"));
    }

    // ------------------------------------------------------------------
    // 提交
    // ------------------------------------------------------------------

    /** 按分支 + 作者 / 起止日期列出提交（新→旧）；兼容旧调用，等价于「第一页、最多 limit 条」。 */
    public List<Commit> listCommits(Repo repo, String branch, String author, String from, String to, int limit) {
        return searchCommits(repo, branch, author, from, to, 1,
                Math.max(1, Math.min(limit, 200)), false).commits;
    }

    /**
     * 分页查询提交（add by ydlixd 20261215）。
     *
     * <p><b>原问题</b>：
     * <ol>
     *   <li>缓存只 clone 一次、之后从未真正更新分支引用（gitea 上 12-04 之后的提交查不到）；</li>
     *   <li>接口固定 `-n 50` 截断，没有总数与翻页，无法浏览全部分支历史；</li>
     *   <li>顺序依赖 `git log` 默认输出，与「按提交时间降序」的口径没有显式声明。</li>
     * </ol>
     *
     * <p><b>新行为</b>：先按需刷新缓存（{@code refresh=true} 时强制，超时/失败不抛错而是返回 warning），
     * 再按「提交时间降序」（{@code --date-order} + committer date）分页取数，并返回精确总数。
     * 过滤条件（提交人 / 起止时间）由 Git 侧完成：传了就只返回符合条件的提交，不传就是该分支全部提交。
     *
     * @param branch  分支名；为空表示全部分支（--all）
     * @param author  提交人过滤（Git --author 匹配姓名/邮箱）；空表示不限制
     * @param from    起始时间（yyyy-MM-dd 或 yyyy-MM-dd HH:mm:ss）；空表示不限制
     * @param to      结束时间；空表示不限制
     * @param page    页码，从 1 开始
     * @param size    每页条数，1~100
     * @param refresh 是否强制刷新缓存后再查（用户点击「查询提交」时为 true）
     */
    public CommitPage searchCommits(Repo repo, String branch, String author, String from, String to,
                                    int page, int size, boolean refresh) {
        int safeSize = Math.max(1, Math.min(size, 100));
        int safePage = Math.max(1, page);
        String warning = null;
        if (refresh) {
            try {
                ensure(repo, true);
            } catch (Exception e) {
                // 已经有可用缓存时降级为「本地缓存 + 告警」，没有缓存才向上抛（前端才需要真的报错）
                if (!hasCache(repo)) {
                    // add by ydlixd 20261222 修复 SEC-19（R-01f）：异常详情仅落日志，
                    // 对外只给固定文案 + 异常类型码（原实现拼接 e.getMessage() 可能带出本机路径）。
                    log.warn("仓库 {} 刷新缓存失败：{}", repo.getId(), e.getMessage(), e);
                    throw e instanceof BizException ? (BizException) e
                            : new BizException("刷新仓库缓存失败（原因码：" + e.getClass().getSimpleName()
                                    + "），详情见服务日志");
                }
                // add by ydlixd 20261222 修复 SEC-19（R-01f）：该告警会随接口返回前端，异常详情仅落日志。
                log.warn("仓库 {} 刷新失败，降级为本地缓存：{}", repo.getId(), e.getMessage(), e);
                warning = "仓库刷新失败，以下为本地缓存结果（可能不是最新）"
                        + "（原因码：" + e.getClass().getSimpleName() + "）";
            }
            String fetchError = lastFetchError.get(repo.getId());
            if (fetchError != null) {
                warning = "仓库刷新失败，以下为本地缓存结果（可能不是最新）：" + fetchError;
            }
        } else {
            ensure(repo);
        }

        Path dir = cacheDir(repo.getId());
        // add by ydlixd 20261210 SEC-01：分支必须命中 refs/heads，杜绝以 "-" 开头的参数注入
        String rev = (branch == null || branch.isBlank()) ? "--all" : requireBranch(repo, branch);
        List<String> filters = new ArrayList<>();
        if (author != null && !author.isBlank()) filters.add("--author=" + safeText(author, 200));
        if (from != null && !from.isBlank()) filters.add("--since=" + timeBound(from, false));
        if (to != null && !to.isBlank()) filters.add("--until=" + timeBound(to, true));

        // 总数：与分页查询用同一组过滤条件，保证「共 N 条」与列表一致
        List<String> count = new ArrayList<>(List.of("git", "--git-dir=" + dir, "rev-list", "--count"));
        count.addAll(filters);
        count.add(rev);
        GitCli.Result cr = GitCli.run(count, null, gitTimeoutMinutes, null);
        int total = -1;
        if (cr.code == 0) {
            try {
                total = Integer.parseInt(cr.out.trim());
            } catch (Exception e) {
                total = -1;
            }
        }
        if (total < 0) {
            log.warn("统计提交总数失败仓库 {}（{}），前端将按「还有下一页」翻页：{}",
                    repo.getId(), rev, GitCli.mask(cr.out, null));
        }

        int skip = (safePage - 1) * safeSize;
        List<String> cmd = new ArrayList<>(List.of("git", "--git-dir=" + dir, "log", "--no-color",
                // add by ydlixd 20261215：显式按提交时间降序（committer date），与展示的「提交时间」一致
                "--date-order",
                "--date=format:%Y-%m-%d %H:%M:%S",
                "--pretty=format:%H%x1f%h%x1f%an%x1f%ae%x1f%cd%x1f%s"));
        cmd.addAll(filters);
        cmd.add("--skip");
        cmd.add(String.valueOf(skip));
        cmd.add("-n");
        cmd.add(String.valueOf(safeSize));
        cmd.add(rev);
        List<Commit> out = new ArrayList<>();
        if (total < 0 || skip < total) {
            GitCli.Result r = GitCli.run(cmd, null, gitTimeoutMinutes, null);
            if (r.code != 0) {
                throw new BizException("读取提交记录失败：" + GitCli.mask(r.out, null));
            }
            for (String line : r.out.split("\n")) {
                if (line.isBlank()) continue;
                String[] p = line.split("\u001f", -1);
                if (p.length < 6) continue;
                out.add(new Commit(p[0], p[1], p[2], p[3], p[4], p[5]));
            }
        }
        return new CommitPage(out, total, safePage, safeSize, warning);
    }

    /**
     * 解析要扫描的提交：给定 SHA 用 SHA（并校验存在）；否则取该分支上符合作者/日期条件的最新提交；
     * 都没有时返回 null（表示就用该分支最新提交）。
     */
    public Commit resolve(Repo repo, String branch, String sha, String author, String from, String to) {
        if (sha != null && !sha.isBlank()) {
            validateSha(sha);
            Path dir = ensure(repo);
            GitCli.Result r = GitCli.run(List.of("git", "--git-dir=" + dir, "rev-parse", "--verify", sha.trim() + "^{commit}"),
                    null, gitTimeoutMinutes, null);
            if (r.code != 0) throw new BizException("指定的 Git SHA 在仓库中不存在：" + sha);
            String full = r.out.trim().split("\n")[0].trim();
            Commit c = describe(repo, full);
            return c != null ? c : new Commit(full, full.substring(0, Math.min(8, full.length())), "", "", "", "");
        }
        boolean hasFilter = (author != null && !author.isBlank()) || (from != null && !from.isBlank()) || (to != null && !to.isBlank());
        if (!hasFilter) return null;
        List<Commit> list = listCommits(repo, branch, author, from, to, 1);
        if (list.isEmpty()) {
            throw new BizException("分支 " + nz(branch) + " 上没有符合条件的提交（提交人：" + nz(author)
                    + "，日期：" + nz(from) + " ~ " + nz(to) + "）");
        }
        return list.get(0);
    }

    /**
     * 时间边界归一：支持 yyyy-MM-dd 与 yyyy-MM-dd HH:mm:ss 两种写法。
     * 只给日期时，起始补 00:00:00、结束补 23:59:59，避免"当天不算"的歧义。
     */
    private static String timeBound(String v, boolean endOfDay) {
        // add by ydlixd 20261210 命名规范：原名 s 改为 boundText（YY-NAME-02）
        String boundText = v == null ? "" : v.trim().replace('T', ' ');
        if (!DATE.matcher(boundText).matches()) {
            throw new BizException("日期格式不正确，应为 yyyy-MM-dd 或 yyyy-MM-dd HH:mm:ss");
        }
        if (boundText.length() <= 10) {
            return boundText + (endOfDay ? " 23:59:59" : " 00:00:00");
        }
        return boundText;
    }

    // add by ydlixd 20261210 SEC-01：Git 参数校验（SHA 仅十六进制、文本去控制字符）
    private static final java.util.regex.Pattern SHA = java.util.regex.Pattern.compile("^[0-9a-fA-F]{4,40}$");
    private static final java.util.regex.Pattern DATE =
            java.util.regex.Pattern.compile("^\\d{4}-\\d{2}-\\d{2}([ T]\\d{2}:\\d{2}:\\d{2})?$");

    static void validateSha(String sha) {
        if (sha == null || sha.isBlank()) return;
        if (!SHA.matcher(sha.trim()).matches()) {
            throw new BizException("Git SHA 只能包含十六进制字符（4~40 位）");
        }
    }

    private static String safeText(String v, int max) {
        if (v == null) return "";
        // add by ydlixd 20261210 命名规范：原名 s 改为 cleanedText（YY-NAME-02）
        String cleanedText = v.replaceAll("[\\r\\n\\t]", " ").trim();
        return cleanedText.length() > max ? cleanedText.substring(0, max) : cleanedText;
    }

    /** 读取指定提交的详情。 */
    public Commit describe(Repo repo, String sha) {
        Path dir = ensure(repo);
        GitCli.Result r = GitCli.run(List.of("git", "--git-dir=" + dir, "log", "-1", "--no-color",
                // add by ydlixd 20261215：与提交列表/排序统一用 committer date（提交时间），避免列表顺序与展示时间不一致
                "--date=format:%Y-%m-%d %H:%M:%S", "--pretty=format:%H%x1f%h%x1f%an%x1f%ae%x1f%cd%x1f%s", sha),
                null, gitTimeoutMinutes, null);
        if (r.code != 0 || r.out.isBlank()) return null;
        String[] p = r.out.split("\u001f", -1);
        if (p.length < 6) return null;
        return new Commit(p[0], p[1], p[2], p[3], p[4], p[5]);
    }

    /** 从本地缓存克隆到指定目录（直接落到 target），再按需 detach 到指定提交。 */
    public Commit checkoutInto(Repo repo, String branch, String sha, Path target) {
        Path cache = ensure(repo);
        deleteTree(target);
        List<String> cmd = new ArrayList<>(List.of("git", "clone", "--no-hardlinks"));
        // add by ydlixd 20261210 SEC-01：分支必须存在，SHA 只允许十六进制
        if (branch != null && !branch.isBlank()) {
            cmd.add("--branch");
            cmd.add(requireBranch(repo, branch));
        }
        if (sha != null && !sha.isBlank()) validateSha(sha);
        cmd.add(cache.toString());
        cmd.add(target.toString());
        GitCli.Result clone = GitCli.run(cmd, null, gitTimeoutMinutes, null);
        if (clone.code != 0) throw new BizException("从本地缓存克隆失败：" + GitCli.mask(clone.out, null));
        if (sha != null && !sha.isBlank()) {
            GitCli.Result co = GitCli.run(List.of("git", "checkout", "--detach", "--force", sha.trim()),
                    target, gitTimeoutMinutes, null);
            if (co.code != 0) throw new BizException("切换到指定提交失败：" + GitCli.mask(co.out, null));
        }
        return head(target);
    }

    /** 从本地缓存克隆到工作目录，切到指定分支（再按需 detach 到提交）；返回实际 HEAD。 */
    public Commit checkout(Repo repo, String branch, String sha, Path destParent) {
        return checkoutInto(repo, branch, sha, destParent.resolve("src"));
    }

    /**
     * 列出某提交相对其父提交的变更文件（add by ydlixd 20261214 按提交增量扫描）。
     *
     * <p><b>原问题</b>：勾选提交后只是把工作区检出到该提交，扫描仍然递归枚举整棵树，
     * 于是「选了 2 个提交、只改了 3 个文件」也会扫完整工程（用户看到的扫描文件数等于整库）。
     *
     * <p><b>新行为</b>：用 {@code git diff-tree} 直接问 Git 这个提交改了哪些文件，作为扫描范围；
     * 只返回工作区里真实存在的源码路径（删除的文件不在检出结果中，由调用方按存在性再过滤）。
     * 取相对<b>第一父提交</b>的差异（合并提交也有明确口径），根提交通过 {@code --root} 列出全部新增文件。
     *
     * <p>安全与稳定：SHA 只允许十六进制；{@code core.quotePath=false} 避免非 ASCII 路径被转义成
     * 八进制序列；返回的路径统一为正斜杠、去重、保持 Git 输出顺序。
     *
     * @return 变更文件相对路径（相对仓库根，正斜杠分隔）；无变更时返回空列表
     */
    public List<String> changedFiles(Repo repo, String sha) {
        if (sha == null || sha.isBlank()) return List.of();
        validateSha(sha);
        Path dir = ensure(repo);
        // --diff-filter=ACMRT：只要新增/复制/修改/重命名/类型变化；删除的路径不参与扫描
        // -m --first-parent：合并提交只取「与第一父提交」的差异，避免同一改动重复列出
        GitCli.Result r = GitCli.run(List.of("git", "--git-dir=" + dir, "-c", "core.quotePath=false",
                "diff-tree", "--no-commit-id", "--name-only", "-r", "--root", "-m", "--first-parent",
                "--diff-filter=ACMRT", sha.trim()), null, gitTimeoutMinutes, null);
        if (r.code != 0) {
            throw new BizException("读取提交变更文件失败：" + GitCli.mask(r.out, null));
        }
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (String line : r.out.split("\n")) {
            // add by ydlixd 20261214 命名规范：原名 s 改为 relPathText（YY-NAME-02）
            String relPathText = line.trim().replace('\\', '/');
            if (relPathText.isEmpty()) continue;
            // 防御：Git 输出只应是仓库内相对路径，出现绝对路径/盘符/上跳段时一律丢弃
            if (relPathText.startsWith("/") || relPathText.matches("^[A-Za-z]:.*") || relPathText.contains("..")) continue;
            out.add(relPathText);
        }
        return new ArrayList<>(out);
    }

    /** 读取工作目录 HEAD 的提交信息。 */
    public Commit head(Path repoDir) {
        GitCli.Result r = GitCli.run(List.of("git", "log", "-1", "--no-color",
                "--date=format:%Y-%m-%d %H:%M:%S", "--pretty=format:%H%x1f%h%x1f%an%x1f%ae%x1f%cd%x1f%s"), repoDir,
                gitTimeoutMinutes, null);
        if (r.code != 0 || r.out.isBlank()) return null;
        String[] p = r.out.split("\u001f", -1);
        if (p.length < 6) return null;
        return new Commit(p[0], p[1], p[2], p[3], p[4], p[5]);
    }

    // ------------------------------------------------------------------
    // 内部
    // ------------------------------------------------------------------

    /** 确保裸仓库缓存可用（必要时克隆 / 增量拉取）。 */
    public Path ensure(Repo repo) {
        return ensure(repo, false);
    }

    /**
     * 确保裸仓库缓存可用（必要时克隆 / 增量拉取），可选强制刷新。
     *
     * <p>add by ydlixd 20261215：修复「缓存永远不更新」——
     * {@code git clone --bare} 生成的缓存没有 {@code remote.origin.fetch} 配置，之后每次
     * {@code git fetch --all} 只会把远端 HEAD 写进 {@code FETCH_HEAD}，{@code refs/heads/*}
     * 永远停在克隆那一刻；查询提交因此看不到之后的新提交（现场：Git 上 12-04 之后的提交查不到）。
     * 现在克隆后补齐 refspec，并在每次拉取时显式带上 {@code +refs/heads/*:refs/heads/*}，
     * 历史遗留的缓存也能在下一次拉取时自愈。
     */
    public Path ensure(Repo repo, boolean force) {
        Path dir = cacheDir(repo.getId());
        Object lock = locks.computeIfAbsent(repo.getId(), k -> new Object());
        synchronized (lock) {
            if (!Files.isDirectory(dir.resolve("objects"))) {
                deleteTree(dir);
                try {
                    Files.createDirectories(dir.getParent());
                } catch (Exception e) {
                    // add by ydlixd 20261222 修复 SEC-19：异常详情仅落日志，对外只给固定文案 + 原因码。
                    log.warn("创建 Git 缓存目录失败 dir={}：{}", dir, e.getMessage(), e);
                    throw new BizException("创建 Git 缓存目录失败（原因码：" + e.getClass().getSimpleName()
                            + "），详情见服务日志");
                }
                List<String> cmd = new ArrayList<>(List.of("git", "clone", "--bare"));
                Path cred = null;
                if (repo.getUsername() != null && !repo.getUsername().isBlank()) {
                    cred = credential(repo);
                    if (cred != null) {
                        cmd.add("-c");
                        cmd.add("credential.helper=store --file=" + cred.toAbsolutePath().toString().replace('\\', '/'));
                    }
                }
                cmd.add(repo.getGitUrl());
                cmd.add(dir.toString());
                GitCli.Result r = GitCli.run(cmd, null, gitTimeoutMinutes, null);
                if (cred != null) {
                    try {
                        Files.deleteIfExists(cred);
                    } catch (Exception e) {
                        // add by ydlixd 20261208 修复 P1-3（二次审计终版）：该文件是含明文口令的 git 凭据，
                        // 删除失败被静默忽略会让凭据残留于 data/tmp。这里记录残留路径，便于运维手工清理；
                        // 服务启动时的 cleanupOnStartup 也会兜底清扫 data/tmp。
                        log.warn("临时 git 凭据文件删除失败，请手工清理：{}（{}）", cred, e.getMessage());
                    }
                }
                if (r.code != 0) {
                    // add by ydlixd 20261222 修复 SEC-19（R-01h）：与 fetch 分支（本文件 588-593 行）保持一致。
                    // 原风险：clone 失败时把 GitCli.mask 后的 stderr 直接拼进 BizException 回显前端，
                    //         其中含 --git-dir 指向的本机绝对路径与内网网关地址。
                    // 新行为：原始输出只落日志，对外只给原因码。
                    log.warn("仓库 {} 克隆失败：{}", repo.getId(),
                            GitCli.mask(r.out, repoService.password(repo)));
                    throw new BizException("拉取仓库失败（原因码：GIT_CLONE_FAILED），详情见服务日志");
                }
                // 克隆完成后补齐 fetch 映射，避免后续增量拉取只更新 FETCH_HEAD
                prepareRemoteConfig(dir);
                lastFetchError.remove(repo.getId());
                lastFetch.put(repo.getId(), System.currentTimeMillis());
                return dir;
            }
            long last = lastFetch.getOrDefault(repo.getId(), 0L);
            if (!force && System.currentTimeMillis() - last < cacheTtlSeconds * 1000L) return dir;
            prepareRemoteConfig(dir);
            List<String> fetch = new ArrayList<>(List.of("git"));
            Path cred = null;
            if (repo.getUsername() != null && !repo.getUsername().isBlank()) {
                cred = credential(repo);
                if (cred != null) {
                    fetch.add("-c");
                    fetch.add("credential.helper=store --file=" + cred.toAbsolutePath().toString().replace('\\', '/'));
                }
            }
            fetch.add("--git-dir=" + dir);
            fetch.add("fetch");
            fetch.add("--prune");
            fetch.add("--tags");
            // 显式 refspec：不依赖缓存里的 remote.origin.fetch 配置，老缓存同样能更新到最新分支
            fetch.add("origin");
            fetch.add("+refs/heads/*:refs/heads/*");
            // 交互式查询用较短的刷新超时，避免用户等满 15 分钟；扫描路径仍用完整超时
            int timeout = force ? Math.max(1, Math.min(refreshTimeoutMinutes, gitTimeoutMinutes)) : gitTimeoutMinutes;
            GitCli.Result r = GitCli.run(fetch, null, timeout, null);
            // add by ydlixd 20261208 原问题：临时凭据文件删除失败被空 catch 吞掉，该文件含明文口令，残留即安全风险；
            // 现改为：记 WARN 带路径与原因，便于运维按路径手工清理；拉取结果判断不受影响。
            if (cred != null) try { Files.deleteIfExists(cred); } catch (Exception e) {
                log.warn("临时 git 凭据文件删除失败（含明文口令，请按路径清理）：{}，原因：{}", cred, e.toString());
            }
            if (r.code != 0) {
                String reason = GitCli.mask(r.out, null);
                // add by ydlixd 20261222 修复 SEC-19（R-01g）：reason 是 git 的原始 stderr，
                // 会经 lastFetchError → warning 回传前端，其中可能带 --git-dir 的本机绝对路径
                // （如 /opt/app/data/gitcache/1.git）。原文只落日志，对外只给固定文案。
                log.warn("仓库 {} 增量拉取失败，沿用本地缓存：{}", repo.getId(), reason);
                lastFetchError.put(repo.getId(),
                        "仓库刷新失败，以下为本地缓存结果（可能不是最新）（原因码：GIT_FETCH_FAILED）");
            } else {
                lastFetchError.remove(repo.getId());
            }
            lastFetch.put(repo.getId(), System.currentTimeMillis());
            return dir;
        }
    }

    /**
     * 修正裸仓库缓存的远端配置（add by ydlixd 20261215）：
     * <ul>
     *   <li>补齐 {@code remote.origin.fetch}，让 {@code git fetch --all} 能更新 refs/heads/*；</li>
     *   <li>清掉克隆时被写入 config 的临时凭据路径（该文件用完即删除，残留路径会让后续拉取认证失败）。</li>
     * </ul>
     */
    private void prepareRemoteConfig(Path dir) {
        GitCli.run(List.of("git", "--git-dir=" + dir, "config", "remote.origin.fetch",
                "+refs/heads/*:refs/heads/*"), null, 1, null);
        GitCli.run(List.of("git", "--git-dir=" + dir, "config", "--unset-all", "credential.helper"),
                null, 1, null);
    }

    /** 本地是否已有可用的裸仓库缓存（用于「刷新失败能否降级返回旧数据」的判断）。 */
    private boolean hasCache(Repo repo) {
        return repo != null && repo.getId() != null && Files.isDirectory(cacheDir(repo.getId()).resolve("objects"));
    }

    /** 最近一次刷新失败的原因（null 表示最近一次刷新成功或尚未刷新）。 */
    public String fetchWarning(Long repoId) {
        return repoId == null ? null : lastFetchError.get(repoId);
    }

    private Path cacheDir(Long repoId) {
        return Paths.get(paths.getDataDir(), "gitcache", repoId + ".git").toAbsolutePath().normalize();
    }

    private Path credential(Repo repo) {
        try {
            String pass = repoService.password(repo);
            return GitCli.credentialFile(paths.getDataDir(), repo.getGitUrl(), repo.getUsername(), pass);
        } catch (Exception e) {
            return null;
        }
    }

    private static String nz(String s) { return s == null ? "" : s; }

    private void deleteTree(Path dir) {
        if (dir == null || !Files.exists(dir)) return;
        try (var walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                // add by ydlixd 20261208 原问题：单文件删除失败被空 catch 吞掉，缓存目录会残留且无日志；
                // 现改为：记 DEBUG 带路径（常见原因是文件被占用），遍历继续。
                try { Files.deleteIfExists(p); } catch (Exception e) {
                    log.debug("删除 git 缓存文件失败：path={}, 原因={}", p, e.toString());
                }
            });
            // add by ydlixd 20261208 原问题：目录遍历失败被空 catch 吞掉，缓存清理静默失败；
            // 现改为：记 DEBUG 说明清理未完成，调用方行为不变（清理为尽力而为）。
        } catch (Exception e) {
            log.debug("遍历 git 缓存目录失败，清理未完成：dir={}, 原因={}", dir, e.toString());
        }
    }
}
