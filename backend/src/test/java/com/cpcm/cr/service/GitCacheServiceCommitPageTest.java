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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 提交查询分页与缓存刷新测试（add by ydlixd 20261215）。
 *
 * <p>修复了两个现场问题，这里用真实 Git 仓库固化口径：
 * <ol>
 *   <li><b>查不到新提交</b>：{@code git clone --bare} 的缓存没有 {@code remote.origin.fetch}，
 *       之后 {@code fetch --all} 只写 FETCH_HEAD，refs/heads/* 永远停在克隆那一刻
 *       （现场：Gitea 上 12-04 之后的提交查不到）。用例模拟「历史遗留缓存」并断言刷新后能看到新提交。</li>
 *   <li><b>列表被截断/无法翻页</b>：原来固定 -n 50、没有总数；现在按提交时间降序分页并返回精确 total。</li>
 * </ol>
 */
class GitCacheServiceCommitPageTest {

    @TempDir
    Path tempDir;

    private GitCacheService service;
    private Path src;
    private Path cache;
    private Repo repo;

    private GitCli.Result git(Path dir, Map<String, String> env, String... args) {
        List<String> cmd = new ArrayList<>();
        cmd.add("git");
        cmd.addAll(List.of(args));
        return GitCli.run(cmd, dir, 2, env);
    }

    private void gitOk(Path dir, Map<String, String> env, String... args) {
        GitCli.Result r = git(dir, env, args);
        assertEquals(0, r.code, "git " + String.join(" ", args) + " 失败：" + r.out);
    }

    /** 用固定作者与提交时间造提交，保证「按时间降序 / 按作者过滤」可断言。 */
    private String commit(String subject, String author, String date) throws Exception {
        Path file = src.resolve("src/History.java");
        Files.createDirectories(file.getParent());
        String previous = Files.exists(file) ? Files.readString(file, StandardCharsets.UTF_8) : "";
        Files.writeString(file, previous + "// " + subject + "\n", StandardCharsets.UTF_8);
        gitOk(src, null, "add", "-A");
        Map<String, String> env = new LinkedHashMap<>();
        env.put("GIT_AUTHOR_NAME", author);
        env.put("GIT_AUTHOR_EMAIL", author.toLowerCase() + "@example.com");
        env.put("GIT_COMMITTER_NAME", author);
        env.put("GIT_COMMITTER_EMAIL", author.toLowerCase() + "@example.com");
        env.put("GIT_AUTHOR_DATE", date);
        env.put("GIT_COMMITTER_DATE", date);
        gitOk(src, env, "commit", "-q", "-m", subject);
        GitCli.Result head = git(src, null, "rev-parse", "HEAD");
        return head.out.trim();
    }

    @BeforeEach
    void setUp() throws Exception {
        Assumptions.assumeTrue(git(Path.of("."), null, "--version").code == 0, "本机没有可用的 git，跳过");

        src = tempDir.resolve("src-repo");
        Files.createDirectories(src);
        gitOk(src, null, "init", "-q", "-b", "main");
        // 6 条提交：Alice 3 条、Bob 3 条，时间从新到旧交错
        commit("c1 init", "Alice", "2026-12-01T09:00:00");
        commit("c2 bob", "Bob", "2026-12-02T09:00:00");
        commit("c3 alice", "Alice", "2026-12-03T09:00:00");
        commit("c4 bob", "Bob", "2026-12-04T09:00:00");
        commit("c5 alice", "Alice", "2026-12-05T09:00:00");
        commit("c6 bob", "Bob", "2026-12-06T09:00:00");

        AppPaths paths = mock(AppPaths.class);
        when(paths.getDataDir()).thenReturn(tempDir.resolve("data").toString());
        service = new GitCacheService(paths, mock(RepoService.class));

        repo = new Repo();
        repo.setId(1L);
        repo.setGitUrl(src.toAbsolutePath().toString());
        repo.setUsername(null);

        cache = tempDir.resolve("data").resolve("gitcache").resolve("1.git");
        Files.createDirectories(cache.getParent());
        gitOk(tempDir, null, "clone", "-q", "--bare", src.toAbsolutePath().toString(), cache.toAbsolutePath().toString());
    }

    @Test
    @DisplayName("分页：默认每页 10 条时返回全部 6 条，并按提交时间降序")
    void firstPageIsNewestFirst() {
        GitCacheService.CommitPage page = service.searchCommits(repo, "main", null, null, null, 1, 10, false);

        assertEquals(6, page.total, "应返回该分支全部提交数，而不是固定截断");
        assertEquals(6, page.commits.size());
        assertEquals(1, page.page);
        assertEquals(10, page.size);
        assertEquals("c6 bob", page.commits.get(0).subject, "最新提交应排第一（按提交时间降序）");
        assertEquals("c1 init", page.commits.get(5).subject, "最旧提交应排最后");
    }

    @Test
    @DisplayName("分页：每页 2 条时可按页切片，总数不变，末页 hasMore=false")
    void pagesSliceCorrectly() {
        GitCacheService.CommitPage p1 = service.searchCommits(repo, "main", null, null, null, 1, 2, false);
        GitCacheService.CommitPage p3 = service.searchCommits(repo, "main", null, null, null, 3, 2, false);
        GitCacheService.CommitPage beyond = service.searchCommits(repo, "main", null, null, null, 9, 2, false);

        assertEquals(2, p1.commits.size());
        assertEquals("c6 bob", p1.commits.get(0).subject);
        assertEquals("c5 alice", p1.commits.get(1).subject);
        assertEquals(6, p1.total);
        assertTrue((Boolean) p1.toMap().get("hasMore"), "还有第 2 页");

        assertEquals("c2 bob", p3.commits.get(0).subject, "第 3 页第 1 条是 c2");
        assertFalse((Boolean) p3.toMap().get("hasMore"), "末页不应再显示有下一页");

        assertTrue(beyond.commits.isEmpty(), "超出范围的页返回空列表");
        assertEquals(6, beyond.total);
    }

    @Test
    @DisplayName("过滤：按提交人只返回该作者的提交（总数同步收敛）")
    void filterByAuthor() {
        GitCacheService.CommitPage page = service.searchCommits(repo, "main", "Alice", null, null, 1, 10, false);

        assertEquals(3, page.total);
        assertEquals(3, page.commits.size());
        assertTrue(page.commits.stream().allMatch(c -> "Alice".equals(c.author)));
    }

    @Test
    @DisplayName("过滤：按起止时间只返回区间内的提交（含边界当天）")
    void filterByDateRange() {
        GitCacheService.CommitPage page = service.searchCommits(repo, "main", null,
                "2026-12-03", "2026-12-04", 1, 10, false);

        assertEquals(2, page.total, "只应命中 12-03 与 12-04 两条");
        assertEquals(List.of("c4 bob", "c3 alice"),
                page.commits.stream().map(c -> c.subject).toList(), "仍按提交时间降序");
    }

    @Test
    @DisplayName("过滤 + 分页同时生效：每页 1 条时 Alice 的 3 条可翻 3 页")
    void filterWithPaging() {
        GitCacheService.CommitPage p2 = service.searchCommits(repo, "main", "Alice", null, null, 2, 1, false);

        assertEquals(3, p2.total);
        assertEquals(1, p2.commits.size());
        assertEquals("c3 alice", p2.commits.get(0).subject);
    }

    @Test
    @DisplayName("兼容旧调用：limit=1 仍返回最新一条（扫描时按条件定位提交依赖它）")
    void compatListCommits() {
        List<GitCacheService.Commit> list = service.listCommits(repo, "main", null, null, null, 1);
        assertEquals(1, list.size());
        assertEquals("c6 bob", list.get(0).subject);
    }

    @Test
    @DisplayName("历史遗留缓存（没有 remote.origin.fetch）：强制刷新后能看到上游新提交")
    void refreshHealsLegacyCacheWithoutFetchRefspec() throws Exception {
        // 模拟线上历史缓存：clone 之后没有 remote.origin.fetch
        // （本地路径克隆时 Git 可能已带 refspec，先删干净；exit 5 = 本来就没有，属正常）
        GitCli.Result unset = git(tempDir, null, "--git-dir=" + cache, "config", "--unset-all", "remote.origin.fetch");
        assertTrue(unset.code == 0 || unset.code == 5, "清理 refspec 失败：" + unset.out);
        assertTrue(git(tempDir, null, "--git-dir=" + cache, "config", "--get", "remote.origin.fetch").code != 0,
                "测试前置条件：缓存不应带 remote.origin.fetch");

        String head = commit("c7 alice new", "Alice", "2026-12-07T09:00:00");

        GitCacheService.CommitPage page = service.searchCommits(repo, "main", null, null, null, 1, 10, true);

        assertEquals(7, page.total, "刷新后应看到上游新增的提交");
        assertEquals("c7 alice new", page.commits.get(0).subject);
        assertNull(service.fetchWarning(1L), "刷新成功不应有告警");
        // 缓存里的分支引用必须真的走到最新提交（原实现永远停在克隆那一刻）
        GitCli.Result cached = git(tempDir, null, "--git-dir=" + cache, "rev-parse", "refs/heads/main");
        assertEquals(head, cached.out.trim());
    }
}
