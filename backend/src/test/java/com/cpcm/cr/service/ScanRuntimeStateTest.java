package com.cpcm.cr.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 扫描运行时状态测试（add by ydlixd 20261211）。
 *
 * <p>这些标记决定「同一任务能否被并发扫描 / 重复复审 / 暂停终止是否生效」，
 * 是并发安全的关键点。集中到本类后必须逐条固化语义。
 */
class ScanRuntimeStateTest {

    private static String newTaskId() {
        return "TEST-" + java.util.UUID.randomUUID();
    }

    @Test
    @DisplayName("运行标记：标记后可见，收尾后不可见")
    void runningFlagLifecycle() {
        String id = newTaskId();
        assertFalse(ScanRuntimeState.isRunning(id));
        ScanRuntimeState.markRunning(id);
        assertTrue(ScanRuntimeState.isRunning(id));
        ScanRuntimeState.clearRun(id);
        assertFalse(ScanRuntimeState.isRunning(id));
    }

    @Test
    @DisplayName("收尾同时清掉暂停与终止标记（避免下一个任务被误暂停）")
    void clearRunAlsoClearsPauseAndCancel() {
        String id = newTaskId();
        ScanRuntimeState.markRunning(id);
        ScanRuntimeState.requestPause(id);
        ScanRuntimeState.requestCancel(id);

        ScanRuntimeState.clearRun(id);

        assertFalse(ScanRuntimeState.isPaused(id));
        assertFalse(ScanRuntimeState.isCancelled(id));
    }

    @Test
    @DisplayName("暂停 / 继续：请求后可见，恢复后不可见")
    void pauseLifecycle() {
        String id = newTaskId();
        ScanRuntimeState.requestPause(id);
        assertTrue(ScanRuntimeState.isPaused(id));
        ScanRuntimeState.clearPause(id);
        assertFalse(ScanRuntimeState.isPaused(id));
    }

    @Test
    @DisplayName("AI 复审：第二次发起会被拒绝，结束后可以再次发起")
    void aiReviewIsExclusive() {
        String id = newTaskId();
        assertTrue(ScanRuntimeState.tryBeginAiReview(id), "首次发起应成功");
        assertFalse(ScanRuntimeState.tryBeginAiReview(id), "重复发起必须被拒绝");
        ScanRuntimeState.endAiReview(id);
        assertTrue(ScanRuntimeState.tryBeginAiReview(id), "结束后可以再次发起");
        ScanRuntimeState.endAiReview(id);
    }

    @Test
    @DisplayName("不同任务之间互不影响")
    void tasksAreIndependent() {
        String a = newTaskId();
        String b = newTaskId();
        ScanRuntimeState.requestPause(a);
        assertFalse(ScanRuntimeState.isPaused(b));
        ScanRuntimeState.clearPause(a);
    }
}
