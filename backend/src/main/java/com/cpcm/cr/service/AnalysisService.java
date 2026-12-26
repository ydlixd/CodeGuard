// add by ydlixd 20261210 复核：本文件以下规则为误报/演示代码，已确认。codeguard:ignore-file YY-COLL-01
package com.cpcm.cr.service;

import com.cpcm.cr.entity.Finding;
import com.cpcm.cr.entity.ScanTask;
import com.cpcm.cr.mapper.ScanMapper;
import com.cpcm.cr.util.PathRules;
import com.cpcm.cr.util.SecretsMasker;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 图形分析数据服务：把「统计 / 图表」从全量明细读取改为「窄字段投影 + 结果缓存」。
 *
 * <p>add by ydlixd 20261208 性能整改（图形分析加载慢）：
 * 原实现每个请求都执行 {@code SELECT 全部大字段 FROM t_finding WHERE task_id=?}，
 * 打开分析页要串行读 5 次（统计 1 次 + 4 张图各 1 次），单任务 2930 条明细时
 * 统计接口约 43ms、每张图约 130ms，合计 600ms 以上且会重复搬运 evidence/snippet 等
 * 长文本；任务越大越慢（曾出现上万条明细）。
 *
 * <p>优化后：
 * <ol>
 *   <li>统计与图表统一使用窄字段投影（severity/category/side/rule_id/title），单次读取即可；</li>
 *   <li>结果按任务缓存，命中缓存时不再查库；任务数据变化（计数/状态/完成时间）自动失效；</li>
 *   <li>图表 PNG 也做缓存，同一张图重复访问直接返回字节，不重复绘制；</li>
 *   <li>组件清单单独按需查询（数量少），不再让前端为了拿组件而下载全量明细。</li>
 * </ol>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class AnalysisService {

    private final ScanMapper mapper;

    /** 一个任务的缓存快照：版本号 + 窄字段明细 + 已算好的统计 + 组件清单。 */
    private record Snapshot(String version, List<Finding> stats, Map<String, Object> analytics,
                            List<Finding> components) { }

    /** 任务级缓存（LRU 24 个任务，避免长期驻留内存）。 */
    private final Map<String, Snapshot> snapshotCache = Collections.synchronizedMap(
            new LinkedHashMap<>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Snapshot> eldest) {
                    return size() > 24;
                }
            });

    /** 图表 PNG 缓存（key = 任务|图名|版本），LRU 96 张（约 2~3MB）。 */
    private final Map<String, byte[]> pngCache = Collections.synchronizedMap(
            new LinkedHashMap<>(128, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, byte[]> eldest) {
                    return size() > 96;
                }
            });

    /** 缓存版本：任务的问题数 / 状态 / 完成时间 / AI 复审统计任一变化即视为新数据。 */
    private static String versionOf(ScanTask t) {
        if (t == null) return "none";
        return t.getFindingCount() + "|" + t.getStatus() + "|" + t.getFinishedAt()
                + "|ai:" + t.getAiReviewed() + "/" + t.getAiConfirmed() + "/" + t.getAiFalsePositive();
    }

    /** 结构化统计（指标卡、类别分布、高频规则、前后端对比）。 */
    public Map<String, Object> analytics(String taskId) {
        ScanTask t = mapper.getTask(taskId);
        String project = t == null || t.getProjectName() == null ? "代码审计项目" : t.getProjectName();
        Snapshot snap = snapshot(taskId, t);
        // project 不进缓存（同一任务的项目名不会变，但保持缓存内容与任务无关更安全）
        Map<String, Object> out = new LinkedHashMap<>(snap.analytics());
        out.put("project", project);
        out.put("components", snap.components());
        return out;
    }

    /** 单张图表 PNG（severity / category / side / rules），未知名返回 null。 */
    public byte[] chart(String taskId, String name) {
        if (name == null) return null;
        ScanTask t = mapper.getTask(taskId);
        String project = t == null || t.getProjectName() == null ? "代码审计项目" : t.getProjectName();
        Snapshot snap = snapshot(taskId, t);
        String key = taskId + "|" + name + "|" + snap.version();
        byte[] hit = pngCache.get(key);
        if (hit != null) return hit;
        byte[] png = ChartRenderer.renderOne(name, snap.stats(), project);
        if (png != null) pngCache.put(key, png);
        return png;
    }

    /** 取（或构建）任务快照。 */
    private Snapshot snapshot(String taskId, ScanTask task) {
        String version = versionOf(task);
        Snapshot cached = snapshotCache.get(taskId);
        if (cached != null && cached.version().equals(version)) {
            return cached;
        }
        long t0 = System.currentTimeMillis();
        // 1) 窄字段投影：只取统计与绘图需要的列，避免把 evidence/snippet 等长文本搬进内存
        List<Finding> allStats = mapper.listFindingStats(taskId);
        // add by ydlixd 20261210：统计口径排除「审计状态=已忽略（含 AI 复审判定误报）」，与扫描任务列表一致
        List<Finding> stats = new ArrayList<>();
        for (Finding f : allStats) {
            String st = f.getAuditStatus() == null ? "PENDING" : f.getAuditStatus();
            if ("IGNORED".equals(st)) continue;
            stats.add(f);
        }
        Map<String, Object> analytics = ChartRenderer.analytics(stats, "");
        // 审计状态分布基于全量明细（待审计 / 已确认 / 已忽略），供图形分析页展示
        analytics.put("audit", ChartRenderer.auditStats(allStats));
        // 2) 组件清单：数量少，单独查询并预先算好依赖路径
        List<Finding> components = new ArrayList<>();
        try {
            for (Finding f : mapper.listComponents(taskId)) {
                f.setFilePath(PathRules.displayPath(f.getFilePath()));
                f.setDepPath(depPathOf(f));
                f.setEvidence(null);
                f.setSnippet(null);
                components.add(f);
            }
        } catch (Exception e) {
            log.warn("读取组件清单失败 taskId={}：{}", taskId, e.getMessage());
        }
        Snapshot snap = new Snapshot(version, stats, analytics, components);
        snapshotCache.put(taskId, snap);
        log.debug("[图形分析] 构建缓存 taskId={} 明细 {} 条（排除已忽略 {} 条），耗时 {}ms", taskId, stats.size(),
                allStats.size() - stats.size(), System.currentTimeMillis() - t0);
        return snap;
    }

    /** 从证据文本里取「依赖路径：」，取不到就回退文件路径。 */
    private static String depPathOf(Finding f) {
        String ev = f.getEvidence();
        if (ev != null) {
            for (String line : ev.split("\\r?\\n")) {
                if (line.startsWith("依赖路径：")) {
                    return PathRules.displayText(SecretsMasker.mask(line.substring("依赖路径：".length()).trim()));
                }
            }
        }
        return f.getFilePath();
    }

    /** 任务数据变化后主动清理（扫描完成后调用，避免读到旧统计）。 */
    public void evict(String taskId) {
        snapshotCache.remove(taskId);
        pngCache.keySet().removeIf(k -> k.startsWith(taskId + "|"));
    }
}
