package com.cpcm.cr.service;

import com.cpcm.cr.config.AppPaths;
import com.cpcm.cr.entity.Repo;
import com.cpcm.cr.util.GitCli;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 提交变更文件解析测试（add by ydlixd 20261214 按提交增量扫描）。
 *
 * <p>原问题：勾选 Git 提交后只把工作区检出到该提交，扫描范围仍是整棵树，
 * 于是「只改了两个文件的提交」也会扫全量代码。
 * 修复后扫描范围取自 {@code git diff-tree}，这里用真实 Git 仓库固化口径：
 * <ul>
 *   <li>根提交：全部文件都算新增（{@code --root}）；</li>
 *   <li>普通提交：只算新增/修改，删除的文件不参与扫描；</li>
 *   <li>SHA 非法或不存在时必须报错，不能静默退回全量。</li>
 * </ul>
 *
 * <p>本机没有 git 时跳过（Assumptions），不把环境依赖变成质量门禁的噪声。
 */
class GitCacheServiceChangedFilesTest {

    @TempDir
    Path tempDir;

    private GitCacheService service;
    private Repo repo;

    /** git 命令薄封装：失败直接断言，避免测试里静默跳过。 */
    private GitCli.Result git(Path dir, String... args) {
        List<String> cmd = new ArrayList<>();
        cmd.add("git");
        cmd.addAll(List.of(args));
        return GitCli.run(cmd, dir, 2, null);
    }

    private void gitOk(Path dir, String... args) {
        GitCli.Result r = git(dir, args);
        assertEquals(0, r.code, "git " + String.join(" ", args) + " 失败：" + r.out);
    }

    private String commit(Path repoDir, String message, String... filesToAdd) throws Exception {
        for (String rel : filesToAdd) {
            Path p = repoDir.resolve(rel);
            Files.createDirectories(p.getParent());
            Files.writeString(p, "// " + message + " " + rel, StandardCharsets.UTF_8);
        }
        gitOk(repoDir, "add", "-A");
        gitOk(repoDir, "-c", "user.name=tester", "-c", "user.email=tester@example.com", "commit", "-q", "-m", message);
        GitCli.Result head = git(repoDir, "rev-parse", "HEAD");
        assertEquals(0, head.code, "读取 HEAD 失败：" + head.out);
        return head.out.trim();
    }

    private String headOf(Path repoDir) {
        GitCli.Result head = git(repoDir, "rev-parse", "HEAD");
        return head.out.trim();
    }

    @BeforeEach
    void setUp() throws Exception {
        // 环境前提：没有 git 可执行文件时跳过（构建机不装 git 也不应红）
        Assumptions.assumeTrue(git(Path.of("."), "--version").code == 0, "本机没有可用的 git，跳过");

        Path src = tempDir.resolve("src-repo");
        Files.createDirectories(src);
        gitOk(src, "init", "-q", "-b", "main");

        // 仓库缓存目录结构与线上一致：data/gitcache/<repoId>.git
        AppPaths paths = mock(AppPaths.class);
        when(paths.getDataDir()).thenReturn(tempDir.resolve("data").toString());
        service = new GitCacheService(paths, mock(RepoService.class));

        repo = new Repo();
        repo.setId(1L);
        // ensure() 会按 TTL 增量 fetch：origin 指向本地源仓库，离线也能立即成功
        repo.setGitUrl(src.toAbsolutePath().toString());
        repo.setUsername(null);

        Path cache = tempDir.resolve("data").resolve("gitcache").resolve("1.git");
        Files.createDirectories(cache.getParent());
        gitOk(tempDir, "clone", "-q", "--bare", src.toAbsolutePath().toString(), cache.toAbsolutePath().toString());
    }

    @Test
    @DisplayName("根提交：所有文件都算新增（--root 生效）")
    void rootCommitListsAllFiles() throws Exception {
        String sha = commit(tempDir.resolve("src-repo"), "init",
                "src/A.java", "pom.xml", "docs/readme.md");

        Set<String> changed = Set.copyOf(service.changedFiles(repo, sha));

        assertEquals(Set.of("src/A.java", "pom.xml", "docs/readme.md"), changed);
    }

    @Test
    @DisplayName("普通提交：只返回新增/修改的文件，删除的文件不参与扫描")
    void normalCommitListsAddedAndModifiedOnly() throws Exception {
        Path src = tempDir.resolve("src-repo");
        commit(src, "init", "src/A.java", "src/Old.java");

        // 第二个提交：改 A、删 Old、加 B
        Files.delete(src.resolve("src/Old.java"));
        Files.writeString(src.resolve("src/A.java"), "// changed", StandardCharsets.UTF_8);
        Files.writeString(src.resolve("src/B.java"), "class B {}", StandardCharsets.UTF_8);
        gitOk(src, "add", "-A");
        gitOk(src, "-c", "user.name=tester", "-c", "user.email=tester@example.com", "commit", "-q", "-m", "fix: 改 A 删 Old 加 B");
        String third = headOf(src);

        // 缓存需要同步到最新（changedFiles 内部会按 TTL 增量 fetch，这里显式再拉一次保证确定性）
        gitOk(tempDir, "--git-dir=" + tempDir.resolve("data/gitcache/1.git"), "fetch", "-q", "--all", "--tags", "--prune");

        Set<String> changed = Set.copyOf(service.changedFiles(repo, third));

        assertTrue(changed.contains("src/A.java"), "修改的文件必须在范围内：" + changed);
        assertTrue(changed.contains("src/B.java"), "新增的文件必须在范围内：" + changed);
        assertTrue(!changed.contains("src/Old.java"), "删除的文件不应参与扫描：" + changed);
        assertEquals(2, changed.size(), "本提交只有「改 A + 加 B」两个变更：" + changed);
    }

    @Test
    @DisplayName("非法或不存在的 SHA：必须报错，不能静默退回全量")
    void invalidShaFailsLoudly() {
        assertThrows(com.cpcm.cr.common.BizException.class, () -> service.changedFiles(repo, "zzzz"));
        assertThrows(com.cpcm.cr.common.BizException.class, () -> service.changedFiles(repo, "deadbeefdeadbeef"));
        assertTrue(service.changedFiles(repo, "").isEmpty());
        assertTrue(service.changedFiles(repo, null).isEmpty());
    }
}
