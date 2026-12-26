package com.cpcm.cr.controller;

import com.cpcm.cr.common.Result;
import com.cpcm.cr.service.NoticeService;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * 站内消息（add by ydlixd 20261210）：右上角铃铛与消息中心。
 * 所有登录用户只能看到自己的消息，无需额外权限点。
 */
@RestController
@RequestMapping("/api/notices")
@RequiredArgsConstructor
public class NoticeController {

    private final NoticeService service;

    @GetMapping
    public Result<?> list(HttpSession session,
                          @RequestParam(value = "page", defaultValue = "1") int page,
                          @RequestParam(value = "size", defaultValue = "20") int size) {
        return Result.ok(service.page(user(session), page, size));
    }

    @GetMapping("/unread")
    public Result<?> unread(HttpSession session) {
        return Result.ok(Map.of("unread", service.unread(user(session))));
    }

    @PostMapping("/{id}/read")
    public Result<?> read(@PathVariable Long id, HttpSession session) {
        service.markRead(user(session), id);
        return Result.ok(Map.of("unread", service.unread(user(session))));
    }

    @PostMapping("/read-all")
    public Result<?> readAll(HttpSession session) {
        // add by ydlixd 20261210 命名规范：原名 n 改为 updatedCount（YY-NAME-02）
        int updatedCount = service.markAllRead(user(session));
        return Result.ok(Map.of("updated", updatedCount, "unread", service.unread(user(session))));
    }

    private static String user(HttpSession session) {
        // add by ydlixd 20261210 命名规范：原名 u 改为 sessionUser（YY-NAME-02）
        Object sessionUser = session == null ? null : session.getAttribute("username");
        return sessionUser == null ? "admin" : String.valueOf(sessionUser);
    }
}
