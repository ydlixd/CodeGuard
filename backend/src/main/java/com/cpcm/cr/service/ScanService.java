// add by ydlixd 20261210 复核：文件较长，后续按职责拆分；本次不改结构（未改逻辑）
package com.cpcm.cr.service;

import com.cpcm.cr.config.AppPaths;
import com.cpcm.cr.entity.*;
import com.cpcm.cr.mapper.ScanMapper;
import com.cpcm.cr.util.CommentFilter;
import com.cpcm.cr.util.GitUrls;
import com.cpcm.cr.util.PathRules;
import com.cpcm.cr.util.TimeUtil;
import com.cpcm.cr.util.ZipSafeExtractor;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.*;

/**
 * 扫描引擎：安全解压、规则扫描、进度事件、问题落库、报告生成。
 *
 * <p>add by ydlixd 20261210 说明（QA-03 超大文件）：本文件较长（2300+ 行，QA-03 为提示级），本次不重构，
 * 以免牵动扫描主链路；后续可按职责拆分为「任务创建与调度」「解压/检出」「规则匹配」「问题落库与统计」等类。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ScanService {

    private final ScanMapper mapper;
    private final SkillService skillService;
    private final ReportService reportService;
    private final AppPaths paths;
    private final com.cpcm.cr.mapper.ProjectMapper projectMapper;
    private final com.cpcm.cr.mapper.RepoMapper repoMapper;
    private final RepoService repoService;
    private final GitCacheService gitCache;
    // add by ydlixd 20261210：SVN 仓库拉取（导出指定路径/版本）
    private final SvnSourceService svnSource;
    // add by ydlixd 20261210：未使用代码分析（独立于技能规则，只产出提示级问题并放行）
    private final DeadCodeAnalyzer deadCodeAnalyzer;
    private final ScaAnalyzer scaAnalyzer;
    private final ScanConfigService scanConfigService;
    private final org.springframework.context.ApplicationEventPublisher events;
    // add by ydlixd 20261209：联网模式的大模型审计与联网检测
    private final AiAuditService aiAuditService;
    private final ModelConfigService modelConfigService;
    // add by ydlixd 20261210：AI 复审完成后清理图形分析缓存，确保页面展示复审后的最终结果
    private final AnalysisService analysisService;
    // add by ydlixd 20261210 SEC-09：规则正则安全（RE2 预筛 + 单技能时间预算）
    private final com.cpcm.cr.util.RegexSafety regexSafety;
    // add by ydlixd 20261211：技能定义编译（字段兜底 / 扩展名转义 / 正则安全 / 启停 / 告警）已拆到 SkillCompiler
    private final SkillCompiler skillCompiler;
    // add by ydlixd 20261210：后台任务完成后的站内消息通知（右上角铃铛）
    private final NoticeService noticeService;

    private final ObjectMapper objectMapper = new ObjectMapper();

    // add by ydlixd 20261211：运行中 / 暂停 / 终止 / AI 复审中的内存标记已集中到 ScanRuntimeState。
    // 这些标记只保证「单进程内」互斥（H2 文件库本身也不支持多节点），集中后若将来要上集群，
    // 只需替换 ScanRuntimeState 的实现，不必在本类里逐个方法找读写点。

    /**
     * AI 复审线程池（异步执行，界面轮询进度与日志）。
     *
     * <p>add by ydlixd 20261208 修复 CONC-02：改为类级共享线程池。
     * 原风险：池对象是实例字段，一旦有人把本服务改成非单例（或在测试里反复 new），
     * 每份实例都会新建 2 条常驻线程且从不关闭，形成线程泄漏。
     * 新行为：{@code static final} 全进程一份，应用关闭时由 {@link #shutdownPools()} 优雅关闭。
     */
    private static final java.util.concurrent.ExecutorService REVIEW_POOL =
            java.util.concurrent.Executors.newFixedThreadPool(2, r -> {
                Thread t = new Thread(r, "ai-review");
                t.setDaemon(true);
                return t;
            });

    /** 用户终止扫描：抛到 run() 顶层按「已终止」收尾，而不是记成扫描失败。 */
    static class ScanCancelledException extends RuntimeException {
        ScanCancelledException(String message) { super(message); }
    }

    private final org.springframework.transaction.PlatformTransactionManager txManager;

    /** Git 主机白名单（逗号分隔，可写完整主机名或以 . 开头的后缀）；为空表示不限制。 */
    @Value("${cpcm.git.allowed-hosts:}")
    private String gitAllowedHosts;

    /** Git 克隆超时（分钟），避免恶意/失联仓库把扫描线程永久挂住。 */
    @Value("${cpcm.git.timeout-minutes:15}")
    private int gitTimeoutMinutes;

    // add by ydlixd 20261210：SVN 主机/端口策略与 Git 分开配置（默认沿用 Git 的配置）
    @Value("${cpcm.svn.allowed-hosts:}")
    private String svnAllowedHosts;
    @Value("${cpcm.svn.allow-private:true}")
    private boolean svnAllowPrivate;
    @Value("${cpcm.svn.allowed-ports:}")
    private String svnAllowedPorts;

    /**
     * add by ydlixd 20261210：是否忽略「注释掉的代码」中的命中（默认开启）。
     * 需求：扫描时被注释掉的代码不检测、直接放行；如需恢复旧口径可设 CPCM_SCAN_IGNORE_COMMENTS=false。
     */
    @Value("${cpcm.scan.ignore-comments:true}")
    private boolean ignoreComments;

    // add by ydlixd 20261210 SEC-16：资源配额（并发扫描数、单任务文件数上限），防止单机被拖垮
    @Value("${cpcm.scan.max-concurrent:2}")
    private int maxConcurrentScans;
    @Value("${cpcm.scan.max-files:20000}")
    private int maxScanFiles;




    /**
     * 单批装载的源码总字节上限（add by ydlixd 20261211）。
     *
     * <p>原问题：全部文件一次性读入 Map&lt;File,String&gt;，峰值约为源码总字节的 2~3 倍，
     * 大工程容易 OOM。现改为按批装载：一批扫完立即释放，峰值被限制在本配置值附近。
     * 调大可以略微减少批次数（略快），调小可以进一步压低内存；扫描口径不受影响。
     */
    @Value("${cpcm.scan.batch-bytes:33554432}")
    private long batchBytes;

    /**
     * add by ydlixd 20261214：按提交扫描时的扫描范围口径。
     *
     * <p>原问题：勾选 Git 提交后只把工作区检出到该提交，扫描仍然枚举整棵树，
     * 「选了 2 个提交、只改了 3 个文件」也会扫完整工程，用户看到的就是「还是扫了全量代码」。
     *
     * <p>默认 {@code diff}：只扫描所选提交相对父提交改动的文件（增量）；
     * 需要恢复旧行为（该提交的整树快照）时设置 {@code CPCM_SCAN_COMMIT_SCOPE=snapshot}，无需改包。
     */
    @Value("${cpcm.scan.commit-scope:diff}")
    private String commitScopeMode;

    private volatile java.util.concurrent.Semaphore scanPermits;

    private java.util.concurrent.Semaphore scanPermits() {
        java.util.concurrent.Semaphore s = scanPermits;
        if (s == null) {
            synchronized (this) {
                if (scanPermits == null) {
                    scanPermits = new java.util.concurrent.Semaphore(Math.max(1, maxConcurrentScans), true);
                }
                s = scanPermits;
            }
        }
        return s;
    }

    /**
     * 规则库与漏洞库文件：即使扩展名匹配也跳过，避免「规则扫自己」的自指误报。
     * （add by ydlixd 20261211：技能包扫描仍在使用，随技能编译拆分后保留在本类。）
     */
    private static final Set<String> RULE_LIB_FILES = Set.of("builtin-skills.json", "sca-vuln-db.json",
            "vendor-public.pem", "pom.xml", "package-lock.json", "package.json");

    /** 云主机元数据等敏感地址，即使配置了白名单也一律拒绝，降低 SSRF 影响面。 */
    private static final Set<String> ALWAYS_BLOCKED_HOSTS = Set.of(
            "169.254.169.254", "metadata.google.internal", "metadata", "100.100.100.200", "0.0.0.0");

    // ------------------------------------------------------------------
    // 任务创建：压缩包 / 仓库接入 / 重扫
    // ------------------------------------------------------------------

    /** 压缩包上传发起扫描（projectId 为空表示未选择项目，兼容旧接口）。 */
    public ScanTask createTask(Long projectId, MultipartFile file, String mode, String skillIds) {
        return createTask(projectId, file, mode, skillIds, null);
    }

    public ScanTask createTask(Long projectId, MultipartFile file, String mode, String skillIds, String scanType) {
        Project project = requireProject(projectId, false);
        String uploadName = file == null ? null : PathRules.sanitizeFileName(file.getOriginalFilename());
        ScanTask t = newTaskRow(project, null,
                project == null ? (uploadName != null ? uploadName : "代码扫描") : project.getName(),
                "zip", null, null, mode, skillIds, null, nextRunNo(project == null ? null : project.getId()), scanType);
        if (file != null) saveUpload(t, file, uploadName);
        return t;
    }

    /** 旧接口兼容：项目名文本 + 可选 Git 参数（不走仓库管理，凭据只用于本次拉取）。 */
    public ScanTask createTask(String projectName, String sourceType, MultipartFile file, String gitUrl,
                               String branch, String username, String password, String mode, String skillIds) {
        return createTask(projectName, sourceType, file, gitUrl, branch, username, password, mode, skillIds, null);
    }

    public ScanTask createTask(String projectName, String sourceType, MultipartFile file, String gitUrl,
                               String branch, String username, String password, String mode, String skillIds,
                               String scanType) {
        String uploadName = file == null ? null : PathRules.sanitizeFileName(file.getOriginalFilename());
        String name = projectName == null || projectName.isBlank()
                ? (uploadName != null ? uploadName : "代码扫描") : projectName.trim();
        ScanTask t = newTaskRow(null, null, name, sourceType == null ? "zip" : sourceType,
                gitUrl, null, mode, skillIds, null, nextRunNo(null), scanType);
        if (file != null) saveUpload(t, file, uploadName);
        return t;
    }

    /** 仓库接入发起扫描：地址/分支/凭据在扫描启动时从仓库配置读取（含解密）。 */
    public ScanTask createRepoTask(Long projectId, Long repoId, String mode, String skillIds) {
        return createRepoTask(projectId, repoId, null, mode, skillIds, null, null, null, null);
    }

    /**
     * 仓库接入发起扫描（支持按提交筛选）：提交人 / 提交日期范围 / SHA1。
     * 有筛选条件时扫描时会解析出具体提交并检出，否则扫描默认分支最新版本。
     */
    public ScanTask createRepoTask(Long projectId, Long repoId, String branch, String mode, String skillIds,
                                   String author, String since, String until, String sha) {
        return createRepoTask(projectId, repoId, branch, mode, skillIds, author, since, until, sha, null);
    }

    public ScanTask createRepoTask(Long projectId, Long repoId, String branch, String mode, String skillIds,
                                   String author, String since, String until, String sha, String scanType) {
        return createRepoTask(projectId, repoId, branch, mode, skillIds, author, since, until, sha, scanType, null);
    }

    /**
     * 仓库接入发起扫描（支持多提交）：shas 为逗号分隔的提交列表，逐个检出后分别扫描。
     * 有 shas 时优先按多提交处理；否则按单 SHA / 作者日期筛选；都不填则扫描所选分支最新版本。
     */
    public ScanTask createRepoTask(Long projectId, Long repoId, String branch, String mode, String skillIds,
                                   String author, String since, String until, String sha, String scanType,
                                   String shas) {
        Project project = requireProject(projectId, true);
        Repo repo = repoService.loadForScan(repoId);
        if (!Objects.equals(repo.getProjectId(), projectId)) {
            throw new com.cpcm.cr.common.BizException("该仓库不属于所选项目，请重新选择");
        }
        // add by ydlixd 20261210：按仓库类型分流——SVN 用路径 + 版本号，Git 用分支 + 提交
        if (RepoService.isSvn(repo)) {
            return createSvnRepoTask(project, repo, branch, mode, skillIds, author, since, until, sha, scanType, shas);
        }
        validateGitFriendly(repo.getGitUrl());
        // 分支是 Git 扫描的第一个必选项：校验存在性（同时确保缓存已就绪）
        String pickedBranch = gitCache.requireBranch(repo, branch);
        if (sha != null && !sha.isBlank() && sha.trim().length() < 4) {
            throw new com.cpcm.cr.common.BizException("Git SHA 至少 4 位（可填短 SHA）");
        }
        String shaList = cleanShaList(shas);
        if (shaList != null && shaList.split(",").length > 50) {
            throw new com.cpcm.cr.common.BizException("一次最多勾选 50 个提交");
        }
        ScanTask t = newTaskRow(project, repo.getId(), project.getName(), "git", repo.getGitUrl(),
                null, mode, skillIds, null, nextRunNo(project.getId()), scanType);
        t.setGitBranch(pickedBranch);
        t.setGitShas(shaList);
        t.setGitShaFilter(shaList != null ? null : blankToNull(sha));
        t.setGitAuthorFilter(blankToNull(author));
        t.setGitSince(blankToNull(since));
        t.setGitUntil(blankToNull(until));
        if (shaList != null) saveGitShas(t, shaList);
        if (t.getGitShaFilter() != null || t.getGitAuthorFilter() != null
                || t.getGitSince() != null || t.getGitUntil() != null) {
            mapper.updateGitFilter(t.getId(), t.getGitShaFilter(), t.getGitAuthorFilter(),
                    t.getGitSince(), t.getGitUntil());
        }
        mapper.updateGitBranch(t.getId(), pickedBranch);
        return t;
    }

    /**
     * SVN 仓库发起扫描（add by ydlixd 20261210）。
     *
     * <p>与 Git 的对应关系：分支 → 可扫描路径（trunk / branches/x / tags/x / 子目录）；
     * 提交 SHA → SVN 版本号（正整数）；多提交 → 多版本号逐个导出后分别扫描。
     */
    private ScanTask createSvnRepoTask(Project project, Repo repo, String branch, String mode, String skillIds,
                                       String author, String since, String until, String sha, String scanType,
                                       String shas) {
        validateSvnFriendly(repo.getGitUrl());
        String password = repoService.password(repo);
        // 路径必选（与服务端 svn ls 结果比对，杜绝把任意路径拼进 URL）
        String pickedPath = svnSource.requirePath(repo.getGitUrl(), branch, repo.getUsername(), password);
        String revList = cleanRevisionList(shas);
        if (revList != null && revList.split(",").length > 50) {
            throw new com.cpcm.cr.common.BizException("一次最多勾选 50 个版本");
        }
        String single = blankToNull(sha);
        if (single != null) SvnSourceService.parseRevision(single);
        if (revList != null) {
            for (String r : revList.split(",")) SvnSourceService.parseRevision(r);
        }
        ScanTask t = newTaskRow(project, repo.getId(), project.getName(), "svn", repo.getGitUrl(),
                null, mode, skillIds, null, nextRunNo(project.getId()), scanType);
        t.setGitBranch(pickedPath);
        t.setGitShas(revList);
        t.setGitShaFilter(revList != null ? null : single);
        t.setGitAuthorFilter(blankToNull(author));
        t.setGitSince(blankToNull(since));
        t.setGitUntil(blankToNull(until));
        if (revList != null) saveGitShas(t, revList);
        mapper.updateGitBranch(t.getId(), pickedPath);
        if (t.getGitShaFilter() != null || t.getGitAuthorFilter() != null
                || t.getGitSince() != null || t.getGitUntil() != null) {
            mapper.updateGitFilter(t.getId(), t.getGitShaFilter(), t.getGitAuthorFilter(),
                    t.getGitSince(), t.getGitUntil());
        }
        return t;
    }

    /** 规范化多版本入参：支持逗号/分号/空白分隔，逐个校验为正整数、去重并保持顺序。 */
    private static String cleanRevisionList(String revisions) {
        if (revisions == null || revisions.isBlank()) return null;
        java.util.LinkedHashSet<String> set = new java.util.LinkedHashSet<>();
        for (String s : revisions.split("[,;\\s]+")) {
            // add by ydlixd 20261210 命名规范：原名 v 改为 revisionText（YY-NAME-02）
            String revisionText = s.trim();
            if (revisionText.isEmpty()) continue;
            set.add(String.valueOf(SvnSourceService.parseRevision(revisionText)));
        }
        return set.isEmpty() ? null : String.join(",", set);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    /** 规范化多提交入参：支持逗号/分号/空白分隔，去重并保持顺序。 */
    private static String cleanShaList(String shas) {
        if (shas == null || shas.isBlank()) return null;
        java.util.LinkedHashSet<String> set = new java.util.LinkedHashSet<>();
        for (String s : shas.split("[,;\\s]+")) {
            // add by ydlixd 20261210 命名规范：原名 v 改为 shaText（YY-NAME-02）
            String shaText = s.trim();
            if (shaText.length() >= 4) set.add(shaText);
        }
        return set.isEmpty() ? null : String.join(",", set);
    }

    /**
     * 重扫：沿用原任务的来源（仓库 / 压缩包）、项目与技能设置，生成新一次扫描记录。
     * Git 任务重扫时按仓库当前配置重新拉取（凭据轮换后无需改任务）；压缩包任务复用原上传包。
     */
    public ScanTask createRescanTask(String taskId) {
        ScanTask old = mapper.getTask(taskId);
        if (old == null) throw new com.cpcm.cr.common.BizException("原任务不存在");
        Project project = old.getProjectId() == null ? null : projectMapper.getProject(old.getProjectId());
        if (isRepoSource(old.getSourceType())) {
            Repo repo = old.getRepoId() == null ? null : repoMapper.getRepo(old.getRepoId());
            String url = repo != null ? repo.getGitUrl() : old.getGitUrl();
            String sourceType = repo != null
                    ? (RepoService.isSvn(repo) ? "svn" : "git") : old.getSourceType();
            if (url == null || url.isBlank()) {
                throw new com.cpcm.cr.common.BizException("原任务没有可复用的仓库地址，请重新选择仓库发起扫描");
            }
            if ("svn".equals(sourceType)) validateSvnFriendly(url);
            else validateGitFriendly(url);
            Long repoId = repo == null ? null : repo.getId();
            ScanTask rt = newTaskRow(project, repoId, old.getProjectName(), sourceType, url,
                    null, old.getScanMode(), old.getSkillIds(), old.getId(),
                    nextRunNo(old.getProjectId()), old.getScanType());
            rt.setGitBranch(old.getGitBranch());
            rt.setGitShaFilter(old.getGitShaFilter());
            rt.setGitAuthorFilter(old.getGitAuthorFilter());
            rt.setGitSince(old.getGitSince());
            rt.setGitUntil(old.getGitUntil());
            rt.setGitShas(old.getGitShas());
            mapper.updateGitBranch(rt.getId(), old.getGitBranch());
            mapper.updateGitFilter(rt.getId(), old.getGitShaFilter(), old.getGitAuthorFilter(),
                    old.getGitSince(), old.getGitUntil());
            if (old.getGitShas() != null && !old.getGitShas().isBlank()) {
                saveGitShas(rt, old.getGitShas());
            }
            return rt;
        }
        // 压缩包：原始上传包仍在则直接复用，不再要求重新上传
        String pkg = PathRules.sanitizeFileName(old.getPackageName());
        if (old.getPackageName() == null || old.getPackageName().isBlank() || !uploadExists(pkg)) {
            throw new com.cpcm.cr.common.BizException(
                    "原始压缩包已在扫描完成后按清理策略删除，无法重扫；请重新上传代码发起新的扫描");
        }
        ScanTask t = newTaskRow(project, null, old.getProjectName(), "zip", null,
                null, old.getScanMode(), old.getSkillIds(), old.getId(),
                nextRunNo(old.getProjectId()), old.getScanType());
        t.setPackageName(pkg);
        mapper.updatePackageName(t.getId(), pkg);
        return t;
    }

    /** 地址校验失败转成可直接展示的业务异常（而不是"系统异常 + 追踪码"）。 */
    private void validateGitFriendly(String url) {
        try {
            GitUrls.validate(url, gitAllowedHosts);
        } catch (IllegalArgumentException e) {
            throw new com.cpcm.cr.common.BizException(e.getMessage());
        }
    }

    // add by ydlixd 20261210：SVN 地址校验（同样在本系统主机白名单/端口策略内）
    private void validateSvnFriendly(String url) {
        try {
            GitUrls.validateSvn(url, svnAllowedHosts, svnAllowPrivate, svnAllowedPorts);
        } catch (IllegalArgumentException e) {
            throw new com.cpcm.cr.common.BizException(e.getMessage());
        }
    }

    // add by ydlixd 20261211：来源判定与展示名统一到 AuditLabels（扫描/审计/报告同一口径），
    // 原实现这里另写一份，和 AuditService 里的同名方法存在「改一处漏一处」的风险。
    private static boolean isRepoSource(String sourceType) {
        return AuditLabels.isRepoSource(sourceType);
    }

    private static String sourceLabel(String sourceType) {
        return AuditLabels.sourceLabel(sourceType);
    }
    private Project requireProject(Long projectId, boolean required) {
        if (projectId == null) {
            if (required) throw new com.cpcm.cr.common.BizException("请选择项目");
            return null;
        }
        Project p = projectMapper.getProject(projectId);
        if (p == null) throw new com.cpcm.cr.common.BizException("项目不存在，请重新选择");
        if (!Boolean.TRUE.equals(p.getEnabled())) throw new com.cpcm.cr.common.BizException("项目已停用，请先在「项目管理」中启用");
        return p;
    }

    private ScanTask newTaskRow(Project project, Long repoId, String projectName, String sourceType,
                                String gitUrl, String unusedBranch, String mode, String skillIds,
                                String parentTaskId) {
        return newTaskRow(project, repoId, projectName, sourceType, gitUrl, unusedBranch, mode, skillIds,
                parentTaskId, nextRunNo(project == null ? null : project.getId()), null);
    }

    private ScanTask newTaskRow(Project project, Long repoId, String projectName, String sourceType,
                                String gitUrl, String unusedBranch, String mode, String skillIds,
                                String parentTaskId, int runNo) {
        return newTaskRow(project, repoId, projectName, sourceType, gitUrl, unusedBranch, mode, skillIds,
                parentTaskId, runNo, null);
    }

    private ScanTask newTaskRow(Project project, Long repoId, String projectName, String sourceType,
                                String gitUrl, String unusedBranch, String mode, String skillIds,
                                String parentTaskId, int runNo, String scanType) {
        ScanTask t = new ScanTask();
        t.setId(new SimpleDateFormat("yyyyMMddHHmmss").format(new Date()) + "-" + UUID.randomUUID().toString().substring(0, 6));
        t.setProjectName(projectName == null || projectName.isBlank() ? "代码扫描" : projectName.trim());
        t.setProjectId(project == null ? null : project.getId());
        t.setRepoId(repoId);
        t.setRunNo(runNo);
        t.setParentTaskId(parentTaskId);
        t.setSourceType(sourceType == null ? "zip" : sourceType);
        t.setGitUrl(gitUrl);
        t.setScanMode(resolveScanMode(mode));
        t.setScanType(com.cpcm.cr.util.ScanTypes.normalizeCsv(scanType));
        t.setStatus("PENDING");
        t.setProgress(0);
        t.setMessage("任务已创建");
        t.setSkillIds(skillIds == null || skillIds.isBlank() ? "ALL" : skillIds);
        t.setCreatedAt(TimeUtil.now());
        mapper.insertTask(t);
        return t;
    }

    private int nextRunNo(Long projectId) {
        if (projectId == null) return 1;
        Integer n = mapper.nextRunNo(projectId);
        return n == null || n < 1 ? 1 : n;
    }

    /**
     * add by ydlixd 20261209：扫描固定执行本地技能规则。
     * AI 复审改为任务完成后由用户手动发起，不再在扫描时自动送审。
     */
    private String resolveScanMode(String mode) {
        return "offline";
    }

    /** 持久化上传包：文件名已净化，只保留末段文件名，杜绝 ../../ 之类路径穿越。 */
    private void saveUpload(ScanTask t, MultipartFile file, String uploadName) {
        try {
            String saved = t.getId() + "_" + uploadName;
            Path uploadRoot = Paths.get(new File(paths.getUploadDir()).getAbsolutePath()).toAbsolutePath().normalize();
            Files.createDirectories(uploadRoot);
            Path dest = uploadRoot.resolve(saved).normalize();
            if (!dest.startsWith(uploadRoot)) throw new IOException("非法文件名");
            try (InputStream in = file.getInputStream()) {
                Files.copy(in, dest, StandardCopyOption.REPLACE_EXISTING);
            }
            t.setPackageName(saved);
            mapper.updatePackageName(t.getId(), saved);
        } catch (IOException e) {
            throw new IllegalStateException("保存上传文件失败：" + e.getMessage());
        }
    }

    @Async
    public void run(String taskId, String gitUrl, String branch, String username, String password) {
        ScanTask task = mapper.getTask(taskId);
        ScanRuntimeState.markRunning(taskId);
        boolean permit = false;
        try {
            // SEC-16：并发扫描配额——超过上限时任务排队（界面显示「排队中」），避免同时跑多个大工程
            java.util.concurrent.Semaphore sem = scanPermits();
            if (!sem.tryAcquire()) {
                updateStatus(taskId, "PENDING", 0, "扫描任务排队中（并发上限 " + Math.max(1, maxConcurrentScans) + "）");
                event(taskId, 0, "排队", "等待其他扫描任务结束（并发上限 " + Math.max(1, maxConcurrentScans) + "）");
                sem.acquire();
            }
            permit = true;
            // add by ydlixd 20261210：记录本次扫描的实际开始时间（排队任务在真正开跑时才写入），
            // 列表「开始时间」与「耗时」改按 started_at → finished_at 计算，不再用创建时间。
            markStarted(taskId);
            event(taskId, 5, "初始化", "开始扫描任务");
            log(taskId, "INFO", "初始化", "任务 " + taskId + " 开始，来源：" + sourceLabel(task.getSourceType()));
            updateStatus(taskId, "RUNNING", 10, "准备代码");
            // add by ydlixd 20261209：暂停 / 终止检查点
            checkpoint(taskId);

            // 1. 准备源码目录：每个任务独占 work/<任务号>，进入前先清空，
            //    确保本次扫描只可能看到本次代码，不会复用任何历史残留。
            Path work = Paths.get(paths.getWorkDir(), taskId).toAbsolutePath().normalize();
            deleteTree(work);
            Files.createDirectories(work);
            // add by ydlixd 20261214：按提交增量扫描。
            // 原问题：勾选 Git 提交后只改变了检出的基线快照，扫描范围仍是整棵树，
            //        用户选了「只改两条文件的提交」，扫描文件数却等于整个工程，看起来就是"还是扫全量代码"。
            // 新行为：commitFiles 收集所选提交相对父提交改动的文件（多提交带 commits/<短SHA>/ 前缀），
            //        文件枚举只解析这些路径；CPCM_SCAN_COMMIT_SCOPE=snapshot 可恢复整树快照口径。
            boolean commitDiffScope = !"snapshot".equalsIgnoreCase(
                    commitScopeMode == null ? "" : commitScopeMode.trim());
            Set<String> commitFiles = new LinkedHashSet<>();
            boolean incremental = false;
            if ("svn".equals(task.getSourceType())) {
                // add by ydlixd 20261210：SVN 任务按「路径 + 版本号」导出源码
                prepareSvnSource(task, work);
            } else if ("git".equals(task.getSourceType())) {
                if (task.getGitShas() != null && !task.getGitShas().isBlank() && task.getRepoId() != null) {
                    // 多提交扫描：逐个提交检出到 work/commits/<短SHA>/src，报告里路径带提交前缀，便于区分
                    Repo repo = repoMapper.getRepo(task.getRepoId());
                    if (repo == null) throw new IllegalStateException("任务关联的仓库已被删除");
                    List<String> shas = new ArrayList<>();
                    for (String s : task.getGitShas().split(",")) if (!s.isBlank()) shas.add(s.trim());
                    event(taskId, 15, "Git 拉取", "正在检出 " + shas.size() + " 个提交");
                    List<String> done = new ArrayList<>();
                    // add by ydlixd 20261210 命名规范：原名 i 改为 commitIdx（YY-NAME-02）
                    int commitIdx = 0;
                    for (String sha : shas) {
                        commitIdx++;
                        GitCacheService.Commit c = gitCache.resolve(repo, task.getGitBranch(), sha, null, null, null);
                        String shortSha = c == null || c.shortSha == null
                                ? sha.substring(0, Math.min(8, sha.length())) : c.shortSha;
                        Path target = work.resolve("commits").resolve(shortSha);
                        event(taskId, 15 + Math.min(14, commitIdx), "Git 拉取", "检出提交 " + commitIdx + "/" + shas.size() + "：" + shortSha);
                        gitCache.checkoutInto(repo, task.getGitBranch(), c == null ? sha : c.sha, target);
                        done.add(shortSha);
                        // add by ydlixd 20261214：只把该提交改动的文件纳入扫描范围（增量口径）
                        List<String> changed = commitDiffScope
                                ? gitCache.changedFiles(repo, c == null ? sha : c.sha) : List.of();
                        for (String rel : changed) commitFiles.add("commits/" + shortSha + "/" + rel);
                        log(taskId, "INFO", "Git 拉取", "已检出 " + shortSha
                                + (c == null ? "" : " 作者 " + c.author + " 日期 " + c.date)
                                + (commitDiffScope ? "；该提交变更文件 " + changed.size() + " 个（按提交增量：仅扫描变更文件）" : ""));
                    }
                    GitCacheService.Commit first = gitCache.resolve(repo, task.getGitBranch(), shas.get(0), null, null, null);
                    recordCommit(task, first);
                    incremental = commitDiffScope;
                    log(taskId, "INFO", "Git 拉取", "多提交扫描，共检出 " + done.size() + " 个提交：" + String.join("、", done));
                } else if (hasGitFilter(task) && task.getRepoId() != null) {
                    Repo repo = repoMapper.getRepo(task.getRepoId());
                    if (repo == null) throw new IllegalStateException("任务关联的仓库已被删除");
                    event(taskId, 15, "Git 拉取", "正在按条件检出提交");
                    GitCacheService.Commit pick = gitCache.resolve(repo, task.getGitBranch(), task.getGitShaFilter(),
                            task.getGitAuthorFilter(), task.getGitSince(), task.getGitUntil());
                    GitCacheService.Commit actual = gitCache.checkout(repo, task.getGitBranch(),
                            pick == null ? null : pick.sha, work);
                    recordCommit(task, actual);
                    // add by ydlixd 20261214：单提交（按 SHA / 提交人 / 日期定位到的提交）同样只扫该提交改动的文件
                    if (commitDiffScope && actual != null) {
                        List<String> changed = gitCache.changedFiles(repo, actual.sha);
                        commitFiles.addAll(changed);
                        incremental = true;
                        log(taskId, "INFO", "Git 拉取", "已检出提交 " + actual.shortSha
                                + " 作者 " + actual.author + " 日期 " + actual.date
                                + "；该提交变更文件 " + changed.size() + " 个（按提交增量：仅扫描变更文件）");
                    } else {
                        log(taskId, "INFO", "Git 拉取", "已检出提交 " + (actual == null ? "-" : actual.shortSha
                                + " 作者 " + actual.author + " 日期 " + actual.date));
                    }
                } else {
                    String[] git = resolveGit(task, gitUrl, branch, username, password);
                    cloneGit(taskId, git[0], git[1], git[2], git[3], work);
                    recordCommit(task, gitCache.head(work.resolve("src")));
                }
            } else {
                File uploaded = uploadFile(task.getPackageName());
                unzipSafe(uploaded, work.resolve("src").toFile(), taskId);
            }
            event(taskId, 30, "代码准备", "代码解压完成，开始枚举文件");
            log(taskId, "INFO", "代码准备", "源码目录：" + work);
            if (incremental) {
                // 扫描口径落库：任务列表/任务详情/报告据此标注「按提交增量」，让用户能核对范围而不是靠猜
                try {
                    mapper.updateScanScope(taskId, "commit");
                } catch (Exception ex) {
                    log.debug("写回扫描口径失败 taskId={}：{}", taskId, ex.getMessage());
                }
                log(taskId, "INFO", "扫描口径", "按提交增量扫描：只扫描所选提交改动的文件"
                        + "（需要恢复「该提交整树快照」口径时设置 CPCM_SCAN_COMMIT_SCOPE=snapshot）");
            }

            // 2. 枚举文件：扫描根统一为 work/<任务号>/src（不存在时回落 work/<任务号>）
            Path root = work.resolve("src");
            if (!Files.isDirectory(root)) root = work;
            log(taskId, "INFO", "文件枚举", "扫描根目录：" + root);
            List<File> files = new ArrayList<>();
            com.cpcm.cr.util.ScanFilter scanFilter = scanConfigService.filterFor(task.getProjectId());
            if (scanFilter.isActive()) {
                log(taskId, "INFO", "扫描配置", "已应用项目级包含/排除规则");
            }
            if (incremental) {
                // add by ydlixd 20261214：按变更清单枚举（而不是递归整棵树），过滤口径与全量扫描完全一致
                files.addAll(SourceEnumerator.collectPaths(root.toFile(), commitFiles, maxScanFiles, scanFilter));
                log(taskId, "INFO", "文件枚举", "提交变更文件 " + commitFiles.size() + " 个，其中可扫描 " + files.size()
                        + " 个（已删除/非源码/被排除的文件不参与规则匹配）");
            } else {
                collectFiles(root, root.toFile(), files, 0, scanFilter);
            }
            log(taskId, "INFO", "文件枚举", "共发现 " + files.size() + " 个可扫描文件");
            if (scanFilter.isActive() && (scanFilter.getSkippedDirs() > 0 || scanFilter.getSkippedFiles() > 0)) {
                log(taskId, "INFO", "扫描配置", "枚举阶段剪枝：跳过目录 " + scanFilter.getSkippedDirs()
                        + " 个、文件 " + scanFilter.getSkippedFiles() + " 个（未读取内容、未参与规则匹配）");
            }
            event(taskId, 40, "文件枚举", "发现 " + files.size() + " 个文件");
            if (incremental && files.isEmpty()) {
                // 增量口径允许「0 个可扫描文件」：提交只改了文档/二进制/被排除目录时不应报错，
                // 但必须留痕，避免用户看到问题数为 0 却不知道为什么（add by ydlixd 20261214）
                log(taskId, "WARN", "扫描口径", "所选提交没有可扫描的代码变更（变更文件 " + commitFiles.size()
                        + " 个，均为已删除/非源码/被排除的文件）；本次将按 0 个文件正常完成");
            }

            // 3. 校验可读性并统计规模（add by ydlixd 20261211：改为按批装载，不再一次性常驻全部源码）
            //    原问题：Map<File,String> 装下全部文件，峰值约为源码总字节的 2~3 倍，大工程容易 OOM。
            //    现改为：这里只确认「能读」并统计行数/字节数，内容按批装载（见 loadBatch），扫完即释放。
            //    统计口径与原来一致：读取失败的文件不计入文件数，避免覆盖率高估。
            List<File> readable = new ArrayList<>();
            int totalLines = 0;
            long totalBytes = 0;
            int unreadable = 0;
            for (File f : files) {
                checkpoint(taskId);   // add by ydlixd 20261209：暂停 / 终止检查点
                try {
                    long size = Files.size(f.toPath());
                    totalLines += com.cpcm.cr.util.SourceBatchLoader.countLines(f);
                    totalBytes += size;
                    readable.add(f);
                } catch (Exception e) {
                    unreadable++;
                    if (unreadable <= 5) {
                        log(taskId, "WARN", "读取文件", "读取失败已跳过：" + f.getName() + "（" + e.getMessage() + "）");
                    }
                }
            }
            if (unreadable > 0) {
                log(taskId, "WARN", "读取文件", "共 " + unreadable + " 个文件读取失败，未参与规则匹配；"
                        + "报告中的文件数按实际读取数统计，避免覆盖率高估");
            }
            int scannedFiles = readable.size();
            updateTaskSafe(taskWithStats(taskId, scannedFiles, totalLines));
            log(taskId, "INFO", "读取文件", "可扫描文件 " + scannedFiles + " 个，共 "
                    + (totalBytes < 1048576L ? (totalBytes / 1024) + " KB"
                       : String.format(java.util.Locale.ROOT, "%.1f MB", totalBytes / 1048576.0))
                    + "；按批装载（单批上限 " + (Math.max(1, batchBytes) / 1048576) + " MB）");

            // 4. 加载技能定义（同时建立目录/文件/Git 清单，供结构性规则使用）
            ScanInventory inventory = ScanInventory.of(root);
            List<JsonNode> skills = loadSkillDefs();
            List<Skill> enabled = skillService.list();
            Set<String> enabledIds = new HashSet<>();
            for (Skill s : enabled) if (Boolean.TRUE.equals(s.getEnabled())) enabledIds.add(s.getId());
            String selected = task.getSkillIds();
            Set<String> selectedIds = null;
            if (selected != null && !selected.isBlank() && !"ALL".equals(selected)) {
                selectedIds = new HashSet<>(Arrays.asList(selected.split(",")));
            }
            final Set<String> sel = selectedIds;
            String scanType = com.cpcm.cr.util.ScanTypes.normalize(task.getScanType());
            List<JsonNode> toRun = new ArrayList<>();
            int skippedByType = 0;
            for (JsonNode s : skills) {
                String sid = s.path("id").asText();
                if (!enabledIds.contains(sid)) continue;
                if (sel != null && !sel.contains(sid)) continue;
                // 扫描类型决定匹配哪些技能（安全 / 代码 / 组件）
                if (!com.cpcm.cr.util.ScanTypes.matches(scanType, s.path("category").asText(""))) {
                    skippedByType++;
                    continue;
                }
                toRun.add(s);
            }
            if (toRun.isEmpty()) {
                throw new IllegalStateException("扫描类型「" + com.cpcm.cr.util.ScanTypes.label(scanType)
                        + "」下没有启用的技能，请到「技能管理」检查启用状态");
            }
            log(taskId, "INFO", "技能加载", "扫描类型：" + com.cpcm.cr.util.ScanTypes.label(scanType)
                    + "，匹配启用技能 " + toRun.size() + " 项"
                    + (skippedByType > 0 ? "（另有 " + skippedByType + " 项不属于该类型已跳过）" : ""));

            // 5. 逐技能扫描（先清空本任务旧结果，保证报告只含本次扫描数据）
            mapper.deleteFindings(taskId);
            int seq = 0;
            int idx = 0;
            int failedSkills = 0;
            // add by ydlixd 20261210：注释区间按文件缓存，供所有技能复用；被注释命中单独计数便于在日志里说明
            Map<File, CommentFilter.CommentMap> commentCache = new HashMap<>();
            java.util.concurrent.atomic.AtomicInteger commentSkipped = new java.util.concurrent.atomic.AtomicInteger();
            for (JsonNode skill : toRun) {
                idx++;
                checkpoint(taskId);   // add by ydlixd 20261209：暂停 / 终止检查点
                String sid = skill.path("id").asText();
                String sname = skill.path("name").asText();
                event(taskId, 40 + (int) (45.0 * idx / Math.max(1, toRun.size())), "扫描技能", "扫描 " + idx + "/" + toRun.size() + "：" + sname);
                log(taskId, "INFO", "扫描技能", "执行技能 " + sid + " - " + sname);
                // 单技能异常隔离：某个技能（或某条技能包规则）出错不影响整轮扫描
                try {
                    // add by ydlixd 20261211：按批装载源码，一批扫完立即释放，峰值内存不再随工程总大小线性增长。
                    // 扫描口径不变：每个技能仍然对全部可读文件做匹配，只是内容不再同时常驻。
                    List<Finding> found = scanSkillBatched(taskId, skill, readable, inventory, root, enabledIds,
                            commentCache, commentSkipped);
                    // add by ydlixd 20261210 需求：支持行内抑制标记，让复核过的误报有明确处理落点。
                    //   // codeguard:ignore SEC-04            → 只抑制该行的 SEC-04
// // codeguard:ignore-file QA-03 → 抑制该文件内所有 QA-03 CONC-02 PAY-003 YY-COLL-01 YY-EXC-01
                    //   不带规则名时抑制全部规则。
                    // 原实现没有抑制机制，误报只能靠人工「标记忽略」，改代码也无法消除。
                    found = filterSuppressed(taskId, found, root);
                    for (Finding f : found) {
                        f.setSeq(++seq);
                        mapper.insertFinding(f);
                    }
                    if (!found.isEmpty()) log(taskId, "WARN", "扫描技能", "技能 " + sid + " 命中 " + found.size() + " 项");
                } catch (ScanCancelledException ce) {
                    throw ce;   // add by ydlixd 20261209：终止不能被当成「技能执行失败」吞掉
                } catch (Exception ex) {
                    failedSkills++;
                    log(taskId, "ERROR", "扫描技能", "技能 " + sid + "（" + sname + "）执行失败，已跳过并继续："



                            + ex.getClass().getSimpleName() + " " + ex.getMessage());
                }
            }
            
            if (failedSkills > 0) {
                log(taskId, "WARN", "扫描技能", "本轮共 " + failedSkills + " 个技能执行失败，其余技能结果不受影响");
            }
            // add by ydlixd 20261210：注释掉的代码不检测——把忽略数量写进扫描日志，便于核对口径
            if (ignoreComments && commentSkipped.get() > 0) {
                log(taskId, "INFO", "扫描规则", "已忽略注释中的命中 " + commentSkipped.get()
                        + " 处（注释掉的代码不参与检测，可在 CPCM_SCAN_IGNORE_COMMENTS 中调整）");
            }

            // 5.1 组件扫描（离线 SCA）：解析真实依赖树（含传递依赖）并与本地漏洞库比对。
            //     仅在「组件扫描」或「代码扫描（全量）」下执行，且对应组件技能已启用。
            Set<String> toRunIds = new HashSet<>();
            for (JsonNode s : toRun) toRunIds.add(s.path("id").asText());
            boolean scaOn = com.cpcm.cr.util.ScanTypes.matches(scanType, "依赖治理");
            boolean anyScaSkill = toRunIds.contains(ScaAnalyzer.SKILL_MAVEN) || toRunIds.contains(ScaAnalyzer.SKILL_NPM)
                    || toRunIds.contains(ScaAnalyzer.SKILL_PIP) || toRunIds.contains(ScaAnalyzer.SKILL_GO);
            if (scaOn && anyScaSkill) {
                event(taskId, 88, "组件扫描", "解析依赖树并比对本地漏洞库（离线）");
                try {
                    // add by ydlixd 20261208 组件扫描增强：按生态映射到对应技能（未启用的生态自动跳过），
                    // maven/gradle → MVN-DEP，npm → NPM-DEP，pypi → PIP-DEP，golang → GO-DEP。
                    java.util.Map<String, String> skillByEco = new java.util.HashMap<>();
                    skillByEco.put("maven", toRunIds.contains(ScaAnalyzer.SKILL_MAVEN) ? ScaAnalyzer.SKILL_MAVEN : null);
                    skillByEco.put("npm", toRunIds.contains(ScaAnalyzer.SKILL_NPM) ? ScaAnalyzer.SKILL_NPM : null);
                    skillByEco.put("pypi", toRunIds.contains(ScaAnalyzer.SKILL_PIP) ? ScaAnalyzer.SKILL_PIP : null);
                    skillByEco.put("golang", toRunIds.contains(ScaAnalyzer.SKILL_GO) ? ScaAnalyzer.SKILL_GO : null);
                    // add by ydlixd 20261214：增量口径下只解析本提交改动过的依赖清单，避免"改了 java 也报全量依赖漏洞"
                    List<Finding> sca = scaAnalyzer.analyze(taskId, root, skillByEco,
                            incremental ? commitFiles : null);
                    int inserted = 0;
                    for (Finding f : sca) {
                        if (f.getSkillId() == null) continue;      // 对应技能未启用则跳过该类生态
                        f.setSeq(++seq);
                        mapper.insertFinding(f);
                        inserted++;
                    }
                    log(taskId, "INFO", "组件扫描", "依赖树比对完成，命中 " + inserted + " 个已知漏洞组件"
                            + (inserted > 0 ? "（含传递依赖）" : ""));
                } catch (Exception ex) {
                    log(taskId, "WARN", "组件扫描", "组件扫描失败（不影响其它规则）：" + ex.getMessage());
                }
            }

            // 5.1.1 未使用代码（add by ydlixd 20261210）
            // 需求：识别未使用代码但不参与技能规则扫描、直接放行；问题类别固定「未使用代码」、级别「提示」，
            // 供图形分析展示总数与问题列表查询，不影响高危/中危/低危统计与质量门禁。
            event(taskId, 89, "未使用代码", "分析未使用代码（提示级，不参与技能规则）");
            try {
                // add by ydlixd 20261211：死代码分析改为逐文件懒读，不再依赖常驻的全文 Map。
                List<Finding> dead = deadCodeAnalyzer.analyze(taskId, root, readable);
                for (Finding f : dead) {
                    f.setSeq(++seq);
                    mapper.insertFinding(f);
                }
                if (!dead.isEmpty()) {
                    log(taskId, "INFO", "未使用代码", "发现未使用代码 " + dead.size()
                            + " 处（提示级，已放行；不参与技能规则扫描，可在「问题列表 → 类别：未使用代码」查看）");
                } else {
                    log(taskId, "INFO", "未使用代码", "未发现未使用代码");
                }
            } catch (Exception ex) {
                log(taskId, "WARN", "未使用代码", "未使用代码分析失败（不影响其它扫描结果）：" + ex.getMessage());
            }

            // 5.2 扫描只执行本地技能规则（add by ydlixd 20261209：按需求取消扫描时自动送审）。
            //     AI 复审改为任务完成后由用户在扫描任务上手动发起（见 aiReview），
            //     只有复审成功才会把任务模式标为联网，避免把未复审的任务标成联网。
            log(taskId, "INFO", "扫描模式", "本地技能规则扫描（AI 复审需在任务上手动发起）");

            // 6. 统计与报告（总数按本任务全部明细统计，含"提示"级别，避免与明细条数不一致）
            checkpoint(taskId);
            int total = mapper.countAll(taskId);
            int high = mapper.countHigh(taskId), mid = mapper.countMid(taskId), low = mapper.countLow(taskId);
            event(taskId, 90, "生成报告", "扫描完成，发现 " + total + " 项问题，正在生成报告");
            log(taskId, "INFO", "生成报告", "问题合计 " + total + " 项（高" + high + "/中" + mid + "/低" + low + "）");

            String docx = reportService.generateDocx(task, mapper.listFindings(taskId));
            String xlsx = reportService.generateXlsx(task, mapper.listFindings(taskId));
            log(taskId, "INFO", "生成报告", "Word/Excel 报告生成完成");

            ScanTask done = mapper.getTask(taskId);
            done.setStatus("DONE");
            done.setProgress(100);
            // add by ydlixd 20261214：任务消息带扫描口径，列表与详情一眼能看出本次是增量还是全量
            done.setMessage(incremental ? "扫描完成（按提交增量：" + scannedFiles + " 个变更文件）" : "扫描完成");
            done.setFindingCount(total);
            done.setHighCount(high);
            done.setMidCount(mid);
            done.setLowCount(low);
            done.setReportDocx(docx);
            done.setReportXlsx(xlsx);
            done.setFinishedAt(TimeUtil.now());
            updateTaskSafe(done);
            event(taskId, 100, "完成", "扫描完成，报告已生成");
            // 扫描结束立即彻底清理源码；AI 复审时按需重新拉取/上传，复审后再清理（add by ydlixd 20261209）
            purgeSource(done);
            publishFinished(taskId, "DONE", total, high);
        } catch (ScanCancelledException ce) {
            // add by ydlixd 20261209：用户主动终止——清理半成品，标记「已终止」而不是失败
            log(taskId, "WARN", "终止", "用户终止扫描任务");
            finalizeCancelled(taskId);
        } catch (Exception e) {
            // add by ydlixd 20261208 修复 P3-4（二次审计终版）：参数化日志，异常作为最后参数保留堆栈。
            log.error("扫描任务失败 taskId={}", taskId, e);
            log(taskId, "ERROR", "失败", e.getMessage());
            // 失败任务不保留半成品结果：既没有报告可对应，也避免下次查看/统计时误以为有扫描结论
            try {
                int orphan = mapper.countAll(taskId);
                if (orphan > 0) {
                    mapper.deleteFindings(taskId);
                    log(taskId, "WARN", "失败", "已清理本次未完成扫描产生的 " + orphan + " 条中间结果");
                }
            } catch (Exception ex) {
                // add by ydlixd 20261208 修复 EXC-01：原为空 catch，清理中间结果失败会被完全吞掉，
                // 现场看到“失败任务仍留着半成品明细”却查不到原因。新行为：至少留一条 WARN。
                log.warn("清理失败任务的中间结果失败 taskId={}：{}", taskId, ex.getMessage());
            }
            ScanTask failed = mapper.getTask(taskId);
            failed.setStatus("FAILED");
            failed.setMessage("扫描失败：" + e.getMessage());
            failed.setFindingCount(0);
            failed.setHighCount(0);
            failed.setMidCount(0);
            failed.setLowCount(0);
            failed.setReportDocx("");
            failed.setReportXlsx("");
            failed.setFinishedAt(TimeUtil.now());
            updateTaskSafe(failed);
            event(taskId, 100, "失败", e.getMessage());
            purgeSource(failed);
            publishFinished(taskId, "FAILED", 0, 0);
        } finally {
            ScanRuntimeState.clearRun(taskId);
            // SEC-16：释放并发配额
            if (permit) {
                try {
                    scanPermits().release();
                } catch (Exception ex) {
                    // add by ydlixd 20261208 修复 EXC-01：信号量释放失败会影响后续任务的并发配额，
                    // 不能静默；此处记录 WARN 便于排查“扫描排队不动”的问题。
                    log.warn("释放扫描并发配额失败 taskId={}：{}", taskId, ex.getMessage());
                }
            }
        }
    }

    /** 终止收尾：删除半成品明细、标记 CANCELLED、清理源码与上传包。 */
    private void finalizeCancelled(String taskId) {
        try {
            int orphan = mapper.countAll(taskId);
            if (orphan > 0) mapper.deleteFindings(taskId);
            ScanTask cancelled = mapper.getTask(taskId);
            if (cancelled == null) return;
            cancelled.setStatus("CANCELLED");
            cancelled.setProgress(100);
            cancelled.setMessage("任务已终止");
            cancelled.setFindingCount(0);
            cancelled.setHighCount(0);
            cancelled.setMidCount(0);
            cancelled.setLowCount(0);
            cancelled.setReportDocx("");
            cancelled.setReportXlsx("");
            cancelled.setFinishedAt(TimeUtil.now());
            updateTaskSafe(cancelled);
            event(taskId, 100, "终止", "任务已终止" + (orphan > 0 ? "（已清理 " + orphan + " 条中间结果）" : ""));
            purgeSource(cancelled);
            publishFinished(taskId, "CANCELLED", 0, 0);
        } catch (Exception e) {
            log.warn("终止任务收尾失败 taskId={}：{}", taskId, e.getMessage());
        }
    }

    /** 通知事件监听者（修复流程据此判定复扫结果）。 */
    private void publishFinished(String taskId, String status, int total, int high) {
        try {
            java.util.Map<String, Object> stats = new java.util.LinkedHashMap<>();
            stats.put("total", total);
            stats.put("high", high);
            events.publishEvent(new ScanFinishedEvent(taskId, status, stats));
        } catch (Exception e) {
            log.warn("发布扫描完成事件失败：{}", e.getMessage());
        }
        // add by ydlixd 20261210 需求：扫描结束后（完成 / 失败 / 终止）都要往消息中心推一条，
        // 右上角铃铛据此高亮。写入失败只记 WARN，绝不影响扫描主流程。
        notifyScanFinished(taskId, status, total, high);
    }

    /** 扫描结束写站内消息（推给全部启用账号；无账号时回退 admin）。 */
    private void notifyScanFinished(String taskId, String status, int total, int high) {
        try {
            ScanTask t = mapper.getTask(taskId);
            String pname = "代码扫描";
            if (t != null) {
                if (t.getProjectLabel() != null && !t.getProjectLabel().isBlank()) pname = t.getProjectLabel();
                else if (t.getProjectName() != null && !t.getProjectName().isBlank()) pname = t.getProjectName();
            }
            int runNo = (t == null || t.getRunNo() == null) ? 1 : t.getRunNo();
            String src = "压缩包";
            if (t != null && "git".equals(t.getSourceType())) src = "Git 仓库";
            else if (t != null && "svn".equals(t.getSourceType())) src = "SVN 仓库";
            String types = com.cpcm.cr.util.ScanTypes.labelOf(t == null ? null : t.getScanType());

            String title;
            String content;
            if ("DONE".equals(status)) {
                int all = Math.max(total, mapper.countAll(taskId));
                int mid = mapper.countMid(taskId);
                int low = mapper.countLow(taskId);
                title = "扫描完成";
                content = "项目「" + pname + "」第 " + runNo + " 次扫描（" + src + " · " + types + "）已完成："
                        + "共发现 " + all + " 项问题（高 " + high + " / 中 " + mid + " / 低 " + low + "）。"
                        + "点击查看图形分析。";
            } else if ("CANCELLED".equals(status)) {
                title = "扫描已终止";
                content = "项目「" + pname + "」第 " + runNo + " 次扫描（" + src + " · " + types + "）已被终止，"
                        + "本次未生成完整报告。";
            } else {
                String msg = (t == null || t.getMessage() == null || t.getMessage().isBlank())
                        ? "未知原因" : t.getMessage();
                title = "扫描失败";
                content = "项目「" + pname + "」第 " + runNo + " 次扫描（" + src + " · " + types + "）失败："
                        + msg + "。请查看扫描日志后重扫。";
            }
            int sent = noticeService.pushAll(NoticeService.typeScan, title, content, taskId);
            log.debug("扫描结束消息已推送 {} 条：taskId={} status={}", sent, taskId, status);
        } catch (Exception e) {
            log.warn("写入扫描完成站内消息失败（不影响业务）：{}", e.getMessage());
        }
    }

    /**
     * 扫描结束立即清理源码的线程池（延迟执行，等扫描线程释放文件句柄）。
     *
     * <p>add by ydlixd 20261208 修复 CONC-02：与 AI 复审池一样改为类级共享 + 应用关闭时优雅 shutdown。
     */
    private static final java.util.concurrent.ScheduledExecutorService PURGE_POOL =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "scan-purge");
                t.setDaemon(true);
                return t;
            });

    /**
     * add by ydlixd 20261208 修复 CONC-02：应用关闭时优雅关闭两个共享线程池。
     *
     * <p>原风险：线程池从未 shutdown，热部署 / 优雅停机时 AI 复审与源码清理任务会被硬中断，
     * 可能留下“删了一半”的工作目录与仍在占用文件句柄的线程。
     * 新行为：先停止接收新任务，最多等 10 秒让在途任务收尾，仍未结束才强制关闭。
     * 池内线程均为 daemon，不会阻塞 JVM 退出。
     */
    @jakarta.annotation.PreDestroy
    public void shutdownPools() {
        shutdownPool(REVIEW_POOL, "ai-review");
        shutdownPool(PURGE_POOL, "scan-purge");
        // add by ydlixd 20261210 修复 CONC-01：SvnCli 的输出读取池是类级共享的（工具类，非 Spring Bean），
        // 在应用关闭时由这里统一优雅关闭，避免停机后仍有线程占用 svn 管道。
        com.cpcm.cr.util.SvnCli.shutdownReaders();
    }

    private static void shutdownPool(java.util.concurrent.ExecutorService pool, String name) {
        if (pool == null) return;
        pool.shutdown();
        try {
            if (!pool.awaitTermination(10, TimeUnit.SECONDS)) {
                pool.shutdownNow();
                log.warn("{} 线程池 10 秒内未结束，已强制关闭", name);
            }
        } catch (InterruptedException e) {
            pool.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    /**
     * 扫描结束后立即清理：删除本次解压/克隆出来的源码与上传包，本机不留存被审代码。
     *
     * <p>Git 任务需要重扫或修复时重新拉取最新代码即可；压缩包任务需重新上传。
     */
    public void purgeSource(ScanTask t) {
        if (t == null) return;
        final String taskId = t.getId();
        PURGE_POOL.schedule(() -> {
            try {
                for (int i = 0; i < 3; i++) {
                    deleteRecursively(new File(paths.getWorkDir(), taskId));
                    deleteByPrefix(new File(paths.getUploadDir()), taskId + "_");
                    if (!new File(paths.getWorkDir(), taskId).exists()) break;
                    try {
                        Thread.sleep(800);
                    } catch (InterruptedException ie) {
                        // add by ydlixd 20261208 修复 EXC-01：原来静默吞掉中断，清理会“无声放弃”。
                        // 新行为：记录并恢复中断标记，由外层结束本次清理（不影响已进行的删除）。
                        log.debug("等待文件句柄释放时被中断，提前结束清理 taskId={}", taskId);
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
                deleteByPrefix(new File(paths.getDataDir(), "tmp"), taskId);
                log.info("扫描任务 {} 结束，已清理本地源码与上传包", taskId);
            } catch (Exception e) {
                log.warn("清理扫描源码失败 {}：{}", taskId, e.getMessage());
            }
        }, 2, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** 启动清理：历史任务的源码/上传包与 Git 缓存一律清除，只保留正在扫描的任务。 */
    @org.springframework.context.event.EventListener(org.springframework.boot.context.event.ApplicationReadyEvent.class)
    public void cleanupOnStartup() {
        try {
            // 上次删除中途被打断的任务：恢复为失败状态，管理员可重新删除
            int pending = mapper.resetDeleting();
            if (pending > 0) log.warn("启动恢复：{} 个中断的删除任务已标记为失败，可重新删除", pending);
            Set<String> keep = new HashSet<>();
            for (ScanTask t : mapper.listTasks(null)) {
                if ("RUNNING".equals(t.getStatus()) || "PENDING".equals(t.getStatus())) keep.add(t.getId());
            }
            // add by ydlixd 20261210 SEC-10：启动清扫可能残留的临时 git 凭据文件
            try {
                File tmp = new File(paths.getDataDir(), "tmp");
                File[] leftovers = tmp.listFiles((d, n) -> n.startsWith("git-cred-"));
                if (leftovers != null) {
                    for (File f : leftovers) { if (f.delete()) log.info("已清理残留的临时 git 凭据文件：{}", f.getName()); }
                }
            } catch (Exception e) {
                log.warn("清理临时 git 凭据文件失败：{}", e.getMessage());
            }
            int dirs = 0, files = 0;
            File[] ws = new File(paths.getWorkDir()).listFiles();
            if (ws != null) {
                for (File f : ws) {
                    if (keep.contains(f.getName())) continue;
                    deleteRecursively(f);
                    dirs++;
                }
            }
            File[] us = new File(paths.getUploadDir()).listFiles();
            if (us != null) {
                for (File f : us) {
                    String name = f.getName();
                    int cut = name.indexOf('_');
                    String taskId = cut > 0 ? name.substring(0, cut) : "";
                    if (keep.contains(taskId)) continue;
                    if (f.isDirectory()) deleteRecursively(f); else f.delete();
                    files++;
                }
            }
            File[] tmpFiles = new File(paths.getDataDir(), "tmp").listFiles();
            if (tmpFiles != null) for (File f : tmpFiles) deleteRecursively(f);
            File[] caches = new File(paths.getDataDir(), "gitcache").listFiles();
            if (caches != null) for (File f : caches) deleteRecursively(f);
            log.info("启动清理完成：清理工作目录 {} 个、上传包 {} 个，Git 缓存已清空", dirs, files);
        } catch (Exception e) {
            log.warn("启动清理失败：{}", e.getMessage());
        }
    }

    /**
     * 删除扫描任务（仅管理员）：级联清理问题明细、扫描日志、进度事件、修复会话与文件。
     *
     * <p>删除前先把任务标记为 DELETING 并检查内存中的运行标记，避免与扫描线程争用同一行；
     * 级联删除放在单个事务里，遇到 H2 行锁超时（50200）自动退避重试，最多 3 次。
     */
    public void deleteTask(String taskId) {
        if (ScanRuntimeState.isRunning(taskId)) {
            throw new com.cpcm.cr.common.BizException("任务正在扫描中，请等待结束或失败后再删除");
        }
        ScanTask t = mapper.getTask(taskId);
        if (t == null) throw new com.cpcm.cr.common.BizException("任务不存在");
        if ("RUNNING".equals(t.getStatus()) || "PENDING".equals(t.getStatus()) || "PAUSED".equals(t.getStatus())
                || "AI_REVIEW".equals(t.getStatus())) {
            throw new com.cpcm.cr.common.BizException("任务正在扫描或已暂停，请先终止后再删除");
        }
        if (mapper.markDeleting(taskId) == 0) {
            throw new com.cpcm.cr.common.BizException("任务状态已变化（可能正在扫描），请刷新后重试");
        }
        List<String> sessions = mapper.listFixSessionIds(taskId);
        org.springframework.transaction.support.TransactionTemplate tx =
                new org.springframework.transaction.support.TransactionTemplate(txManager);
        int attempts = 3;
        for (int i = 1; ; i++) {
            try {
                tx.executeWithoutResult(st -> {
                    mapper.deleteFindings(taskId);
                    mapper.deleteLogs(taskId);
                    mapper.deleteEvents(taskId);
                    mapper.deleteFixItemsByTask(taskId);
                    mapper.deleteFixSessionsByTask(taskId);
                    mapper.clearParentRef(taskId);
                    mapper.deleteTask(taskId);
                });
                break;
            } catch (RuntimeException e) {
                boolean lockTimeout = isLockTimeout(e);
                if (i >= attempts || !lockTimeout) {
                    mapper.markDeleteFailed(taskId);
                    throw new com.cpcm.cr.common.BizException(lockTimeout
                            ? "删除失败：任务数据被占用（扫描/复扫可能正在写入），请稍后重试"
                            : "删除失败：" + e.getMessage());
                }
                log.warn("删除任务 {} 遇到锁冲突，第 {} 次重试：{}", taskId, i, e.getMessage());
                try {
                    Thread.sleep(600L * i);
                } catch (InterruptedException ie) {
                    // add by ydlixd 20261208 修复 EXC-01：原为空 catch，中断后既不留痕也不恢复中断标记，
                    // 删除线程会继续用“已清除中断”的状态重试。新行为：debug 留痕 + 恢复中断标记。
                    log.debug("删除任务重试等待被中断，结束本次重试 taskId={}", taskId);
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }

        deleteRecursively(new File(paths.getWorkDir(), taskId));
        if (sessions != null) {
            File fixRoot = new File(paths.getDataDir(), "fix");
            for (String sid : sessions) deleteRecursively(new File(fixRoot, sid));
        }
        deleteByPrefix(new File(paths.getUploadDir()), taskId + "_");
        deleteByPrefix(new File(paths.getReportDir()), taskId + "_");
        log.info("已删除扫描任务 {}（级联修复会话 {} 个）", taskId, sessions == null ? 0 : sessions.size());
    }

    /** 判断异常链里是否有 H2 行锁超时（错误码 50200）。 */
    private boolean isLockTimeout(Throwable e) {
        for (Throwable x = e; x != null; x = x.getCause()) {
            String msg = x.getMessage();
            if (msg != null && (msg.contains("Timeout trying to lock") || msg.contains("[50200"))) return true;
            if (x instanceof java.sql.SQLException sql && sql.getErrorCode() == 50200) return true;
        }
        return false;
    }

    /** 递归删除目录/文件，失败只记日志，不影响删除事务。 */
    private void deleteRecursively(File f) {
        // add by ydlixd 20261211：只读放开、先收集后删除、失败留痕统一由 WorkspaceCleaner 处理
        if (f == null) return;
        com.cpcm.cr.util.WorkspaceCleaner.deleteTree(f.toPath());
    }

    /** 删除目录下以指定前缀开头的文件（上传包 / 报告按任务号命名）。 */
    private void deleteByPrefix(File dir, String prefix) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (!f.isFile() || !f.getName().startsWith(prefix)) continue;
            try {
                Files.deleteIfExists(f.toPath());
            } catch (Exception ex) {
                // add by ydlixd 20261208 修复 EXC-01：按前缀清理（上传包/报告）失败曾被静默吞掉，
                // 残留文件会一直占盘并且“任务已删除”与磁盘现状不一致。新行为：WARN 记录残留路径。
                log.warn("清理残留文件失败 {}：{}", f, ex.getMessage());
            }
        }
    }

    /**
     * 按库内已保存的问题明细重新生成 Word / Excel 报告（管理员操作）。
     * 用于历史任务：不重新扫描即可把报告刷新为当前口径（相对路径、脱敏证据、新页脚与图表）。
     */
    public void rebuildReport(String taskId) {
        ScanTask t = mapper.getTask(taskId);
        if (t == null) throw new com.cpcm.cr.common.BizException("任务不存在");
        if (!"DONE".equals(t.getStatus())) throw new com.cpcm.cr.common.BizException("仅已完成的任务可以重新生成报告");
        if (mapper.countAll(taskId) == 0) throw new com.cpcm.cr.common.BizException("该任务没有问题明细，无法生成报告");
        String docx = reportService.generateDocx(t, mapper.listFindings(taskId));
        String xlsx = reportService.generateXlsx(t, mapper.listFindings(taskId));
        if ((docx == null || docx.isBlank()) || (xlsx == null || xlsx.isBlank())) {
            throw new com.cpcm.cr.common.BizException("报告生成失败，请查看服务端日志");
        }
        t.setReportDocx(docx);
        t.setReportXlsx(xlsx);
        updateTaskSafe(t);
        log(taskId, "INFO", "重新生成报告", "已按当前报告口径重新生成 Word/Excel");
    }

    /**
     * 分批扫描单个技能（add by ydlixd 20261211）。
     *
     * <p>原问题：{@code run()} 把全部文件内容一次性装进 {@code Map<File,String>} 后传给本方法，
     * 峰值内存随工程总字节线性增长。现改为：本方法只负责切批，每批装载后调用
     * {@link #scanSkill}，批结束即释放；跨批次保留命中上限与时间预算状态，语义与原先一致。
     */
    private List<Finding> scanSkillBatched(String taskId, JsonNode skill, List<File> files,
                                           ScanInventory inventory, Path root, Set<String> enabledSkillIds,
                                           Map<File, CommentFilter.CommentMap> commentCache,
                                           java.util.concurrent.atomic.AtomicInteger commentSkipped) {
        List<Finding> out = new ArrayList<>();
        String kind = skill.path("kind").asText("regex");
        // 结构性规则（目录/文件/Git 提交）只依赖存在性，与文件内容无关：直接跑一次即可，
        // 既不随批次重复，也不会因为「所有文件都读不出来」而漏判（add by ydlixd 20261211）。
        if (SkillCompiler.STRUCTURAL_KINDS.contains(kind)) {
            return scanSkill(taskId, skillCompiler.compile(taskId, skill, this::log), new LinkedHashMap<>(),
                    inventory, root, commentCache, commentSkipped, new SkillScanState());
        }
        if (files == null || files.isEmpty()) return out;
        // 正则编译与启停状态只做一次，不随批次重复（add by ydlixd 20261211）
        SkillCompiler.SkillCompiled compiled =
                "pack".equals(kind) ? null : skillCompiler.compile(taskId, skill, this::log);
        SkillCompiler.PackCompiled pack = "pack".equals(kind) ? skillCompiler.compilePack(skill) : null;
        SkillScanState state = new SkillScanState();
        // add by ydlixd 20261211：技能定义的 max_files 生效（原先该字段未被读取）
        state.maxFiles = compiled != null ? compiled.maxFiles : Math.max(0, skill.path("max_files").asInt(0));
        long budgetStart = System.currentTimeMillis();
        boolean budgetWarned = false;
        int from = 0;
        while (from < files.size()) {
            checkpoint(taskId);
            if (System.currentTimeMillis() - budgetStart > regexSafety.budgetMs()) {
                if (!budgetWarned) {
                    log(taskId, "WARN", "扫描技能", "技能 " + skill.path("id").asText()
                            + " 超过时间预算 " + regexSafety.budgetMs() + "ms，已跳过其余文件（规则可能存在灾难性回溯，请改写）");
                    budgetWarned = true;
                }
                break;
            }
            com.cpcm.cr.util.SourceBatchLoader.Batch batch =
                    com.cpcm.cr.util.SourceBatchLoader.load(files, from, batchBytes);
            from = batch.nextIndex();
            if (batch.contents().isEmpty()) continue;
            List<Finding> part = pack != null
                    ? scanPackSkill(taskId, pack, batch.contents(), root, commentCache, commentSkipped, state)
                    : scanSkill(taskId, compiled, batch.contents(), inventory, root, commentCache, commentSkipped, state);
            out.addAll(part);
            if (state.stopped) break;   // 命中上限已达，剩余批次无需再装载
        }
        // add by ydlixd 20261211：max_files 截断必须留痕——否则运营只看到「问题变少了」，
        // 却不知道是规则收敛还是配置截断。扫描范围不变，仅问题清单按文件数收敛。
        if (state.fileLimitHit) {
            log(taskId, "WARN", "扫描技能", "技能 " + skill.path("id").asText()
                    + " 已达技能定义 max_files=" + state.maxFiles
                    + "，同一技能其余文件的命中不再列入问题清单（如需全量请调大该技能定义的 max_files）");
        }
        return out;
    }

    // add by ydlixd 20261211：SkillCompiled / PackCompiled / compileSkill / compilePack / 扩展名常量
    // 已搬到 SkillCompiler（技能 JSON → 编译产物），本类只保留扫描编排。

    /** 单个技能跨批次的扫描状态（命中上限、文件数上限、是否可提前结束）。 */
    private static final class SkillScanState {
        int hits;
        boolean stopped;
        /** 技能定义的 max_files（0 = 不限制）。 */
        int maxFiles;
        /** 已经产出过命中的文件数（同一文件只计一次）。 */
        int filesReported;
        /** 是否因 max_files 截断（用于在扫描日志里留痕，避免静默少报）。 */
        boolean fileLimitHit;
    }

    private List<Finding> scanSkill(String taskId, SkillCompiler.SkillCompiled c, Map<File, String> contents,
                                    ScanInventory inventory, Path root,
                                    Map<File, CommentFilter.CommentMap> commentCache,
                                    java.util.concurrent.atomic.AtomicInteger commentSkipped,
                                    SkillScanState state) {
        List<Finding> out = new ArrayList<>();
        String sid = c.sid;
        String title = c.title;
        String severity = c.severity;
        String category = c.category;
        String side = c.side;
        String basis = c.basis;
        String remediation = c.remediation;
        String description = c.description;
        String kind = c.kind;
        String pathPattern = c.pathPattern;
        int threshold = c.threshold;
        List<Pattern> extensions = c.extensions;
        Pattern pathRe = c.pathRe;
        List<Pattern> fileRules = c.fileRules;
        List<String> ruleIds = c.ruleIds;
        Set<String> disabledRules = c.disabledRules;
        Pattern[] allOf = c.allOf;
        Pattern[] noneOf = c.noneOf;
        // 结构性规则的模式来源（path_pattern 优先，回退到首条规则的 pattern）
        String structuralSource = c.structuralSource;

        // 结构性规则：不再对每个文件跑 pattern，避免"每个文件一条命中"的虚假结果
        if ("missing_dir".equals(kind)) {
            Pattern p = structuralPattern(structuralSource);
            if (p != null && !inventory.hasDirMatching(p)) {
                out.add(makeFinding(taskId, sid, sid, severity, category, side, title, basis, description,
                        "（项目根目录）", 1, "未发现匹配 " + pathPattern + " 的目录；已扫描目录 "
                                + inventory.dirs.size() + " 个", remediation));
            }
            return out;
        }
        if ("missing_file".equals(kind)) {
            Pattern p = structuralPattern(structuralSource);
            if (p != null && !inventory.hasFileMatching(p)) {
                out.add(makeFinding(taskId, sid, sid, severity, category, side, title, basis, description,
                        "（项目根目录）", 1, "未发现匹配 " + pathPattern + " 的文件；已扫描文件 "
                                + inventory.files.size() + " 个", remediation));
            }
            return out;
        }
        if ("git_commit".equals(kind)) {
            Finding f = gitCommitFinding(taskId, sid, severity, category, side, title, basis, description,
                    remediation, inventory, threshold);
            if (f != null) out.add(f);
            return out;
        }

        // add by ydlixd 20261211：命中上限与时间预算改为跨批次累计（切批与预算检查都在
        // scanSkillBatched），这里只负责单批内的匹配，语义与原先「一次遍历全部文件」一致。
        for (Map.Entry<File, String> entry : contents.entrySet()) {
            checkpoint(taskId);   // add by ydlixd 20261209：暂停 / 终止检查点
            if (state.stopped) break;
            // add by ydlixd 20261211：技能定义的 max_files 生效（按「有命中的文件数」收敛）
            if (state.maxFiles > 0 && state.filesReported >= state.maxFiles) {
                state.stopped = true;
                state.fileLimitHit = true;
                break;
            }
            File f = entry.getKey();
            // 相对路径写入问题清单：报告只出现项目内路径，不泄露服务器目录、也不与其他任务混淆
            String rel = PathRules.relPath(root, f);
            if (!extensions.isEmpty() && extensions.stream().noneMatch(p -> p.matcher(rel).find())) continue;
            if (pathRe != null && !pathRe.matcher(rel).find()) continue;
            String content = entry.getValue();
            // 超大文件跳过正则匹配：既避免长时间占用扫描线程，也降低灾难性回溯的影响面
            if (content.length() > regexSafety.maxBytes()) continue;

            if ("large_file".equals(kind)) {
                int lines = content.split("\\R", -1).length;
                if (lines >= threshold) {
                    out.add(makeFinding(taskId, sid, sid, severity, category, side, title, basis, description, rel, 1, rel + "：" + lines + " 行", remediation));
                }
                continue;
            }

            int matched = 0;
            List<String> evidences = new ArrayList<>();
            // add by ydlixd 20261210：注释掉的代码不检测——本文件的注释区间只算一次，供各规则复用
            CommentFilter.CommentMap comments = commentMap(commentCache, f, rel, content);
            for (int i = 0; i < fileRules.size(); i++) {
                if (disabledRules.contains(ruleIds.get(i))) continue;
                Pattern p = fileRules.get(i);
                Matcher m = p.matcher(content);
                int hit = firstCodeMatch(m, comments, commentSkipped);
                if (hit >= 0) {
                    matched++;
                    int line = lineOf(content, hit);
                    String snippet = snippet(content, hit);
                    evidences.add(rel + ":" + line + " " + snippet);
                }
            }
            // all_of / none_of
            boolean ok = true;
            for (Pattern p : allOf) if (!p.matcher(content).find()) { ok = false; break; }
            if (ok) for (Pattern p : noneOf) if (p.matcher(content).find()) { ok = false; break; }
            if (ok && matched > 0 && !evidences.isEmpty()) {
                out.add(makeFinding(taskId, sid, sid, severity, category, side, title, basis, description,
                        rel, lineOf(content, 0), String.join("\n", evidences), remediation));
                state.hits++;
                state.filesReported++;
            }
            if (state.hits >= 200) { state.stopped = true; break; }
        }
        return out;
    }

    /**
     * 技能包扫描：按「技能包 → 明细规则」逐条匹配，每条规则单独出一条问题，
     * 保留该规则自己的标题、级别、分类、规范依据与整改建议；规则级启停在此生效。
     */
    private List<Finding> scanPackSkill(String taskId, SkillCompiler.PackCompiled c, Map<File, String> contents,
                                        Path root,
                                        Map<File, CommentFilter.CommentMap> commentCache,
                                        java.util.concurrent.atomic.AtomicInteger commentSkipped,
                                        SkillScanState state) {
        List<Finding> out = new ArrayList<>();
        String sid = c.sid;
        String sname = c.sname;
        Map<String, Pattern> patterns = c.patterns;
        Map<String, JsonNode> meta = c.meta;
        Map<String, Set<String>> ruleExts = c.ruleExts;
        if (patterns.isEmpty()) return out;

        // add by ydlixd 20261211：计数与时间预算改为跨批次累计（切批与预算检查上移到 scanSkillBatched），
        // 语义与原先「一次遍历全部文件」一致。
        for (Map.Entry<File, String> entry : contents.entrySet()) {
            checkpoint(taskId);   // add by ydlixd 20261209：暂停 / 终止检查点
            if (state.stopped) break;
            // add by ydlixd 20261211：技能定义的 max_files 生效（按「有命中的文件数」收敛）
            if (state.maxFiles > 0 && state.filesReported >= state.maxFiles) {
                state.stopped = true;
                state.fileLimitHit = true;
                break;
            }
            String rel = PathRules.relPath(root, entry.getKey());
            String content = entry.getValue();
            if (content.length() > regexSafety.maxBytes()) continue;
            String lowRel = rel.toLowerCase(Locale.ROOT);
            String fileName = lowRel.substring(lowRel.lastIndexOf('/') + 1);
            // 规则库/漏洞库与文档不参与技能包匹配（否则规则会扫到自己描述的危险模式）
            if (RULE_LIB_FILES.contains(fileName) || lowRel.endsWith(".md")) continue;
            // add by ydlixd 20261210：注释掉的代码不检测（同一文件的注释区间只计算一次）
            CommentFilter.CommentMap comments = commentMap(commentCache, entry.getKey(), rel, content);
            // add by ydlixd 20261211：同一文件命中多条规则只算「一个文件」，与 max_files 的语义一致
            boolean fileHit = false;
            for (Map.Entry<String, Pattern> p : patterns.entrySet()) {





                if (state.hits >= 400) { state.stopped = true; return out; }
                Set<String> exts = ruleExts.getOrDefault(p.getKey(), SkillCompiler.PACK_DEFAULT_EXT);
                boolean extOk = false;
                for (String e : exts) {
                    if (lowRel.endsWith(e)) { extOk = true; break; }
                }
                if (!extOk) continue;
                Matcher m = p.getValue().matcher(content);
                int hit = firstCodeMatch(m, comments, commentSkipped);
                if (hit < 0) continue;
                JsonNode r = meta.get(p.getKey());
                int line = lineOf(content, hit);
                String evidence = rel + ":" + line + " " + snippet(content, hit);
                out.add(makeFinding(taskId, sid, p.getKey(),
                        r.path("severity").asText("中"),
                        r.path("category").asText("代码质量"),
                        r.path("side").asText("通用"),
                        r.path("title").asText(sname),
                        r.path("basis").asText(""),
                        r.path("pattern").asText(""),
                        rel, line, evidence,
                        r.path("remediation").asText("")));
                state.hits++;
                fileHit = true;
            }
            if (fileHit) state.filesReported++;
        }
        return out;
    }

    /**
     * 过滤被行内抑制标记抑制的命中（add by ydlixd 20261210）。
     *
     * <p>支持两种写法（写在被审代码的注释里即可，扫描时自动跳过对应规则）：
     * <pre>
     *   int x = ...;   //  codeguard:ignore SEC-04
     *   // codeguard:ignore-file QA-03      （放在文件任意位置，作用于该文件）
     * </pre>
     * 不写规则名时抑制该行/该文件的全部规则。这样"复核过但确认是误报"的项有明确落点，
     * 不用改代码去迁就规则，也不必反复在系统里手工标记忽略。
     *
     * <p>add by ydlixd 20261211：解析与过滤抽到 {@link com.cpcm.cr.util.SuppressionFilter}，
     * 并把<b>被豁免的明细写进扫描日志</b>——原实现只有一句 DEBUG 计数，事后无法回答
     * 「这条规则为什么从来没报过」，豁免容易变成永久静默盲区。
     */
    private List<Finding> filterSuppressed(String taskId, List<Finding> found, Path root) {
        if (found == null || found.isEmpty()) return found == null ? new ArrayList<>() : found;
        // 抑制标记只需要「命中文件」的内容，按需读取，避免为这一步常驻全部源码。
        Map<File, String> contents = com.cpcm.cr.util.SourceBatchLoader.readFindingsSources(root, found);
        com.cpcm.cr.util.SuppressionFilter.Result result =
                com.cpcm.cr.util.SuppressionFilter.apply(found, contents, root);
        if (!result.suppressed().isEmpty()) {
            logSuppressed(taskId, result.suppressed());
        }
        return result.kept();
    }

    /**
     * 豁免审计（add by ydlixd 20261211）：逐条写入扫描日志，界面上能看到「哪些命中被
     * codeguard:ignore 豁免、写在哪一行」。超过上限时只写前 N 条并汇总其余，避免日志膨胀。
     */
    private void logSuppressed(String taskId, List<com.cpcm.cr.util.SuppressionFilter.Suppressed> items) {
        int limit = 20;
        int shown = 0;
        for (com.cpcm.cr.util.SuppressionFilter.Suppressed sup : items) {
            if (shown >= limit) break;
            String where = sup.filePath() + (sup.lineNo() == null ? "（整文件）" : ":" + sup.lineNo());
            String rule = sup.ruleId() == null || sup.ruleId().isBlank() ? "（全部规则）" : sup.ruleId();
            log(taskId, "INFO", "豁免审计", "命中已被 codeguard:ignore 豁免：" + where + "　规则：" + rule);
            shown++;
        }
        if (items.size() > shown) {
            log(taskId, "INFO", "豁免审计", "另有 " + (items.size() - shown) + " 条命中被豁免（明细过多，已省略）");
        }
        log(taskId, "WARN", "豁免审计", "本轮共豁免 " + items.size()
                + " 条命中；豁免清单随任务日志留档，复核时请核对是否符合预期");
    }

    /**
     * 结构性规则的模式来源：优先 path_pattern，其次单条规则的 pattern（"." 视为无模式）。
     *
     * <p>add by ydlixd 20261211：改为接收已解析好的原始正则，避免在分批扫描里重复访问技能节点。
     */
    private Pattern structuralPattern(String rawPattern) {
        if (rawPattern == null || rawPattern.isBlank() || ".".equals(rawPattern)) return null;
        return regexSafety.compileSafe(rawPattern, "structural", "-").orElse(null);
    }

    /**
     * Git 提交规范分析：直接读 {@code .git/logs/HEAD}，不再对每个文件产生一条命中。
     * threshold 为「规范提交占比」下限（百分比），默认 80；无 Git 元数据时不出结论。
     */
    private Finding gitCommitFinding(String taskId, String sid, String severity, String category, String side,
                                     String title, String basis, String desc, String rem,
                                     ScanInventory inventory, int threshold) {
        if (inventory.gitLog.isEmpty()) return null;
        int limit = threshold <= 0 || threshold > 100 ? 80 : threshold;
        Pattern conventional = Pattern.compile("^(feat|fix|chore|refactor|revert|docs|style|test|perf|build)(\\(|:|\\s)");
        int total = 0;
        List<String> bad = new ArrayList<>();
        for (String line : inventory.gitLog) {
            if (line == null || line.isBlank()) continue;
            // reflog 行格式：<old> <new> <name> <email> <ts> <tz>\t<动作>: <主题>
            int tab = line.indexOf('\t');
            String text = tab >= 0 && tab + 1 < line.length() ? line.substring(tab + 1).trim() : "";
            String action = text.indexOf(':') > 0 ? text.substring(0, text.indexOf(':')).toLowerCase(Locale.ROOT) : "";
            // 只统计"提交"动作：clone/checkout/pull 等不是提交信息，计进去会误报
            if (!action.isEmpty() && !action.startsWith("commit")) continue;
            if (action.startsWith("commit")) text = text.substring(text.indexOf(':') + 1).trim();
            total++;
            if (!conventional.matcher(text).find()) {
                if (bad.size() < 5) bad.add(text.isEmpty() ? "(空提交信息)" : text);
            }
        }
        if (total == 0) return null;
        int good = total - bad.size();
        int ratio = (int) Math.round(100.0 * good / total);
        if (ratio >= limit) return null;
        StringBuilder ev = new StringBuilder("共 " + total + " 次提交，符合 Conventional Commits 的 "
                + good + " 次（" + ratio + "%，要求 ≥" + limit + "%）");
        for (String b : bad) ev.append("\n示例：").append(b.length() > 160 ? b.substring(0, 160) : b);
        return makeFinding(taskId, sid, sid, severity, category, side, title, basis, desc,
                ".git/logs/HEAD", 1, ev.toString(), rem);
    }

    /** 单文件参与正则匹配的长度上限（字符）。 */


    // add by ydlixd 20261211：问题构造、行号定位、证据截取、注释区间判断已抽到 FindingFactory，
    // 这里保留同名薄委托，主流程调用点无需改动（行为与原先完全一致）。
    private Finding makeFinding(String taskId, String sid, String rule, String sev, String cat, String side,
                                String title, String basis, String desc, String file, int line, String evidence, String rem) {
        return FindingFactory.of(taskId, sid, rule, sev, cat, side, title, basis, desc, file, line, evidence, rem);
    }

    private int lineOf(String content, int pos) {
        return FindingFactory.lineOf(content, pos);
    }

    private CommentFilter.CommentMap commentMap(Map<File, CommentFilter.CommentMap> cache,
                                                File file, String rel, String content) {
        return FindingFactory.commentMap(cache, file, rel, content, ignoreComments);
    }

    private static int firstCodeMatch(Matcher m, CommentFilter.CommentMap comments,
                                      java.util.concurrent.atomic.AtomicInteger skipped) {
        return FindingFactory.firstCodeMatch(m, comments, skipped);
    }

    private String snippet(String content, int pos) {
        return FindingFactory.snippet(content, pos);
    }

    /**
     * 扫描可用的技能定义：classpath 内建技能 + skills 目录技能包。
     *
     * <p>技能包（ZIP / 侧车 rules.json）此前只写入库表、不参与扫描，导致「技能管理」里
     * 看得到规则、扫出来却永远是 0 命中。这里把库内的技能包规则转换成与内建技能一致的
     * JSON 结构（kind=pack），交给 {@link #scanPackSkill} 逐条规则匹配、逐条出问题。
     */
    private List<JsonNode> loadSkillDefs() {
        List<JsonNode> out = new ArrayList<>();
        try (InputStream in = new ClassPathResource("builtin-skills.json").getInputStream()) {
            JsonNode arr = objectMapper.readTree(in);
            arr.forEach(out::add);
        } catch (Exception ex) {
            // add by ydlixd 20261208 修复 EXC-01：内建技能包读取/解析失败原来完全静默，
            // 表现是“所有内建规则都不出问题”，现场很难定位。新行为：ERROR 记录，影响范围明确。
            log.error("加载内建技能定义 builtin-skills.json 失败，本次扫描将缺少内建规则：{}", ex.getMessage(), ex);
        }
        try {
            for (Skill s : skillService.list()) {
                if (!Boolean.TRUE.equals(s.getSkillPack())) continue;
                List<SkillRule> rules = skillService.rules(s.getId());
                if (rules == null || rules.isEmpty()) continue;
                ObjectNode node = objectMapper.createObjectNode();
                node.put("id", s.getId());
                node.put("name", s.getName());
                node.put("kind", "pack");
                node.put("category", s.getCategory());
                node.put("severity", s.getSeverity());
                node.put("side", s.getSide() == null ? "通用" : s.getSide());
                node.put("basis", s.getBasis());
                node.put("remediation", s.getRemediation());
                ArrayNode arr = node.putArray("rules");
                for (SkillRule r : rules) {
                    String pattern = r.getDescription();
                    if (pattern == null || pattern.isBlank()) continue;
                    ObjectNode rn = arr.addObject();
                    rn.put("label", r.getRuleId());
                    rn.put("pattern", pattern);
                    rn.put("title", r.getTitle() == null ? r.getRuleId() : r.getTitle());
                    rn.put("category", r.getCategory() == null ? "代码质量" : r.getCategory());
                    rn.put("severity", r.getSeverity() == null ? "中" : r.getSeverity());
                    rn.put("basis", r.getBasis() == null ? "" : r.getBasis());
                    rn.put("remediation", r.getRemediation() == null ? "" : r.getRemediation());
                }
                // add by ydlixd 20261210 修复 YY-COLL-01：集合判空用 isEmpty()，语义不变
                if (!arr.isEmpty()) out.add(node);
            }
        } catch (Exception e) {
            log.warn("加载 skills 目录技能包失败：{}", e.getMessage());
        }
        return out;
    }

    // add by ydlixd 20261211：文件枚举已抽到 SourceEnumerator，这里保留同名薄委托。
    private void collectFiles(Path root, File dir, List<File> out, int depth, com.cpcm.cr.util.ScanFilter filter) {
        SourceEnumerator.collect(root.toFile(), dir, out, depth, maxScanFiles, filter);
    }

    private boolean uploadExists(String packageName) {
        try {
            return uploadFile(packageName).isFile();
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /**
     * 为"修复"准备工作区源码：Git 任务按仓库当前配置克隆，压缩包任务重新解压上传包。
     * 供 {@link FixService} 在扫描工作区已被清理时兜底使用。
     */
    public void prepareFixSource(ScanTask task, Path fixRoot) throws Exception {
        Files.createDirectories(fixRoot.resolve("src"));
        if ("svn".equals(task.getSourceType())) {
            prepareSvnFixSource(task, fixRoot);
        } else if ("git".equals(task.getSourceType())) {
            String[] git = resolveGit(task, null, null, null, null);
            GitUrls.validate(git[0], gitAllowedHosts);
            cloneGit(task.getId(), git[0], git[1], git[2], git[3], fixRoot);
        } else {
            File pkg = uploadFile(task.getPackageName());
            if (pkg == null || !pkg.isFile()) {
                throw new com.cpcm.cr.common.BizException(
                        "原始压缩包已在扫描完成后按清理策略删除，无法自动修复；请重新上传代码发起扫描后再修复");
            }
            unzipSafe(pkg, fixRoot.resolve("src").toFile(), task.getId());
        }
    }

    /** SVN 修复工作区：导出该任务实际扫描的版本（add by ydlixd 20261210）。 */
    private void prepareSvnFixSource(ScanTask task, Path fixRoot) throws Exception {
        Repo repo = task.getRepoId() == null ? null : repoMapper.getRepo(task.getRepoId());
        if (repo == null) throw new IllegalStateException("任务关联的仓库已被删除");
        validateSvnFriendly(repo.getGitUrl());
        String revision = notBlank(task.getGitSha()) ? task.getGitSha() : task.getGitShaFilter();
        svnSource.checkout(repo.getGitUrl(), task.getGitBranch(), revision, repo.getUsername(),
                repoService.password(repo), fixRoot.resolve("src"));
    }

    /**
     * 用现成压缩包创建扫描任务（修复后复扫用）：把包复制进上传目录并登记任务，
     * 保持项目/仓库/父任务与"第几次扫描"的连续性，便于与原任务对比。
     */
    public ScanTask createTaskFromPackage(Long projectId, String projectName, File zipFile, String mode,
                                          String skillIds, String parentTaskId, Long repoId) throws IOException {
        return createTaskFromPackage(projectId, projectName, zipFile, mode, skillIds, parentTaskId, repoId, null);
    }

    public ScanTask createTaskFromPackage(Long projectId, String projectName, File zipFile, String mode,
                                          String skillIds, String parentTaskId, Long repoId,
                                          String scanType) throws IOException {
        Project project = projectId == null ? null : projectMapper.getProject(projectId);
        int runNo = nextRunNo(projectId);
        ScanTask t = newTaskRow(project, repoId, projectName, "zip", null, null, mode, skillIds,
                parentTaskId, runNo, scanType);
        Path uploadRoot = Paths.get(paths.getUploadDir()).toAbsolutePath().normalize();
        Files.createDirectories(uploadRoot);
        String saved = t.getId() + "_fixed.zip";
        Files.copy(zipFile.toPath(), uploadRoot.resolve(saved), StandardCopyOption.REPLACE_EXISTING);
        t.setPackageName(saved);
        mapper.updatePackageName(t.getId(), saved);
        return t;
    }
    /** 按任务号取出上传包；同时校验解析结果仍在上传目录内（防路径穿越读取）。 */
    private File uploadFile(String packageName) throws IOException {        Path uploadRoot = Paths.get(paths.getUploadDir()).toAbsolutePath().normalize();
        String name = PathRules.sanitizeFileName(packageName);
        Path target = uploadRoot.resolve(name).normalize();
        if (!target.startsWith(uploadRoot)) throw new IOException("非法上传文件名");
        File f = target.toFile();
        if (!f.isFile()) throw new IOException("上传文件不存在：" + f.getName());
        return f;
    }

    /**
     * 安全解压：兼容 GBK/UTF-8 混合文件名与损坏的中央目录，防路径穿越、防解压炸弹。
     * 具体兼容性降级策略见 {@link ZipSafeExtractor}，解压摘要写入任务日志便于排查。
     */
    private void unzipSafe(File zip, File dest, String taskId) throws IOException {
        ZipSafeExtractor.Result r = ZipSafeExtractor.extract(zip, dest);
        log(taskId, "INFO", "代码准备", "压缩包解压完成：" + r.summary());
    }

    /**
     * 解析本次 Git 拉取参数：任务来自「仓库接入」时以仓库当前配置为准（凭据在此解密），
     * 否则使用调用方传入的临时参数（兼容旧的一次性 Git 扫描接口）。
     *
     * @return {url, branch, username, password}
     */
    private String[] resolveGit(ScanTask task, String gitUrl, String branch, String username, String password) {
        if (task.getRepoId() != null) {
            Repo repo = repoMapper.getRepo(task.getRepoId());
            if (repo == null) {
                throw new IllegalStateException("任务关联的仓库已被删除，请重新在「仓库接入」中维护后发起扫描");
            }
            if (!Boolean.TRUE.equals(repo.getEnabled())) {
                throw new IllegalStateException("任务关联的仓库已停用，请先启用后再扫描");
            }
            String picked = task.getGitBranch() != null && !task.getGitBranch().isBlank()
                    ? task.getGitBranch() : repo.getBranch();
            return new String[]{repo.getGitUrl(), picked, repo.getUsername(), repoService.password(repo)};
        }
        String url = gitUrl != null && !gitUrl.isBlank() ? gitUrl : task.getGitUrl();
        String br = (branch == null || branch.isBlank()) ? task.getGitBranch() : branch;
        return new String[]{url, br, username, password};
    }

    private boolean hasGitFilter(ScanTask t) {
        return notBlank(t.getGitShaFilter()) || notBlank(t.getGitAuthorFilter())
                || notBlank(t.getGitSince()) || notBlank(t.getGitUntil());
    }

    /**
     * SVN 源码准备（add by ydlixd 20261210）。
     *
     * <p>单版本：导出到 {@code work/src}；多版本：逐个导出到 {@code work/commits/r<版本>}，
     * 与 Git 多提交扫描的报告路径结构保持一致（报告里带上版本前缀，便于区分）。
     * 没有指定版本时，按提交人/起止时间挑最近一个符合条件的版本，否则取该路径最新版本。
     */
    private void prepareSvnSource(ScanTask task, Path work) throws Exception {
        Repo repo = task.getRepoId() == null ? null : repoMapper.getRepo(task.getRepoId());
        if (repo == null) {
            throw new IllegalStateException("任务关联的仓库已被删除，请重新在「仓库接入」中维护后发起扫描");
        }
        if (!Boolean.TRUE.equals(repo.getEnabled())) {
            throw new IllegalStateException("任务关联的仓库已停用，请先启用后再扫描");
        }
        if (!RepoService.isSvn(repo)) {
            throw new IllegalStateException("该任务关联的仓库不是 SVN 仓库，无法按 SVN 方式拉取");
        }
        String url = repo.getGitUrl();
        String user = repo.getUsername();
        String pass = repoService.password(repo);
        String path = task.getGitBranch();
        validateSvnFriendly(url);

        List<String> revs = new ArrayList<>();
        if (notBlank(task.getGitShas())) {
            for (String s : task.getGitShas().split(",")) if (!s.isBlank()) revs.add(s.trim());
        }
        if (!revs.isEmpty()) {
            event(task.getId(), 15, "SVN 拉取", "正在导出 " + revs.size() + " 个版本");
            List<String> done = new ArrayList<>();
            SourceCommit first = null;
            // add by ydlixd 20261210 命名规范：原名 i 改为 revIdx（YY-NAME-02）
            int revIdx = 0;
            for (String rev : revs) {
                revIdx++;
                event(task.getId(), 15 + Math.min(14, revIdx), "SVN 拉取",
                        "导出第 " + revIdx + "/" + revs.size() + " 个版本：r" + rev);
                Path target = work.resolve("commits").resolve("r" + rev);
                SourceCommit c = svnSource.checkout(url, path, rev, user, pass, target);
                if (first == null) first = c;
                done.add("r" + rev);
                log(task.getId(), "INFO", "SVN 拉取",
                        "已导出 r" + rev + "（作者 " + c.author + "，时间 " + c.date + "）");
            }
            recordCommit(task, first);
            log(task.getId(), "INFO", "SVN 拉取", "多版本扫描，共导出 " + done.size()
                    + " 个版本：" + String.join("、", done));
            return;
        }

        String revision = task.getGitShaFilter();
        if (!notBlank(revision)) {
            boolean hasFilter = notBlank(task.getGitAuthorFilter())
                    || notBlank(task.getGitSince()) || notBlank(task.getGitUntil());
            if (hasFilter) {
                List<SourceCommit> list = svnSource.listRevisions(url, path, user, pass,
                        task.getGitAuthorFilter(), task.getGitSince(), task.getGitUntil(), 1);
                if (list.isEmpty()) {
                    throw new IllegalStateException("路径 " + path + " 上没有符合条件的版本（提交人："
                            + safe(task.getGitAuthorFilter()) + "，时间：" + safe(task.getGitSince())
                            + " ~ " + safe(task.getGitUntil()) + "）");
                }
                revision = list.get(0).sha;
            }
        }
        event(task.getId(), 15, "SVN 拉取", "正在导出 "
                + (notBlank(revision) ? "r" + revision : "最新版本"));
        SourceCommit actual = svnSource.checkout(url, path, revision, user, pass, work.resolve("src"));
        recordCommit(task, actual);
        log(task.getId(), "INFO", "SVN 拉取", "已导出 " + (path == null || path.isBlank() ? "仓库根目录" : path)
                + " r" + actual.sha + "（作者 " + actual.author + "，时间 " + actual.date + "）");
    }

    private static String safe(String s) { return s == null ? "" : s; }

    private static boolean notBlank(String s) { return s != null && !s.isBlank(); }

    /** 记录本次实际扫描的提交（SHA/作者/日期/标题），报告与列表可见。 */
    private void recordCommit(ScanTask task, GitCacheService.Commit c) {
        if (c == null) return;
        recordCommit(task, c.sha, c.shortSha, c.author, c.date, c.subject);
    }

    /** SVN 版本记录（sha=版本号、shortSha=r1234），与 Git 提交共用同一组落库字段。 */
    private void recordCommit(ScanTask task, SourceCommit c) {
        if (c == null) return;
        recordCommit(task, c.sha, c.shortSha, c.author, c.date, c.subject);
    }

    private void recordCommit(ScanTask task, String sha, String shortSha, String author,
                              String date, String subject) {
        if (sha == null || sha.isBlank()) return;
        task.setGitSha(sha);
        task.setGitShortSha(shortSha);
        task.setGitCommitAuthor(author);
        task.setGitCommitDate(date);
        task.setGitCommitSubject(subject != null && subject.length() > 500 ? subject.substring(0, 500) : subject);
        mapper.updateGitCommit(task.getId(), sha, shortSha, author, date, task.getGitCommitSubject());
    }

    private void cloneGit(String taskId, String url, String branch, String username, String password, Path dest) throws Exception {
        validateGitUrl(url);
        boolean hasCreds = username != null && !username.isBlank();
        event(taskId, 15, "Git 拉取", "正在克隆仓库");
        log(taskId, "INFO", "Git 拉取", "克隆 " + url);
        Path target = dest.resolve("src");
        try {
            ExecResult r = cloneOnce(url, branch, username, password, hasCreds, target);
            if (r.code != 0) {
                deleteTree(target);
                // 凭据文件方式失败时回退为 URL 内置凭据（保持旧行为，避免客户环境因凭据方式差异拉取失败）
                if (hasCreds) {
                    String scheme = url.substring(0, url.indexOf("://") + 3);
                    String rest = url.substring(scheme.length());
                    String cloneUrl = scheme + java.net.URLEncoder.encode(username, StandardCharsets.UTF_8.name()) + ":" +
                            java.net.URLEncoder.encode(password == null ? "" : password, StandardCharsets.UTF_8.name()) + "@" + rest;
                    List<String> cmd = new ArrayList<>(List.of("git", "clone"));
                    if (branch != null && !branch.isBlank()) { cmd.add("--branch"); cmd.add(branch); }
                    cmd.add(cloneUrl);
                    cmd.add(target.toString());
                    r = exec(cmd, dest.toFile());
                }
            }
            if (r.code != 0) throw new IllegalStateException("Git 拉取失败：" + mask(r.out, password));
        } finally {
            // 去掉任何可能残留的明文凭据
            try {
                ProcessBuilder pb = new ProcessBuilder("git", "remote", "set-url", "origin", url);
                pb.directory(target.toFile());
                pb.redirectErrorStream(true).start().waitFor(10, TimeUnit.SECONDS);
            } catch (Exception ex) {
                // add by ydlixd 20261208 修复 EXC-01：远程地址回填失败曾被静默吞掉，
                // 若回填没成功，工作区 .git/config 里可能留着带凭据的地址。新行为：WARN 明确提示需人工确认。
                log.warn("回填 Git 远程地址失败，请确认工作区 .git/config 中不含明文凭据：{}（{}）",
                        target, ex.getMessage());
            }
        }
    }

    /** 一次性克隆：优先使用临时 git-credentials 文件，避免把密码写进命令行参数。 */
    private ExecResult cloneOnce(String url, String branch, String username, String password,
                                 boolean hasCreds, Path target) throws Exception {
        List<String> cmd = new ArrayList<>(List.of("git"));
        Path credFile = null;
        if (hasCreds) {
            try {
                credFile = writeCredentialFile(url, username, password);
                cmd.add("-c");
                // 必须用正斜杠：git 执行 credential helper 时会按 shell 规则吃掉反斜杠，导致凭据文件被写到别处
                cmd.add("credential.helper=store --file=" + credFile.toAbsolutePath().toString().replace('\\', '/'));
            } catch (Exception e) {
                log.warn("临时凭据文件创建失败，回退到 URL 内置凭据：{}", e.getMessage());
            }
        }
        cmd.add("clone");
        cmd.add("--depth");
        cmd.add("1");
        if (branch != null && !branch.isBlank()) { cmd.add("--branch"); cmd.add(branch); }
        cmd.add(url);
        cmd.add(target.toString());
        try {
            return exec(cmd, null);
        } finally {
            // add by ydlixd 20261208 修复 SEC-08：临时凭据文件含明文口令，清理失败必须留痕。
            // 原风险：catch 里静默忽略，删除失败时口令会长期留在 data/tmp 且无人知晓。
            // 新行为：WARN 打印残留路径与异常（原文要求 log.warn("临时凭据文件清理失败: {}", path, e)）。
            if (credFile != null) {
                try {
                    Files.deleteIfExists(credFile);
                } catch (Exception e) {
                    log.warn("临时凭据文件清理失败: {}", credFile, e);
                }
            }
        }
    }

    private static final class ExecResult {
        final int code;
        final String out;
        ExecResult(int code, String out) { this.code = code; this.out = out; }
    }

    /** 执行外部命令：超时强制结束、输出合并、返回退出码（返回值不落实例字段，避免并发任务互相覆盖）。 */
    private ExecResult exec(List<String> cmd, File dir) throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
        if (dir != null) pb.directory(dir);
        pb.environment().put("GIT_TERMINAL_PROMPT", "0");
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (!p.waitFor(Math.max(1, gitTimeoutMinutes), TimeUnit.MINUTES)) {
            p.destroyForcibly();
            throw new IllegalStateException("Git 操作超时（超过 " + gitTimeoutMinutes + " 分钟），已中止");
        }
        return new ExecResult(p.exitValue(), out);
    }

    /** git-credentials 临时文件（标准格式 protocol://user:pass@host，仅本次克隆使用，紧随其后删除）。 */
    private Path writeCredentialFile(String url, String username, String password) throws IOException {
        Path dir = Paths.get(paths.getDataDir(), "tmp").toAbsolutePath().normalize();
        Files.createDirectories(dir);
        Path f = dir.resolve("git-cred-" + UUID.randomUUID().toString().substring(0, 8));
        URI u = URI.create(url.trim());
        String host = u.getHost() + (u.getPort() > 0 ? ":" + u.getPort() : "");
        String line = u.getScheme() + "://"
                + java.net.URLEncoder.encode(username, StandardCharsets.UTF_8.name()) + ":"
                + java.net.URLEncoder.encode(password == null ? "" : password, StandardCharsets.UTF_8.name())
                + "@" + host + "\n";
        Files.writeString(f, line, StandardCharsets.UTF_8);
        // add by ydlixd 20261208 修复 SEC-07：临时凭据文件含明文口令，必须仅属主可读。
        // 原风险：只调 setReadable 且整体 catch {} 静默吞掉，失败（Windows 上常见“返回 false 且不抛异常”）
        // 没有任何痕迹，POSIX 平台也从未设置过 0600。
        // 新行为：统一委托 PathRules.restrictToOwner —— POSIX 设 0600、Windows 用 ACL/setReadable 只留属主，
        // 失败在工具方法内 WARN，这里再补一条业务提示；不阻断克隆（否则 Windows 不可用）。
        if (!PathRules.restrictToOwner(f, "临时 git 凭据文件")) {
            log.warn("临时 git 凭据文件（{}）权限未能收紧为仅当前用户可读：该文件含明文口令，使用后立即删除", f);
        }
        try {
            f.toFile().deleteOnExit();
        } catch (Exception ex) {
            // add by ydlixd 20261208 修复 EXC-01：deleteOnExit 只是兜底，失败不影响克隆
            //（文件已在 cloneOnce 的 finally 中显式删除），记录 debug 即可。
            log.debug("登记临时凭据文件 deleteOnExit 失败（不影响显式删除）：{}", ex.getMessage());
        }
        return f;
    }

    private void validateGitUrl(String url) {
        if (url == null || url.isBlank()) throw new IllegalArgumentException("Git 地址不能为空");
        URI u;
        try { u = new URI(url.trim()); }
        catch (Exception e) { throw new IllegalArgumentException("Git 地址格式不正确"); }
        String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw new IllegalArgumentException("仅支持 http/https 类型的 Git 地址");
        }
        if (u.getUserInfo() != null) {
            throw new IllegalArgumentException("请把用户名/密码填写在对应输入框，不要写在 Git 地址里");
        }
        String host = u.getHost();
        if (host == null || host.isBlank()) throw new IllegalArgumentException("Git 地址缺少主机名");
        String lower = host.toLowerCase(Locale.ROOT);
        if (ALWAYS_BLOCKED_HOSTS.contains(lower)) {
            throw new IllegalArgumentException("出于安全考虑，禁止访问该地址：" + host);
        }
        if (!hostAllowed(lower)) {
            throw new IllegalArgumentException("Git 主机不在允许访问的名单内：" + host
                    + "（管理员可通过 CPCM_GIT_ALLOWED_HOSTS 配置，多个用逗号分隔）");
        }
    }

    private boolean hostAllowed(String host) {
        if (gitAllowedHosts == null || gitAllowedHosts.isBlank()) return true;
        for (String raw : gitAllowedHosts.split(",")) {
            String rule = raw.trim().toLowerCase(Locale.ROOT);
            if (rule.isEmpty()) continue;
            if (rule.startsWith(".")) {
                if (host.endsWith(rule) || host.equals(rule.substring(1))) return true;
            } else if (host.equals(rule)) return true;
        }
        return false;
    }

    private String mask(String output, String password) {
        String out = output == null ? "" : output;
        if (password != null && !password.isEmpty()) out = out.replace(password, "***");
        return out.replaceAll("://[^/@\\s]+:[^/@\\s]+@", "://***@");
    }

    /** 删除任务工作目录（只传本任务目录，避免误删其他任务）。 */
    private void deleteTree(Path dir) {
        // add by ydlixd 20261211：与 AuditService / FixService 统一走 WorkspaceCleaner
        com.cpcm.cr.util.WorkspaceCleaner.deleteTree(dir);
    }

    // ------------------------------------------------------------------
    // 暂停 / 继续 / 终止（add by ydlixd 20261209）
    // 扫描线程在 checkpoint 处响应：暂停即阻塞等待，终止抛异常由 run() 统一收尾。
    // ------------------------------------------------------------------

    public String pause(String taskId) {
        ScanTask t = mapper.getTask(taskId);
        if (t == null) throw new com.cpcm.cr.common.BizException("任务不存在");
        String st = String.valueOf(t.getStatus());
        if (!"RUNNING".equals(st)) throw new com.cpcm.cr.common.BizException("只有「扫描中」的任务可以暂停");
        ScanRuntimeState.requestPause(taskId);
        // add by ydlixd 20261210 命名规范：原名 p 改为 progress（YY-NAME-02）
        int progress = t.getProgress() == null ? 0 : t.getProgress();
        updateStatus(taskId, "PAUSED", progress, "任务已暂停");
        event(taskId, progress, "暂停", "任务已暂停，点击「继续」恢复扫描");
        return "任务已暂停";
    }

    public String resume(String taskId) {
        ScanTask t = mapper.getTask(taskId);
        if (t == null) throw new com.cpcm.cr.common.BizException("任务不存在");
        String st = String.valueOf(t.getStatus());
        if (!"PAUSED".equals(st)) throw new com.cpcm.cr.common.BizException("只有「已暂停」的任务可以继续");
        ScanRuntimeState.clearPause(taskId);
        // add by ydlixd 20261210 命名规范：原名 p 改为 progress（YY-NAME-02）
        int progress = t.getProgress() == null ? 0 : t.getProgress();
        updateStatus(taskId, "RUNNING", progress, "任务已恢复");
        event(taskId, progress, "恢复", "任务已恢复扫描");
        return "任务已恢复";
    }

    public String cancel(String taskId) {
        ScanTask t = mapper.getTask(taskId);
        if (t == null) throw new com.cpcm.cr.common.BizException("任务不存在");
        String st = String.valueOf(t.getStatus());
        if ("CANCELLED".equals(st)) return "任务已终止";
        if (!"RUNNING".equals(st) && !"PAUSED".equals(st) && !"PENDING".equals(st)) {
            throw new com.cpcm.cr.common.BizException("当前状态不可终止：" + st);
        }
        ScanRuntimeState.requestCancel(taskId);
        ScanRuntimeState.clearPause(taskId);
        if ("PENDING".equals(st) || !ScanRuntimeState.isRunning(taskId)) {
            // 还没有扫描线程在跑（待启动任务，或线程已退出）：直接收尾
            finalizeCancelled(taskId);
            return "任务已终止";
        }
        // add by ydlixd 20261210 命名规范：原名 p 改为 progress（YY-NAME-02）
        int progress = t.getProgress() == null ? 0 : t.getProgress();
        updateStatus(taskId, "RUNNING", progress, "正在终止…");
        event(taskId, progress, "终止", "正在终止任务…");
        return "已请求终止，任务将在当前步骤结束后停止";
    }

    /**
     * AI 复审（add by ydlixd 20261209）：异步执行，界面可实时看到进度与日志。
     * 对已完成任务的中危及以上问题调用大模型复核，回写结论并重新生成报告；不是新发起扫描。
     */
    public Map<String, Object> aiReview(String taskId) {
        return aiReview(taskId, null);
    }

    /**
     * AI 复审（add by ydlixd 20261209）：异步执行，界面可实时看到进度与日志。
     * 源码已按原有策略在扫描结束时清理：Git 任务复审时重新拉取；压缩包任务必须重新上传 .zip。
     * 复审结束（无论成功失败）立即彻底清理本次拉取/上传的源码。
     */
    public Map<String, Object> aiReview(String taskId, org.springframework.web.multipart.MultipartFile file) {
        return aiReview(taskId, file, "admin");
    }

    /** 带发起人的复审入口：完成后向发起人推送站内消息（add by ydlixd 20261210）。 */
    public Map<String, Object> aiReview(String taskId, org.springframework.web.multipart.MultipartFile file, String username) {
        ScanTask t = mapper.getTask(taskId);
        if (t == null) throw new com.cpcm.cr.common.BizException("任务不存在");
        if (!"DONE".equals(t.getStatus())) throw new com.cpcm.cr.common.BizException("只有「已完成」的任务可以做 AI 复审");
        boolean zipTask = !isRepoSource(t.getSourceType());
        if (zipTask && (file == null || file.isEmpty())) {
            throw new com.cpcm.cr.common.BizException("该任务来自上传压缩包，AI 复审需要重新上传对应的源码工程（仅支持 .zip）");
        }
        Path reviewZip = null;
        if (file != null && !file.isEmpty()) {
            String name = file.getOriginalFilename();
            if (name == null || !name.toLowerCase(java.util.Locale.ROOT).endsWith(".zip")) {
                throw new com.cpcm.cr.common.BizException("仅支持 .zip 压缩包");
            }
            reviewZip = saveReviewUpload(taskId, file);
        }
        ModelConfigService.Detection d = modelConfigService.detect();
        if (!d.online()) {
            deleteQuietly(reviewZip);
            throw new com.cpcm.cr.common.BizException("当前为离线模式，AI 复审不可用：" + d.reason());
        }
        if (!ScanRuntimeState.tryBeginAiReview(taskId)) {
            deleteQuietly(reviewZip);
            throw new com.cpcm.cr.common.BizException("该任务正在进行 AI 复审，请稍候");
        }
        try {
            // add by ydlixd 20261210：复审期间任务状态显示「AI 复审中」，行内展示进度条
            updateStatus(taskId, "AI_REVIEW", 0, "AI 复审：准备中");
            event(taskId, 0, "AI 复审", "开始 AI 复审，正在准备源码");
            log(taskId, "INFO", "AI 复审", "用户发起 AI 复审，模型 "
                    + (modelConfigService.raw().getModel() == null ? "" : modelConfigService.raw().getModel()));
            final Path zip = reviewZip;
            REVIEW_POOL.submit(() -> runAiReview(taskId, zip, username));
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("task_id", taskId);
            out.put("message", "AI 复审已开始");
            return out;
        } catch (RuntimeException e) {
            ScanRuntimeState.endAiReview(taskId);
            deleteQuietly(reviewZip);
            throw e;
        }
    }

    /** 保存复审上传的源码包（临时文件，复审结束后随任务源码一起清理）。 */
    private Path saveReviewUpload(String taskId, org.springframework.web.multipart.MultipartFile file) {
        try {
            Path dir = Paths.get(paths.getUploadDir()).toAbsolutePath().normalize();
            Files.createDirectories(dir);
            Path dest = dir.resolve(taskId + "_review_" + System.currentTimeMillis() + ".zip");
            try (InputStream in = file.getInputStream()) {
                Files.copy(in, dest, StandardCopyOption.REPLACE_EXISTING);
            }
            return dest;
        } catch (Exception e) {
            throw new com.cpcm.cr.common.BizException("保存复审源码包失败：" + e.getMessage());
        }
    }

    private void deleteQuietly(Path p) {
        // add by ydlixd 20261211：统一到 WorkspaceCleaner（失败仍只留 DEBUG，不影响主流程）
        com.cpcm.cr.util.WorkspaceCleaner.deleteQuietly(p);
    }

    /** AI 复审后台执行：重新拉取/解压源码 → 中危及以上复核 → 写回结论 → 重生成报告 → 清理源码。 */
    private void runAiReview(String taskId, Path reviewZip, String username) {
        ScanTask t = null;
        try {
            t = mapper.getTask(taskId);
            Path work = Paths.get(paths.getWorkDir(), taskId).toAbsolutePath().normalize();
            event(taskId, 2, "AI 复审", "正在准备源码工程");
            log(taskId, "INFO", "AI 复审", "复审需要源码：正在重新准备 " + work);
            prepareSourceForReview(t, work, reviewZip);
            File root = new File(work.toFile(), "src");
            if (!root.isDirectory()) root = work.toFile();
            List<Finding> all = mapper.listFindings(taskId);
            Map<File, String> contents = readFindingsSources(root, all);
            log(taskId, "INFO", "AI 复审", "源码已准备：" + root.getAbsolutePath() + "（相关文件 " + contents.size() + " 个）");
            AiAuditService.Result rr = aiAuditService.review(t, root.toPath(), contents, all, (done, total) -> {
                // add by ydlixd 20261210 命名规范：原名 p 改为 progress（YY-NAME-02）
                int progress = 5 + (int) (80.0 * done / Math.max(1, total));
                updateStatus(taskId, "AI_REVIEW", progress, "AI 复审：已复核 " + done + "/" + total);
                event(taskId, progress, "AI 复审", "复核进度 " + done + "/" + total);
                log(taskId, "INFO", "AI 复审", "已复核 " + done + "/" + total + " 条");
            });
            updateStatus(taskId, "AI_REVIEW", 90, "AI 复审：正在写回结论并重新生成报告");
            event(taskId, 90, "AI 复审", "正在写回复核结论并重新生成报告");
            int updated = 0;
            String now = TimeUtil.now();
            for (AiAuditService.Reviewed r : rr.updates()) {
                // add by ydlixd 20261210：复审判定误报 → 问题状态置「已忽略」；确认存在 → 「已确认」，
                // 审计人记为「AI 复审」，问题列表的审计状态与统计随即更新。
                boolean confirmed = "CONFIRMED".equals(r.verdict());
                String auditStatus = confirmed ? "CONFIRMED" : "IGNORED";
                String auditNote = "AI 复审判定" + (confirmed ? "确认存在" : "疑似误报")
                        + (r.reason() == null || r.reason().isBlank() ? "" : "：" + r.reason());
                mapper.updateFindingReview(r.finding().getId(), r.description(), r.remediation(),
                        r.verdict(), r.reason(), now, auditStatus, "AI 复审", auditNote);
                updated++;
            }
            // 复审成功：记录联网模式与复审统计，并按复审后的明细重新生成报告（源码仍在，度量准确）
            t.setScanMode("online");
            t.setAiReviewed(rr.reviewed());
            t.setAiConfirmed(rr.confirmed());
            t.setAiFalsePositive(rr.falsePositive());
            String docx = reportService.generateDocx(t, mapper.listFindings(taskId));
            String xlsx = reportService.generateXlsx(t, mapper.listFindings(taskId));
            ScanTask done = mapper.getTask(taskId);
            done.setScanMode("online");
            done.setAiReviewed(rr.reviewed());
            done.setAiConfirmed(rr.confirmed());
            done.setAiFalsePositive(rr.falsePositive());
            done.setReportDocx(docx);
            done.setReportXlsx(xlsx);
            done.setMessage("AI 复审完成：复核 " + rr.reviewed() + " 条（确认 " + rr.confirmed()
                    + "，疑似误报 " + rr.falsePositive() + "）");
            // add by ydlixd 20261210：复审也是本任务的一次结果更新——刷新结束时间并按明细重算问题统计，
            // 避免界面上「结束时间 / 耗时 / 问题数量」仍停留在首次扫描那一刻。
            int total = mapper.countAll(taskId);
            int high = mapper.countHigh(taskId), mid = mapper.countMid(taskId), low = mapper.countLow(taskId);
            done.setFindingCount(total);
            done.setHighCount(high);
            done.setMidCount(mid);
            done.setLowCount(low);
            done.setFinishedAt(TimeUtil.now());
            updateTaskSafe(done);
            mapper.updateScanMode(taskId, "online");
            // 复审后图形分析缓存必须失效，否则页面仍展示复审前的统计
            try {
                analysisService.evict(taskId);
            } catch (Exception ex) {
                // add by ydlixd 20261208 修复 EXC-01：缓存失效失败曾被静默吞掉，
                // 后果是页面继续展示复审前的统计且没人知道。新行为：WARN 指出影响。
                log.warn("AI 复审后清理图形分析缓存失败 taskId={}，页面可能仍显示复审前统计：{}",
                        taskId, ex.getMessage());
            }
            updateStatus(taskId, "DONE", 100, done.getMessage());
            event(taskId, 100, "AI 复审", done.getMessage());
            log(taskId, "INFO", "AI 复审", "完成：复核 " + rr.reviewed() + " 条，确认 " + rr.confirmed()
                    + "，疑似误报 " + rr.falsePositive() + "，回写 " + updated + " 条，模型 " + rr.model());
            // add by ydlixd 20261210：复审结果推送站内消息（右上角铃铛高亮），点击可查看详情
            noticeService.push(username, NoticeService.typeAiReview, "AI 复审完成",
                    "任务 " + taskId + "（" + (t.getProjectName() == null ? "代码审计" : t.getProjectName())
                            + "）复审完成：复核 " + rr.reviewed() + " 条，确认 " + rr.confirmed()
                            + " 条，疑似误报 " + rr.falsePositive() + " 条（已置为「已忽略」）；"
                            + "有效问题 " + total + " 条（高 " + high + " / 中 " + mid + " / 低 " + low + "）。",
                    taskId);
        } catch (Exception e) {
            String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            updateStatus(taskId, "DONE", 100, "AI 复审失败：" + msg);
            event(taskId, 100, "AI 复审", "AI 复审失败：" + msg);
            log(taskId, "ERROR", "AI 复审", "失败：" + msg);
            // add by ydlixd 20261210：失败也要通知发起人
            noticeService.push(username, NoticeService.typeAiReview, "AI 复审失败",
                    "任务 " + taskId + " 的 AI 复审失败：" + msg, taskId);
        } finally {
            // 复审结束立即彻底清理本次拉取/上传的源码（add by ydlixd 20261209）
            try {
                if (t != null) purgeSource(t);
                deleteQuietly(reviewZip);
            } catch (Exception ex) {
                // add by ydlixd 20261208 修复 EXC-01：清理失败曾被静默吞掉，被审源码可能残留在 work 目录。
                // 新行为：WARN 记录（AI_REVIEWING 标记仍会移除，不影响下次复审）。
                log.warn("AI 复审结束后的源码清理失败 taskId={}，请检查 work 目录是否有残留：{}",
                        taskId, ex.getMessage());
            }
            ScanRuntimeState.endAiReview(taskId);
        }
    }


    /**
     * AI 复审前准备源码（add by ydlixd 20261209）：
     * Git 任务按原任务的分支/提交重新拉取；压缩包任务使用用户重新上传的 .zip。
     */
    private void prepareSourceForReview(ScanTask task, Path work, Path reviewZip) throws Exception {
        deleteTree(work);
        Files.createDirectories(work);
        if ("svn".equals(task.getSourceType())) {
            // add by ydlixd 20261210：SVN 任务按原任务的路径/版本重新导出，多版本结构与首次扫描一致
            prepareSvnSource(task, work);
        } else if ("git".equals(task.getSourceType())) {
            Repo repo = task.getRepoId() == null ? null : repoMapper.getRepo(task.getRepoId());
            if (repo != null) {
                if (task.getGitShas() != null && !task.getGitShas().isBlank()) {
                    // 多提交任务：逐个检出到 work/commits/<短SHA>，与首次扫描的路径结构保持一致
                    for (String s : task.getGitShas().split(",")) {
                        String sha = s.trim();
                        if (sha.isEmpty()) continue;
                        GitCacheService.Commit c = gitCache.resolve(repo, task.getGitBranch(), sha, null, null, null);
                        String shortSha = c == null || c.shortSha == null
                                ? sha.substring(0, Math.min(8, sha.length())) : c.shortSha;
                        gitCache.checkoutInto(repo, task.getGitBranch(), c == null ? sha : c.sha,
                                work.resolve("commits").resolve(shortSha));
                    }
                } else {
                    String sha = task.getGitSha() == null || task.getGitSha().isBlank()
                            ? task.getGitShaFilter() : task.getGitSha();
                    GitCacheService.Commit pick = gitCache.resolve(repo, task.getGitBranch(), sha,
                            task.getGitAuthorFilter(), task.getGitSince(), task.getGitUntil());
                    gitCache.checkout(repo, task.getGitBranch(), pick == null ? sha : pick.sha, work);
                }
            } else {
                String[] git = resolveGit(task, null, null, null, null);
                cloneGit(task.getId(), git[0], git[1], git[2], git[3], work);
            }
        } else {
            if (reviewZip == null) {
                throw new IllegalStateException("该任务来自上传压缩包，请重新上传对应的源码工程（仅支持 .zip）");
            }
            unzipSafe(reviewZip.toFile(), work.resolve("src").toFile(), task.getId());
        }
    }

    /** 读取问题涉及的文件源码，供大模型复审参考（限制数量与大小）。 */
    private Map<File, String> readFindingsSources(File root, List<Finding> findings) {
        Map<File, String> map = new LinkedHashMap<>();
        if (root == null || !root.isDirectory()) return map;
        java.nio.file.Path base = root.toPath().toAbsolutePath().normalize();
        Set<String> seen = new HashSet<>();
        for (Finding f : findings) {
            if (map.size() >= 40) break;
            String rel = f.getFilePath();
            if (rel == null || rel.isBlank()) continue;
            rel = rel.replace('\\', '/');
            if (rel.startsWith("/")) rel = rel.substring(1);
            if (!seen.add(rel)) continue;
            try {
                java.nio.file.Path p = base.resolve(rel).normalize();
                if (!p.startsWith(base) || !Files.isRegularFile(p) || Files.size(p) > 500_000) continue;
                map.put(p.toFile(), Files.readString(p, StandardCharsets.UTF_8));
            } catch (Exception ex) {
                // add by ydlixd 20261208 修复 EXC-01：读不到源码时静默跳过，模型复审会缺少上下文
                // 却没有提示。新行为：debug 记录路径与原因（单文件失败不影响整体复审）。
                log.debug("读取待复审源码失败，已跳过 {}：{}", rel, ex.getMessage());
            }
        }
        return map;
    }

    /** 扫描线程检查点：可在此安全地暂停（阻塞）或终止（抛 ScanCancelledException）。 */    private void checkpoint(String taskId) {
        if (ScanRuntimeState.isCancelled(taskId)) throw new ScanCancelledException("任务已被终止");
        if (!ScanRuntimeState.isPaused(taskId)) return;
        int progress = 0;
        try {
            ScanTask t = mapper.getTask(taskId);
            if (t != null && t.getProgress() != null) progress = t.getProgress();
        } catch (Exception ex) {
            // add by ydlixd 20261208 修复 EXC-01：读进度失败曾被静默吞掉，暂停后会显示 0%。
            // 新行为：debug 留痕，进度退回 0 但暂停/恢复本身继续可用。
            log.debug("暂停时读取任务进度失败，按 0% 展示 taskId={}：{}", taskId, ex.getMessage());
        }
        updateStatus(taskId, "PAUSED", progress, "任务已暂停");
        event(taskId, progress, "暂停", "任务已暂停，点击「继续」恢复扫描");
        log(taskId, "WARN", "暂停", "用户暂停扫描任务");
        while (ScanRuntimeState.isPaused(taskId)) {
            if (ScanRuntimeState.isCancelled(taskId)) throw new ScanCancelledException("任务已被终止");
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ScanCancelledException("任务已被终止");
            }
        }
        updateStatus(taskId, "RUNNING", progress, "任务已恢复");
        event(taskId, progress, "恢复", "任务已恢复扫描");
        log(taskId, "INFO", "恢复", "用户恢复扫描任务");
    }

    /** 记录本次扫描的实际开始时间；失败不影响扫描本身（只是列表展示回退到创建时间）。 */
    private void markStarted(String taskId) {
        try {
            String now = TimeUtil.now();
            mapper.updateStartedAt(taskId, now, mapper.currentVersion(taskId));
            ScanTask row = mapper.getTask(taskId);
            if (row != null) row.setStartedAt(now);
        } catch (Exception e) {
            log.warn("记录扫描开始时间失败 taskId={}：{}", taskId, e.getMessage());
        }
    }

    /**
     * 带乐观锁的任务行更新（add by ydlixd 20261210）。
     *
     * <p>扫描进度/状态回写是后台高频路径，不能因为并发冲突抛出异常打断扫描：
     * 先按任务对象上的版本更新，0 行则<b>重读一次版本再更新一次</b>（最多 1 次重试），
     * 仍失败只记 WARN 并继续——后续进度写回仍会刷新任务行，界面不会永久卡住。
     * 正常路径（版本恰好匹配）第一次即成功，行为与改造前一致。
     */
    private void updateTaskSafe(ScanTask t) {
        if (t.getVersion() == null) t.setVersion(mapper.currentVersion(t.getId()));
        // add by ydlixd 20261210 命名规范：原名 n 改为 updatedRows（YY-NAME-02）
        int updatedRows = mapper.updateTask(t);
        if (updatedRows == 0) {
            Integer retry = mapper.currentVersion(t.getId());
            if (retry != null) {
                t.setVersion(retry);
                updatedRows = mapper.updateTask(t);
            }
            if (updatedRows == 0) {
                log.warn("扫描任务并发更新冲突，已放弃本次写入 taskId={}（后续进度/状态写回会继续刷新）", t.getId());
                return;
            }
        }
        // DB 侧 version+1，内存对象同步 +1，避免同一对象连续写回时版本落后
        t.setVersion((t.getVersion() == null ? 0 : t.getVersion()) + 1);
    }

    /**
     * 带乐观锁写回多提交列表（add by ydlixd 20261210 乐观锁：read-check-update（BANK-007））。
     *
     * <p>建任务时会写一次 git_shas，属后台初始化路径：先读版本再更新，0 行重读版本重试 1 次，
     * 仍失败只记 WARN，不抛错打断任务创建；正常路径版本匹配即一次成功，行为与改造前一致。
     */
    private void saveGitShas(ScanTask task, String shaList) {
        if (task == null || task.getId() == null || shaList == null) return;
        Integer version = task.getVersion() == null ? mapper.currentVersion(task.getId()) : task.getVersion();
        if (version == null) return;                          // 任务已不存在：幂等，直接返回
        // add by ydlixd 20261210 命名规范：原名 n 改为 updatedRows（YY-NAME-02）
        int updatedRows = mapper.updateGitShas(task.getId(), shaList, version);
        if (updatedRows == 0) {
            Integer retry = mapper.currentVersion(task.getId());
            if (retry != null) updatedRows = mapper.updateGitShas(task.getId(), shaList, retry);
            if (updatedRows == 0) log.warn("写回提交列表并发冲突，已放弃本次写入 taskId={}", task.getId());
        }
    }

    private void updateStatus(String id, String status, int progress, String message) {
        ScanTask t = mapper.getTask(id);
        t.setStatus(status); t.setProgress(progress); t.setMessage(message);
        updateTaskSafe(t);
    }

    private ScanTask taskWithStats(String id, int files, int lines) {
        ScanTask t = mapper.getTask(id);
        t.setTotalFiles(files); t.setTotalLines(lines);
        return t;
    }

    private void event(String taskId, int progress, String stage, String message) {
        Map<String, Object> e = new HashMap<>();
        e.put("taskId", taskId); e.put("ts", TimeUtil.now());
        e.put("progress", progress); e.put("stage", stage); e.put("message", clean(message));
        mapper.insertEvent(e);
        // 进度同时写回任务行：扫描详情页轮询 /api/tasks/{id} 时进度条才会随之变化
        try {
            mapper.updateProgress(taskId, Math.max(0, Math.min(100, progress)));
        } catch (Exception ex) {
            // add by ydlixd 20261208 修复 EXC-01：进度写回失败曾被静默吞掉（事件行已写入，页面进度条会卡住）。
            // 新行为：debug 留痕，不阻断扫描主流程。
            log.debug("进度写回任务行失败 taskId={} progress={}：{}", taskId, progress, ex.getMessage());
        }
    }

    private void log(String taskId, String level, String stage, String message) {
        ScanLog log = new ScanLog();
        log.setTaskId(taskId); log.setTs(TimeUtil.now()); log.setLevel(level); log.setStage(stage);
        log.setMessage(clean(message));
        mapper.insertLog(log);
    }

    /** 去掉换行/控制字符，避免外部输入（项目名、Git 地址、异常信息）伪造日志行。 */
    private static String clean(String s) {
        return s == null ? "" : s.replaceAll("[\\r\\n\\t]", " ").trim();
    }
}
