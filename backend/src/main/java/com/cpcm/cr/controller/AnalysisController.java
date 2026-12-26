package com.cpcm.cr.controller;

import com.cpcm.cr.common.Result;
import com.cpcm.cr.service.AnalysisService;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;

/**
 * 扫描结果图形化分析接口：结构化统计 + 图表 PNG。
 *
 * <p>add by ydlixd 20261208 性能整改：统计与图表改由 {@link AnalysisService} 提供，
 * 使用窄字段投影 + 任务级缓存，避免原先「每个请求都全量读 t_finding 大字段」的开销
 * （打开分析页原本要读 5 次全量明细，单任务 2930 条时合计 600ms 以上）。
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class AnalysisController {

    private final AnalysisService analysisService;

    @GetMapping("/tasks/{id}/analytics")
    public Result<?> analytics(@PathVariable String id) {
        return Result.ok(analysisService.analytics(id));
    }

    /** 图表 PNG：severity / category / side / rules（只渲染被请求的那一张，并缓存结果） */
    @GetMapping("/tasks/{id}/chart/{name}")
    public void chart(@PathVariable String id, @PathVariable String name, HttpServletResponse resp) throws IOException {
        byte[] png = analysisService.chart(id, name);
        if (png == null) {
            resp.sendError(404, "未知图表");
            return;
        }
        resp.setContentType("image/png");
        // 图表内容随扫描结果变化，这里允许浏览器短期缓存，配合服务端缓存进一步提速
        resp.setHeader("Cache-Control", "private, max-age=300");
        resp.setContentLength(png.length);
        resp.getOutputStream().write(png);
    }
}
