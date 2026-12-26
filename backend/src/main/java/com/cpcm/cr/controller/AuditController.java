package com.cpcm.cr.controller;

import com.cpcm.cr.common.Result;
import com.cpcm.cr.entity.AuditChange;
import com.cpcm.cr.entity.AuditSession;
import com.cpcm.cr.entity.AuditStep;
import com.cpcm.cr.service.AuditService;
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

import java.io.File;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 报告审计（add by ydlixd 20261210）。
 *
 * <p>仅联网模式：大模型解析扫描报告出具修复方案 → 按方案生成暂存态源码修改 → 人工逐项/批量审计
 * → 合并到源码工程 / 一键推送仓库。权限：查看 task:view；生成方案与修复 fix:apply；
 * 人工审计、撤回与推送 fix:review。
 */
@Slf4j
@RestController
@RequestMapping("/api/audit")
@RequiredArgsConstructor
public class AuditController {

    private final AuditService service;
    // add by ydlixd 20261210：修复报告生成与下载写操作日志
    private final LogService logService;

    /** 会话列表（按项目筛选）。 */
    @GetMapping("/sessions")
    public Result<?> sessions(@RequestParam(value = "projectId", required = false) Long projectId) {
        return Result.ok(service.list(projectId));
    }

    /** 针对已完成扫描任务发起报告审计（异步调用大模型，界面轮询 detail 查看步骤）。 */
    @PostMapping("/start")
    public Result<?> start(@RequestBody Map<String, Object> body, HttpSession session) {
        String taskId = str(body.get("task_id"));
        if (taskId.isBlank()) return Result.error("请选择要审计的扫描任务");
        AuditSession s = service.start(taskId, operator(session));
        return Result.ok(s);
    }

    /** 会话详情：会话 + 执行步骤 + 逐文件修改 + 任务/仓库信息。 */
    @GetMapping("/{id}")
    public Result<?> detail(@PathVariable String id) {
        return Result.ok(service.detail(id));
    }

    /** 执行步骤（前端轮询展示大模型详细执行过程）。 */
    @GetMapping("/{id}/steps")
    public Result<?> steps(@PathVariable String id) {
        Map<String, Object> out = new LinkedHashMap<>();
        AuditSession s = service.get(id);
        List<AuditStep> steps = service.steps(id);
        out.put("status", s == null ? "" : s.getStatus());
        out.put("message", s == null ? "" : s.getMessage());
        out.put("steps", steps);
        return Result.ok(out);
    }

    /** 按修复方案生成暂存态源码修改（仓库任务：按仓库地址/分支重新拉取）。 */
    @PostMapping("/{id}/fix")
    public Result<?> fix(@PathVariable String id, HttpSession session) {
        return Result.ok(service.applyFix(id, operator(session)));
    }

    /** 压缩包任务：重新上传源码后生成暂存态修改。 */
    @PostMapping(value = "/{id}/fix/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Result<?> fixUpload(@PathVariable String id, @RequestParam("file") MultipartFile file,
                               HttpSession session) throws Exception {
        return Result.ok(service.applyFixWithUpload(id, file, operator(session)));
    }

    /** 人工审计：支持单个与批量；approved=true 通过，false 驳回（驳回会恢复原文件）。 */
    @PostMapping("/{id}/review")
    public Result<?> review(@PathVariable String id, @RequestBody Map<String, Object> body, HttpSession session) {
        List<Long> ids = new ArrayList<>();
        Object raw = body.get("changeIds");
        if (raw instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Number n) ids.add(n.longValue());
                else if (o != null) {
                    // add by ydlixd 20261210 修复 EXC-01：原来 catch 体为空（静默吞异常），非法 id 被悄悄丢弃，
                    // 调用方会误以为「全部已提交」。新行为：DEBUG 记录被忽略的输入，仍按丢弃处理（不改变批量语义）。
                    try {
                        ids.add(Long.parseLong(String.valueOf(o).trim()));
                    } catch (NumberFormatException e) {
                        log.debug("忽略无法解析的审计项 id：{}", o);
                    }
                }
            }
        }
        boolean approved = !Boolean.FALSE.equals(body.get("approved"));
        String comment = str(body.get("comment"));
        return Result.ok(service.review(id, ids.isEmpty() ? null : ids, approved, comment, operator(session)));
    }

    /** 撤回一项暂存修改（恢复原文件）。 */
    @PostMapping("/{id}/revert")
    public Result<?> revert(@PathVariable String id, @RequestBody Map<String, Object> body, HttpSession session) {
        Long changeId = asLong(body.get("changeId"));
        if (changeId == null) return Result.error("请指定要撤回的修改");
        AuditChange c = service.revert(id, changeId, operator(session));
        return Result.ok(c);
    }

    /** 合并已通过的修改到源码工作区（不推送）。 */
    @PostMapping("/{id}/merge")
    public Result<?> merge(@PathVariable String id, HttpSession session) {
        return Result.ok(service.merge(id, operator(session)));
    }

    /** 一键推送仓库（仅 Git 仓库任务，且已合并通过项）。 */
    @PostMapping("/{id}/push")
    public Result<?> push(@PathVariable String id, HttpSession session) {
        return Result.ok(service.push(id, operator(session)));
    }

    /** 下载合并后的源码包（排除 .git/.svn）。 */
    @GetMapping("/{id}/download")
    public void download(@PathVariable String id, HttpServletRequest req, HttpServletResponse resp) throws Exception {
        File f = service.download(id);
        resp.setContentType("application/zip");
        String name = "codeguard-audit-" + id + ".zip";
        resp.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''"
                + URLEncoder.encode(name, StandardCharsets.UTF_8));
        Files.copy(f.toPath(), resp.getOutputStream());
    }

    // ------------------------------------------------------------------
    // 最终修复报告（add by ydlixd 20261210）
    // ------------------------------------------------------------------

    /** 重新生成最终修复报告（Word，装了 LibreOffice 时同时生成 PDF）。 */
    @PostMapping("/{id}/report/rebuild")
    public Result<?> rebuildReport(@PathVariable String id, HttpServletRequest req) {
        AuditSession s = service.generateReport(id);
        logService.operation(req, "报告审计", "重新生成修复报告", id, true, "最终修复报告已重新生成");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", s.getStatus());
        out.put("reportAt", s.getReportAt());
        out.put("hasPdf", s.getReportPdf() != null && !s.getReportPdf().isBlank());
        return Result.ok(out);
    }

    /** 下载最终修复报告：type = docx（默认）/ pdf。 */
    @GetMapping("/{id}/report")
    public void report(@PathVariable String id,
                       @RequestParam(value = "type", defaultValue = "docx") String type,
                       HttpServletRequest req, HttpServletResponse resp) throws Exception {
        File f = service.reportFile(id, type);
        boolean pdf = "pdf".equalsIgnoreCase(type);
        resp.setContentType(pdf ? "application/pdf"
                : "application/vnd.openxmlformats-officedocument.wordprocessingml.document");
        String name = "修复报告-" + id + (pdf ? ".pdf" : ".docx");
        resp.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''"
                + URLEncoder.encode(name, StandardCharsets.UTF_8));
        logService.operation(req, "报告审计", "下载修复报告", id, true,
                "类型=" + (pdf ? "PDF" : "Word"));
        Files.copy(f.toPath(), resp.getOutputStream());
    }

    private static String operator(HttpSession session) {
        // add by ydlixd 20261210 命名规范：原名 u 改为 sessionUser（YY-NAME-02）
        Object sessionUser = session == null ? null : session.getAttribute("username");
        return sessionUser == null ? "admin" : String.valueOf(sessionUser);
    }

    private static Long asLong(Object o) {
        if (o == null) return null;
        if (o instanceof Number n) return n.longValue();
        try { return Long.parseLong(String.valueOf(o).trim()); } catch (Exception e) { return null; }
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }
}
