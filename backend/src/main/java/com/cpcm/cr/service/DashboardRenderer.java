package com.cpcm.cr.service;

import java.awt.*;
import java.awt.geom.Arc2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.util.*;
import java.util.List;

/**
 * 工作台大屏渲染：把聚合数据画成 1920×1080 的大屏位图（深色科技风），供 PDF 导出使用。
 *
 * <p>与前端大屏使用同一份聚合结果，保证"页面看到的"和"导出 PDF 的"数字一致。
 */
public final class DashboardRenderer {

    // add by ydlixd 20261210 命名规范：原名 W 改为 plotWidth、H 改为 plotHeight（YY-NAME-02）
    private static final int plotWidth = 1920, plotHeight = 1080;
    private static final Color BG = new Color(0xFF, 0xFF, 0xFF);
    private static final Color PANEL = new Color(0xF8, 0xFA, 0xFC);
    private static final Color PANEL2 = new Color(0xEE, 0xF2, 0xF7);
    private static final Color GRID = new Color(0xE2, 0xE8, 0xF0);
    private static final Color TEXT = new Color(0x24, 0x34, 0x47);
    private static final Color MUTED = new Color(0x84, 0x92, 0xA6);
    private static final Color ACCENT = new Color(0x2C, 0x52, 0x82);
    private static final Color HIGH = new Color(0xC0, 0x39, 0x2B);
    private static final Color MID = new Color(0xE6, 0xA2, 0x3C);
    private static final Color LOW = new Color(0x2E, 0x9E, 0x5B);
    private static final Color HINT = new Color(0x2E, 0x75, 0xB6);

    private DashboardRenderer() { }

    public static List<BufferedImage> render(Map<String, Object> data, String title, String filterText) {
        List<BufferedImage> pages = new ArrayList<>();
        pages.add(pageOne(data, title, filterText));
        pages.add(pageTwo(data, title, filterText));
        return pages;
    }

    // ------------------------------------------------------------------
    // 第一页：KPI + 分布 + 趋势
    // ------------------------------------------------------------------

    private static BufferedImage pageOne(Map<String, Object> d, String title, String filterText) {
        BufferedImage img = new BufferedImage(plotWidth, plotHeight, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = gfx(img);
        header(g, title, filterText, String.valueOf(d.get("generatedAt")));
        Map<String, Object> kpi = (Map<String, Object>) d.get("kpi");

        String[][] cards = {
                {"扫描任务", num(kpi.get("tasks")), "已完成 " + num(kpi.get("done")) + " · 失败 " + num(kpi.get("failed"))},
                {"项目 / 仓库", num(kpi.get("projects")) + " / " + num(kpi.get("repos")), "覆盖 " + num(kpi.get("files")) + " 个源码文件"},
                {"问题总数", num(kpi.get("findings")), "平均每任务 " + num(kpi.get("avgFindings")) + " 条"},
                {"高危问题", num(kpi.get("high")), "中 " + num(kpi.get("mid")) + " · 低 " + num(kpi.get("low"))},
                {"自动修复", num(kpi.get("autoFixed")), "修复会话 " + num(kpi.get("fixSessions")) + " 次"},
                {"已推送仓库", num(kpi.get("pushed")), "扫描通过率 " + num(kpi.get("passRate")) + "%"},
        };
        // add by ydlixd 20261210 命名规范：原名 x/y 改为 cardX/cardY（YY-NAME-02）
        int cardX = 40, cardY = 118, cw = 300, ch = 104, gap = 14;
        for (int i = 0; i < cards.length; i++) {
            roundRect(g, cardX + i * (cw + gap), cardY, cw, ch, PANEL);
            g.setColor(MUTED);
            g.setFont(PdfImageWriter.font(Font.PLAIN, 18));
            g.drawString(cards[i][0], cardX + i * (cw + gap) + 22, cardY + 34);
            g.setColor(i == 3 ? HIGH : (i == 4 ? LOW : ACCENT));
            g.setFont(PdfImageWriter.font(Font.BOLD, 40));
            g.drawString(cards[i][1], cardX + i * (cw + gap) + 22, cardY + 76);
            g.setColor(MUTED);
            g.setFont(PdfImageWriter.font(Font.PLAIN, 15));
            g.drawString(cards[i][2], cardX + i * (cw + gap) + 22, cardY + 96);
        }

        // 左：严重级别环形图
        int px = 40, py = 250, pw = 560, ph = 360;
        panel(g, px, py, pw, ph, "问题严重级别分布");
        Map<String, Object> sev = (Map<String, Object>) d.get("severity");
        int high = i(sev.get("高")), mid = i(sev.get("中")), low = i(sev.get("低")), hint = i(sev.get("提示"));
        int total = high + mid + low + hint;
        int cx = px + 190, cy = py + 205, r = 108;
        double start = 90;
        int[][] parts = {{high, 0}, {mid, 1}, {low, 2}, {hint, 3}};
        Color[] colors = {HIGH, MID, LOW, HINT};
        for (int k = 0; k < 4; k++) {
            // add by ydlixd 20261210 命名规范：原名 n 改为 partCount（YY-NAME-02）
            int partCount = parts[k][0];
            if (partCount <= 0) continue;
            double extent = total == 0 ? 0 : 360.0 * partCount / total;
            g.setColor(colors[k]);
            g.fill(new Arc2D.Double(cx - r, cy - r, 2 * r, 2 * r, start, -extent, Arc2D.PIE));
            start -= extent;
        }
        g.setColor(BG);
        g.fillOval(cx - 68, cy - 68, 136, 136);
        g.setColor(TEXT);
        g.setFont(PdfImageWriter.font(Font.BOLD, 38));
        String ts = String.valueOf(total);
        g.drawString(ts, cx - g.getFontMetrics().stringWidth(ts) / 2, cy + 8);
        g.setColor(MUTED);
        g.setFont(PdfImageWriter.font(Font.PLAIN, 14));
        g.drawString("问题总数", cx - 28, cy + 32);
        String[] labels = {"高危", "中危", "低危", "提示"};
        int[] vals = {high, mid, low, hint};
        int lx = px + 340, ly = py + 120;
        for (int k = 0; k < 4; k++) {
            g.setColor(colors[k]);
            g.fill(new RoundRectangle2D.Double(lx, ly - 13, 16, 16, 4, 4));
            g.setColor(TEXT);
            g.setFont(PdfImageWriter.font(Font.PLAIN, 17));
            g.drawString(labels[k], lx + 26, ly);
            g.setColor(colors[k]);
            g.setFont(PdfImageWriter.font(Font.BOLD, 18));
            g.drawString(String.valueOf(vals[k]), lx + 110, ly);
            g.setColor(MUTED);
            g.setFont(PdfImageWriter.font(Font.PLAIN, 14));
            g.drawString(total == 0 ? "0%" : String.format("%.1f%%", 100.0 * vals[k] / total), lx + 170, ly);
            ly += 52;
        }

        // 中：14 天趋势
        int mx = 40 + pw + 20, my = 250, mw = 680, mh = 360;
        panel(g, mx, my, mw, mh, "近 14 天扫描任务 / 问题趋势");
        List<Integer> dayTasks = (List<Integer>) d.get("dayTasks");
        List<Integer> dayFindings = (List<Integer>) d.get("dayFindings");
        List<String> days = (List<String>) d.get("days");
        lineChart(g, mx + 40, my + 70, mw - 80, mh - 120, days, dayTasks, dayFindings);

        // 右：来源 + 状态
        int rx = 40 + pw + mw + 40, ry = 250, rw = plotWidth - rx - 40, rh = 360;
        panel(g, rx, ry, rw, rh, "任务来源与状态分布");
        Map<String, Object> bySource = (Map<String, Object>) d.get("bySource");
        Map<String, Object> byStatus = (Map<String, Object>) d.get("byStatus");
        int by = ry + 56;
        g.setFont(PdfImageWriter.font(Font.PLAIN, 16));
        for (Map.Entry<String, Object> e : bySource.entrySet()) {
            g.setColor(MUTED);
            g.drawString(e.getKey(), rx + 24, by);
            g.setColor(ACCENT);
            g.drawString(String.valueOf(e.getValue()), rx + 200, by);
            by += 30;
        }
        by += 10;
        g.setColor(GRID);
        g.drawLine(rx + 20, by - 16, rx + rw - 20, by - 16);
        by += 10;
        for (Map.Entry<String, Object> e : byStatus.entrySet()) {
            g.setColor(MUTED);
            g.drawString(statusText(String.valueOf(e.getKey())), rx + 24, by);
            g.setColor(TEXT);
            g.drawString(String.valueOf(e.getValue()), rx + 200, by);
            by += 30;
        }

        // 底部：类别 TOP（横向条）
        int bx = 40, byy = 630, bw = (plotWidth - 80 - 20) / 2, bh = 410;
        panel(g, bx, byy, bw, bh, "问题类别 TOP 8");
        List<Map<String, Object>> cats = (List<Map<String, Object>>) d.get("topCategories");
        hbars(g, bx + 24, byy + 56, bw - 48, bh - 90, cats, "category", MID);

        panel(g, bx + bw + 20, byy, bw, bh, "高频命中规则 TOP 10");
        List<Map<String, Object>> rules = (List<Map<String, Object>>) d.get("topRules");
        hbars(g, bx + bw + 44, byy + 56, bw - 48, bh - 90, rules, "title", HIGH);

        footer(g);
        g.dispose();
        return img;
    }

    // ------------------------------------------------------------------
    // 第二页：排行 + 最近任务 + 修复概况
    // ------------------------------------------------------------------

    private static BufferedImage pageTwo(Map<String, Object> d, String title, String filterText) {
        BufferedImage img = new BufferedImage(plotWidth, plotHeight, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = gfx(img);
        header(g, title + " · 明细", filterText, String.valueOf(d.get("generatedAt")));

        // add by ydlixd 20261210 命名规范：原名 x/y 改为 panelX/panelY（YY-NAME-02）
        int panelX = 40, panelY = 118, w = (plotWidth - 80 - 20) / 2, h = 420;
        panel(g, panelX, panelY, w, h, "项目问题排行（按问题数）");
        List<Map<String, Object>> rank = (List<Map<String, Object>>) d.get("projectRank");
        hbars(g, panelX + 24, panelY + 56, w - 48, h - 80, rank, "name", ACCENT);

        panel(g, panelX + w + 20, panelY, w, h, "修复会话概况");
        List<Map<String, Object>> fixStatus = (List<Map<String, Object>>) d.get("fixByStatus");
        int fy = panelY + 70;
        g.setFont(PdfImageWriter.font(Font.PLAIN, 17));
        if (fixStatus == null || fixStatus.isEmpty()) {
            g.setColor(MUTED);
            g.drawString("暂无修复会话", panelX + w + 44, fy);
        } else {
            int max = 1;
            for (Map<String, Object> m : fixStatus) max = Math.max(max, i(m.get("cnt")));
            for (Map<String, Object> m : fixStatus) {
                String st = statusText(String.valueOf(m.get("status")));
                // add by ydlixd 20261210 命名规范：原名 c 改为 statusCount（YY-NAME-02）
                int statusCount = i(m.get("cnt"));
                g.setColor(MUTED);
                g.drawString(st, panelX + w + 44, fy);
                g.setColor(PANEL2);
                g.fill(new RoundRectangle2D.Double(panelX + w + 200, fy - 14, 360, 18, 6, 6));
                g.setColor(ACCENT);
                g.fill(new RoundRectangle2D.Double(panelX + w + 200, fy - 14, 360.0 * statusCount / max, 18, 6, 6));
                g.setColor(TEXT);
                g.drawString(String.valueOf(statusCount), panelX + w + 580, fy);
                fy += 42;
            }
        }

        int ty = panelY + h + 20, th = plotHeight - ty - 70;
        panel(g, 40, ty, plotWidth - 80, th, "最近扫描任务");
        List<Map<String, Object>> recent = (List<Map<String, Object>>) d.get("recent");
        String[] heads = {"项目", "来源", "第几次", "状态", "问题数", "高危", "创建时间"};
        int[] widths = {560, 140, 120, 150, 120, 100, 300};
        int cx = 60, cy = ty + 50;
        g.setFont(PdfImageWriter.font(Font.BOLD, 16));
        g.setColor(MUTED);
        for (int k = 0; k < heads.length; k++) {
            g.drawString(heads[k], cx, cy);
            cx += widths[k];
        }
        cy += 16;
        g.setColor(GRID);
        g.drawLine(60, cy, plotWidth - 60, cy);
        cy += 28;
        g.setFont(PdfImageWriter.font(Font.PLAIN, 16));
        for (Map<String, Object> r : recent) {
            cx = 60;
            String[] vals = {
                    cut(str(r.get("project")), 34), str(r.get("source")),
                    "第" + str(r.get("runNo")) + "次", statusText(str(r.get("status"))),
                    str(r.get("findings")), str(r.get("high")), str(r.get("createdAt"))
            };
            for (int k = 0; k < vals.length; k++) {
                g.setColor(k == 5 && i(r.get("high")) > 0 ? HIGH : TEXT);
                g.drawString(vals[k], cx, cy);
                cx += widths[k];
            }
            cy += 30;
            if (cy > ty + th - 20) break;
        }
        footer(g);
        g.dispose();
        return img;
    }

    // ------------------------------------------------------------------
    // 绘图工具
    // ------------------------------------------------------------------

    private static Graphics2D gfx(BufferedImage img) {
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setColor(BG);
        g.fillRect(0, 0, plotWidth, plotHeight);
        // 顶部渐变条
        GradientPaint gp = new GradientPaint(0, 0, new Color(0xF1, 0xF5, 0xFB), plotWidth, 0, new Color(0xE6, 0xEE, 0xF8));
        g.setPaint(gp);
        g.fillRect(0, 0, plotWidth, 96);
        return g;
    }

    private static void header(Graphics2D g, String title, String filterText, String generatedAt) {
        g.setColor(TEXT);
        g.setFont(PdfImageWriter.font(Font.BOLD, 34));
        g.drawString(title, 40, 58);
        g.setColor(MUTED);
        g.setFont(PdfImageWriter.font(Font.PLAIN, 16));
        g.drawString(filterText == null ? "" : filterText, 40, 84);
        String right = "生成时间 " + (generatedAt == null ? "" : generatedAt);
        g.drawString(right, plotWidth - 40 - g.getFontMetrics().stringWidth(right), 60);
    }

    private static void footer(Graphics2D g) {
        g.setColor(MUTED);
        g.setFont(PdfImageWriter.font(Font.PLAIN, 13));
        // add by ydlixd 20261210 命名规范：原名 s 改为 footerText、p 改为 pageText（YY-NAME-02）
        String footerText = "码盾（CodeGuard）代码审计系统 · 工作台数据导出";
        g.drawString(footerText, 40, plotHeight - 24);
        String pageText = "第 页";
        g.drawString(pageText, plotWidth - 80, plotHeight - 24);
    }

    private static void panel(Graphics2D g, int x, int y, int w, int h, String title) {
        roundRect(g, x, y, w, h, PANEL);
        g.setColor(ACCENT);
        g.fill(new RoundRectangle2D.Double(x + 16, y + 18, 4, 18, 2, 2));
        g.setColor(TEXT);
        g.setFont(PdfImageWriter.font(Font.BOLD, 19));
        g.drawString(title, x + 30, y + 33);
    }

    private static void roundRect(Graphics2D g, int x, int y, int w, int h, Color fill) {
        g.setColor(fill);
        g.fill(new RoundRectangle2D.Double(x, y, w, h, 12, 12));
        g.setColor(GRID);
        g.draw(new RoundRectangle2D.Double(x, y, w, h, 12, 12));
    }

    private static void hbars(Graphics2D g, int x, int y, int w, int h, List<Map<String, Object>> rows,
                              String key, Color color) {
        if (rows == null || rows.isEmpty()) {
            g.setColor(MUTED);
            g.setFont(PdfImageWriter.font(Font.PLAIN, 15));
            g.drawString("暂无数据", x, y + 20);
            return;
        }
        long max = 1;
        for (Map<String, Object> r : rows) max = Math.max(max, i(r.get("cnt")));
        int rowH = Math.min(38, (h - 20) / Math.max(1, rows.size()));
        int cy = y + 8;
        g.setFont(PdfImageWriter.font(Font.PLAIN, 15));
        for (Map<String, Object> r : rows) {
            String name = cut(String.valueOf(r.get(key) == null ? "" : r.get(key)), 26);
            int cnt = i(r.get("cnt"));
            g.setColor(TEXT);
            g.drawString(name, x, cy + 12);
            int barX = x + 330, barW = Math.max(80, w - 420);
            g.setColor(PANEL2);
            g.fill(new RoundRectangle2D.Double(barX, cy, barW, 14, 6, 6));
            g.setColor(color);
            g.fill(new RoundRectangle2D.Double(barX, cy, Math.max(3, (double) barW * cnt / max), 14, 6, 6));
            g.setColor(TEXT);
            g.drawString(String.valueOf(cnt), barX + barW + 12, cy + 13);
            cy += rowH;
        }
    }

    private static void lineChart(Graphics2D g, int x, int y, int w, int h,
                                  List<String> days, List<Integer> tasks, List<Integer> findings) {
        if (days == null || days.isEmpty()) return;
        int max = 1;
        for (Integer v : tasks) max = Math.max(max, v == null ? 0 : v);
        for (Integer v : findings) max = Math.max(max, v == null ? 0 : v);
        // 网格
        g.setColor(GRID);
        for (int i = 0; i <= 4; i++) {
            int gy = y + h * i / 4;
            g.drawLine(x, gy, x + w, gy);
        }
        drawSeries(g, x, y, w, h, tasks, max, ACCENT, true);
        drawSeries(g, x, y, w, h, findings, max, MID, false);
        g.setFont(PdfImageWriter.font(Font.PLAIN, 13));
        g.setColor(MUTED);
        int step = Math.max(1, days.size() / 7);
        for (int i = 0; i < days.size(); i += step) {
            int gx = x + (int) ((double) w * i / Math.max(1, days.size() - 1));
            g.drawString(days.get(i), gx - 16, y + h + 22);
        }
        // 图例
        g.setColor(ACCENT);
        g.fill(new RoundRectangle2D.Double(x + w - 210, y - 24, 12, 12, 3, 3));
        g.setColor(TEXT);
        g.drawString("扫描任务", x + w - 192, y - 13);
        g.setColor(MID);
        g.fill(new RoundRectangle2D.Double(x + w - 110, y - 24, 12, 12, 3, 3));
        g.setColor(TEXT);
        g.drawString("问题数", x + w - 92, y - 13);
    }

    private static void drawSeries(Graphics2D g, int x, int y, int w, int h, List<Integer> vals,
                                   int max, Color color, boolean fill) {
        if (vals == null || vals.isEmpty()) return;
        // add by ydlixd 20261210 命名规范：原名 n 改为 pointCount、v 改为 pointValue（YY-NAME-02）
        int pointCount = vals.size();
        int[] px = new int[pointCount], py = new int[pointCount];
        for (int i = 0; i < pointCount; i++) {
            int pointValue = vals.get(i) == null ? 0 : vals.get(i);
            px[i] = x + (int) ((double) w * i / Math.max(1, pointCount - 1));
            py[i] = y + h - (int) ((double) h * pointValue / Math.max(1, max));
        }
        if (fill) {
            Polygon poly = new Polygon();
            for (int i = 0; i < pointCount; i++) poly.addPoint(px[i], py[i]);
            poly.addPoint(x + w, y + h);
            poly.addPoint(x, y + h);
            g.setColor(new Color(color.getRed(), color.getGreen(), color.getBlue(), 40));
            g.fill(poly);
        }
        g.setColor(color);
        g.setStroke(new BasicStroke(2.2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        for (int i = 1; i < pointCount; i++) g.drawLine(px[i - 1], py[i - 1], px[i], py[i]);
        g.setStroke(new BasicStroke(1f));
    }


    private static String statusText(String st) {
        return switch (String.valueOf(st)) {
            case "DONE" -> "已完成";
            case "RUNNING" -> "扫描中";
            case "FAILED" -> "失败";
            case "PENDING" -> "等待中";
            case "RUNNING_FIX" -> "修复中";
            case "READY" -> "待复核";
            case "REVIEWED" -> "复核通过";
            case "REVIEW_REJECTED" -> "复核驳回";
            case "RESCANNING" -> "复扫中";
            case "RESCANNED" -> "复扫完成";
            case "PUSHED" -> "已推送";
            case "PUSH_FAILED" -> "推送失败";
            case "RESCAN_FAILED" -> "复扫未通过";
            default -> String.valueOf(st);
        };
    }

    private static int i(Object o) {
        if (o == null) return 0;
        if (o instanceof Number n) return n.intValue();
        try { return Integer.parseInt(String.valueOf(o).trim()); } catch (Exception e) { return 0; }
    }

    private static String num(Object o) { return String.valueOf(i(o)); }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }

    private static String cut(String s, int n) {
        return s.length() <= n ? s : s.substring(0, n) + "…";
    }
}
