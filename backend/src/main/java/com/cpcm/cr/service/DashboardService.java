package com.cpcm.cr.service;

import com.cpcm.cr.entity.ScanTask;
import com.cpcm.cr.mapper.DashboardMapper;
import com.cpcm.cr.mapper.ScanMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.*;

/**
 * 工作台数据聚合：所有扫描任务的整体情况，支持按项目 / 状态 / 来源 / 日期筛选。
 *
 * <p>同一份聚合结果既供大屏 JSON 使用，也供 PDF 导出渲染使用，保证两处数字一致。
 */
@Service
@RequiredArgsConstructor
public class DashboardService {

    private final ScanMapper scanMapper;
    private final DashboardMapper dashMapper;

    public Map<String, Object> summary(Long projectId, String status, String sourceType, String from, String to) {
        return summary(projectId, status, sourceType, from, to, null);
    }

    /**
     * 汇总统计。scanType 为逗号分隔的扫描类型（security / code / component），
     * 一个任务可能同时属于多个类型（如 "security,code"），按"包含即命中"过滤。
     */
    public Map<String, Object> summary(Long projectId, String status, String sourceType, String from, String to,
                                       String scanType) {
        // 扫描类型筛选：后端聚合查询与任务列表共用同一份条件，保证统计卡与图表口径一致
        List<String> scanTypes = new ArrayList<>();
        if (scanType != null && !scanType.isBlank()) {
            for (String s : scanType.split(",")) {
                // add by ydlixd 20261210 命名规范：原名 v 改为 scanTypeText（YY-NAME-02）
                String scanTypeText = s.trim();
                if (!scanTypeText.isEmpty() && !scanTypes.contains(scanTypeText)) scanTypes.add(scanTypeText);
            }
        }
        // 任务筛选下推到数据库（WHERE + 类型 LIKE 展开），避免把全部任务拉到内存再过滤
        List<ScanTask> tasks = scanMapper.listTasksFiltered(projectId, status, sourceType, from, to, scanTypes);

        int done = 0, failed = 0, running = 0, pending = 0;
        long findings = 0, high = 0, mid = 0, low = 0;
        long files = 0, lines = 0;
        Map<String, Integer> byDay = new TreeMap<>();
        Map<String, Integer> byDayFindings = new TreeMap<>();
        Map<String, long[]> byProject = new LinkedHashMap<>();
        Map<String, Integer> byStatus = new LinkedHashMap<>();
        Map<String, Integer> bySource = new LinkedHashMap<>();
        for (ScanTask t : tasks) {
            switch (String.valueOf(t.getStatus())) {
                case "DONE" -> done++;
                case "FAILED" -> failed++;
                case "RUNNING" -> running++;
                // add by ydlixd 20261209：暂停算进行中，终止算未完成（与工作台「进行中/失败」口径一致）
                case "PAUSED" -> running++;
                case "CANCELLED" -> failed++;
                default -> pending++;
            }
            findings += nz(t.getFindingCount());
            high += nz(t.getHighCount());
            mid += nz(t.getMidCount());
            low += nz(t.getLowCount());
            files += nz(t.getTotalFiles());
            lines += nz(t.getTotalLines());
            byStatus.merge(String.valueOf(t.getStatus()), 1, Integer::sum);
            bySource.merge(sourceLabel(t.getSourceType()), 1, Integer::sum);
            String day = t.getCreatedAt() == null ? "" : t.getCreatedAt().substring(0, Math.min(10, t.getCreatedAt().length()));
            if (!day.isEmpty()) {
                byDay.merge(day, 1, Integer::sum);
                byDayFindings.merge(day, (int) nz(t.getFindingCount()), Integer::sum);
            }
            String pname = t.getProjectLabel() == null || t.getProjectLabel().isBlank()
                    ? (t.getProjectName() == null ? "未归类" : t.getProjectName()) : t.getProjectLabel();
            long[] acc = byProject.computeIfAbsent(pname, k -> new long[3]);
            acc[0] += nz(t.getFindingCount());
            acc[1] += nz(t.getHighCount());
            acc[2]++;
        }

        // 最近 14 天补齐日期
        List<String> days = new ArrayList<>();
        List<Integer> dayTasks = new ArrayList<>();
        List<Integer> dayFindings = new ArrayList<>();
        LocalDate today = LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));
        for (int i = 13; i >= 0; i--) {
            // add by ydlixd 20261210 命名规范：原名 d 改为 dateText（YY-NAME-02）
            String dateText = today.minusDays(i).toString();
            days.add(dateText.substring(5));
            dayTasks.add(byDay.getOrDefault(dateText, 0));
            dayFindings.add(byDayFindings.getOrDefault(dateText, 0));
        }

        List<Map<String, Object>> projectRank = new ArrayList<>();
        byProject.entrySet().stream()
                .sorted((a, b) -> Long.compare(b.getValue()[0], a.getValue()[0]))
                .limit(8)
                .forEach(e -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("name", e.getKey());
                    m.put("findings", e.getValue()[0]);
                    m.put("high", e.getValue()[1]);
                    m.put("tasks", e.getValue()[2]);
                    projectRank.add(m);
                });

        List<Map<String, Object>> recent = new ArrayList<>();
        for (ScanTask t : tasks.subList(0, Math.min(10, tasks.size()))) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", t.getId());
            m.put("project", t.getProjectLabel() == null ? t.getProjectName() : t.getProjectLabel());
            // add by ydlixd 20261209：最近扫描任务增加仓库名称列
            m.put("repoName", t.getRepoName());
            m.put("source", sourceShort(t.getSourceType()));
            m.put("scanType", t.getScanType() == null || t.getScanType().isBlank() ? "code" : t.getScanType());
            m.put("branch", t.getGitBranch());
            m.put("shas", t.getGitShas());
            m.put("status", t.getStatus());
            m.put("runNo", t.getRunNo());
            m.put("findings", nz(t.getFindingCount()));
            m.put("high", nz(t.getHighCount()));
            m.put("createdAt", t.getCreatedAt());
            m.put("finishedAt", t.getFinishedAt());
            m.put("fixSessionId", t.getFixSessionId());
            m.put("fixStatus", t.getFixStatus());
            recent.add(m);
        }

        Map<String, Object> kpi = new LinkedHashMap<>();
        kpi.put("projects", dashMapper.projectCount());
        kpi.put("repos", dashMapper.repoCount());
        kpi.put("tasks", tasks.size());
        kpi.put("done", done);
        kpi.put("failed", failed);
        kpi.put("running", running + pending);
        kpi.put("findings", findings);
        kpi.put("high", high);
        kpi.put("mid", mid);
        kpi.put("low", low);
        kpi.put("files", files);
        kpi.put("lines", lines);
        kpi.put("fixSessions", dashMapper.fixSessionCount());
        kpi.put("autoFixed", dashMapper.autoFixedTotal());
        kpi.put("pushed", dashMapper.pushedCount());
        kpi.put("passRate", tasks.isEmpty() ? 0 : Math.round(1000.0 * done / tasks.size()) / 10.0);
        kpi.put("avgFindings", tasks.isEmpty() ? 0 : Math.round((double) findings / tasks.size()));
        // add by ydlixd 20261209：审计进度（工作台「已审计」卡片与穿透用）
        kpi.put("audited", dashMapper.auditedCount(projectId, status, sourceType, from, to, scanTypes));
        kpi.put("pendingAudit", dashMapper.pendingAuditCount(projectId, status, sourceType, from, to, scanTypes));

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("kpi", kpi);
        out.put("byStatus", byStatus);
        out.put("bySource", bySource);
        out.put("severity", severity(dashMapper.severityCounts(projectId, status, sourceType, from, to, scanTypes)));
        out.put("topRules", normalize(dashMapper.topRules(projectId, status, sourceType, from, to, scanTypes),
                new String[]{"ruleId", "title", "sev", "cnt"}));
        out.put("topCategories", normalize(dashMapper.topCategories(projectId, status, sourceType, from, to, scanTypes),
                new String[]{"category", "cnt"}));
        out.put("projectRank", projectRank);
        out.put("recent", recent);
        out.put("days", days);
        out.put("dayTasks", dayTasks);
        out.put("dayFindings", dayFindings);
        out.put("fixByStatus", normalize(dashMapper.fixByStatus(), new String[]{"status", "cnt"}));
        out.put("generatedAt", com.cpcm.cr.util.TimeUtil.now());
        out.put("filter", Map.of(
                "projectId", projectId == null ? "" : projectId,
                "status", status == null ? "" : status,
                "sourceType", sourceType == null ? "" : sourceType,
                "from", from == null ? "" : from,
                "to", to == null ? "" : to));
        return out;
    }

    private Map<String, Integer> severity(List<Map<String, Object>> rows) {
        Map<String, Integer> m = new LinkedHashMap<>();
        for (String k : new String[]{"高", "中", "低", "提示"}) m.put(k, 0);
        for (Map<String, Object> r : rows) {
            Object sev = ci(r, "sev");
            Object cnt = ci(r, "cnt");
            if (sev == null) continue;
            m.merge(String.valueOf(sev), cnt instanceof Number n ? n.intValue() : 0, Integer::sum);
        }
        return m;
    }

    /** H2 对未加引号的别名返回大写列名，这里统一按目标键名重建 Map。 */
    private static List<Map<String, Object>> normalize(List<Map<String, Object>> rows, String[] keys) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (rows == null) return out;
        for (Map<String, Object> r : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            for (String k : keys) m.put(k, ci(r, k));
            out.add(m);
        }
        return out;
    }

    /** 大小写不敏感取列值（兼容 H2 大写别名与 MySQL 原样别名）。 */
    private static Object ci(Map<String, Object> row, String key) {
        if (row == null) return null;
        if (row.containsKey(key)) return row.get(key);
        for (Map.Entry<String, Object> e : row.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(key)) return e.getValue();
        }
        return null;
    }

    private static long nz(Integer v) { return v == null ? 0 : v; }

    /** 来源展示名（add by ydlixd 20261210：新增 SVN 仓库来源）。 */
    private static String sourceLabel(String sourceType) {
        if ("svn".equals(sourceType)) return "SVN 仓库";
        if ("git".equals(sourceType)) return "Git 仓库";
        return "压缩包";
    }

    /** 来源短名（图表/表格列用）。 */
    private static String sourceShort(String sourceType) {
        if ("svn".equals(sourceType)) return "SVN";
        if ("git".equals(sourceType)) return "Git";
        return "压缩包";
    }
}
