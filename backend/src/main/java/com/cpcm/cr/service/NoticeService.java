package com.cpcm.cr.service;

import com.cpcm.cr.entity.Notice;
import com.cpcm.cr.mapper.NoticeMapper;
import com.cpcm.cr.util.TimeUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 站内消息（add by ydlixd 20261210）：后台任务（AI 复审等）完成后通知发起人，
 * 右上角铃铛据此高亮，消息中心查看详情。写入失败不影响业务。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class NoticeService {

    private final NoticeMapper mapper;
    private final com.cpcm.cr.mapper.UserMapper userMapper;

    // add by ydlixd 20261210 命名规范：原名 TYPE_AI_REVIEW 改为 typeAiReview（YY-NAME-02）
    public static final String typeAiReview = "AI_REVIEW";

    /** add by ydlixd 20261210 需求：扫描任务结束后也要进消息中心。 */
    // add by ydlixd 20261210 命名规范：原名 TYPE_SCAN 改为 typeScan（YY-NAME-02）
    public static final String typeScan = "SCAN";

    /** 发一条消息（失败只记 WARN）。 */
    public void push(String username, String type, String title, String content, String taskId) {
        try {
            if (username == null || username.isBlank()) username = "admin";
            Notice n = new Notice();
            n.setTs(TimeUtil.now());
            n.setUsername(username);
            n.setType(type);
            n.setTitle(cut(title, 300));
            n.setContent(cut(content, 2000));
            n.setTaskId(cut(taskId, 64));
            mapper.insert(n);
        } catch (Exception e) {
            log.warn("写入站内消息失败（不影响业务）：{}", e.getMessage());
        }
    }

    /**
     * 广播给全部启用账号（add by ydlixd 20261210）。
     *
     * <p>扫描任务是任务级事件，谁都能在任务列表看到，因此消息也发给所有人，
     * 避免"别人发起的扫描我看不到结果"。没有任何启用账号时回退到 admin。
     */
    public int pushAll(String type, String title, String content, String taskId) {
        // add by ydlixd 20261210 命名规范：原名 n 改为 pushedCount（YY-NAME-02）
        int pushedCount = 0;
        try {
            for (com.cpcm.cr.entity.User u : userMapper.listUsers()) {
                if (u == null || u.getUsername() == null || u.getUsername().isBlank()) continue;
                if (Boolean.FALSE.equals(u.getEnabled())) continue;
                push(u.getUsername(), type, title, content, taskId);
                pushedCount++;
            }
        } catch (Exception e) {
            log.warn("广播站内消息失败（不影响业务）：{}", e.getMessage());
        }
        if (pushedCount == 0) {
            push("admin", type, title, content, taskId);
            pushedCount = 1;
        }
        return pushedCount;
    }

    public Map<String, Object> page(String username, int page, int size) {
        // add by ydlixd 20261210 命名规范：原名 s 改为 pageSize（YY-NAME-02）
        int pageSize = Math.min(Math.max(size, 1), 100);
        // add by ydlixd 20261210 命名规范：原名 p 改为 pageNo（YY-NAME-02）
        int pageNo = Math.max(page, 1);
        List<Notice> rows = mapper.page(username, (pageNo - 1) * pageSize, pageSize);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", rows);
        out.put("total", mapper.count(username));
        out.put("unread", mapper.unreadCount(username));
        out.put("page", pageNo);
        out.put("size", pageSize);
        return out;
    }

    public long unread(String username) { return mapper.unreadCount(username); }

    /**
     * 标记单条消息已读（add by ydlixd 20261210 乐观锁）。
     *
     * <p>提醒消息是后台/幂等路径：先读版本再更新，0 行说明期间版本变了（或已被读），
     * 重读一次版本重试一次；仍失败只记 WARN，绝不抛错打断页面轮询。
     */
    public void markRead(String username, Long id) {
        Integer version = mapper.currentVersion(id);
        if (version == null) return;                          // 消息已不存在：幂等，直接返回
        // add by ydlixd 20261210 命名规范：原名 n 改为 updatedCount（YY-NAME-02）
        int updatedCount = mapper.markRead(id, username, version);
        if (updatedCount == 0) {
            Integer retry = mapper.currentVersion(id);
            if (retry != null) updatedCount = mapper.markRead(id, username, retry);
            if (updatedCount == 0) log.warn("标记消息已读并发冲突，已放弃本次写入 id={} user={}", id, username);
        }
    }

    /**
     * 全部标记已读（add by ydlixd 20261210 乐观锁）。
     *
     * <p>批量已读是后台/幂等路径：先按「该用户消息的最大版本」取一个快照版本再更新，
     * 0 行时重读快照重试一次；仍 0 行只记 WARN，不抛错打断页面轮询。
     * 本来就没有未读消息时 0 行属正常幂等结果，不重试也不告警。
     */
    public int markAllRead(String username) {
        // add by ydlixd 20261210 乐观锁：read-check-update（BANK-007）
        Integer version = mapper.maxVersion(username);
        // add by ydlixd 20261210 命名规范：原名 n 改为 updatedCount（YY-NAME-02）
        int updatedCount = mapper.markAllRead(username, version == null ? 0 : version);
        if (updatedCount == 0 && mapper.unreadCount(username) > 0) {
            Integer retryVersion = mapper.maxVersion(username);
            updatedCount = mapper.markAllRead(username, retryVersion == null ? 0 : retryVersion);
            if (updatedCount == 0) log.warn("批量标记消息已读并发冲突，已放弃本次写入 user={}", username);
        }
        return updatedCount;
    }

    private static String cut(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(0, n);
    }
}
