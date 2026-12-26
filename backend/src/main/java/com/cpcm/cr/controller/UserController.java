package com.cpcm.cr.controller;

import com.cpcm.cr.common.Result;
import com.cpcm.cr.service.UserService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** 用户管理与权限分配（仅管理员可访问，由 PermissionInterceptor 保证） */
@RestController
@RequestMapping("/api/users")
@RequiredArgsConstructor
public class UserController {

    private final UserService service;

    @GetMapping
    public Result<?> list() { return Result.ok(service.list()); }

    @GetMapping("/catalog")
    public Result<?> catalog() { return Result.ok(service.catalog()); }

    @PostMapping
    public Result<?> create(@RequestBody Map<String, Object> body) {
        service.create(body);
        return Result.ok();
    }

    @PutMapping("/{id}")
    public Result<?> update(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        service.update(id, body);
        return Result.ok();
    }

    @PostMapping("/{id}/toggle")
    public Result<?> toggle(@PathVariable Long id, @RequestBody Map<String, Boolean> body) {
        service.toggle(id, body.getOrDefault("enabled", true));
        return Result.ok();
    }

    @PostMapping("/{id}/password")
    public Result<?> resetPassword(@PathVariable Long id, @RequestBody Map<String, String> body) {
        service.resetPassword(id, body.get("password"));
        return Result.ok();
    }

    @DeleteMapping("/{id}")
    public Result<?> delete(@PathVariable Long id) {
        service.delete(id);
        return Result.ok();
    }
}
