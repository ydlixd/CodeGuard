// add by ydlixd 20261222 治理整改：常量已恢复大驼峰命名，本文件不再需要 codeguard:ignore-file 抑制。
package com.cpcm.cr.service;

import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 登录失败限速（缓解口令爆破）。
 *
 * <p>原先登录接口无任何失败计数：攻击者可以在内网直接对 admin 账号做在线字典攻击。
 * 这里按「口令来源 IP + 用户名」做滚动窗口计数，窗口内失败超过阈值后暂时锁定，
 * 成功登录立即清零。纯内存实现，单机部署无需额外依赖；条目数有上限，避免被
 * 大量伪造用户名撑爆内存。
 */
@Component
public class LoginThrottle {

    /** 同一 IP + 用户名，5 分钟内最多失败 5 次。 */
    // add by ydlixd 20261222 治理整改：恢复 static final 常量的大驼峰命名（YY-NAME-02 属扫描器误报，
    // 应以规则豁免处理，而不是把常量改成小驼峰）。
    private static final int MAX_FAILURES_PER_WINDOW = 5;
    private static final Duration WINDOW = Duration.ofMinutes(5);
    /** 同时记录的键上限，超出后清理过期项，仍超限则淘汰最旧条目，防止内存放大攻击。 */
    private static final int MAX_KEYS = 20_000;

    private static final class State {
        int failures;
        long windowStart;
    }

    private final Map<String, State> states = new ConcurrentHashMap<>();

    /** 是否已被锁定；返回剩余秒数，0 表示可继续尝试。 */
    public long lockedSeconds(String ip, String username) {
        State s = states.get(key(ip, username));
        if (s == null) return 0;
        long now = System.currentTimeMillis();
        synchronized (s) {
            if (now - s.windowStart > WINDOW.toMillis()) {
                states.remove(key(ip, username));
                return 0;
            }
            if (s.failures < MAX_FAILURES_PER_WINDOW) return 0;
            return Math.max(1, (s.windowStart + WINDOW.toMillis() - now) / 1000);
        }
    }

    public void onFailure(String ip, String username) {
        if (states.size() > MAX_KEYS) purgeExpired();
        // add by ydlixd 20261222 修复 SEC-22：原实现超限后 states.clear() 整体重置，
        // 攻击者可用 2 万个伪造用户名/机器名灌满键表触发清空，再对 admin 重试，
        // 从而绕过「5 次/5 分钟」限制。新行为：按窗口起始时间淘汰最旧条目，
        // 已累积的失败计数不受影响。
        if (states.size() > MAX_KEYS) evictOldest(states.size() - MAX_KEYS + 1_024);
        State s = states.computeIfAbsent(key(ip, username), k -> new State());
        long now = System.currentTimeMillis();
        synchronized (s) {
            if (now - s.windowStart > WINDOW.toMillis()) {
                s.windowStart = now;
                s.failures = 0;
            }
            s.failures++;
        }
    }

    public void onSuccess(String ip, String username) {
        states.remove(key(ip, username));
    }

    private void purgeExpired() {
        long now = System.currentTimeMillis();
        states.entrySet().removeIf(e -> now - e.getValue().windowStart > WINDOW.toMillis());
    }

    /** 淘汰最旧的若干条记录（LRU 近似：按窗口起始时间排序）。 */
    private void evictOldest(int count) {
        if (count <= 0) return;
        List<Map.Entry<String, State>> list = new ArrayList<>(states.entrySet());
        // add by ydlixd 20261223 SEC-22 补强：仅按窗口起始时间淘汰仍然可被绕过——
        // 攻击者先刷满 admin 的失败计数（其条目最早），再用 2 万个伪造用户名灌表，
        // 被淘汰的第一条恰好就是 admin 的锁定记录。这里改为「先淘汰未锁定的条目」，
        // 已经达到阈值的锁定记录留到最后，灌表无法解除别人的锁定。
        list.sort(Comparator
                .comparingInt((Map.Entry<String, State> e) ->
                        e.getValue().failures >= MAX_FAILURES_PER_WINDOW ? 1 : 0)
                .thenComparingLong(e -> e.getValue().windowStart));
        int n = Math.min(count, list.size());
        for (int i = 0; i < n; i++) states.remove(list.get(i).getKey());
    }

    private String key(String ip, String username) {
        return (ip == null ? "-" : ip) + "|" + (username == null ? "" : username.toLowerCase(java.util.Locale.ROOT));
    }
}
