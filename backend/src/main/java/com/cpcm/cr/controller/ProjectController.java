package com.cpcm.cr.controller;

import com.cpcm.cr.common.Result;
import com.cpcm.cr.service.ProjectService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** 项目管理：维护项目基本信息（仓库接入与扫描任务都归属到项目）。 */
@RestController
@RequestMapping("/api/projects")
@RequiredArgsConstructor
public class ProjectController {

    private final ProjectService service;

    @GetMapping
    public Result<?> list() { return Result.ok(service.list()); }

    @GetMapping("/{id}")
    public Result<?> get(@PathVariable Long id) { return Result.ok(service.get(id)); }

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
