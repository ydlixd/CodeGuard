package com.cpcm.cr.controller;

import com.cpcm.cr.common.Result;
import com.cpcm.cr.config.AppPaths;
import com.cpcm.cr.entity.Finding;
import com.cpcm.cr.entity.ScanTask;
import com.cpcm.cr.mapper.ScanMapper;
import com.cpcm.cr.mapper.SkillMapper;
import com.cpcm.cr.service.PreviewService;
import com.cpcm.cr.service.ReportService;
import com.cpcm.cr.service.RunCompareService;
import com.cpcm.cr.service.ScanService;
import com.cpcm.cr.service.LogService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.*;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;

@Slf4j
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class ScanController {

    private final ScanService scanService;
    private final ScanMapper mapper;
    private final SkillMapper skillMapper;
    private final PreviewService previewService;
    private final RunCompareService compareService;
    private final AppPaths paths;
    // add by ydlixd 20261209：按筛选条件即时生成报告（级别/分类）
    private final ReportService reportService;
    // add by ydlixd 20261209：PDF 报告渲染
    private final com.cpcm.cr.service.PdfReportService pdfReportService;
    // add by ydlixd 20261209：日志管理——扫描任务操作写入操作日志
    private final LogService logService;
    // add by ydlixd 20261210：删除任务时级联清理报告审计会话与工作区
    private final com.cpcm.cr.service.AuditService auditService;

    // ------------------------------------------------------------------
    // 发起扫描：压缩包 / 仓库接入 / 一次性 Git / 重扫
    // ------------------------------------------------------------------

    /** 压缩包上传扫描。project_id 可选（未选项目时退化为"不归属项目"的自由任务）。 */
    @PostMapping(value = "/scan", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Result<?> scan(@RequestParam("file") MultipartFile file,
                          @RequestParam(value = "project_id", required = false) Long projectId,
                          @RequestParam(value = "project_name", required = false) String projectName,
                          @RequestParam(value = "mode", required = false, defaultValue = "offline") String mode,
                          @RequestParam(value = "skill_ids", required = false) String skillIds,
                          @RequestParam(value = "scan_type", required = false) String scanType,
                          @RequestParam(value = "draft", required = false) String draftFlag,
                          HttpServletRequest req) {
        if (file == null || file.isEmpty()) return Result.error("请选择要扫描的代码压缩包");
        ScanTask t = projectId != null
                ? scanService.createTask(projectId, file, mode, skillIds, scanType)
                : scanService.createTask(projectName, "zip", file, null, null, null, null, mode, skillIds, scanType);
        boolean draftUpload = "true".equalsIgnoreCase(String.valueOf(draftFlag));
        if (!draftUpload) scanService.run(t.getId(), null, null, null, null);
        logService.operation(req, "扫描任务", "创建扫描", t.getId(), true,
                "来源=压缩包; 项目=" + (projectId == null ? projectName : projectId)
                        + "; 类型=" + (t.getScanType() == null ? "code" : t.getScanType())
                        + (draftUpload ? "; 保存为待启动" : "; 已启动"));
        return Result.ok(Map.of("task_id", t.getId(), "run_no", t.getRunNo() == null ? 1 : t.getRunNo(),
                "scan_type", t.getScanType() == null ? "code" : t.getScanType(),
                "draft", draftUpload,
                "message", draftUpload ? "已保存为待启动任务" : "扫描任务已创建"));
    }

    /** 从「仓库接入」选择仓库直接扫描：地址/分支/凭据由仓库配置决定。 */
    @PostMapping("/scan/repo")
    public Result<?> scanRepo(@RequestBody Map<String, Object> body, HttpServletRequest req) {
        Long projectId = asLong(body.get("project_id"));
        Long repoId = asLong(body.get("repo_id"));
        ScanTask t = scanService.createRepoTask(projectId, repoId, str(body.get("branch")),
                str(body.get("mode")), str(body.get("skill_ids")),
                str(body.get("author")), str(body.get("since")), str(body.get("until")), str(body.get("sha")),
                str(body.get("scan_type")), join(body.get("shas")));
        boolean draft = Boolean.TRUE.equals(body.get("draft"));
        if (!draft) scanService.run(t.getId(), null, null, null, null);
        logService.operation(req, "扫描任务", "创建扫描", t.getId(), true,
                "来源=" + sourceLabel(t.getSourceType()) + "; 项目=" + projectId + "; 仓库="
                        + (t.getRepoName() == null ? repoId : t.getRepoName())
                        + ("svn".equals(t.getSourceType()) ? "; 路径=" : "; 分支=")
                        + t.getGitBranch() + (draft ? "; 保存为待启动" : "; 已启动"));
        return Result.ok(Map.of("task_id", t.getId(), "run_no", t.getRunNo() == null ? 1 : t.getRunNo(),
                "scan_type", t.getScanType() == null ? "code" : t.getScanType(),
                "draft", draft,
                "message", draft ? "已保存为待启动任务" : "扫描任务已创建"));
    }

    /** 兼容旧接口：直接填写 Git 地址做一次性扫描（不落仓库配置）。 */
    @PostMapping("/scan/git")
    public Result<?> scanGit(@RequestBody Map<String, String> body, HttpServletRequest req) {
        ScanTask t = scanService.createTask(body.get("project_name"), "git", null,
                body.get("git_url"), body.get("branch"), body.get("username"), body.get("password"),
                body.get("mode"), body.get("skill_ids"), body.get("scan_type"));
        scanService.run(t.getId(), body.get("git_url"), body.get("branch"), body.get("username"), body.get("password"));
        logService.operation(req, "扫描任务", "创建扫描", t.getId(), true,
                "来源=Git地址; 项目=" + body.get("project_name") + "; 类型=" + (t.getScanType() == null ? "code" : t.getScanType()));
        return Result.ok(Map.of("task_id", t.getId(), "run_no", t.getRunNo() == null ? 1 : t.getRunNo(),
                "scan_type", t.getScanType() == null ? "code" : t.getScanType(),
                "message", "扫描任务已创建"));
    }

    /** 暂停扫描任务（add by ydlixd 20261209）：扫描线程在下一个检查点阻塞，状态变 PAUSED。 */
    @PostMapping("/tasks/{id}/pause")
    public Result<?> pauseTask(@PathVariable String id, HttpServletRequest req) {
        String msg = scanService.pause(id);
        logService.operation(req, "扫描任务", "暂停任务", id, true, msg);
        return Result.ok(Map.of("task_id", id, "message", msg));
    }

    /** 继续已暂停的扫描任务。 */
    @PostMapping("/tasks/{id}/resume")
    public Result<?> resumeTask(@PathVariable String id, HttpServletRequest req) {
        String msg = scanService.resume(id);
        logService.operation(req, "扫描任务", "继续任务", id, true, msg);
        return Result.ok(Map.of("task_id", id, "message", msg));
    }

    /** 终止扫描任务：清理半成品后标记「已终止」，不生成报告。 */
    @PostMapping("/tasks/{id}/cancel")
    public Result<?> cancelTask(@PathVariable String id, HttpServletRequest req) {
        String msg = scanService.cancel(id);
        logService.operation(req, "扫描任务", "终止任务", id, true, msg);
        return Result.ok(Map.of("task_id", id, "message", msg));
    }

    /**
     * AI 复审（add by ydlixd 20261209）：联网可用，对已完成任务的中危及以上问题做人工触发的大模型复核，
     * 回写结论并重新生成报告；不是新发起扫描。
     */
    @PostMapping("/tasks/{id}/ai-review")
    public Result<?> aiReview(@PathVariable String id, HttpServletRequest req) {
        Map<String, Object> out = scanService.aiReview(id, null, username(req));
        logService.operation(req, "扫描任务", "AI 复审", id, true, "已开始（Git 任务重新拉取源码）");
        out.put("task_id", id);
        return Result.ok(out);
    }

    /** 压缩包任务的 AI 复审：必须重新上传对应的源码工程（仅 .zip）。 */
    @PostMapping(value = "/tasks/{id}/ai-review/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Result<?> aiReviewUpload(@PathVariable String id,
                                    @RequestParam("file") MultipartFile file,
                                    HttpServletRequest req) {
        Map<String, Object> out = scanService.aiReview(id, file, username(req));
        logService.operation(req, "扫描任务", "AI 复审", id, true,
                "已开始（重新上传源码包 " + (file.getOriginalFilename() == null ? "" : file.getOriginalFilename()) + "）");
        out.put("task_id", id);
        return Result.ok(out);
    }

    /** 启动待启动（草稿）任务：只有 PENDING 状态可以启动，原子认领避免重复启动。 */
    @PostMapping("/tasks/{id}/start")
    public Result<?> startDraft(@PathVariable String id, HttpServletRequest req) {
        ScanTask t = mapper.getTask(id);
        if (t == null) return Result.error("任务不存在");
        if (!"PENDING".equals(t.getStatus())) {
            return Result.error("只有「待启动」的任务可以启动，当前状态：" + t.getStatus());
        }
        if (mapper.claimPending(id) == 0) return Result.error("任务已被启动，请刷新后查看");
        scanService.run(id, null, null, null, null);
        logService.operation(req, "扫描任务", "启动任务", id, true, "待启动任务已开始执行");
        return Result.ok(Map.of("task_id", id, "message", "任务已启动"));
    }

    /** 重扫：复用原任务来源（仓库/压缩包）与项目，生成新一次扫描记录，便于对比。 */
    @PostMapping("/tasks/{id}/rescan")
    public Result<?> rescan(@PathVariable String id, HttpServletRequest req) {
        ScanTask t = scanService.createRescanTask(id);
        scanService.run(t.getId(), null, null, null, null);
        logService.operation(req, "扫描任务", "重扫", t.getId(), true, "由任务 " + id + " 发起重扫（第 " + t.getRunNo() + " 次）");
        return Result.ok(Map.of("task_id", t.getId(), "run_no", t.getRunNo() == null ? 1 : t.getRunNo(),
                "parent_task_id", id, "message", "已发起重扫"));
    }

    // ------------------------------------------------------------------
    // 任务查询 / 对比
    // ------------------------------------------------------------------

    @GetMapping("/tasks")
    public Result<?> tasks(@RequestParam(value = "projectId", required = false) Long projectId) {
        return Result.ok(mapper.listTasks(projectId));
    }

    @GetMapping("/tasks/{id}")
    public Result<?> task(@PathVariable String id) { return Result.ok(mapper.getTask(id)); }

    /**
     * 扫描明细。
     *
     * <p>add by ydlixd 20261208 性能整改（图形分析加载慢）：新增分页与级别过滤，并只返回列表需要的列。
     * 原实现一次返回某任务的全部明细（含 evidence/snippet/description 等长文本），
     * 单任务 2930 条时响应 3.05MB、耗时约 1 秒，任务越大越慢；明细内容改为点「详情」时
     * 由 /api/issues/{id} 按需拉取。仍保留「不传 page 返回全量」的旧行为以兼容既有调用。
     */
    @GetMapping("/findings/{id}")
    public Result<?> findings(@PathVariable String id,
                              @RequestParam(value = "page", required = false) Integer page,
                              @RequestParam(value = "size", required = false, defaultValue = "20") int size,
                              @RequestParam(value = "severity", required = false) String severity) {
        if (page == null) {
            List<Finding> fs = mapper.listFindings(id);
            // 历史数据里存的是服务器绝对路径，返回前端前统一裁剪为项目内相对路径
            for (Finding f : fs) {
                f.setFilePath(com.cpcm.cr.util.PathRules.displayPath(f.getFilePath()));
                f.setEvidence(com.cpcm.cr.util.PathRules.displayText(
                        com.cpcm.cr.util.SecretsMasker.mask(f.getEvidence())));
                f.setSnippet(com.cpcm.cr.util.PathRules.displayText(
                        com.cpcm.cr.util.SecretsMasker.mask(f.getSnippet())));
            }
            return Result.ok(Map.of("findings", fs, "total", fs.size()));
        }
        // add by ydlixd 20261210 命名规范：原名 s 改为 pageSize、p 改为 pageNo（YY-NAME-02）
        int pageSize = Math.min(Math.max(size, 1), 200);
        int pageNo = Math.max(page, 1);
        String sev = severity == null || severity.isBlank() || "all".equalsIgnoreCase(severity)
                ? null : severity.trim();
        List<Finding> rows = mapper.pageFindingList(id, sev, pageSize, (pageNo - 1) * pageSize);
        for (Finding f : rows) {
            f.setFilePath(com.cpcm.cr.util.PathRules.displayPath(f.getFilePath()));
        }
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("findings", rows);
        out.put("total", mapper.countFindingBySeverity(id, sev));
        out.put("page", pageNo);
        out.put("size", pageSize);
        return Result.ok(out);
    }

    /** 扫描过程日志（查看按钮） */
    @GetMapping("/tasks/{id}/logs")
    public Result<?> logs(@PathVariable String id) { return Result.ok(mapper.listLogs(id)); }

    /** 扫描进度事件（查看按钮） */
    @GetMapping("/tasks/{id}/events")
    public Result<?> events(@PathVariable String id) { return Result.ok(mapper.listEvents(id)); }

    /** 两次扫描结果对比：新增 / 已修复 / 仍存在。 */
    @GetMapping("/compare")
    public Result<?> compare(@RequestParam("base") String base, @RequestParam("target") String target) {
        return Result.ok(compareService.compare(base, target));
    }

    /** 某项目最近两次已完成扫描（界面默认对比组合）。 */
    @GetMapping("/compare/latest")
    public Result<?> compareLatest(@RequestParam(value = "projectId", required = false) Long projectId) {
        return Result.ok(compareService.latestPair(projectId));
    }

    @GetMapping("/state")
    public Result<?> state() {
        return Result.ok(Map.of("skill_count", skillMapper.skillCount(), "enabled_skill_count",
                skillMapper.enabledSkillCount(), "task_count", mapper.taskCount()));
    }

    /**
     * 删除扫描任务（仅管理员）：连同问题明细、日志、事件、修复会话与报告/工作目录一起清理。
     * 扫描中的任务不允许删除，避免删除后线程继续写库。
     */
    @DeleteMapping("/tasks/{id}")
    public Result<?> deleteTask(@PathVariable String id, HttpSession session, HttpServletRequest req) {
        if (session == null || !"ADMIN".equals(String.valueOf(session.getAttribute("role")))) {
            return Result.error(403, "仅管理员可删除扫描任务");
        }
        scanService.deleteTask(id);
        // add by ydlixd 20261210：级联清理报告审计会话（DB 记录 + data/audit 工作区）
        auditService.deleteByTask(id);
        logService.operation(req, "扫描任务", "删除任务", id, true, "任务及其问题明细、日志、报告已级联删除");
        return Result.ok(Map.of("message", "任务已删除"));
    }

    /**
     * 重新生成报告（仅管理员）：历史任务无需重新扫描即可按当前口径刷新报告
     * （相对路径、脱敏证据、新页脚与图表）。
     */
    @PostMapping("/tasks/{id}/report/rebuild")
    public Result<?> rebuildReport(@PathVariable String id, HttpSession session, HttpServletRequest req) {
        if (session == null || !"ADMIN".equals(session.getAttribute("role"))) {
            return Result.error(403, "仅管理员可执行此操作");
        }
        scanService.rebuildReport(id);
        logService.operation(req, "报告", "重建报告", id, true, "按当前口径重新生成 Word/Excel 报告");
        return Result.ok(Map.of("message", "报告已重新生成"));
    }

    @GetMapping("/health")
    public Result<?> health() { return Result.ok(Map.of("ok", true, "time", com.cpcm.cr.util.TimeUtil.now())); }

    // ------------------------------------------------------------------
    // 报告：预览 / 下载
    // ------------------------------------------------------------------

    /** 在线预览：返回自包含 HTML，浏览器直接展示，预览页内提供下载按钮。 */
    @GetMapping("/report/{id}/{type}/preview")
    public void preview(@PathVariable String id, @PathVariable String type, HttpServletResponse resp) throws IOException {
        if (!isReportType(type)) { resp.sendError(400, "不支持的报告类型"); return; }
        ScanTask t = mapper.getTask(id);
        if (t == null) { resp.sendError(404, "任务不存在"); return; }
        File f = reportFile(t, type);
        if (f == null) { resp.sendError(404, "报告尚未生成"); return; }
        String project = t.getProjectName() == null ? "代码审计项目" : t.getProjectName();
        resp.setContentType("text/html;charset=UTF-8");
        resp.setHeader("Cache-Control", "no-cache");
        resp.getWriter().write(previewService.html(f, type, id, project));
    }

    /**
     * 下载报告（add by ydlixd 20261209）：支持自定义报告名称与「问题级别 / 问题分类」筛选。
     * name 为空时沿用默认「项目名_代码审计报告」；带筛选时按筛选结果即时生成，不改动任务原始报告。
     */
    @GetMapping("/report/{id}/{type}")
    public void report(@PathVariable String id, @PathVariable String type,
                       @RequestParam(value = "name", required = false) String name,
                       @RequestParam(value = "severities", required = false) String severities,
                       @RequestParam(value = "categories", required = false) String categories,
                       HttpServletRequest req,
                       HttpServletResponse resp) throws IOException {
        if (!isReportType(type)) { resp.sendError(400, "不支持的报告类型"); return; }
        ScanTask t = mapper.getTask(id);
        if (t == null) { resp.sendError(404, "任务不存在"); return; }
        resp.setHeader("Cache-Control", "no-store");
        // add by ydlixd 20261210 SEC-17：报告导出留痕（含筛选条件），便于审计追溯
        logService.operation(req, "报告", "导出报告", id, true,
                "类型=" + type + "; 名称=" + (name == null || name.isBlank() ? "默认" : name)
                        + (severities == null || severities.isBlank() ? "" : "; 级别=" + severities)
                        + (categories == null || categories.isBlank() ? "" : "; 分类=" + categories));
        Set<String> sev = csvSet(severities);
        Set<String> cat = csvSet(categories);
        if (!sev.isEmpty() || !cat.isEmpty()) {
            List<Finding> filtered = selectFindings(id, sev, cat);
            Path tmp = Files.createTempFile("cpcm-report-", "." + type);
            try {
                if ("docx".equals(type)) reportService.buildDocx(t, filtered, tmp.toFile());
                else reportService.buildXlsx(t, filtered, tmp.toFile());
                resp.setContentType("docx".equals(type)
                        ? "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                        : "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
                resp.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" +
                        URLEncoder.encode(safeFileName(name, t.getProjectName(), type), StandardCharsets.UTF_8));
                Files.copy(tmp, resp.getOutputStream());
            } catch (Exception e) {
                log.warn("按筛选条件生成报告失败 taskId={}：{}", id, e.getMessage());
                if (!resp.isCommitted()) {
                    resp.reset();
                    // add by ydlixd 20261208 修复 SEC-18（异常信息泄露）：原实现把 e.getMessage() 拼进 sendError 文案
                    // 直接回给浏览器，绕过了 GlobalExceptionHandler 的异常脱敏逻辑——application.yml 的
                    // error.include-message: never 只作用于 Spring 默认错误页，管不到手写的 sendError。
                    // 异常消息可能带出本地绝对路径、临时目录、字体文件路径或 POI 内部类名。
                    // 现改为：对外只返回固定文案 + 任务号（便于对日志），异常细节只落服务端日志（见上一行 log.warn）。
                    resp.sendError(500, "生成报告失败，请联系管理员查看服务日志（任务 " + id + "）");
                }
            } finally {
                // add by ydlixd 20261208 原问题：临时报告文件删除失败被空 catch 吞掉，只会在 data/tmp 留垃圾且无人知晓；
                // 现改为：记 DEBUG 带路径与原因，删除失败不影响已经返回给浏览器的下载结果。
                try { Files.deleteIfExists(tmp); } catch (Exception e) {
                    log.debug("清理临时报告文件失败（不影响本次导出）：path={}, 原因={}", tmp, e.toString());
                }
            }
            return;
        }
        File f = reportFile(t, type);
        if (f == null) { resp.sendError(404, "报告尚未生成"); return; }
        resp.setContentType("docx".equals(type)
                ? "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
                : "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        resp.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" +
                URLEncoder.encode(safeFileName(name, t.getProjectName(), type), StandardCharsets.UTF_8));
        Files.copy(f.toPath(), resp.getOutputStream());
    }

    /** 报告导出弹框的选项：问题级别与问题分类（含数量）。 */
    @GetMapping("/tasks/{id}/finding-facets")
    public Result<?> findingFacets(@PathVariable String id) {
        List<Finding> rows = mapper.listFindingFacets(id);
        Map<String, Integer> sev = new LinkedHashMap<>();
        Map<String, Integer> cat = new LinkedHashMap<>();
        for (Finding f : rows) {
            if (f.getSeverity() != null && !f.getSeverity().isBlank()) sev.merge(f.getSeverity(), 1, Integer::sum);
            if (f.getCategory() != null && !f.getCategory().isBlank()) cat.merge(f.getCategory(), 1, Integer::sum);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("severities", sev);
        out.put("categories", cat);
        return Result.ok(out);
    }

    /** 当前登录用户名（用于站内消息推送，add by ydlixd 20261210）。 */
    private static String username(HttpServletRequest req) {
        if (req == null) return "admin";
        HttpSession s = req.getSession(false);
        // add by ydlixd 20261210 命名规范：原名 u 改为 sessionUser（YY-NAME-02）
        Object sessionUser = s == null ? null : s.getAttribute("username");
        return sessionUser == null ? "admin" : String.valueOf(sessionUser);
    }

    private static Set<String> csvSet(String csv) {
        Set<String> out = new LinkedHashSet<>();
        if (csv == null) return out;
        for (String s : csv.split(",")) if (!s.isBlank()) out.add(s.trim());
        return out;
    }

    private List<Finding> selectFindings(String taskId, Set<String> sev, Set<String> cat) {
        List<Finding> all = mapper.listFindings(taskId);
        if (sev.isEmpty() && cat.isEmpty()) return all;
        List<Finding> out = new ArrayList<>();
        for (Finding f : all) {
            if (!sev.isEmpty() && !sev.contains(f.getSeverity())) continue;
            if (!cat.isEmpty() && !cat.contains(f.getCategory())) continue;
            out.add(f);
        }
        return out;
    }

    /**
     * 下载 PDF 报告（add by ydlixd 20261209）：同一份报告模板渲染。
     * 优先 LibreOffice 转 Word，其次用预览 HTML + 无头浏览器打印。
     */
    @GetMapping("/report/{id}/pdf")
    public void reportPdf(@PathVariable String id,
                          @RequestParam(value = "name", required = false) String name,
                          @RequestParam(value = "severities", required = false) String severities,
                          @RequestParam(value = "categories", required = false) String categories,
                          HttpServletRequest req,
                          HttpServletResponse resp) throws IOException {
        ScanTask t = mapper.getTask(id);
        if (t == null) { resp.sendError(404, "任务不存在"); return; }
        resp.setHeader("Cache-Control", "no-store");
        // add by ydlixd 20261210 SEC-17：PDF 导出留痕
        logService.operation(req, "报告", "导出 PDF 报告", id, true,
                "名称=" + (name == null || name.isBlank() ? "默认" : name)
                        + (severities == null || severities.isBlank() ? "" : "; 级别=" + severities)
                        + (categories == null || categories.isBlank() ? "" : "; 分类=" + categories));
        Set<String> sev = csvSet(severities);
        Set<String> cat = csvSet(categories);
        File docx = reportFile(t, "docx");
        Path tmpDocx = null;
        if (!sev.isEmpty() || !cat.isEmpty()) {
            // 筛选后先即时生成 Word，再转 PDF，保证 PDF 与筛选结果一致
            tmpDocx = Files.createTempFile("cpcm-report-", ".docx");
            try {
                reportService.buildDocx(t, selectFindings(id, sev, cat), tmpDocx.toFile());
            } catch (Exception e) {
                // add by ydlixd 20261208 原问题：生成失败后清理临时 Word 的空 catch 无任何记录，失败原因只剩一条 500；
                // 现改为：记 DEBUG 说明清理步骤与残留路径；异常本身不再回显给浏览器（见下方 SEC-18 处理）。
                try { Files.deleteIfExists(tmpDocx); } catch (Exception ce) {
                    log.debug("清理临时 Word 文件失败：path={}, 原因={}", tmpDocx, ce.toString());
                }
                // add by ydlixd 20261208 修复 SEC-18：同上，不再把底层异常消息回显给浏览器，只给固定文案 + 任务号。
                // add by ydlixd 20261208 注意：必须写成 varargs 形式（3 个实参，异常在最后），
                // SLF4J 的 warn(String, Object, Object) 重载不会把末尾 Throwable 当异常打印，会丢堆栈。
                log.warn("生成筛选报告失败 taskId={}，异常类型={}", id, e.getClass().getSimpleName(), e);
                if (!resp.isCommitted()) resp.sendError(500, "生成筛选报告失败，请联系管理员查看服务日志（任务 " + id + "）");
                return;
            }
            docx = tmpDocx.toFile();
        }
        if (docx == null) { resp.sendError(404, "Word 报告尚未生成，无法生成 PDF"); return; }
        File pdf = null;
        try {
            pdf = pdfReportService.generate(t, docx, id);
            resp.setContentType("application/pdf");
            resp.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''" +
                    URLEncoder.encode(safeFileName(name, t.getProjectName(), "pdf"), StandardCharsets.UTF_8));
            Files.copy(pdf.toPath(), resp.getOutputStream());
        } catch (Exception e) {
            log.warn("生成 PDF 报告失败 taskId={}：{}", id, e.getMessage());
            if (!resp.isCommitted()) {
                resp.reset();
                // add by ydlixd 20261208 修复 SEC-18：异常消息仅落日志，对外只给固定文案 + 任务号。
                resp.sendError(500, "PDF 生成失败，请联系管理员查看服务日志（任务 " + id + "）");
            }
        } finally {
            // add by ydlixd 20261208 原问题：PDF / 临时 Word 清理失败均为空 catch，磁盘残留无痕迹；
            // 现改为：分别记 DEBUG 带路径，清理失败不影响已经写出的响应。
            if (pdf != null) {
                try { Files.deleteIfExists(pdf.toPath()); } catch (Exception e) {
                    log.debug("清理临时 PDF 文件失败：path={}, 原因={}", pdf, e.toString());
                }
            }
            if (tmpDocx != null) {
                try { Files.deleteIfExists(tmpDocx); } catch (Exception e) {
                    log.debug("清理临时 Word 文件失败：path={}, 原因={}", tmpDocx, e.toString());
                }
            }
        }
    }

    /** 报告文件名：去掉路径分隔符等非法字符，扩展名由服务端决定；最长 80 字。 */
    private static String safeFileName(String name, String projectName, String ext) {
        String base = name == null ? "" : name.trim();
        if (base.isEmpty()) base = safe(projectName == null ? "代码审计项目" : projectName) + "_代码审计报告";
        base = base.replaceAll("[\\\\/:*?\"<>|\\r\\n\\t]", "_").replaceAll("\\.+$", "").trim();
        if (base.isEmpty()) base = "代码审计报告";
        if (base.length() > 80) base = base.substring(0, 80);
        // 用户如果自己带了扩展名，避免出现 xxx.docx.docx
        String lower = base.toLowerCase();
        for (String e : new String[]{".docx", ".xlsx", ".pdf"}) {
            if (lower.endsWith(e)) { base = base.substring(0, base.length() - e.length()); break; }
        }
        return base + "." + ext;
    }

    /** 只接受 docx / xlsx，且解析出的文件必须落在报告目录内（防路径穿越）。 */
    private boolean isReportType(String type) { return "docx".equals(type) || "xlsx".equals(type); }

    private File reportFile(ScanTask task, String type) {
        String stored = "docx".equals(type) ? task.getReportDocx() : task.getReportXlsx();
        if (stored == null || stored.isBlank()) return null;
        try {
            Path root = Paths.get(paths.getReportDir()).toAbsolutePath().normalize();
            Path f = Paths.get(stored).toAbsolutePath().normalize();
            if (!f.startsWith(root) || !Files.isRegularFile(f)) return null;
            return f.toFile();
        } catch (Exception e) {
            return null;
        }
    }

    private static Long asLong(Object o) {
        if (o == null) return null;
        if (o instanceof Number n) return n.longValue();
        try { return Long.parseLong(String.valueOf(o).trim()); } catch (Exception e) { return null; }
    }

    private static String str(Object o) {
        if (o == null) return "";
        if (o instanceof String s) return s;
        if (o instanceof java.util.Collection<?> c) return join(c);      // 多选扫描类型 / 多个提交
        return String.valueOf(o);
    }

    /** 集合入参拼成逗号分隔（scan_type、shas 都支持数组形式）。 */
    private static String join(Object o) {
        if (o == null) return "";
        if (o instanceof java.util.Collection<?> c) {
            java.util.List<String> parts = new java.util.ArrayList<>();
            for (Object x : c) if (x != null && !String.valueOf(x).isBlank()) parts.add(String.valueOf(x).trim());
            return String.join(",", parts);
        }
        if (o instanceof String[] arr) return String.join(",", arr);
        return String.valueOf(o);
    }

    private static String safe(String s) { return s == null ? "" : s.replaceAll("[\\\\/:*?\"<>|]", "_"); }

    /** 来源展示名（add by ydlixd 20261210：仓库来源新增 SVN）。 */
    private static String sourceLabel(String sourceType) {
        if ("svn".equals(sourceType)) return "SVN仓库";
        if ("git".equals(sourceType)) return "Git仓库";
        return "压缩包";
    }
}
