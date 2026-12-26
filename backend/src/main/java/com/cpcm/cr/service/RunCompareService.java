package com.cpcm.cr.service;

import com.cpcm.cr.common.BizException;
import com.cpcm.cr.entity.Finding;
import com.cpcm.cr.entity.ScanTask;
import com.cpcm.cr.mapper.ScanMapper;
import com.cpcm.cr.util.PathRules;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * 多次扫描结果对比。
 *
 * <p>用于"改完再扫一次看有没有真的修好"：按 {@code 技能 + 规则 + 文件} 生成问题指纹，
 * 两次扫描之间对比出三类结果——
 * <ul>
 *   <li><b>新增</b>：本次才出现（改出来的新问题）；</li>
 *   <li><b>已修复</b>：上次有、本次没有；</li>
 *   <li><b>仍存在</b>：两次都有（可看出级别是否变化）。</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class RunCompareService {

    // add by ydlixd 20261210 命名规范：原名 MAX_ITEMS_VALUE 改为 maxCompareItems（YY-NAME-02）
    private static final int maxCompareItems = 3000;

    private final ScanMapper mapper;

    public Map<String, Object> compare(String baseId, String targetId) {
        if (baseId == null || baseId.isBlank() || targetId == null || targetId.isBlank()) {
            throw new BizException("请选择要对比的两次扫描");
        }
        if (baseId.equals(targetId)) throw new BizException("请选择两次不同的扫描");
        ScanTask base = mapper.getTask(baseId);
        ScanTask target = mapper.getTask(targetId);
        if (base == null || target == null) throw new BizException("任务不存在");

        Map<String, Finding> baseMap = index(mapper.listFindings(baseId));
        Map<String, Finding> targetMap = index(mapper.listFindings(targetId));

        List<Map<String, Object>> added = new ArrayList<>();
        List<Map<String, Object>> fixed = new ArrayList<>();
        List<Map<String, Object>> same = new ArrayList<>();
        int addedHigh = 0, fixedHigh = 0;

        for (Map.Entry<String, Finding> e : targetMap.entrySet()) {
            Finding now = e.getValue();
            Finding before = baseMap.get(e.getKey());
            if (before == null) {
                if ("高".equals(now.getSeverity())) addedHigh++;
                addItem(added, "新增", before, now);
            } else {
                addItem(same, "仍存在", before, now);
            }
        }
        for (Map.Entry<String, Finding> e : baseMap.entrySet()) {
            Finding before = e.getValue();
            if (!targetMap.containsKey(e.getKey())) {
                if ("高".equals(before.getSeverity())) fixedHigh++;
                addItem(fixed, "已修复", before, null);
            }
        }

        List<Map<String, Object>> items = new ArrayList<>();
        items.addAll(trim(added));
        int room = maxCompareItems - items.size();
        if (room > 0) items.addAll(trim(fixed).subList(0, Math.min(room, fixed.size())));
        room = maxCompareItems - items.size();
        if (room > 0) items.addAll(trim(same).subList(0, Math.min(room, same.size())));

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("baseTotal", baseMap.size());
        summary.put("targetTotal", targetMap.size());
        summary.put("added", added.size());
        summary.put("fixed", fixed.size());
        summary.put("same", same.size());
        summary.put("addedHigh", addedHigh);
        summary.put("fixedHigh", fixedHigh);
        summary.put("delta", targetMap.size() - baseMap.size());
        summary.put("addedBySeverity", severityCount(added));
        summary.put("fixedBySeverity", severityCount(fixed));
        summary.put("baseBySeverity", severityCount(baseMap.values()));
        summary.put("targetBySeverity", severityCount(targetMap.values()));
        summary.put("truncated", added.size() + fixed.size() + same.size() > items.size());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("base", brief(base));
        out.put("target", brief(target));
        out.put("summary", summary);
        out.put("items", items);
        return out;
    }

    /** 同一项目最近两次已完成扫描（供界面"默认对比"）。 */
    public Map<String, Object> latestPair(Long projectId) {
        List<ScanTask> tasks = mapper.listTasks(projectId);
        List<ScanTask> done = new ArrayList<>();
        for (ScanTask t : tasks) if ("DONE".equals(t.getStatus())) done.add(t);
        Map<String, Object> out = new LinkedHashMap<>();
        // tasks 已按创建时间倒序：[0] 最新，[1] 上一次
        if (done.size() >= 2) {
            out.put("base", brief(done.get(1)));
            out.put("target", brief(done.get(0)));
        } else if (done.size() == 1) {
            out.put("target", brief(done.get(0)));
        }
        return out;
    }

    private Map<String, Finding> index(List<Finding> findings) {
        Map<String, Finding> m = new LinkedHashMap<>();
        for (Finding f : findings) {
            String key = s(f.getSkillId()) + "|" + s(f.getRuleId()) + "|" + PathRules.displayPath(f.getFilePath());
            m.putIfAbsent(key, f);
        }
        return m;
    }

    private void addItem(List<Map<String, Object>> out, String status, Finding before, Finding now) {
        Finding f = now != null ? now : before;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("status", status);
        m.put("ruleId", s(f.getRuleId()));
        m.put("skillId", s(f.getSkillId()));
        m.put("title", s(f.getTitle()));
        m.put("category", s(f.getCategory()));
        m.put("side", s(f.getSide()));
        m.put("filePath", PathRules.displayPath(f.getFilePath()));
        m.put("lineNo", f.getLineNo());
        m.put("severityBefore", before == null ? "" : s(before.getSeverity()));
        m.put("severityNow", now == null ? "" : s(now.getSeverity()));
        m.put("changed", before != null && now != null && !s(before.getSeverity()).equals(s(now.getSeverity())));
        out.add(m);
    }

    private List<Map<String, Object>> trim(List<Map<String, Object>> list) {
        return list.size() <= maxCompareItems ? list : list.subList(0, maxCompareItems);
    }

    private Map<String, Integer> severityCount(Collection<Finding> fs) {
        Map<String, Integer> m = new LinkedHashMap<>();
        for (String k : new String[]{"高", "中", "低", "提示"}) m.put(k, 0);
        for (Finding f : fs) m.merge(s(f.getSeverity()), 1, Integer::sum);
        return m;
    }

    private Map<String, Integer> severityCount(List<Map<String, Object>> items) {
        Map<String, Integer> m = new LinkedHashMap<>();
        for (String k : new String[]{"高", "中", "低", "提示"}) m.put(k, 0);
        for (Map<String, Object> it : items) {
            String sev = String.valueOf(it.get("severityNow"));
            if (sev.isEmpty()) sev = String.valueOf(it.get("severityBefore"));
            m.merge(sev, 1, Integer::sum);
        }
        return m;
    }

    private Map<String, Object> brief(ScanTask t) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", t.getId());
        m.put("projectId", t.getProjectId());
        m.put("projectName", t.getProjectName());
        m.put("runNo", t.getRunNo());
        m.put("sourceType", t.getSourceType());
        m.put("status", t.getStatus());
        m.put("createdAt", t.getCreatedAt());
        m.put("findingCount", t.getFindingCount());
        m.put("highCount", t.getHighCount());
        m.put("midCount", t.getMidCount());
        m.put("lowCount", t.getLowCount());
        return m;
    }

    private static String s(String v) { return v == null ? "" : v; }
}
