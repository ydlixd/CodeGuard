package com.cpcm.cr.config;

import com.cpcm.cr.entity.ScanTask;
import com.cpcm.cr.mapper.ScanMapper;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 启动期任务自愈：回收上一次进程被杀时遗留的「扫描中」任务。
 *
 * <p>扫描是在工作线程里跑的，如果进程被强杀（部署重启、断电、安全软件结束进程），
 * 收尾逻辑不会执行，任务状态会永远停在 RUNNING，界面一直显示"扫描中"且进度不动。
 * 服务启动时统一把这些孤儿任务标记为失败，并给出可操作提示（重扫），避免用户误以为还在跑。
 */
@Component
@RequiredArgsConstructor
public class TaskRecovery {

    private static final Logger log = LoggerFactory.getLogger(TaskRecovery.class);

    private final ScanMapper scanMapper;

    @PostConstruct
    public void recoverOrphanTasks() {
        try {
            // add by ydlixd 20261210 命名规范：原名 n 改为 orphanCount（YY-NAME-02）
            int orphanCount = scanMapper.failOrphanRunning();
            int ai = scanMapper.resetAiReviewing();
            if (ai > 0) log.warn("[任务自愈] 已将 {} 个被中断的「AI 复审中」任务标记为已完成（请重新发起复审）", ai);
            if (orphanCount > 0) log.warn("[任务自愈] 已将 {} 个上次中断的「扫描中」任务标记为失败（请重扫）", orphanCount);
        } catch (Exception e) {
            // 自愈失败不应阻塞启动
            log.warn("[任务自愈] 回收中断任务失败：{}", e.getMessage());
        }
        repairZeroCounters();
        recalcEffectiveCounters();
        backfillStartedAt();
    }

    /**
     * add by ydlixd 20261210：历史任务回填「实际开始时间」。
     * 新增 started_at 后，老任务该列为空，列表只能显示空或回退创建时间；
     * 这里用创建时间兜底一次，保证界面口径统一（已有值不动）。
     */
    private void backfillStartedAt() {
        try {
            // add by ydlixd 20261210 命名规范：原名 n 改为 backfilledCount（YY-NAME-02）
            int backfilledCount = scanMapper.backfillStartedAt();
            if (backfilledCount > 0) log.info("[任务自愈] 已为 {} 个历史任务回填开始时间（取创建时间）", backfilledCount);
        } catch (Exception e) {
            log.warn("[任务自愈] 回填开始时间失败（不影响启动）：{}", e.getMessage());
        }
    }

    /**
     * add by ydlixd 20261210：统计口径统一为「排除审计状态=已忽略」。
     *
     * <p>AI 复审会把疑似误报置为 IGNORED，历史任务行里的计数是复审前算的，
     * 启动时按当前口径重算一次，保证扫描任务列表 / 工作台 / 图形分析与问题明细一致。
     */
    private void recalcEffectiveCounters() {
        try {
            int fixed = 0;
            for (ScanTask t : scanMapper.listTasks(null)) {
                if (t.getId() == null) continue;
                int total = scanMapper.countAll(t.getId());
                int high = scanMapper.countHigh(t.getId());
                int mid = scanMapper.countMid(t.getId());
                int low = scanMapper.countLow(t.getId());
                int oldTotal = t.getFindingCount() == null ? 0 : t.getFindingCount();
                int oldHigh = t.getHighCount() == null ? 0 : t.getHighCount();
                int oldMid = t.getMidCount() == null ? 0 : t.getMidCount();
                int oldLow = t.getLowCount() == null ? 0 : t.getLowCount();
                if (total == oldTotal && high == oldHigh && mid == oldMid && low == oldLow) continue;
                scanMapper.updateTaskCounters(t.getId(), total, high, mid, low);
                fixed++;
            }
            if (fixed > 0) log.info("[任务自愈] 已按「排除已忽略」口径重算 {} 个任务的问题统计", fixed);
        } catch (Exception e) {
            log.warn("[任务自愈] 重算问题统计失败（不影响启动）：{}", e.getMessage());
        }
    }

    /**
     * add by ydlixd 20261208 修复统计口径漂移（二次审计 P1-5 关联项）：
     *
     * <p>工作台与报告中的「问题总数」按 t_scan_task 的统计列出数，而问题列表按 t_finding 行数出数。
     * 历史上存在任务计数被清零（异常中断 / 数据恢复）但明细仍在的情况，导致两处数字对不上
     * （示例：某任务计数 0、库里却有 2216 条明细，工作台少算 2216）。
     * 启动时对「计数为 0 且有明细」的任务按明细重算一次，幂等且只修不覆盖非零值。
     */
    private void repairZeroCounters() {
        try {
            java.util.List<java.util.Map<String, Object>> rows = scanMapper.findTasksWithZeroCount();
            int fixed = 0;
            for (java.util.Map<String, Object> r : rows) {
                String taskId = String.valueOf(pick(r, "taskId"));
                int total = intOf(pick(r, "total"));
                int high = intOf(pick(r, "high"));
                int mid = intOf(pick(r, "mid"));
                int low = intOf(pick(r, "low"));
                if (taskId.isBlank() || total <= 0) continue;
                scanMapper.updateTaskCounters(taskId, total, high, mid, low);
                fixed++;
                log.info("[任务自愈] 已按明细回填任务计数：{} -> 问题 {}（高{}/中{}/低{}）", taskId, total, high, mid, low);
            }
            if (fixed > 0) log.warn("[任务自愈] 共修复 {} 个任务的统计计数（工作台与问题列表口径已对齐）", fixed);
        } catch (Exception e) {
            log.warn("[任务自愈] 修复任务计数失败（不影响启动）：{}", e.getMessage());
        }
    }

    /** H2 返回的列名大小写不固定，按忽略大小写取值。 */
    private static Object pick(java.util.Map<String, Object> m, String key) {
        for (java.util.Map.Entry<String, Object> e : m.entrySet()) {
            if (e.getKey().equalsIgnoreCase(key)) return e.getValue();
        }
        return null;
    }

    private static int intOf(Object o) {
        return o instanceof Number n ? n.intValue() : 0;
    }
}
