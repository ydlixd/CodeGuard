package com.cpcm.cr.config;

import com.cpcm.cr.service.FixService;
import com.cpcm.cr.service.ScanFinishedEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 扫描结束监听：修复流程据此判断"复扫是否通过"并触发自动推送。
 *
 * <p>用事件而不是让 ScanService 直接依赖 FixService，避免两者互相依赖。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class FixScanListener {

    private final FixService fixService;

    @EventListener
    public void onScanFinished(ScanFinishedEvent event) {
        try {
            fixService.onScanFinished(event.taskId());
        } catch (Exception e) {
            log.warn("处理复扫结果失败 {}：{}", event.taskId(), e.getMessage());
        }
    }
}
