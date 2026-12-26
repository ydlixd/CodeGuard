package com.cpcm.cr.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 登录失败限速单测（add by ydlixd 20261223，补齐 SEC-22 回归防线）。
 *
 * <p>核心断言是 {@link #fillingKeyTableCannotUnlockVictim()}：
 * 原实现在键表超限后调用 {@code states.clear()} 整体重置，攻击者可以用 2 万个伪造用户名
 * 灌满键表触发清空，再对 admin 重试，从而彻底绕过「5 次 / 5 分钟」的限制。
 */
class LoginThrottleTest {

    @Test
    @DisplayName("窗口内失败 5 次后锁定，返回 (0,300] 之间的剩余秒数")
    void locksAfterFiveFailures() {
        LoginThrottle t = new LoginThrottle();
        for (int i = 0; i < 5; i++) {
            assertEquals(0, t.lockedSeconds("1.1.1.1", "admin"), "第 " + (i + 1) + " 次失败前不应锁定");
            t.onFailure("1.1.1.1", "admin");
        }
        long locked = t.lockedSeconds("1.1.1.1", "admin");
        assertTrue(locked > 0 && locked <= 300, "锁定秒数应在 (0,300] 内，实际=" + locked);
    }

    @Test
    @DisplayName("成功登录后立即清零")
    void successClearsState() {
        LoginThrottle t = new LoginThrottle();
        for (int i = 0; i < 5; i++) t.onFailure("1.1.1.1", "admin");
        assertTrue(t.lockedSeconds("1.1.1.1", "admin") > 0);
        t.onSuccess("1.1.1.1", "admin");
        assertEquals(0, t.lockedSeconds("1.1.1.1", "admin"));
    }

    @Test
    @DisplayName("灌满键表不能解除已有锁定（SEC-22 反回归核心用例）")
    void fillingKeyTableCannotUnlockVictim() {
        LoginThrottle t = new LoginThrottle();
        for (int i = 0; i < 5; i++) t.onFailure("1.1.1.1", "admin");
        assertTrue(t.lockedSeconds("1.1.1.1", "admin") > 0, "先让 admin 达到锁定");

        // 攻击者用大量伪造用户名灌满键表，试图触发整体重置
        for (int i = 0; i < 25_000; i++) t.onFailure("9.9.9.9", "fake" + i);

        assertTrue(t.lockedSeconds("1.1.1.1", "admin") > 0,
                "键表超限后 admin 的锁定状态必须仍然有效（原实现在此处被 states.clear() 清空）");
    }

    @Test
    @DisplayName("不同 IP / 不同用户名的键相互隔离，不互相影响")
    void keysAreIsolated() {
        LoginThrottle t = new LoginThrottle();
        for (int i = 0; i < 5; i++) t.onFailure("1.1.1.1", "admin");
        assertEquals(0, t.lockedSeconds("2.2.2.2", "admin"));
        assertEquals(0, t.lockedSeconds("1.1.1.1", "other"));
    }

    @Test
    @DisplayName("用户名大小写归一：Admin 与 admin 共用一个计数")
    void usernameIsCaseInsensitive() {
        LoginThrottle t = new LoginThrottle();
        for (int i = 0; i < 5; i++) {
            t.onFailure("1.1.1.1", i % 2 == 0 ? "admin" : "Admin");
        }
        assertTrue(t.lockedSeconds("1.1.1.1", "ADMIN") > 0,
                "大小写不同的同一用户名必须共用失败计数，否则可用大小写变体绕过限速");
    }

    @Test
    @DisplayName("null 入参不抛异常（key 归一化为占位符）")
    void nullArgumentsAreSafe() {
        LoginThrottle t = new LoginThrottle();
        assertEquals(0, t.lockedSeconds(null, null));
        t.onFailure(null, null);
        t.onSuccess(null, null);
    }
}
