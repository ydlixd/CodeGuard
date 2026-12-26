package com.cpcm.cr.controller;

import com.cpcm.cr.common.Result;
import com.cpcm.cr.service.ModelConfigService;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 大模型配置（add by ydlixd 20261209）。
 *
 * <p>配置维护仅管理员；{@code /status} 供所有登录用户读取，用于右上角展示联网 / 离线模式。
 */
@RestController
@RequestMapping("/api/model")
@RequiredArgsConstructor
public class ModelConfigController {

    private final ModelConfigService service;

    @GetMapping("/config")
    public Result<?> config() {
        return Result.ok(service.publicView());
    }

    @PostMapping("/config")
    public Result<?> save(@RequestBody Map<String, Object> body, HttpSession session) {
        // add by ydlixd 20261210 命名规范：原名 u 改为 sessionUser（YY-NAME-02）
        Object sessionUser = session == null ? null : session.getAttribute("username");
        if (sessionUser != null) body.put("updatedBy", String.valueOf(sessionUser));
        service.save(body);
        return Result.ok(service.publicView());
    }

    /** 测试连接：使用表单当前值（可不先保存），不修改已保存配置。 */
    @PostMapping("/test")
    public Result<?> test(@RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(service.test(body));
    }

    /** add by ydlixd 20261209：清空模型配置，恢复纯离线运行。 */
    @DeleteMapping("/config")
    public Result<?> clear(HttpSession session) {
        // add by ydlixd 20261210 命名规范：原名 u 改为 sessionUser（YY-NAME-02）
        Object sessionUser = session == null ? null : session.getAttribute("username");
        service.clear(sessionUser == null ? "admin" : String.valueOf(sessionUser));
        return Result.ok(service.publicView());
    }

    /** 联网状态：登录后由前端轮询/登录时读取，用于顶部模式标识。 */
    @GetMapping("/status")
    public Result<?> status() {
        ModelConfigService.Detection d = service.detect();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("online", d.online());
        out.put("mode", d.online() ? "online" : "offline");
        out.put("modeText", d.online() ? "联网模式" : "离线模式");
        out.put("reason", d.reason());
        out.put("model", d.model());
        out.put("baseUrl", d.baseUrl());
        out.put("checkedAt", d.checkedAt());
        return Result.ok(out);
    }
}
