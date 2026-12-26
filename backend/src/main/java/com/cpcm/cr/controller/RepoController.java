package com.cpcm.cr.controller;

import com.cpcm.cr.common.Result;
import com.cpcm.cr.entity.Repo;
import com.cpcm.cr.service.GitCacheService;
import com.cpcm.cr.service.RepoService;
import com.cpcm.cr.service.SvnSourceService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 仓库接入：维护待扫描工程的 Git / SVN 地址与访问凭据（分支在发起扫描时选择）。
 *
 * <p>add by ydlixd 20261210：按仓库类型分流——Git 复用本地裸库缓存（{@link GitCacheService}），
 * SVN 直接走 {@link SvnSourceService} 的 svn ls / svn log；SVN 没有本地缓存，状态显示「无需缓存」。
 */
@RestController
@RequestMapping("/api/repos")
@RequiredArgsConstructor
public class RepoController {

    /** SVN 缺省缓存状态：SVN 没有裸库缓存模型，界面据此显示「无需缓存」。 */
    // add by ydlixd 20261210 命名规范：原名 CACHE_NA_VALUE 改为 cacheNotApplicable（YY-NAME-02）
    private static final String cacheNotApplicable = "NA";

    private final RepoService service;
    private final GitCacheService gitCache;
    private final SvnSourceService svnSource;

    @GetMapping
    public Result<?> list(@RequestParam(value = "projectId", required = false) Long projectId) {
        var list = service.list(projectId);
        // 附带缓存状态，界面可显示「已就绪 / 预热中 / 未缓存 / 无需缓存」，并据此决定是否预热
        for (var r : list) {
            r.setCacheState(RepoService.isSvn(r)
                    ? cacheNotApplicable : String.valueOf(gitCache.status(r.getId()).get("state")));
        }
        return Result.ok(list);
    }

    @GetMapping("/{id}")
    public Result<?> get(@PathVariable Long id) { return Result.ok(service.get(id)); }

    /**
     * 仓库提交列表（按提交人 / 起止日期过滤，按提交时间降序，带分页）。
     * 供扫描任务选择「要扫描哪一次提交」，首次访问会克隆裸仓库缓存，可能稍慢。
     * SVN 返回的是版本记录（sha 为版本号，shortSha 形如 r1234）。
     *
     * <p>add by ydlixd 20261215：原实现固定只返回最近 50 条、无总数、无法翻页，用户看不到更早历史；
     * 且 Git 缓存从未真正更新分支引用，Gitea 上的新提交查不到。现在：
     * <ul>
     *   <li>Git：按需刷新缓存（失败降级为本地缓存 + warning），返回精确 total 与分页数据；</li>
     *   <li>过滤口径：传了提交人/起止时间就只返回符合条件的提交，不传就是该分支全部提交；</li>
     *   <li>SVN：按 page*size 窗口取数后切片（总数未知时 total=-1，前端按 hasMore 翻页）。</li>
     * </ul>
     */
    @GetMapping("/{id}/commits")
    public Result<?> commits(@PathVariable Long id,
                             @RequestParam(value = "branch", required = false) String branch,
                             @RequestParam(value = "author", required = false) String author,
                             @RequestParam(value = "from", required = false) String from,
                             @RequestParam(value = "to", required = false) String to,
                             @RequestParam(value = "page", required = false) Integer page,
                             @RequestParam(value = "size", required = false) Integer size,
                             // 用户点「查询」时要求强制刷新；翻页传 0 复用缓存，避免每页都跑一次网络
                             @RequestParam(value = "refresh", required = false) Boolean refresh,
                             // 兼容旧调用：只给 limit 时等价于「第 1 页、每页 limit 条」
                             @RequestParam(value = "limit", required = false) Integer limit,
                             @RequestParam(value = "path", required = false) String path) {
        var repo = service.loadForScan(id);
        int pickedPage = page == null || page < 1 ? 1 : page;
        int pickedSize = size != null ? size : (limit != null ? limit : 10);
        pickedSize = Math.max(1, Math.min(pickedSize, 100));
        boolean force = refresh == null || refresh;
        String picked = branch == null || branch.isBlank() ? path : branch;
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("repo", repo.getName());
        body.put("branch", picked == null ? "" : picked);
        body.put("repoType", RepoService.normalizeType(repo.getRepoType()));
        if (RepoService.isSvn(repo)) {
            // SVN：一次取全量（受 cpcm.svn.log-max-revisions 保护）后分页，返回精确总数；
            // 与 Git 提交分页同一套字段，前端复用同一套分页与跨页勾选。
            var result = svnSource.searchRevisions(repo.getGitUrl(), picked, repo.getUsername(),
                    service.password(repo), author, from, to, pickedPage, pickedSize, force);
            body.putAll(result.toMap());
        } else {
            var result = gitCache.searchCommits(repo, picked, author, from, to, pickedPage, pickedSize, force);
            body.putAll(result.toMap());
        }
        return Result.ok(body);
    }

    /** 仓库分支列表（扫描时「第一个条件」必选分支）。首次会拉取缓存，可能稍慢；SVN 返回可扫描路径。 */
    @GetMapping("/{id}/branches")
    public Result<?> branches(@PathVariable Long id) {
        var repo = service.loadForScan(id);
        List<String> branches;
        String def;
        if (RepoService.isSvn(repo)) {
            branches = svnSource.listPaths(repo.getGitUrl(), repo.getUsername(), service.password(repo));
            def = SvnSourceService.defaultPath(branches);
        } else {
            branches = gitCache.listBranches(repo);
            def = branches.contains("main") ? "main"
                    : (branches.contains("master") ? "master" : (branches.isEmpty() ? "" : branches.get(0)));
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("repo", repo.getName());
        m.put("repoType", RepoService.normalizeType(repo.getRepoType()));
        m.put("branches", branches);
        m.put("defaultBranch", def);
        return Result.ok(m);
    }

    /** 预热仓库缓存（进仓库列表时后台调用，冷仓库先克隆好，首次选分支不再干等）。SVN 无需预热。 */
    @PostMapping("/preheat")
    public Result<?> preheatAll(@RequestParam(value = "projectId", required = false) Long projectId) {
        var list = service.list(projectId);
        int queued = 0;
        for (Repo r : list) {
            if (!Boolean.TRUE.equals(r.getEnabled())) continue;
            if (RepoService.isSvn(r)) continue;                  // SVN 直接导出，无本地缓存可预热
            String st = String.valueOf(gitCache.status(r.getId()).get("state"));
            if ("READY".equals(st) || "RUNNING".equals(st)) continue;
            gitCache.preheatAsync(r.getId());
            queued++;
            if (queued >= 5) break;              // 一次最多预热 5 个，避免磁盘/网络被打满
        }
        return Result.ok(Map.of("queued", queued, "message",
                queued == 0 ? "缓存已就绪或无待预热仓库" : "已开始后台预热 " + queued + " 个仓库"));
    }

    /** 单仓库预热状态（前端展示进度）。SVN 返回 NA（无需缓存）。 */
    @GetMapping("/{id}/cache")
    public Result<?> cache(@PathVariable Long id) {
        Repo repo = service.get(id);
        if (repo != null && RepoService.isSvn(repo)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("state", cacheNotApplicable);
            m.put("message", "SVN 仓库无需本地缓存，扫描时直接导出");
            m.put("updatedAt", "");
            return Result.ok(m);
        }
        return Result.ok(gitCache.status(id));
    }

    /**
     * 连通性测试（add by ydlixd 20261208；20261210 支持 SVN）。
     * 传表单值即可试：{ repoType, gitUrl, username, password, id? }；编辑既有仓库且口令留空时传 id 复用已存凭据。
     * 返回 { ok, message, elapsedMs, branchCount, branches, defaultBranch }。
     */
    @PostMapping("/test")
    public Result<?> test(@RequestBody Map<String, Object> body) {
        return Result.ok(service.testConnectivity(body));
    }

    /** 用已保存的仓库配置测连通性（列表页「测试」按钮用）。 */
    @PostMapping("/{id}/test")
    public Result<?> testSaved(@PathVariable Long id) {
        return Result.ok(service.testConnectivity(id));
    }

    @PostMapping
    public Result<?> create(@RequestBody Map<String, Object> body) {
        return Result.ok(service.create(body));
    }

    @PutMapping("/{id}")
    public Result<?> update(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        service.update(id, body);
        return Result.ok();
    }

    @DeleteMapping("/{id}")
    public Result<?> delete(@PathVariable Long id) {
        service.delete(id);
        return Result.ok();
    }
}
