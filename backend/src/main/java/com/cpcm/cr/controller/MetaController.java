package com.cpcm.cr.controller;

import com.cpcm.cr.common.Result;
import com.cpcm.cr.config.AppMeta;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 系统身份信息（名称 / 版本 / 版权）。
 *
 * <p>登录页需要在未登录状态下显示名称、版本与版权，因此该接口对未登录请求开放，
 * 但只返回展示用的静态信息，不含任何授权、账号或环境细节。
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class MetaController {

    private final AppMeta meta;

    @GetMapping("/meta")
    public Result<?> meta() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", meta.getName());
        m.put("shortName", meta.getShortName());
        m.put("nameEn", meta.getNameEn());
        m.put("version", meta.displayVersion());
        m.put("copyright", meta.getCopyright());
        m.put("vendor", meta.getVendor());
        // add by ydlixd 20261208：顶栏需要展示「系统服务器时间」。
        // 返回毫秒时间戳 + 格式化字符串：前端用毫秒值算与本机的偏差，之后本地每秒走动，
        // 避免每秒请求服务端；格式化串用于首屏立刻显示，不受浏览器时区/本地时钟偏差影响。
        long now = System.currentTimeMillis();
        m.put("serverTimeMillis", now);
        m.put("serverTime", com.cpcm.cr.util.TimeUtil.now());
        m.put("serverZone", com.cpcm.cr.util.TimeUtil.ZONE.getId());
        return Result.ok(m);
    }
}
