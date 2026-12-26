package com.cpcm.cr.controller;

import com.cpcm.cr.common.Result;
import com.cpcm.cr.service.ScanConfigService;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** 扫描配置：按项目维护文件包含 / 排除规则。 */
@RestController
@RequestMapping("/api/scan-config")
@RequiredArgsConstructor
public class ScanConfigController {

    private final ScanConfigService service;

    @GetMapping
    public Result<?> list() { return Result.ok(service.list()); }

    @GetMapping("/{projectId}")
    public Result<?> get(@PathVariable Long projectId) { return Result.ok(service.get(projectId)); }

    @PutMapping("/{projectId}")
    public Result<?> save(@PathVariable Long projectId, @RequestBody Map<String, Object> body, HttpSession session) {
        String operator = session == null ? "" : String.valueOf(session.getAttribute("username"));
        return Result.ok(service.save(projectId, body, operator));
    }

    @DeleteMapping("/{projectId}")
    public Result<?> delete(@PathVariable Long projectId) {
        service.delete(projectId);
        return Result.ok(Map.of("message", "已删除该项目的扫描配置"));
    }
}
