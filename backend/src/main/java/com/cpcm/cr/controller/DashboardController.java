package com.cpcm.cr.controller;

import com.cpcm.cr.common.Result;
import com.cpcm.cr.service.DashboardRenderer;
import com.cpcm.cr.service.DashboardService;
import com.cpcm.cr.service.PdfImageWriter;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.*;

import java.awt.image.BufferedImage;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 工作台：整体扫描情况大屏数据与 PDF 导出。
 *
 * <p>筛选条件（项目 / 状态 / 来源 / 起止日期）对 JSON 与 PDF 同时生效。
 */
@Slf4j
@RestController
@RequestMapping("/api/dashboard")
@RequiredArgsConstructor
public class DashboardController {

    private final DashboardService dashboardService;

    @GetMapping
    public Result<?> summary(@RequestParam(value = "projectId", required = false) Long projectId,
                             @RequestParam(value = "status", required = false) String status,
                             @RequestParam(value = "sourceType", required = false) String sourceType,
                             @RequestParam(value = "from", required = false) String from,
                             @RequestParam(value = "to", required = false) String to,
                             @RequestParam(value = "scanType", required = false) String scanType) {
        return Result.ok(dashboardService.summary(projectId, status, sourceType, from, to, scanType));
    }

    /** 导出大屏 PDF：两页（概览 + 明细），可直接归档。 */
    @GetMapping("/pdf")
    public void pdf(@RequestParam(value = "projectId", required = false) Long projectId,
                    @RequestParam(value = "status", required = false) String status,
                    @RequestParam(value = "sourceType", required = false) String sourceType,
                    @RequestParam(value = "from", required = false) String from,
                    @RequestParam(value = "to", required = false) String to,
                    @RequestParam(value = "scanType", required = false) String scanType,
                    HttpServletResponse resp) throws Exception {
        Map<String, Object> data = dashboardService.summary(projectId, status, sourceType, from, to, scanType);
        String filter = filterText(data);
        List<BufferedImage> pages = DashboardRenderer.render(data, "码盾（CodeGuard）代码审计工作台", filter);
        Path tmp = Files.createTempFile("codeguard-dashboard-", ".pdf");
        try {
            PdfImageWriter.write(pages, tmp);
            resp.setContentType("application/pdf");
            String name = "码盾代码审计工作台_" + data.get("generatedAt").toString().substring(0, 10) + ".pdf";
            resp.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename*=UTF-8''"
                    + URLEncoder.encode(name, StandardCharsets.UTF_8));
            resp.setContentLengthLong(Files.size(tmp));
            Files.copy(tmp, resp.getOutputStream());
        } finally {
            try {
                Files.deleteIfExists(tmp);
            } catch (Exception e) {
                // add by ydlixd 20261208 按二次审计结论补日志：临时 PDF 清理失败不影响导出结果，
                // 但保留 DEBUG 便于排查磁盘残留。
                log.debug("临时 PDF 清理失败：{}（{}）", tmp, e.getMessage());
            }
        }
    }

    private String filterText(Map<String, Object> data) {
        Map<?, ?> f = (Map<?, ?>) data.get("filter");
        List<String> parts = new ArrayList<>();
        String[] keys = {"projectId", "status", "sourceType", "from", "to"};
        String[] labels = {"项目", "状态", "来源", "起始日期", "结束日期"};
        for (int i = 0; i < keys.length; i++) {
            // add by ydlixd 20261210 命名规范：原名 v 改为 cellValue（YY-NAME-02）
            Object cellValue = f.get(keys[i]);
            if (cellValue != null && !String.valueOf(cellValue).isBlank()) parts.add(labels[i] + "：" + cellValue);
        }
        return parts.isEmpty() ? "筛选条件：全部数据" : "筛选条件：" + String.join("　", parts);
    }
}
