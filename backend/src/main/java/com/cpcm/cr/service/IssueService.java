package com.cpcm.cr.service;

import com.cpcm.cr.common.BizException;
import com.cpcm.cr.entity.Finding;
import com.cpcm.cr.mapper.IssueMapper;
import com.cpcm.cr.util.TimeUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.*;

/** 问题列表：跨任务分页查询、详情与批量审计。 */
@Service
@RequiredArgsConstructor
@Slf4j
public class IssueService {

    private static final Set<String> STATUS = Set.of("PENDING", "CONFIRMED", "IGNORED");
    private static final Set<String> SEV = Set.of("高", "中", "低", "提示");

    private final IssueMapper mapper;

    public Map<String, Object> page(Long projectId, String taskId, String severity, String auditStatus,
                                    String category, String keyword, int page, int size) {
        // add by ydlixd 20261210 命名规范：原名 p 改为 pageNo（YY-NAME-02）
        int pageNo = Math.max(1, page);
        // add by ydlixd 20261210 命名规范：原名 s 改为 pageSize（YY-NAME-02）
        int pageSize = size <= 0 ? 20 : Math.min(size, 200);
        String kw = keyword == null || keyword.isBlank() ? null : "%" + keyword.trim().toLowerCase(Locale.ROOT) + "%";
        String sev = severity != null && SEV.contains(severity) ? severity : (severity == null || severity.isBlank() ? null : null);
        // add by ydlixd 20261209：工作台穿透用 audited（非待审计）/ pending（待审计）两种聚合口径，
        // 原先白名单只认 CONFIRMED/IGNORED/PENDING，这两个值会被静默置空导致"筛选无效"。
        String st = null;
        if (auditStatus != null && !auditStatus.isBlank()) {
            // add by ydlixd 20261210 命名规范：原名 v 改为 statusText（YY-NAME-02）
            String statusText = auditStatus.trim();
            if ("audited".equalsIgnoreCase(statusText)) st = "audited";
            else if ("pending".equalsIgnoreCase(statusText)) st = "pending";
            else if (STATUS.contains(statusText)) st = statusText;
        }
        String cat = category == null || category.isBlank() ? null : category.trim();
        List<Finding> rows = mapper.page(projectId, taskId, sev, st, cat, keyword, kw, pageSize, (pageNo - 1) * pageSize);
        int total = mapper.count(projectId, taskId, sev, st, cat, keyword, kw);
        // 列表 SQL 只取展示列，大字段（证据/描述/依据/整改建议）由详情接口返回，
        // 此处保留一次兜底置空：即便后续有人往列表 SQL 里加回大字段，也不会把内容带到列表响应里
        for (Finding f : rows) {
            f.setEvidence(null);
            f.setSnippet(null);
            f.setDescription(null);
            f.setBasis(null);
            f.setRemediation(null);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", total);
        out.put("page", pageNo);
        out.put("size", pageSize);
        out.put("items", rows);
        return out;
    }

    public Finding detail(Long id) {
        Finding f = mapper.get(id);
        if (f == null) throw new BizException("问题不存在或已被删除");
        return f;
    }

    /** 统计：按级别 × 审计状态汇总，并给出总览。 */
    public Map<String, Object> stats(Long projectId, String taskId) {
        List<Map<String, Object>> rows = mapper.stats(projectId, taskId);
        Map<String, Integer> byStatus = new LinkedHashMap<>();
        for (String k : STATUS) byStatus.put(k, 0);
        Map<String, Integer> bySeverity = new LinkedHashMap<>();
        for (String k : new String[]{"高", "中", "低", "提示"}) bySeverity.put(k, 0);
        int total = 0;
        for (Map<String, Object> r : rows) {
            int cnt = num(r, "cnt");
            String st = text(r, "st");
            String sev = text(r, "sev");
            total += cnt;
            byStatus.merge(st.isEmpty() ? "PENDING" : st, cnt, Integer::sum);
            if (!sev.isEmpty()) bySeverity.merge(sev, cnt, Integer::sum);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", total);
        out.put("byStatus", byStatus);
        out.put("bySeverity", bySeverity);
        out.put("byTask", mapper.byTask(projectId));
        // add by ydlixd 20261208：类别清单（问题列表的类别下拉数据源）
        java.util.List<Map<String, Object>> cats = new java.util.ArrayList<>();
        for (Map<String, Object> r : mapper.listCategories(projectId, taskId)) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("category", text(r, "category"));
            m.put("count", num(r, "cnt"));
            cats.add(m);
        }
        out.put("categories", cats);
        return out;
    }

    /** 批量审计：把选中的问题标记为已确认 / 已忽略 / 待审计。 */
    public Map<String, Object> audit(List<Long> ids, String status, String note, String operator) {
        if (ids == null || ids.isEmpty()) throw new BizException("请先选择要审计的问题");
        String st = status == null ? "" : status.trim().toUpperCase(Locale.ROOT);
        if (!STATUS.contains(st)) throw new BizException("审计状态不合法");
        if (ids.size() > 500) throw new BizException("单次最多批量审计 500 条");
        String at = TimeUtil.now();
        int ok = 0;
        List<Long> failed = new ArrayList<>();
        for (Long id : ids) {
            if (id == null) continue;
            try {
                // add by ydlixd 20261208 修复 P1-4（二次审计终版）：原实现把逐条写库的异常完全吞掉，
                // 调用方只看到 updated 变少，无法知道“哪些没写进去、为什么”，审计留痕可能静默缺失。
                // 现在按「影响行数为 0」或「抛异常」两种失败都收集，循环后统一告警并回传失败明细。
                // add by ydlixd 20261210 乐观锁：先读版本再写；0 行说明这条问题期间被别处改过
                // （如 AI 复审回写 / 另一位审计人），重读版本重试一次；仍失败只计入失败并统一 WARN，
                // 不抛错、不中断整批审计（审计回写属后台幂等路径）。
                Integer version = mapper.currentVersion(id);
                // add by ydlixd 20261210 命名规范：原名 n 改为 updatedCount（YY-NAME-02）
                int updatedCount = version == null ? 0 : mapper.audit(id, st, operator, at, note == null ? "" : note, version);
                if (updatedCount == 0) {
                    Integer retry = mapper.currentVersion(id);
                    if (retry != null) updatedCount = mapper.audit(id, st, operator, at, note == null ? "" : note, retry);
                }
                if (updatedCount <= 0) failed.add(id);
                else ok += updatedCount;
            } catch (Exception e) {
                failed.add(id);
            }
        }
        if (!failed.isEmpty()) {
            log.warn("批量审计部分失败：目标状态={}，失败 {} 条（样例 id={}），请稍后重试这些条目",
                    st, failed.size(), failed.subList(0, Math.min(5, failed.size())));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("updated", ok);
        out.put("failed", failed.size());
        out.put("failedIds", failed.subList(0, Math.min(20, failed.size())));
        out.put("status", st);
        return out;
    }

    private static int num(Map<String, Object> m, String key) {
        // add by ydlixd 20261210 命名规范：原名 v 改为 cellValue（YY-NAME-02）
        Object cellValue = pick(m, key);
        return cellValue instanceof Number n ? n.intValue() : 0;
    }

    private static String text(Map<String, Object> m, String key) {
        // add by ydlixd 20261210 命名规范：原名 v 改为 cellValue（YY-NAME-02）
        Object cellValue = pick(m, key);
        return cellValue == null ? "" : String.valueOf(cellValue);
    }

    /** H2 会返回大写别名，这里做大小写无关取值。 */
    private static Object pick(Map<String, Object> m, String key) {
        for (Map.Entry<String, Object> e : m.entrySet()) {
            if (e.getKey().equalsIgnoreCase(key)) return e.getValue();
        }
        return null;
    }
}
