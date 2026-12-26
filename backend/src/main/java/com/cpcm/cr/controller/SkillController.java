package com.cpcm.cr.controller;

import com.cpcm.cr.common.Result;
import com.cpcm.cr.service.SkillService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api/skills")
@RequiredArgsConstructor
public class SkillController {

    private final SkillService service;
    private final com.cpcm.cr.service.ScaAnalyzer scaAnalyzer;

    @GetMapping
    public Result<?> list() {
        return Result.ok(Map.of("skills", service.list()));
    }

    /** 诊断：当前扫描到的技能目录 */
    @GetMapping("/dirs")
    public Result<?> dirs() {
        return Result.ok(Map.of("dirs", service.skillsDirs()));
    }

    @GetMapping("/{id}/rules")
    public Result<?> rules(@PathVariable String id) {
        return Result.ok(Map.of("rules", service.rules(id)));
    }

    @PostMapping("/{id}/toggle")
    public Result<?> toggleSkill(@PathVariable String id, @RequestBody Map<String, Boolean> body) {
        service.toggleSkill(id, body.getOrDefault("enabled", true));
        return Result.ok();
    }

    @PostMapping("/rule/{id}/toggle")
    public Result<?> toggleRule(@PathVariable Long id, @RequestBody Map<String, Boolean> body) {
        service.toggleRule(id, body.getOrDefault("enabled", true));
        return Result.ok();
    }

    @PostMapping("/refresh")
    public Result<?> refresh() {
        service.refresh();
        scaAnalyzer.reload();
        return Result.ok(Map.of("message", "技能目录与组件漏洞库已重新加载"));
    }

    /** 组件漏洞库信息：条目数、生态分布、来源（内置基线 / 现场覆盖文件）。 */
    @GetMapping("/sca-db")
    public Result<?> scaDb() {
        return Result.ok(scaAnalyzer.dbInfo());
    }

    /** 停用/启用单条组件漏洞：body = { key: "npm|lodash|CVE-2021-23337", disabled: true } */
    @PostMapping("/sca-db/toggle")
    public Result<?> toggleScaEntry(@RequestBody Map<String, Object> body) {
        String key = String.valueOf(body.get("key"));
        boolean disabled = Boolean.TRUE.equals(body.get("disabled"));
        if (key.isBlank() || "null".equals(key)) {
            return Result.error("缺少条目标识");
        }
        return Result.ok(scaAnalyzer.setDisabled(key, disabled));
    }

    /** 重新加载组件漏洞库：离线替换 data/sca/vuln-db.json 后调用，无需重启、无需联网。 */
    @PostMapping("/sca-db/reload")
    public Result<?> reloadScaDb() {
        scaAnalyzer.reload();
        return Result.ok(scaAnalyzer.dbInfo());
    }
}
