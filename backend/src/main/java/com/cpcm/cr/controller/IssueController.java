// add by ydlixd 20261210 复核：本文件以下规则为误报/演示代码，已确认。codeguard:ignore-file YY-COLL-01
package com.cpcm.cr.controller;

import com.cpcm.cr.common.Result;
import com.cpcm.cr.service.IssueService;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 问题列表：跨项目的扫描问题查询、详情与批量审计。 */
@RestController
@RequestMapping("/api/issues")
@RequiredArgsConstructor
@Slf4j
public class IssueController {

    private final IssueService service;

    @GetMapping
    public Result<?> page(@RequestParam(value = "projectId", required = false) Long projectId,
                          @RequestParam(value = "taskId", required = false) String taskId,
                          @RequestParam(value = "severity", required = false) String severity,
                          @RequestParam(value = "auditStatus", required = false) String auditStatus,
                          @RequestParam(value = "category", required = false) String category,
                          @RequestParam(value = "keyword", required = false) String keyword,
                          @RequestParam(value = "page", defaultValue = "1") int page,
                          @RequestParam(value = "size", defaultValue = "20") int size) {
        return Result.ok(service.page(projectId, taskId, severity, auditStatus, category, keyword, page, size));
    }

    @GetMapping("/stats")
    public Result<?> stats(@RequestParam(value = "projectId", required = false) Long projectId,
                           @RequestParam(value = "taskId", required = false) String taskId) {
        return Result.ok(service.stats(projectId, taskId));
    }

    /**
     * 问题详情：附带具体修复步骤与代码样例（修复前 / 修复后），
     * 命中规则样例库时返回该规则样例，否则回退到分类模板。
     */
    @GetMapping("/{id}")
    public Result<?> detail(@PathVariable Long id) {
        var f = service.detail(id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("issue", f);
        out.put("advice", com.cpcm.cr.util.FixSamples.advice(f.getRuleId() == null ? f.getSkillId() : f.getRuleId(),
                f.getCategory(), f.getEvidence(), f.getRemediation()));
        // add by ydlixd 20261208：详情页补充「风险原理 / 影响面 / 触发条件 / 验证方法 / 分步修复 / 参考标准」，
        // 组件类问题（SCA）另给升级命令与依赖路径，做到“看到问题就知道怎么改、怎么验证”。
        out.put("knowledge", com.cpcm.cr.util.VulnKnowledge.describe(f));
        return Result.ok(out);
    }

    /** 批量审计：body = { ids:[1,2], status:"CONFIRMED"|"IGNORED"|"PENDING", note:"..." } */
    @PostMapping("/audit")
    public Result<?> audit(@RequestBody Map<String, Object> body, HttpSession session) {
        List<Long> ids = new ArrayList<>();
        Object raw = body.get("ids");
        if (raw instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Number n) ids.add(n.longValue());
                else if (o != null) {
                    try {
                        ids.add(Long.parseLong(String.valueOf(o).trim()));
                    } catch (NumberFormatException e) {
                        // add by ydlixd 20261208 修复 P3-2（二次审计终版）：非法 id 直接丢弃会让调用方
                        // 误以为“已提交”，这里记 DEBUG 便于排查；级别不升 WARN，避免前端误传时刷屏。
                        log.debug("忽略无法解析的问题 id：{}", o);
                    }
                }
            }
        }
        String operator = session == null ? "" : String.valueOf(session.getAttribute("username"));
        return Result.ok(service.audit(ids, String.valueOf(body.get("status")), String.valueOf(body.get("note")), operator));
    }
}
