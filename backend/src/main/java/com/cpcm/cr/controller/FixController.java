package com.cpcm.cr.controller;

import com.cpcm.cr.common.Result;
import com.cpcm.cr.entity.FixSession;
import com.cpcm.cr.service.FixService;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.*;

import java.io.File;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 自动修复 / 复核 / 复扫 / 推送 接口。
 *
 * <p>修复与复扫是重操作，均返回会话/任务编号后在后台异步执行，页面轮询详情即可看到过程。
 */
@RestController
@RequestMapping("/api/fix")
@RequiredArgsConstructor
public class FixController {

    private final FixService fixService;

    /** 发起修复（若已有进行中的会话则直接返回该会话，不重复执行）。 */
    @PostMapping("/tasks/{taskId}")
    public Result<?> start(@PathVariable String taskId, HttpSession session) {
        FixSession exist = fixService.latestByTask(taskId);
        if (exist != null && java.util.Set.of("RUNNING", "READY", "REVIEWED", "RESCANNING", "RESCANNED")
                .contains(exist.getStatus())) {
            return Result.ok(Map.of("session_id", exist.getId(), "status", exist.getStatus(),
                    "message", "该任务已有进行中的修复会话，已打开"));
        }
        FixSession s = fixService.start(taskId, operatorName(session));
        fixService.run(s.getId());
        return Result.ok(Map.of("session_id", s.getId(), "status", s.getStatus(), "message", "修复任务已创建"));
    }

    @GetMapping
    public Result<?> list(@RequestParam(value = "projectId", required = false) Long projectId) {
        return Result.ok(fixService.list(projectId));
    }

    @GetMapping("/by-task/{taskId}")
    public Result<?> byTask(@PathVariable String taskId) {
        return Result.ok(fixService.latestByTask(taskId));
    }

    @GetMapping("/{id}")
    public Result<?> detail(@PathVariable String id) {
        return Result.ok(fixService.detail(id));
    }

    @GetMapping("/{id}/diff")
    public Result<?> diff(@PathVariable String id, @RequestParam("path") String path) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("path", path);
        m.put("diff", fixService.diffOf(id, path));
        return Result.ok(m);
    }

    @GetMapping("/{id}/file")
    public Result<?> file(@PathVariable String id, @RequestParam("path") String path,
                          @RequestParam(value = "side", defaultValue = "after") String side) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("path", path);
        m.put("side", side);
        m.put("content", fixService.fileContent(id, path, side));
        return Result.ok(m);
    }

    /** 复核：approved=true 通过后可发起复扫；false 驳回，可重新发起修复。 */
    @PostMapping("/{id}/review")
    public Result<?> review(@PathVariable String id, @RequestBody(required = false) Map<String, Object> body,
                            HttpSession session) {
        boolean approved = body == null || !Boolean.FALSE.equals(body.get("approved"));
        boolean overrideSelf = body != null && Boolean.TRUE.equals(body.get("overrideSelfReview"));
        String comment = body == null || body.get("comment") == null ? "" : String.valueOf(body.get("comment"));
        fixService.review(id, approved, comment, operatorName(session), overrideSelf);
        return Result.ok(Map.of("approved", approved));
    }

    /** 复扫：把修复后的代码打包成新任务重新扫描，与原任务形成第 N 次对比。 */
    @PostMapping("/{id}/rescan")
    public Result<?> rescan(@PathVariable String id) {
        FixSession s = fixService.rescan(id);
        return Result.ok(Map.of("session_id", s.getId(), "rescan_task_id", s.getRescanTaskId(),
                "message", "已发起复扫"));
    }

    /** 推送：复扫通过后把修复提交并推送到对应 Git 仓库（压缩包任务请改用下载）。 */
    @PostMapping("/{id}/push")
    public Result<?> push(@PathVariable String id) {
        FixSession s = fixService.push(id);
        return Result.ok(Map.of("status", s.getStatus(), "push_status", s.getPushStatus(),
                "message", s.getPushMessage()));
    }

    /** 下载修复后的代码包（压缩包扫描的"自行下载最新代码"，Git 任务也可先取走核对）。 */
    @GetMapping("/{id}/download")
    public void download(@PathVariable String id, HttpServletResponse resp) throws Exception {
        FixSession s = fixService.get(id);
        File f = fixService.download(id);
        resp.setContentType("application/zip");
        String name = "codeguard-fixed-" + id + ".zip";
        resp.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''"
                + URLEncoder.encode(name, StandardCharsets.UTF_8));
        Files.copy(f.toPath(), resp.getOutputStream());
    }

    /** 当前登录用户（用于修复注释里的 add by 与"复核人不能是发起人"校验）。 */
    private String operatorName(HttpSession session) {
        Object user = session == null ? null : session.getAttribute("username");
        return user == null ? "unknown" : String.valueOf(user);
    }

    /** 修复过程事件（页面时间线）。 */
    @GetMapping("/{id}/events")
    public Result<?> events(@PathVariable String id) {
        return Result.ok(fixService.events(id));
    }
}
