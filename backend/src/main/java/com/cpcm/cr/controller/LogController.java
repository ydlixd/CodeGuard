package com.cpcm.cr.controller;

import com.cpcm.cr.common.Result;
import com.cpcm.cr.service.LogService;
import com.cpcm.cr.service.ModelLogService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * 日志管理（add by ydlixd 20261209）：系统日志（登录/退出）与操作日志（业务操作）查询。
 * 仅管理员可访问（见 PermissionInterceptor）。
 */
@RestController
@RequestMapping("/api/logs")
@RequiredArgsConstructor
public class LogController {

    private final LogService service;
    // add by ydlixd 20261209：模型日志（每次调用大模型的详细记录）
    private final ModelLogService modelLogService;

    @GetMapping("/system")
    public Result<?> system(@RequestParam(value = "page", defaultValue = "1") int page,
                            @RequestParam(value = "size", defaultValue = "20") int size,
                            @RequestParam(value = "action", required = false) String action,
                            @RequestParam(value = "keyword", required = false) String keyword,
                            @RequestParam(value = "from", required = false) String from,
                            @RequestParam(value = "to", required = false) String to) {
        return Result.ok(service.pageSystem(page, size, action, keyword, from, to));
    }

    @GetMapping("/operation")
    public Result<?> operation(@RequestParam(value = "page", defaultValue = "1") int page,
                               @RequestParam(value = "size", defaultValue = "20") int size,
                               @RequestParam(value = "module", required = false) String module,
                               @RequestParam(value = "keyword", required = false) String keyword,
                               @RequestParam(value = "from", required = false) String from,
                               @RequestParam(value = "to", required = false) String to) {
        return Result.ok(service.pageOperation(page, size, module, keyword, from, to));
    }

    @GetMapping("/modules")
    public Result<?> modules() {
        return Result.ok(Map.of("modules", service.modules()));
    }

    /** 模型日志：调用大模型的详细记录（add by ydlixd 20261209）。 */
    @GetMapping("/model")
    public Result<?> model(@RequestParam(value = "page", defaultValue = "1") int page,
                           @RequestParam(value = "size", defaultValue = "20") int size,
                           @RequestParam(value = "action", required = false) String action,
                           @RequestParam(value = "status", required = false) String status,
                           @RequestParam(value = "keyword", required = false) String keyword,
                           @RequestParam(value = "from", required = false) String from,
                           @RequestParam(value = "to", required = false) String to) {
        return Result.ok(modelLogService.page(page, size, action, status, keyword, from, to));
    }

    @GetMapping("/model/{id}")
    public Result<?> modelDetail(@PathVariable Long id) {
        return Result.ok(modelLogService.get(id));
    }
}
