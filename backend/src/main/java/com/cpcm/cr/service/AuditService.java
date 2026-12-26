// add by ydlixd 20261210 复核：文件较长，后续按职责拆分；本次不改结构（未改逻辑）
package com.cpcm.cr.service;

import com.cpcm.cr.common.BizException;
import com.cpcm.cr.config.AppPaths;
import com.cpcm.cr.entity.*;
import com.cpcm.cr.mapper.AuditMapper;
import com.cpcm.cr.mapper.RepoMapper;
import com.cpcm.cr.mapper.ScanMapper;
import com.cpcm.cr.util.PathRules;
import com.cpcm.cr.util.TimeUtil;
import com.cpcm.cr.util.ZipSafeExtractor;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 报告审计（add by ydlixd 20261210）。
 *
 * <p>add by ydlixd 20261210 说明（QA-03 超大文件）：本文件较长（1300+ 行，QA-03 为提示级），本次不重构，
 * 以免牵动已上线的人工审计/合并/推送链路；后续可按职责拆分为「方案生成」「暂存修复」「人工审计与合并」
 * 「报告打包」四个协作类。
 *
 * <p>仅联网模式可用，流程分三步，每一步的执行过程都写入 {@code t_audit_step} 供界面实时查看：
 * <ol>
 *   <li><b>解析报告出方案</b>：把扫描任务的问题清单与上下文交给大模型，输出可落地的 Markdown 修复方案；</li>
 *   <li><b>按方案生成修复（暂存态）</b>：按扫描时的仓库地址/分支重新拉取源码（或由用户重新上传源码包），
 *       逐文件让大模型按方案产出完整的新文件，写入会话工作区 {@code data/audit/<会话>/staged}，
 *       不直接改动源码工程；每个文件记录修改前后内容与 unified diff；</li>
 *   <li><b>人工审计与合并</b>：逐项或批量通过/驳回/撤回；通过项可合并到源码工作区并下载，
 *       Git 仓库任务在合并后可一键推送仓库。</li>
 * </ol>
 *
 * <p>安全与边界：源码只在会话工作区暂存；模型提示词只包含问题相关文件；源码与结果在会话目录内，
 * 不修改扫描任务与历史数据；SVN/压缩包任务不提供推送（仅下载）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuditService {

    private final AuditMapper mapper;
    private final ScanMapper scanMapper;
    private final RepoMapper repoMapper;
    private final RepoService repoService;
    private final ScanService scanService;
    private final ModelConfigService modelConfigService;
    private final GitPublisher gitPublisher;
    // add by ydlixd 20261210：最终修复报告（Word / PDF）
    private final AuditReportBuilder reportBuilder;
    private final PdfReportService pdfReportService;
    private final AppPaths paths;

    /** 单次最多让模型修改多少个文件（防止一次会话调用过多模型）。 */
    @Value("${cpcm.audit.max-files:6}")
    private int maxFiles;
    /** 单文件参与模型修复的字符上限（小文件走整文件模式，超过则走片段级修复）。 */
    @Value("${cpcm.audit.fix-file-chars:24000}")
    private int fixFileChars;
    /** add by ydlixd 20261210：大文件片段级修复时，单文件最多处理多少个问题点。 */
    @Value("${cpcm.audit.max-snippets-per-file:3}")
    private int maxSnippetsPerFile;
    /** 片段级修复提交给模型的上下文行数（问题行前后各多少行）。 */
    @Value("${cpcm.audit.snippet-context-lines:60}")
    private int snippetContextLines;
    /** 模型输出上限（与模型配置一致）。 */
    @Value("${cpcm.model.max-tokens:8000}")
    private int maxTokens;
    /** 提示词上限（仅在方案生成阶段使用）。 */
    @Value("${cpcm.model.max-chars:12000}")
    private int maxPromptChars;

    /**
     * 报告审计后台线程池（方案生成 / 修复生成 / 报告打包）。
     *
     * <p>add by ydlixd 20261210 修复 CONC-02：由实例字段改为类级共享线程池 + 应用关闭时优雅 shutdown。
     * 原风险：池对象是实例字段，每份 AuditService 实例都会新建 2 条常驻线程且从不关闭；一旦容器重建
     * Bean（热部署、上下文刷新、测试里反复 new），线程就持续堆积并持有旧实例，形成线程与内存泄漏。
     * 新行为：{@code static final} 全进程一份，池内线程为 daemon，应用关闭时由
     * {@link #shutdownPools()}（{@code @PreDestroy}）先停止收任务、最多等 10 秒让在途审计收尾再强制关闭。
     * 提交语义不变：仍是异步执行、界面轮询步骤日志。
     */
    private static final ExecutorService POOL = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "report-audit");
        t.setDaemon(true);
        return t;
    });

    /**
     * 应用关闭时优雅关闭审计线程池（add by ydlixd 20261210 修复 CONC-02）。
     *
     * <p>在途会话可能正在写暂存文件/报告，直接硬中断会留下半成品；这里先 shutdown 停止收新任务，
     * 最多等 10 秒，仍未结束才 shutdownNow。
     */
    @jakarta.annotation.PreDestroy
    public void shutdownPools() {
        POOL.shutdown();
        try {
            if (!POOL.awaitTermination(10, java.util.concurrent.TimeUnit.SECONDS)) {
                POOL.shutdownNow();
                log.warn("report-audit 线程池 10 秒内未结束，已强制关闭");
            }
        } catch (InterruptedException e) {
            POOL.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    // ------------------------------------------------------------------
    // 查询
    // ------------------------------------------------------------------

    public List<AuditSession> list(Long projectId) {
        return mapper.listSessions(projectId);
    }

    public AuditSession get(String id) {
        return mapper.getSession(id);
    }

    public List<AuditStep> steps(String id) {
        return mapper.listSteps(id);
    }

    public Map<String, Object> detail(String id) {
        AuditSession s = must(id);
        List<AuditStep> steps = mapper.listSteps(id);
        List<AuditChange> changes = mapper.listChanges(id);
        // add by ydlixd 20261210：历史会话的修改没有类别（该列后加），按扫描问题反查并回填，
        // 保证界面能显示类别、推送时能按类别分组（否则全部落到「其他」，看起来像没生效）。
        backfillCategories(s.getTaskId(), changes);
        ScanTask task = scanMapper.getTask(s.getTaskId());
        Repo repo = s.getRepoId() == null ? null : repoMapper.getRepo(s.getRepoId());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("session", s);
        out.put("steps", steps);
        out.put("changes", changes);
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("id", s.getTaskId());
        t.put("projectName", task == null ? "" : task.getProjectName());
        t.put("sourceType", task == null ? s.getSourceType() : task.getSourceType());
        t.put("branch", task == null ? "" : task.getGitBranch());
        t.put("gitSha", task == null ? "" : task.getGitSha());
        t.put("modifiedAfterScan", task != null && task.getGitSha() != null && !task.getGitSha().isBlank());
        out.put("task", t);
        if (repo != null) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("name", repo.getName());
            r.put("repoType", RepoService.normalizeType(repo.getRepoType()));
            r.put("gitUrl", repo.getGitUrl());
            out.put("repo", r);
        }
        out.put("canFix", "PLAN_READY".equals(s.getStatus()) || "FAILED".equals(s.getStatus()));
        out.put("canPush", "git".equals(s.getSourceType()) && s.getRepoId() != null
                && Set.of("MERGED", "PUSH_FAILED").contains(String.valueOf(s.getStatus())));
        out.put("canDownload", Set.of("MERGED", "PUSHED", "PUSH_FAILED").contains(String.valueOf(s.getStatus())));
        // add by ydlixd 20261210：最终修复报告（审计完成后可下载 Word / PDF）
        out.put("hasReport", hasReport(s));
        out.put("canReport", Set.of("REVIEWED", "MERGED", "PUSHED", "PUSH_FAILED")
                .contains(String.valueOf(s.getStatus())));
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("docx", s.getReportDocx() == null ? "" : s.getReportDocx());
        report.put("pdf", s.getReportPdf() == null ? "" : s.getReportPdf());
        report.put("at", s.getReportAt() == null ? "" : s.getReportAt());
        out.put("report", report);
        return out;
    }

    // ------------------------------------------------------------------
    // 1. 解析报告，出具修复方案
    // ------------------------------------------------------------------

    public AuditSession start(String taskId, String operator) {
        ScanTask task = scanMapper.getTask(taskId);
        if (task == null) throw new BizException("扫描任务不存在");
        if (!"DONE".equals(task.getStatus())) throw new BizException("只有「已完成」的扫描任务可以做报告审计");
        ensureOnline();

        AuditSession s = new AuditSession();
        s.setId("AUDIT" + new SimpleDateFormat("yyyyMMddHHmmss").format(new Date())
                + "-" + UUID.randomUUID().toString().substring(0, 4));
        s.setTaskId(taskId);
        s.setProjectId(task.getProjectId());
        s.setRepoId(task.getRepoId());
        s.setSourceType(task.getSourceType());
        s.setStatus("PLANNING");
        s.setPlan("");
        s.setModel("");
        s.setMessage("正在解析扫描报告并生成修复方案");
        s.setWorkspace(Paths.get(paths.getDataDir(), "audit", s.getId(), "src").toAbsolutePath().toString());
        s.setPushStatus("");
        s.setPushMessage("");
        s.setMergedFiles(0);
        s.setCreatedBy(operator == null ? "admin" : operator);
        s.setCreatedAt(TimeUtil.now());
        s.setUpdatedAt(TimeUtil.now());
        mapper.insertSession(s);
        step(s.getId(), "开始", "INFO", "创建报告审计会话（任务 " + taskId + "）", null);
        step(s.getId(), "开始", "INFO", "模型：" + modelConfigService.raw().getModel()
                + "；来源：" + AuditLabels.sourceLabel(task.getSourceType()), null);
        POOL.submit(() -> runPlan(s.getId()));
        return mapper.getSession(s.getId());
    }

    private void runPlan(String id) {
        AuditSession s = mapper.getSession(id);
        if (s == null) return;
        try {
            ScanTask task = scanMapper.getTask(s.getTaskId());
            step(id, "分析报告", "INFO", "读取扫描任务与问题清单", null);
            List<Finding> all = scanMapper.listFindings(s.getTaskId());
            int high = 0, mid = 0, low = 0, tip = 0, dead = 0;
            for (Finding f : all) {
                if (DeadCodeAnalyzer.isDeadCode(f)) dead++;
                switch (f.getSeverity() == null ? "" : f.getSeverity()) {
                    case "高" -> high++;
                    case "中" -> mid++;
                    case "低" -> low++;
                    default -> tip++;
                }
            }
            String summary = "共 " + all.size() + " 条：高 " + high + " / 中 " + mid + " / 低 " + low
                    + " / 提示 " + tip + "（其中未使用代码 " + dead + " 条，仅提示级）";
            step(id, "分析报告", "INFO", "问题清单：" + summary, null);

            ModelConfig c = modelConfigService.raw();
            String key = modelConfigService.decryptKey(c);
            String system = "你是资深代码安全与质量审计专家，负责把静态扫描结果转化为可直接执行的修复方案。"
                    + "输出中文 Markdown，方案必须具体到文件、位置、修改要点与验证方法，不要泛泛而谈。";
            String prompt = buildPlanPrompt(task, all);
            step(id, "出具方案", "INFO", "调用大模型解析报告（模型 " + c.getModel() + "）",
                    "提示词摘要：\n" + cut(prompt, 2000));
            String reply = modelConfigService.chatWithKey(c, key, system, prompt, maxTokens,
                    s.getTaskId(), ModelLogService.actAudit);
            s.setPlan(cut(reply, 19500));
            s.setModel(c.getModel());
            s.setStatus("PLAN_READY");
            s.setMessage("修复方案已生成，可执行「生成修复（暂存态）」");
            s.setUpdatedAt(TimeUtil.now());
            saveSession(s);
            step(id, "出具方案", "SUCCESS", "修复方案已生成（" + reply.length() + " 字）", cut(reply, 6000));
        } catch (Exception e) {
            fail(s, "报告审计失败：" + msg(e));
        }
    }

    private String buildPlanPrompt(ScanTask task, List<Finding> findings) {
        StringBuilder sb = new StringBuilder();
        sb.append("项目：").append(task.getProjectName() == null ? "代码审计" : task.getProjectName())
                .append("\n任务：").append(task.getId())
                .append("\n来源：").append(AuditLabels.sourceLabel(task.getSourceType()))
                .append(task.getGitBranch() == null || task.getGitBranch().isBlank() ? "" : ("，分支/路径：" + task.getGitBranch()))
                .append("\n\n");
        // 按级别排序，优先把高/中危送给模型；同时保留提示级中的未使用代码数量
        List<Finding> ordered = new ArrayList<>(findings);
        ordered.sort(Comparator.comparingInt((Finding f) -> -AuditLabels.severityScore(f.getSeverity())));
        // add by ydlixd 20261210 命名规范：原名 n 改为 includedCount（YY-NAME-02）
        int includedCount = 0;
        int dead = 0;
        for (Finding f : ordered) {
            if (f == null) continue;
            if (DeadCodeAnalyzer.isDeadCode(f)) { dead++; continue; }
            if (includedCount >= 80) break;
            includedCount++;
            sb.append("#").append(includedCount).append(" [").append(s(f.getSeverity())).append("] ")
                    .append(s(f.getRuleId()).isBlank() ? s(f.getSkillId()) : s(f.getRuleId()))
                    .append(" ").append(cut(s(f.getTitle()), 120))
                    .append(" | ").append(PathRules.displayPath(s(f.getFilePath())))
                    .append(f.getLineNo() == null || f.getLineNo() <= 0 ? "" : (":" + f.getLineNo()))
                    .append("\n");
            if (f.getDescription() != null && !f.getDescription().isBlank()) {
                sb.append("    说明：").append(cut(f.getDescription(), 220)).append("\n");
            }
            if (f.getRemediation() != null && !f.getRemediation().isBlank()) {
                sb.append("    既有建议：").append(cut(f.getRemediation(), 220)).append("\n");
            }
        }
        sb.append("\n提示级「未使用代码」共 ").append(dead).append(" 条（不参与技能规则扫描，仅需给出清理建议）。\n\n");
        sb.append("请输出《修复方案》，必须包含：\n")
                .append("1) 总体风险判断（3~5 句）；\n")
                .append("2) 按优先级排列的修复项：每项写明 文件路径、问题位置、修复要点、修改示例（代码块）、验证方法；\n")
                .append("3) 未使用代码清理建议；\n")
                .append("4) 回归验证清单（编译/单测/接口验证）。\n")
                .append("使用 Markdown 标题与列表，内容要具体、可直接落地。");
        return cut(sb.toString(), Math.max(4000, maxPromptChars));
    }

    // ------------------------------------------------------------------
    // 2. 按方案生成修复（暂存态）
    // ------------------------------------------------------------------

    public AuditSession applyFix(String id, String operator) {
        AuditSession s = must(id);
        if (!Set.of("PLAN_READY", "FAILED").contains(String.valueOf(s.getStatus()))) {
            throw new BizException("请先生成修复方案，再执行源码修复");
        }
        if (s.getPlan() == null || s.getPlan().isBlank()) throw new BizException("修复方案为空，请重新生成");
        ensureOnline();
        s.setStatus("FIXING");
        s.setMessage("正在按修复方案生成暂存态源码修改");
        s.setUpdatedAt(TimeUtil.now());
        saveSession(s);
        step(id, "生成修复", "INFO", "开始生成暂存态修复（不直接改动源码工程，修复点会写入修复说明注释）", null);
        POOL.submit(() -> runFix(id, null, operator));
        return mapper.getSession(id);
    }

    /** 压缩包任务：重新上传源码后生成修复。 */
    public AuditSession applyFixWithUpload(String id, MultipartFile file, String operator) throws IOException {
        AuditSession s = must(id);
        if (!Set.of("PLAN_READY", "FAILED").contains(String.valueOf(s.getStatus()))) {
            throw new BizException("请先生成修复方案，再执行源码修复");
        }
        if (file == null || file.isEmpty()) throw new BizException("请选择要修复的源码压缩包（仅支持 .zip）");
        String name = file.getOriginalFilename();
        if (name == null || !name.toLowerCase(Locale.ROOT).endsWith(".zip")) {
            throw new BizException("仅支持 .zip 源码压缩包");
        }
        ensureOnline();
        Path root = root(s);
        Files.createDirectories(root);
        Path zip = root.resolve("source.zip");
        try (InputStream in = file.getInputStream()) {
            Files.copy(in, zip, StandardCopyOption.REPLACE_EXISTING);
        }
        s.setStatus("FIXING");
        s.setMessage("正在解压上传源码并生成暂存态修改");
        s.setUpdatedAt(TimeUtil.now());
        saveSession(s);
        step(id, "准备源码", "INFO", "已接收源码包：" + PathRules.sanitizeFileName(name), null);
        POOL.submit(() -> runFix(id, zip, operator));
        return mapper.getSession(id);
    }

    private void runFix(String id, Path uploadedZip, String operator) {
        AuditSession s = mapper.getSession(id);
        if (s == null) return;
        try {
            ScanTask task = scanMapper.getTask(s.getTaskId());
            Path root = root(s);
            Path src = root.resolve("src");
            Files.createDirectories(root);
            // 1) 准备源码：仓库任务按仓库地址/分支重新拉取；压缩包任务解压重新上传的包
            if (AuditLabels.isRepoSource(s.getSourceType())) {
                step(id, "准备源码", "INFO", "按仓库地址与分支重新拉取源码（"
                        + AuditLabels.sourceLabel(s.getSourceType()) + "）", null);
                if (task.getGitSha() != null && !task.getGitSha().isBlank()) {
                    step(id, "准备源码", "WARN", "修复基于仓库当前分支最新代码，可能与扫描时的历史提交不同",
                            "扫描提交：" + task.getGitSha());
                }
                scanService.prepareFixSource(task, root);
            } else {
                if (uploadedZip == null || !Files.isRegularFile(uploadedZip)) {
                    throw new BizException("该任务来自上传压缩包，请重新上传对应源码 .zip 后再生成修复");
                }
                deleteTree(src);
                step(id, "准备源码", "INFO", "解压重新上传的源码包", null);
                ZipSafeExtractor.Result r = ZipSafeExtractor.extract(uploadedZip.toFile(), src.toFile());
                step(id, "准备源码", "INFO", "源码解压完成：" + r.summary(), null);
            }
            if (!Files.isDirectory(src)) throw new BizException("源码工作区准备失败（未找到 src 目录）");
            step(id, "准备源码", "SUCCESS", "源码工作区就绪：" + src.getFileName(), null);

            // 2) 选择要修复的文件：高/中/低危，按级别聚合，最多 maxFiles 个
            List<Finding> findings = scanMapper.listFindings(s.getTaskId());
            Map<String, List<Finding>> byFile = new LinkedHashMap<>();
            Map<String, Integer> score = new LinkedHashMap<>();
            for (Finding f : findings) {
                if (f == null || DeadCodeAnalyzer.isDeadCode(f)) continue;
                String rel = AuditTextTools.normalizeRel(f.getFilePath());
                if (rel.isEmpty() || rel.startsWith("（")) continue;         // 项目级问题无具体文件
                int sc = AuditLabels.severityScore(f.getSeverity());
                if (sc <= 0) continue;                                     // 提示级不进入自动修复
                byFile.computeIfAbsent(rel, k -> new ArrayList<>()).add(f);
                score.merge(rel, sc, Integer::sum);
            }
            List<String> files = new ArrayList<>(byFile.keySet());
            files.sort((a, b) -> Integer.compare(score.getOrDefault(b, 0), score.getOrDefault(a, 0)));
            if (files.size() > Math.max(1, maxFiles)) files = files.subList(0, Math.max(1, maxFiles));
            if (files.isEmpty()) {
                finish(s, "STAGED", "没有可自动生成修复的问题（高/中/低危），可查看修复方案后人工处理", 0);
                step(id, "生成修复", "WARN", "没有可自动修复的问题，未生成暂存修改", null);
                return;
            }
            step(id, "生成修复", "INFO", "选定 " + files.size() + " 个文件生成修复：" + String.join("、", files), null);

            ModelConfig c = modelConfigService.raw();
            String key = modelConfigService.decryptKey(c);
            String fixer = operator == null || operator.isBlank() ? "admin" : operator;
            String fixTime = TimeUtil.now();
            int made = 0;
            int idx = 0;
            int snippetFiles = 0;
            for (String rel : files) {
                idx++;
                Path file = src.resolve(rel).normalize();
                if (!file.startsWith(src) || !Files.isRegularFile(file)) {
                    step(id, "生成修复", "WARN", "跳过（工作区中不存在该文件）：" + rel, null);
                    continue;
                }
                String before;
                try {
                    long size = Files.size(file);
                    if (size > 8L * 1024 * 1024) {
                        step(id, "生成修复", "WARN", "跳过（文件超过 8MB，非普通源码文件）：" + rel, null);
                        continue;
                    }
                    before = Files.readString(file, StandardCharsets.UTF_8);
                } catch (Exception e) {
                    step(id, "生成修复", "WARN", "跳过（无法按 UTF-8 文本读取）：" + rel, null);
                    continue;
                }
                if (before.isBlank()) {
                    step(id, "生成修复", "WARN", "跳过（空文件）：" + rel, null);
                    continue;
                }
                List<Finding> fs = byFile.get(rel);
                // add by ydlixd 20261210：大文件不再跳过——超过整文件上限时改用「片段级精确修改」，
                // 只把问题行附近的上下文交给模型，由模型返回「原片段 → 新片段」，本地校验唯一命中后替换。
                boolean bigFile = before.length() > Math.max(4000, fixFileChars);
                String after;
                String modeText;
                if (!bigFile) {
                    modeText = "整文件模式";
                    step(id, "生成修复", "INFO", "第 " + idx + "/" + files.size() + " 个文件：整文件修复 " + rel,
                            "文件 " + before.length() + " 字符");
                    after = fixWholeFile(id, s, c, key, rel, before, fs);
                } else {
                    modeText = "片段模式（大文件）";
                    snippetFiles++;
                    step(id, "生成修复", "INFO", "第 " + idx + "/" + files.size() + " 个文件：片段级修复（大文件）" + rel,
                            "文件 " + before.length() + " 字符，超过整文件上限 " + fixFileChars
                                    + "，改为只提交问题行附近上下文，按片段替换");
                    after = fixBySnippets(id, s, c, key, rel, before, fs);
                }
                if (after == null || after.equals(before)) {
                    continue;   // 具体原因已在各自方法里写入步骤
                }
                // 修复点注释：写明修复内容、依据、修复人与时间（add by ydlixd 20261210）
                after = insertFixComment(rel, before, after, fs, fixer, fixTime, s.getId(), s.getModel());
                if (after.equals(before)) {
                    step(id, "生成修复", "INFO", "模型未修改该文件，跳过：" + rel, null);
                    continue;
                }
                Path staged = root.resolve("staged").resolve(rel).normalize();
                Files.createDirectories(staged.getParent());
                Files.writeString(staged, after, StandardCharsets.UTF_8);

                AuditChange ch = new AuditChange();
                ch.setSessionId(id);
                ch.setSeq(mapper.nextChangeSeq(id));
                ch.setFilePath(rel);
                ch.setLineNo(fs.isEmpty() ? 1 : locationLine(fs.get(0)));
                ch.setTitle(fs.isEmpty() ? ("修复 " + rel) : cut(s(fs.get(0).getTitle()), 300));
                // add by ydlixd 20261210：记录问题类别，推送仓库时按类别分别提交
                ch.setCategory(AuditLabels.categoriesOf(fs));
                ch.setBeforeText(cut(before, 7900));
                ch.setAfterText(cut(after, 7900));
                ch.setDiff(cut(FixEngine.unifiedDiff(rel, before, after), 15900));
                ch.setStatus("PENDING");
                ch.setNote(modeText + "；修复人 " + fixer + "；暂存待人工审计");
                mapper.insertChange(ch);
                made++;
                step(id, "生成修复", "SUCCESS", "已暂存修改（" + modeText + "）：" + rel,
                        cut(FixEngine.unifiedDiff(rel, before, after), 4000));
            }
            if (made == 0) {
                finish(s, "STAGED", "模型未产生有效修改，可查看方案后人工处理", 0);
                step(id, "生成修复", "WARN", "未产生有效修改（可能模型输出无法解析、与原文件一致或片段未能唯一匹配）", null);
            } else {
                finish(s, "STAGED", "已生成 " + made + " 个文件的暂存修复"
                        + (snippetFiles > 0 ? "（其中 " + snippetFiles + " 个为大文件片段级修复）" : "")
                        + "，等待人工审计", made);
                step(id, "生成修复", "SUCCESS", "暂存修复生成完成：共 " + made + " 个文件"
                        + (snippetFiles > 0 ? "（大文件片段级修复 " + snippetFiles + " 个）" : "") + "，等待人工审计", null);
            }
        } catch (Exception e) {
            fail(s, "生成修复失败：" + msg(e));
            step(id, "生成修复", "ERROR", "生成修复失败：" + msg(e), null);
        }
    }

    /** 整文件修复（小文件）：模型输出修改后的完整文件。 */
    private String fixWholeFile(String id, AuditSession s, ModelConfig c, String key, String rel,
                                String before, List<Finding> fs) {
        String system = "你是资深修复工程师。严格按给定的修复方案修改代码，只输出修改后的完整文件源码，"
                + "放在一个 Markdown 代码块中；不要输出解释文字，不要省略未修改部分。";
        StringBuilder items = new StringBuilder();
        for (Finding f : fs) {
            items.append("- [").append(s(f.getSeverity())).append("] ")
                    .append(f.getRuleId() == null ? f.getSkillId() : f.getRuleId())
                    .append(" ").append(s(f.getTitle()))
                    .append("（第 ").append(f.getLineNo() == null ? 1 : f.getLineNo()).append(" 行）\n");
            if (f.getRemediation() != null && !f.getRemediation().isBlank()) {
                items.append("  建议：").append(cut(f.getRemediation(), 300)).append("\n");
            }
        }
        String prompt = "【审计修复方案（节选）】\n" + cut(s.getPlan(), 3500)
                + "\n\n【本文件待修复问题】\n" + items
                + "\n【当前文件内容开始】\n" + before + "\n【当前文件内容结束】\n\n"
                + "请依据修复方案修改以上文件，输出修改后的完整文件源码（保留未涉及部分），"
                + "只放在一个 ``` 代码块中，不要输出任何解释。";
        String reply;
        try {
            reply = modelConfigService.chatWithKey(c, key, system, prompt, maxTokens,
                    s.getTaskId(), ModelLogService.actAudit);
        } catch (Exception e) {
            step(id, "生成修复", "ERROR", "模型调用失败（" + rel + "）：" + msg(e), null);
            return null;
        }
        String after = AuditTextTools.extractCode(reply);
        if (after == null || after.isBlank()) {
            step(id, "生成修复", "WARN", "模型未返回代码块，跳过：" + rel, cut(reply, 2000));
            return null;
        }
        if (before.endsWith("\n") && !after.endsWith("\n")) after += "\n";
        return after;
    }

    /**
     * 片段级修复（大文件，add by ydlixd 20261210）。
     *
     * <p>原实现对超过上限的文件直接「跳过」，大工程里的核心类（引擎、网关等）恰好是最需要修的文件。
     * 现在改为：按问题行取上下文窗口（默认前后 60 行）交给模型，模型只返回需要替换的
     * 「原片段 → 新片段」，本地校验原片段在文件中唯一命中后再替换，因此文件多大都不影响。
     * 校验失败会再给一次「逐字复制上下文」的重试；仍失败则记录失败原因（不再静默跳过）。
     */
    private String fixBySnippets(String id, AuditSession s, ModelConfig c, String key, String rel,
                                 String before, List<Finding> fs) {
        String content = before;
        int applied = 0;
        int attempted = 0;
        List<String> fails = new ArrayList<>();
        List<Finding> ordered = new ArrayList<>(fs);
        ordered.sort(Comparator.comparingInt(AuditService::locationLine));
        int limit = Math.max(1, Math.min(ordered.size(), maxSnippetsPerFile));
        for (Finding f : ordered) {
            if (attempted >= limit) break;
            attempted++;
            int line = locationLine(f);
            String window = windowOf(content, line, snippetContextLines);
            if (window.isBlank()) continue;
            String item = "- [" + s(f.getSeverity()) + "] "
                    + (s(f.getRuleId()).isBlank() ? s(f.getSkillId()) : s(f.getRuleId()))
                    + " " + s(f.getTitle()) + "（第 " + line + " 行）"
                    + (s(f.getRemediation()).isBlank() ? "" : "\n  建议：" + cut(s(f.getRemediation()), 300));
            step(id, "生成修复", "INFO", "片段修复 " + rel + " 第 " + line + " 行（" + attempted + "/" + limit + "）",
                    "上下文 " + window.length() + " 字符");
            String after = snippetOnce(id, s, c, key, rel, content, window, item, f, false);
            if (after == null) {
                // 重试一次：明确要求逐字复制原片段，避免模型“顺手改写”导致无法定位
                after = snippetOnce(id, s, c, key, rel, content, window, item, f, true);
            }
            if (after == null) {
                fails.add(rel + ":" + line);
                continue;
            }
            content = after;
            applied++;
        }
        if (applied == 0) {
            step(id, "生成修复", "WARN", "大文件片段修复未成功：" + rel
                    + (fails.isEmpty() ? "" : "（" + String.join("、", fails) + "）")
                    + "；可查看方案后人工修改，或在「审计修复上限」中调大单文件上限", null);
            return null;
        }
        step(id, "生成修复", "INFO", "大文件片段修复完成：" + rel + "，应用 " + applied + " 处"
                + (fails.isEmpty() ? "" : "，未成功 " + fails.size() + " 处"), null);
        return content;
    }

    /** 单次片段替换：模型返回 {"old":"...","new":"..."}，本地校验唯一命中后替换。 */
    private String snippetOnce(String id, AuditSession s, ModelConfig c, String key, String rel,
                               String content, String window, String item, Finding f, boolean strict) {
        String system = "你是资深修复工程师。只输出一个 JSON 对象，不要输出解释或 Markdown 代码块。"
                + "对象字段：old（原文件中需要被替换的代码，必须与原文逐字一致）、"
                + "new（替换后的代码）、note（一句话说明改了什么）。";
        String prompt = "【审计修复方案（节选）】\n" + cut(s.getPlan(), 2000)
                + "\n\n【待修复问题】\n" + item
                + "\n\n【原文件上下文（节选，行号仅供参考）】\n" + window + "\n\n"
                + "请只修改与该问题相关的最小代码片段：" + (strict
                ? "old 必须从上下文里逐字复制（含缩进与符号，不要改写其它内容）；"
                : "old 取上下文中的连续若干行原文；")
                + "new 为修复后的对应片段；不要包含整段无关代码。"
                + "输出示例：{\"old\":\"...\",\"new\":\"...\",\"note\":\"...\"}";
        String reply;
        try {
            reply = modelConfigService.chatWithKey(c, key, system, prompt, Math.min(maxTokens, 4000),
                    s.getTaskId(), ModelLogService.actAudit);
        } catch (Exception e) {
            step(id, "生成修复", "ERROR", "片段修复调用模型失败（" + rel + "）：" + msg(e), null);
            return null;
        }
        JsonNode json = parseJsonObject(reply);
        if (json == null) {
            step(id, "生成修复", "WARN", "片段修复未返回合法 JSON（" + rel + "）", cut(reply, 1500));
            return null;
        }
        String oldText = json.path("old").asText("");
        String newText = json.path("new").asText("");
        if (oldText.isBlank() || newText.isBlank()) {
            step(id, "生成修复", "WARN", "片段修复返回的 old / new 为空（" + rel + "）", cut(reply, 1200));
            return null;
        }
        if (oldText.equals(newText)) {
            step(id, "生成修复", "WARN", "片段修复未产生变化（" + rel + "）", null);
            return null;
        }
        int at = indexOfUnique(content, oldText);
        if (at < 0) {
            step(id, "生成修复", "WARN", "片段无法在文件中唯一匹配（" + rel + "），"
                    + (strict ? "已重试仍失败，改为人工处理" : "将再重试一次"),
                    "模型返回的 old 片段：\n" + cut(oldText, 800));
            return null;
        }
        String note = json.path("note").asText("");
        if (!note.isBlank()) {
            step(id, "生成修复", "INFO", "片段修复说明（" + rel + "）：" + cut(note, 200), null);
        }
        return content.substring(0, at) + newText + content.substring(at + oldText.length());
    }

    /**
     * 问题的真实位置行（add by ydlixd 20261210）。
     *
     * <p>技能级命中入库时 line_no 常记为 1，真正的行号在证据文本里（形如 {@code 路径:123 代码片段}）。
     * 片段修复必须按真实行号取窗口，否则大文件会取到文件开头，模型根本看不到问题代码。
     */
    // add by ydlixd 20261211：以下四个纯文本方法已抽到 AuditTextTools，这里保留同名薄委托，
    // 调用点无需改动（行为与原先完全一致，且可独立单测）。
    private static int locationLine(Finding f) {
        return AuditTextTools.locationLine(f);
    }

    private static String windowOf(String content, int line, int ctxLines) {
        return AuditTextTools.windowOf(content, line, ctxLines);
    }

    private static int indexOfUnique(String content, String needle) {
        return AuditTextTools.indexOfUnique(content, needle);
    }

    private static String normalizeText(String s) {
        return AuditTextTools.normalizeText(s);
    }

    private static JsonNode parseJsonObject(String reply) {
        if (reply == null || reply.isBlank()) return null;
        // add by ydlixd 20261210 命名规范：原名 t 改为 replyText（YY-NAME-02）
        String replyText = reply.trim();
        int start = replyText.indexOf('{');
        int end = replyText.lastIndexOf('}');
        if (start < 0 || end <= start) return null;
        try {
            JsonNode node = new com.fasterxml.jackson.databind.ObjectMapper().readTree(replyText.substring(start, end + 1));
            return node != null && node.isObject() ? node : null;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 在首个改动位置插入修复说明注释（add by ydlixd 20261210）。
     *
     * <p>需求：修复点要有详细注释说明与当前登录用户信息。注释按语言选择写法，
     * 内容包含：修复内容、规则/问题、修复人、时间、依据与复核提醒，缩进与目标行对齐。
     */
    private static String insertFixComment(String rel, String before, String after, List<Finding> fs,
                                           String operator, String fixTime, String sessionId, String model) {
        return AuditTextTools.insertFixComment(rel, before, after, fs, operator, fixTime, sessionId, model);
    }

    /**
     * 按扫描问题反查「文件 → 类别」，并回填到缺少类别的暂存修改（add by ydlixd 20261210）。
     *
     * <p>类别列是后加的：升级前生成的审计会话该列为空，直接推送会把所有文件归入「其他」。
     * 这里用扫描任务的问题清单（文件 → 问题分类）反查补齐，既修正界面显示，也让推送能真正按类别分组。
     * 只有在库里确实为空时才写，已有值不覆盖。
     */
    private void backfillCategories(String taskId, List<AuditChange> changes) {
        if (changes == null || changes.isEmpty()) return;
        boolean need = false;
        for (AuditChange c : changes) {
            if (s(c.getCategory()).isBlank()) { need = true; break; }
        }
        if (!need) return;
        Map<String, String> byFile = categoryMap(taskId);
        if (byFile.isEmpty()) return;
        for (AuditChange c : changes) {
            if (!s(c.getCategory()).isBlank()) continue;
            String cat = lookupCategory(byFile, c.getFilePath());
            if (cat.isBlank()) continue;
            c.setCategory(cat);
            try {
                mapper.updateChangeCategory(c.getId(), cat);
            } catch (Exception e) {
                log.warn("回填审计修改类别失败 change={}：{}", c.getId(), e.getMessage());
            }
        }
    }

    /** 扫描任务的问题分类：文件（相对路径）→ 去重后的类别串。 */
    private Map<String, String> categoryMap(String taskId) {
        Map<String, String> map = new LinkedHashMap<>();
        try {
            Map<String, LinkedHashSet<String>> acc = new LinkedHashMap<>();
            for (Finding f : scanMapper.listFindings(taskId)) {
                if (f == null) continue;
                String rel = AuditTextTools.normalizeRel(f.getFilePath());
                String cat = s(f.getCategory()).trim();
                if (rel.isEmpty() || cat.isEmpty()) continue;
                acc.computeIfAbsent(rel, k -> new LinkedHashSet<>()).add(cat);
            }
            for (Map.Entry<String, LinkedHashSet<String>> e : acc.entrySet()) {
                map.put(e.getKey(), cut(String.join("、", e.getValue()), 300));
            }
        } catch (Exception e) {
            log.warn("读取任务问题分类失败 task={}：{}", taskId, e.getMessage());
        }
        return map;
    }

    /** 文件路径查类别：先精确匹配，再按路径后缀匹配（兼容多提交任务带 commits/<sha>/ 前缀的路径）。 */
    private static String lookupCategory(Map<String, String> byFile, String filePath) {
        String rel = AuditTextTools.normalizeRel(filePath == null ? "" : filePath);
        if (rel.isEmpty()) return "";
        String exact = byFile.get(rel);
        if (exact != null) return exact;
        for (Map.Entry<String, String> e : byFile.entrySet()) {
            String f = e.getKey();
            if (f.endsWith("/" + rel) || rel.endsWith("/" + f)) return e.getValue();
        }
        return "";
    }
    // add by ydlixd 20261211：categoriesOf / primaryCategory / severityScore / sourceLabel 已收敛到
    // AuditLabels（口径不变、可单测）；commentStyle 在本类中已无调用点（注释插入走 AuditTextTools），
    // 属于重构遗留的死代码，一并删除，避免两份注释样式实现悄悄漂移。

    // ------------------------------------------------------------------
    // 3. 人工审计（单个 / 批量）、撤回、合并、推送
    // ------------------------------------------------------------------

    /** 批量或单个审计：approved=true 通过，false 驳回（驳回会把暂存文件恢复为原文件）。 */
    public Map<String, Object> review(String id, List<Long> changeIds, boolean approved, String comment, String operator) {
        AuditSession s = must(id);
        if (!Set.of("STAGED", "REVIEWED").contains(String.valueOf(s.getStatus()))) {
            throw new BizException("当前会话不在待审计状态");
        }
        List<AuditChange> changes = mapper.listChanges(id);
        if (changes.isEmpty()) throw new BizException("当前没有可审计的修改");
        Set<Long> wanted = changeIds == null ? null : new LinkedHashSet<>(changeIds);
        if (wanted != null && wanted.size() > 200) throw new BizException("单次最多批量审计 200 项");
        String at = TimeUtil.now();
        int updated = 0;
        for (AuditChange ch : changes) {
            if (wanted != null && !wanted.contains(ch.getId())) continue;
            if ("MERGED".equals(ch.getStatus())) continue;
            ch.setStatus(approved ? "APPROVED" : "REJECTED");
            ch.setNote(cut(comment == null ? "" : comment, 2000));
            ch.setReviewedBy(operator == null ? "admin" : operator);
            ch.setReviewedAt(at);
            mapper.updateChange(ch, ch.getVersion() != null ? ch.getVersion() : mapper.currentChangeVersion(ch.getId()));
            if (!approved) restoreStaged(s, ch);
            updated++;
        }
        if (updated == 0) throw new BizException("没有匹配的待审计修改");
        if (mapper.countPending(id) == 0) {
            s.setStatus("REVIEWED");
            s.setMessage("人工审计完成：通过 " + mapper.countApproved(id) + " 项");
            s.setUpdatedAt(TimeUtil.now());
            saveSession(s);
            // add by ydlixd 20261210：全部审计完成后自动出具最终修复报告（Word，可下载）
            generateReportAsync(id);
        }
        step(id, "人工审计", "INFO", (approved ? "通过 " : "驳回 ") + updated + " 项修改"
                + (comment == null || comment.isBlank() ? "" : "（" + cut(comment, 100) + "）"), null);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("updated", updated);
        out.put("approved", mapper.countApproved(id));
        out.put("pending", mapper.countPending(id));
        out.put("status", mapper.getSession(id).getStatus());
        return out;
    }

    /** 撤回一项修改：暂存文件恢复为原文件，状态置「已撤回」。 */
    public AuditChange revert(String id, Long changeId, String operator) {
        AuditSession s = must(id);
        if (Set.of("MERGED", "PUSHED").contains(String.valueOf(s.getStatus()))) {
            throw new BizException("已合并且推送的修改不能撤回");
        }
        AuditChange ch = mapper.getChange(changeId);
        if (ch == null || !id.equals(ch.getSessionId())) throw new BizException("修改记录不存在");
        if ("MERGED".equals(ch.getStatus())) throw new BizException("已合并的修改不能撤回");
        ch.setStatus("REVERTED");
        ch.setNote("人工撤回");
        ch.setReviewedBy(operator == null ? "admin" : operator);
        ch.setReviewedAt(TimeUtil.now());
        mapper.updateChange(ch, ch.getVersion() != null ? ch.getVersion() : mapper.currentChangeVersion(ch.getId()));
        restoreStaged(s, ch);
        step(id, "人工审计", "WARN", "已撤回：" + ch.getFilePath(), null);
        return ch;
    }

    /** 合并已通过的修改到源码工作区（不推送）；生成可下载的源码包。 */
    public AuditSession merge(String id, String operator) {
        AuditSession s = must(id);
        if (!Set.of("STAGED", "REVIEWED").contains(String.valueOf(s.getStatus()))) {
            throw new BizException("请先完成人工审计（通过/驳回）后再合并");
        }
        int approved = mapper.countApproved(id);
        if (approved <= 0) throw new BizException("没有已通过的修改，不能合并");
        Path root = root(s);
        Path src = root.resolve("src");
        Path target = isRepo(s) ? src : root.resolve("merged");
        int merged = 0;
        try {
            if (!isRepo(s)) {
                deleteTree(target);
                copyTree(src, target);
            }
            for (AuditChange ch : mapper.listChanges(id)) {
                if (!"APPROVED".equals(ch.getStatus())) continue;
                Path staged = root.resolve("staged").resolve(ch.getFilePath()).normalize();
                Path dest = target.resolve(ch.getFilePath()).normalize();
                if (!staged.startsWith(root) || !dest.startsWith(target) || !Files.isRegularFile(staged)) continue;
                Files.createDirectories(dest.getParent());
                Files.copy(staged, dest, StandardCopyOption.REPLACE_EXISTING);
                ch.setStatus("MERGED");
                mapper.updateChange(ch, ch.getVersion() != null ? ch.getVersion() : mapper.currentChangeVersion(ch.getId()));
                merged++;
            }
        } catch (IOException e) {
            throw new BizException("合并修复失败：" + msg(e));
        }
        Path zip = root.resolve("merged.zip");
        try {
            zipDir(target, zip);
        } catch (Exception e) {
            log.warn("审计合并后打包失败 session={}：{}", id, e.getMessage());
        }
        s.setStatus("MERGED");
        s.setMergedFiles(merged);
        s.setMessage("已合并 " + merged + " 个文件的修复到源码工作区"
                + (isRepo(s) ? "（可一键推送仓库）" : "（可下载源码包）"));
        s.setUpdatedAt(TimeUtil.now());
        saveSession(s);
        step(id, "合并", "SUCCESS", "已合并 " + merged + " 个文件" + (isRepo(s) ? "，可推送仓库" : "，可下载源码包"), null);
        // 合并后刷新最终修复报告（合并结果、推送前状态）
        generateReportAsync(id);
        return s;
    }

    /** 一键推送仓库（仅 Git 仓库任务，且已合并通过项）。 */
    public AuditSession push(String id, String operator) {
        AuditSession s = must(id);
        if (!"git".equals(s.getSourceType())) {
            throw new BizException("只有 Git 仓库任务支持推送；SVN / 压缩包任务请下载后人工提交");
        }
        if (!Set.of("MERGED", "PUSH_FAILED", "PUSHED").contains(String.valueOf(s.getStatus()))) {
            throw new BizException("请先合并已通过的修改，再推送仓库");
        }
        ScanTask task = scanMapper.getTask(s.getTaskId());
        Repo repo = s.getRepoId() == null ? null : repoMapper.getRepo(s.getRepoId());
        if (task == null || repo == null) throw new BizException("关联的扫描任务或仓库不存在");
        String branch = task.getGitBranch() == null || task.getGitBranch().isBlank()
                ? (repo.getBranch() == null ? "" : repo.getBranch()) : task.getGitBranch();
        step(id, "推送仓库", "INFO", "推送分支 " + (branch.isBlank() ? "默认分支" : branch)
                + "（" + repo.getName() + "），按问题类别分别提交", null);

        // add by ydlixd 20261210：按类别分组提交（同一类别一次提交），全部提交后统一推送一次
        // 推送前先回填类别：历史会话该列为空，不回填会全部归入「其他」，看起来与未改造一致。
        List<AuditChange> allChanges = mapper.listChanges(id);
        backfillCategories(s.getTaskId(), allChanges);
        Map<String, List<String>> byCategory = new LinkedHashMap<>();
        Map<String, List<String>> categoryFiles = new LinkedHashMap<>();
        for (AuditChange ch : allChanges) {
            if (!"MERGED".equals(ch.getStatus())) continue;
            String cat = AuditLabels.primaryCategory(ch.getCategory());
            byCategory.computeIfAbsent(cat, k -> new ArrayList<>()).add(ch.getFilePath());
            categoryFiles.computeIfAbsent(cat, k -> new ArrayList<>()).add(
                    ch.getFilePath() + "（" + s(ch.getTitle()) + "）");
        }
        if (byCategory.isEmpty()) {
            throw new BizException("没有已合并的修改可推送，请先在暂存修改中「合并到源码工程」");
        }
        List<GitPublisher.CommitGroup> groups = new ArrayList<>();
        for (Map.Entry<String, List<String>> e : byCategory.entrySet()) {
            StringBuilder msg = new StringBuilder();
            msg.append("fix(").append(e.getKey()).append("): 报告审计修复 - ").append(e.getKey()).append("\n\n");
            msg.append("任务：").append(s.getTaskId()).append("　审计会话：").append(s.getId()).append("\n");
            msg.append("类别：").append(e.getKey()).append("　文件数：").append(e.getValue().size()).append("\n\n");
            for (String line : categoryFiles.get(e.getKey())) msg.append("- ").append(line).append("\n");
            groups.add(new GitPublisher.CommitGroup(e.getKey(), e.getValue(), msg.toString()));
            step(id, "推送仓库", "INFO", "类别「" + e.getKey() + "」准备提交 " + e.getValue().size()
                    + " 个文件：" + String.join("、", e.getValue()), null);
        }
        GitPublisher.PushResult r = gitPublisher.commitAndPushGroups(root(s).resolve("src"), branch,
                repo.getGitUrl(), repo.getUsername(), repoService.password(repo), groups);
        s.setPushStatus(r.ok ? "SUCCESS" : "FAILED");
        s.setPushMessage(r.message);
        s.setStatus(r.ok ? "PUSHED" : "PUSH_FAILED");
        s.setMessage(r.ok ? ("已推送：" + r.message) : ("推送失败：" + r.message));
        s.setUpdatedAt(TimeUtil.now());
        saveSession(s);
        step(id, "推送仓库", r.ok ? "SUCCESS" : "ERROR", r.message, null);
        // 推送后刷新最终修复报告（补充推送结果）
        generateReportAsync(id);
        return s;
    }

    /** 下载合并后的源码包（排除 .git/.svn 等版本库目录）。 */
    public File download(String id) {
        AuditSession s = must(id);
        if (!Set.of("MERGED", "PUSHED", "PUSH_FAILED").contains(String.valueOf(s.getStatus()))) {
            throw new BizException("请先合并已通过的修改，再下载源码包");
        }
        Path root = root(s);
        Path zip = root.resolve("merged.zip");
        try {
            Path src = isRepo(s) ? root.resolve("src") : root.resolve("merged");
            if (!Files.isDirectory(src)) throw new BizException("源码工作区已丢失");
            zipDir(src, zip);
            return zip.toFile();
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException("打包失败：" + msg(e));
        }
    }

    // ------------------------------------------------------------------
    // 4. 最终修复报告（add by ydlixd 20261210）
    // ------------------------------------------------------------------

    /** 后台生成最终修复报告，不阻塞审计/合并/推送请求。 */
    private void generateReportAsync(String id) {
        POOL.submit(() -> {
            try {
                generateReport(id);
            } catch (Exception e) {
                log.warn("生成审计修复报告失败 session={}：{}", id, e.getMessage());
                step(id, "修复报告", "WARN", "最终修复报告生成失败：" + msg(e), null);
            }
        });
    }

    /**
     * 生成最终修复报告（Word），并尽力转一份 PDF。
     * 报告落在 {@code data/audit/<会话>/report/}，路径写回会话行，供下载接口直接使用。
     */
    public AuditSession generateReport(String id) {
        AuditSession s = must(id);
        ScanTask task = scanMapper.getTask(s.getTaskId());
        Repo repo = s.getRepoId() == null ? null : repoMapper.getRepo(s.getRepoId());
        List<AuditChange> changes = mapper.listChanges(id);
        // 报告生成前回填类别，避免历史会话报告里类别为空
        backfillCategories(s.getTaskId(), changes);
        List<AuditStep> steps = mapper.listSteps(id);
        String project = task == null ? "" : (task.getProjectLabel() == null ? task.getProjectName() : task.getProjectLabel());
        if (project == null || project.isBlank()) project = task == null ? "代码审计项目" : task.getProjectName();
        AuditReportBuilder.Ctx ctx = new AuditReportBuilder.Ctx(
                s, project, s.getTaskId(), AuditLabels.sourceLabel(s.getSourceType()),
                task == null ? "" : task.getGitBranch(),
                repo == null ? "" : repo.getName(),
                repo == null ? "" : RepoService.normalizeType(repo.getRepoType()),
                changes, steps);
        Path dir = root(s).resolve("report");
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            throw new BizException("创建报告目录失败：" + msg(e));
        }
        String base = "修复报告-" + s.getTaskId() + "-" + s.getId();
        Path docx = dir.resolve(base + ".docx");
        String at = TimeUtil.now();
        s.setReportAt(at);
        try {
            reportBuilder.build(ctx, docx.toString());
        } catch (Exception e) {
            throw new BizException("生成修复报告失败：" + msg(e));
        }
        // PDF 为可选：装了 LibreOffice 才有；失败不影响 Word 报告下载
        String pdfPath = "";
        try {
            File pdf = pdfReportService.convertDocx(docx.toFile());
            if (pdf != null && pdf.isFile()) {
                Path dest = dir.resolve(base + ".pdf");
                Files.copy(pdf.toPath(), dest, StandardCopyOption.REPLACE_EXISTING);
                pdfPath = dest.toString();
                // add by ydlixd 20261210 修复 EXC-01：LibreOffice 产出的临时 PDF 删不掉时原来完全静默，
                // 会在系统临时目录留下报告副本。新行为：DEBUG 记录残留路径，不影响已生成的报告。
                try {
                    Files.deleteIfExists(pdf.toPath());
                } catch (Exception e) {
                    log.debug("删除临时 PDF 失败（已在临时目录残留，不影响报告下载）：{}，原因：{}", pdf, e.toString());
                }
            }
        } catch (Exception e) {
            log.info("审计修复报告 PDF 转换未完成（可下载 Word）：{}", e.getMessage());
        }
        // add by ydlixd 20261210 乐观锁：read-check-update（BANK-007）——写报告是用户可见操作，
        // 版本取自本次读出的会话行（must 刚读），0 行说明期间会话已被他人推进，与 updateSession 一致抛业务异常提示刷新。
        Integer reportVersion = s.getVersion() == null ? mapper.currentVersion(id) : s.getVersion();
        if (mapper.updateReport(id, docx.toString(), pdfPath, at, reportVersion) == 0) {
            throw new BizException("数据已被他人修改，请刷新后重试");
        }
        s.setVersion((reportVersion == null ? 0 : reportVersion) + 1);
        s.setReportDocx(docx.toString());
        s.setReportPdf(pdfPath);
        step(id, "修复报告", "SUCCESS", "最终修复报告已生成（" + (pdfPath.isBlank() ? "Word" : "Word + PDF")
                + "，共 " + changes.size() + " 项修改）", docx.getFileName().toString());
        return s;
    }

    /** 下载最终修复报告：type = docx / pdf。 */
    public File reportFile(String id, String type) {
        AuditSession s = must(id);
        String want = "pdf".equalsIgnoreCase(type) ? "pdf" : "docx";
        String stored = "pdf".equals(want) ? s.getReportPdf() : s.getReportDocx();
        if (stored == null || stored.isBlank()) {
            if ("pdf".equals(want)) {
                throw new BizException("PDF 尚未生成（可能未安装 LibreOffice），请下载 Word 报告");
            }
            // 尚未生成过报告时按需生成一次（例如历史会话）
            generateReport(id);
            s = must(id);
            stored = s.getReportDocx();
        }
        Path root = root(s);
        Path file = Paths.get(stored).toAbsolutePath().normalize();
        if (!file.startsWith(root) || !Files.isRegularFile(file)) {
            throw new BizException("修复报告文件不存在，请重新生成");
        }
        return file.toFile();
    }

    /** 报告是否已生成（界面据此决定是否显示下载按钮）。 */
    public boolean hasReport(AuditSession s) {
        return s != null && s.getReportDocx() != null && !s.getReportDocx().isBlank();
    }

    /** 任务删除时级联清理审计会话（add by ydlixd 20261210）。 */
    public void deleteByTask(String taskId) {
        try {
            for (String sid : mapper.listIdsByTask(taskId)) {
                deleteSession(sid);
            }
        } catch (Exception e) {
            log.warn("清理任务审计会话失败 task={}：{}", taskId, e.getMessage());
        }
    }

    public void deleteSession(String id) {
        mapper.deleteSteps(id);
        mapper.deleteChanges(id);
        mapper.deleteSession(id);
        deleteTree(Paths.get(paths.getDataDir(), "audit", id));
    }

    // ------------------------------------------------------------------
    // 内部工具
    // ------------------------------------------------------------------

    private void ensureOnline() {
        ModelConfig c = modelConfigService.raw();
        if (!Boolean.TRUE.equals(c.getEnabled())) {
            throw new BizException("当前为离线模式，报告审计仅联网可用：模型配置未启用");
        }
        if (modelConfigService.decryptKey(c).isBlank()) {
            throw new BizException("当前为离线模式，报告审计仅联网可用：未配置模型密钥");
        }
        ModelConfigService.Detection d = modelConfigService.detect();
        if (!d.online()) {
            throw new BizException("当前为离线模式，报告审计仅联网可用：" + d.reason());
        }
    }

    private AuditSession must(String id) {
        AuditSession s = mapper.getSession(id);
        if (s == null) throw new BizException("审计会话不存在");
        return s;
    }

    private Path root(AuditSession s) {
        return Paths.get(s.getWorkspace()).getParent().toAbsolutePath().normalize();
    }

    private static boolean isRepo(AuditSession s) {
        return "git".equals(s.getSourceType()) || "svn".equals(s.getSourceType());
    }

    private void step(String sessionId, String phase, String level, String message, String detail) {
        try {
            AuditStep st = new AuditStep();
            st.setSessionId(sessionId);
            st.setSeq(mapper.nextStepSeq(sessionId));
            st.setTs(TimeUtil.now());
            st.setPhase(cut(phase, 40));
            st.setLevel(level);
            st.setMessage(cut(message, 1900));
            st.setDetail(detail == null ? null : cut(detail, 7900));
            mapper.insertStep(st);
        } catch (Exception e) {
            log.warn("写审计步骤失败 session={}：{}", sessionId, e.getMessage());
        }
    }

    /**
     * 带乐观锁保存审计会话（add by ydlixd 20261210）。
     *
     * <p>版本取自刚读出的会话行（must / getSession）。UPDATE 影响 0 行说明期间会话已被其他人推进，
     * 抛 BizException，由全局异常处理返回「数据已被他人修改，请刷新后重试」，避免后写覆盖先写；
     * 正常路径版本恰好匹配，仍一次成功。成功后同步内存版本号（DB 侧 +1），供同一流程的后续保存使用。
     */
    private void saveSession(AuditSession s) {
        if (s.getVersion() == null) s.setVersion(mapper.currentVersion(s.getId()));
        if (mapper.updateSession(s) == 0) {
            throw new BizException("数据已被他人修改，请刷新后重试");
        }
        s.setVersion((s.getVersion() == null ? 0 : s.getVersion()) + 1);
    }

    private void finish(AuditSession s, String status, String message, int mergedCandidates) {
        s.setStatus(status);
        s.setMessage(message);
        s.setUpdatedAt(TimeUtil.now());
        saveSession(s);
    }

    private void fail(AuditSession s, String message) {
        s.setStatus("FAILED");
        s.setMessage(cut(message, 1900));
        s.setUpdatedAt(TimeUtil.now());
        saveSession(s);
        step(s.getId(), "失败", "ERROR", message, null);
        log.warn("报告审计失败 session={}：{}", s.getId(), message);
    }

    /** 驳回/撤回：把暂存文件恢复成源码工作区里的原文件。 */
    private void restoreStaged(AuditSession s, AuditChange ch) {
        try {
            Path root = root(s);
            Path src = root.resolve("src").resolve(ch.getFilePath()).normalize();
            Path staged = root.resolve("staged").resolve(ch.getFilePath()).normalize();
            if (Files.isRegularFile(src) && staged.startsWith(root)) {
                Files.createDirectories(staged.getParent());
                Files.copy(src, staged, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            log.warn("恢复暂存文件失败 {}：{}", ch.getFilePath(), e.getMessage());
        }
    }

    // add by ydlixd 20261211：extractCode / normalizeRel 已收进 AuditTextTools（纯函数、可单测），
    // 行为与原先逐字一致；本类只保留审计编排。

    /**
     * 异常对外文案（add by ydlixd 20261210 修复 EXC-03）。
     *
     * <p>原风险：直接把 {@code e.getMessage()}（或异常类名）拼进「审计失败 / 合并失败」等文案，
     * 这些文案会写入会话 message、步骤日志并<b>原样回传前端</b>，而底层异常里常带本机绝对路径
     * （D:\...\data\audit\...）、SQL 片段、内网地址与类名，属于内部信息泄露。
     * <p>新行为：详细异常（含堆栈）只写服务端日志，对外统一给通用文案 + 8 位追踪码，
     * 运维可凭追踪码在日志里定位同一次失败；调用方拼接方式与返回结构不变。
     */
    private static String msg(Exception e) {
        String trace = java.util.UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        log.error("报告审计流程异常 traceId={}", trace, e);
        return "处理失败，请稍后重试或联系管理员（追踪码 " + trace + "）";
    }

    private static String s(String v) { return v == null ? "" : v; }

    private static int nz(Integer v) { return v == null ? 0 : v; }

    private static String cut(String v, int n) {
        if (v == null) return "";
        return v.length() <= n ? v : v.substring(0, n);
    }

    private static void copyTree(Path from, Path to) throws IOException {
        if (!Files.isDirectory(from)) return;
        try (var walk = Files.walk(from)) {
            var it = walk.iterator();
            while (it.hasNext()) {
                Path p = it.next();
                Path dest = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) {
                    Files.createDirectories(dest);
                } else if (Files.isRegularFile(p)) {
                    Files.createDirectories(dest.getParent());
                    Files.copy(p, dest, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    private static void zipDir(Path src, Path out) throws IOException {
        if (!Files.isDirectory(src)) throw new IOException("源码目录不存在");
        Files.createDirectories(out.getParent());
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(out))) {
            try (var walk = Files.walk(src)) {
                var it = walk.iterator();
                while (it.hasNext()) {
                    Path p = it.next();
                    if (!Files.isRegularFile(p)) continue;
                    String rel = src.relativize(p).toString().replace('\\', '/');
                    if (rel.startsWith(".git/") || rel.startsWith(".svn/")) continue;
                    zos.putNextEntry(new ZipEntry(rel));
                    Files.copy(p, zos);
                    zos.closeEntry();
                }
            }
        }
    }

    private static void deleteTree(Path dir) {
        // add by ydlixd 20261211：与扫描 / 修复工作区清理统一到 WorkspaceCleaner
        com.cpcm.cr.util.WorkspaceCleaner.deleteTree(dir);
    }
}
