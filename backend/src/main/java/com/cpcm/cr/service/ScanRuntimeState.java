package com.cpcm.cr.service;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 扫描运行时状态（add by ydlixd 20261211）。
 *
 * <p><b>原问题</b>：{@code ScanService} 里有 4 个 {@code static} 集合
 * （运行中 / 暂停 / 终止 / AI 复审中），既是「进程内单实例」的隐含假设，又和扫描编排混在一起：
 * 想换成集群部署时必须逐个方法去找这些集合的读写点，容易漏。
 *
 * <p><b>新行为</b>：集中到本类，所有读写都走这里。语义与原来完全一致（进程内内存标记），
 * 但把「单实例假设」显式化：
 * <ul>
 *   <li>本类只保证<b>单进程内</b>互斥：同一任务不会被并发扫描/复审，暂停与终止能及时生效；</li>
 *   <li>数据库是 H2 文件库（{@code FILE_LOCK=FS} 独占），本身不支持多节点同时写，
 *       因此当前版本没有跨进程协调的需求；</li>
 *   <li>若将来要支持集群，<b>只需替换本类的实现</b>（改为库表 + 分布式锁），
 *       调用方（{@code ScanService}）不需要改动。</li>
 * </ul>
 */
public final class ScanRuntimeState {

    /** 正在扫描的任务号（内存标记，阻止并发删除同一任务）。 */
    private static final Set<String> RUNNING = ConcurrentHashMap.newKeySet();

    /** 已请求暂停的任务号（扫描线程在检查点阻塞等待）。 */
    private static final Set<String> PAUSED = ConcurrentHashMap.newKeySet();

    /** 已请求终止的任务号（扫描线程在检查点抛异常收尾）。 */
    private static final Set<String> CANCELLED = ConcurrentHashMap.newKeySet();

    /** 正在做 AI 复审的任务号（防止重复点击并发调用模型）。 */
    private static final Set<String> AI_REVIEWING = ConcurrentHashMap.newKeySet();

    private ScanRuntimeState() { }

    // ---------------- 扫描 ----------------

    public static void markRunning(String taskId) {
        RUNNING.add(taskId);
    }

    public static boolean isRunning(String taskId) {
        return RUNNING.contains(taskId);
    }

    /** 扫描收尾：同时清掉运行、暂停、终止三个标记（与原 finally 块一致）。 */
    public static void clearRun(String taskId) {
        RUNNING.remove(taskId);
        PAUSED.remove(taskId);
        CANCELLED.remove(taskId);
    }

    // ---------------- 暂停 / 继续 / 终止 ----------------

    public static void requestPause(String taskId) {
        PAUSED.add(taskId);
    }

    public static void clearPause(String taskId) {
        PAUSED.remove(taskId);
    }

    public static boolean isPaused(String taskId) {
        return PAUSED.contains(taskId);
    }

    public static void requestCancel(String taskId) {
        CANCELLED.add(taskId);
    }

    public static boolean isCancelled(String taskId) {
        return CANCELLED.contains(taskId);
    }

    // ---------------- AI 复审 ----------------

    /** 尝试占用复审标记；已占用时返回 {@code false}（调用方据此拒绝重复发起）。 */
    public static boolean tryBeginAiReview(String taskId) {
        return AI_REVIEWING.add(taskId);
    }

    public static void endAiReview(String taskId) {
        AI_REVIEWING.remove(taskId);
    }

    public static boolean isAiReviewing(String taskId) {
        return AI_REVIEWING.contains(taskId);
    }
}
