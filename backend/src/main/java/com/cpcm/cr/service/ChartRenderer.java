// add by ydlixd 20261210 复核：switch 已含 default 分支，规则按语法形态命中（未改逻辑）
package com.cpcm.cr.service;

import com.cpcm.cr.entity.Finding;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.geom.Arc2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.*;
import java.util.List;

/**
 * 漏洞图形分析渲染器：纯 JDK Graphics2D 生成 PNG，无第三方依赖、无外网请求。
 * 同一批图表同时用于前端详情图形化展示、Excel 报告与 Word 报告，保证三处一致。
 */
public final class ChartRenderer {

    // add by ydlixd 20261210 命名规范：原名 W 改为 plotWidth、H 改为 plotHeight（YY-NAME-02）
    private static final int plotWidth = 900, plotHeight = 460;
    private static final Color TITLE = new Color(0x1F, 0x4E, 0x79);
    private static final Color GRID = new Color(0xE2, 0xE8, 0xF0);
    private static final Color TEXT = new Color(0x33, 0x41, 0x55);
    private static final Color MUTED = new Color(0x94, 0xA3, 0xB8);
    private static final String[] SEVS = {"高", "中", "低", "提示"};
    private static final Color[] SEV_COLORS = {
            new Color(0xC0, 0x39, 0x2B), new Color(0xE6, 0xA2, 0x3C),
            new Color(0x2E, 0x9E, 0x5B), new Color(0x2E, 0x75, 0xB6)};

    private ChartRenderer() { }

    /** 生成 4 张图表：severity / category / side / rules（报告与前端详情页共用）。 */
    public static Map<String, byte[]> render(List<Finding> findings, String project) {
        Map<String, byte[]> out = new LinkedHashMap<>();
        for (String key : CHART_KEYS) out.put(key, renderOne(key, findings, project));
        return out;
    }

    public static final String[] CHART_KEYS = {"severity", "category", "side", "rules"};

    /**
     * 只生成请求的那一张图。
     * 此前 {@code GET /api/tasks/{id}/chart/{name}} 每次都把 4 张 900×460 的图全部画一遍
     * （约 6.6MB 内存 + 数百次字体枚举），登录用户循环请求即可放大 CPU/内存开销。
     */
    public static byte[] renderOne(String name, List<Finding> findings, String project) {
        if (name == null) return null;
        return switch (name) {
            case "severity" -> png(g -> severity(g, findings, project), findings);
            case "category" -> png(g -> category(g, findings, project), findings);
            case "side" -> png(g -> side(g, findings, project), findings);
            case "rules" -> png(g -> rules(g, findings, project), findings);
            default -> null;
        };
    }

    /** 图表对应的结构化数据，供前端指标卡与筛选使用。 */
    public static Map<String, Object> analytics(List<Finding> findings, String project) {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Integer> sev = count(findings, Finding::getSeverity, SEVS);
        Map<String, Integer> cat = countBy(findings, Finding::getCategory);
        Map<String, Integer> rule = countBy(findings, f -> no(f) + " " + s(f.getTitle()));
        int back = 0, front = 0;
        for (Finding f : findings) {
            if ("前端".equals(s(f.getSide()))) front++; else back++;
        }
        int high = sev.getOrDefault("高", 0);
        out.put("project", project);
        out.put("total", findings.size());
        out.put("high", high);
        out.put("highRatio", findings.isEmpty() ? 0 : Math.round(high * 1000.0 / findings.size()) / 10.0);
        out.put("severity", sev);
        // add by ydlixd 20261208：问题分类要覆盖全部类别（不再只给前 10），
        // 上限 60 仅为极端情况兜底（正常工程类别数在 20 以内）。
        out.put("category", top(cat, 60));
        out.put("categoryTotal", cat.size());
        out.put("topRules", top(rule, 8));
        out.put("side", Map.of("后端", back, "前端", front));
        // add by ydlixd 20261210：未使用代码（提示级、不参与技能规则扫描）单独统计，供图形分析卡片展示
        int unused = 0;
        Map<String, Integer> deadByRule = new LinkedHashMap<>();
        for (Finding f : findings) {
            if (!DeadCodeAnalyzer.isDeadCode(f)) continue;
            unused++;
            deadByRule.merge(s(f.getRuleId()), 1, Integer::sum);
        }
        out.put("unused", Map.of(
                "total", unused,
                "methods", deadByRule.getOrDefault(DeadCodeAnalyzer.RULE_METHOD, 0),
                "fields", deadByRule.getOrDefault(DeadCodeAnalyzer.RULE_FIELD, 0),
                "imports", deadByRule.getOrDefault(DeadCodeAnalyzer.RULE_IMPORT, 0),
                "classes", deadByRule.getOrDefault(DeadCodeAnalyzer.RULE_CLASS, 0)));
        out.put("riskLevel", high >= 5 ? "高风险" : (high > 0 ? "中风险" : "低风险"));
        return out;
    }

    /**
     * 审计状态分布（add by ydlixd 20261210）：待审计 / 已确认 / 已忽略。
     * 入参为「未排除已忽略」的全量明细，用于图形分析页的审计状态卡片。
     */
    public static Map<String, Integer> auditStats(List<Finding> all) {
        int pending = 0, confirmed = 0, ignored = 0;
        for (Finding f : all) {
            String st = f.getAuditStatus() == null ? "PENDING" : f.getAuditStatus();
            switch (st) {
                case "CONFIRMED" -> confirmed++;
                case "IGNORED" -> ignored++;
                default -> pending++;
            }
        }
        Map<String, Integer> out = new LinkedHashMap<>();
        out.put("pending", pending);
        out.put("confirmed", confirmed);
        out.put("ignored", ignored);
        return out;
    }

    // ------------------------------------------------------------------
    // 绘图
    // ------------------------------------------------------------------

    private interface Painter { void paint(Graphics2D g); }

    private static byte[] png(Painter p, List<Finding> findings) {
        BufferedImage img = new BufferedImage(plotWidth, plotHeight, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, plotWidth, plotHeight);
        p.paint(g);
        g.dispose();
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            ImageIO.write(img, "png", bos);
            return bos.toByteArray();
        } catch (Exception e) {
            // add by ydlixd 20261208 修复 P3-3（二次审计终版）：原实现裸抛 RuntimeException，
            // 上层无法按异常类型区分处理，也没有可追溯的错误语义；改为 IllegalStateException 并保留 cause。
            throw new IllegalStateException("图表渲染失败（PNG 编码）", e);
        }
    }

    private static void frame(Graphics2D g, String title, String sub) {
        g.setColor(TITLE);
        g.setFont(cn(Font.BOLD, 21));
        g.drawString(title, 34, 42);
        g.setColor(MUTED);
        g.setFont(cn(Font.PLAIN, 12));
        g.drawString(sub, 34, 64);
        g.setColor(GRID);
        g.drawLine(34, 78, plotWidth - 34, 78);
    }

    private static void severity(Graphics2D g, List<Finding> fs, String project) {
        frame(g, "问题严重级别分布", project + " · 共 " + fs.size() + " 项问题");
        Map<String, Integer> c = count(fs, Finding::getSeverity, SEVS);
        // 扇区口径与图例一致：只累加四类已知级别，避免出现非标准级别时角度和不足 360°
        int total = 0;
        for (String k : SEVS) total += c.getOrDefault(k, 0);
        int cx = 250, cy = 265, r = 145, inner = 88;
        double start = 90;
        if (total == 0) {
            g.setColor(new Color(0xED, 0xF2, 0xF7));
            g.fillOval(cx - r, cy - r, 2 * r, 2 * r);
        } else {
            for (int i = 0; i < SEVS.length; i++) {
                // add by ydlixd 20261210 命名规范：原名 n 改为 sevCount（YY-NAME-02）
                int sevCount = c.getOrDefault(SEVS[i], 0);
                if (sevCount <= 0) continue;
                double extent = 360.0 * sevCount / total;
                g.setColor(SEV_COLORS[i]);
                g.fill(new Arc2D.Double(cx - r, cy - r, 2 * r, 2 * r, start, -extent, Arc2D.PIE));
                start -= extent;
            }
        }
        g.setColor(Color.WHITE);
        g.fillOval(cx - inner, cy - inner, 2 * inner, 2 * inner);
        g.setColor(TITLE);
        g.setFont(cn(Font.BOLD, 40));
        // add by ydlixd 20261210 命名规范：原名 t 改为 totalText（YY-NAME-02）
        String totalText = String.valueOf(total);
        g.drawString(totalText, cx - g.getFontMetrics().stringWidth(totalText) / 2, cy + 6);
        g.setColor(MUTED);
        g.setFont(cn(Font.PLAIN, 14));
        g.drawString("问题总数", cx - 28, cy + 30);

        int lx = 470, ly = 135;
        g.setFont(cn(Font.PLAIN, 16));
        for (int i = 0; i < SEVS.length; i++) {
            // add by ydlixd 20261210 命名规范：原名 n 改为 sevCount（YY-NAME-02）
            int sevCount = c.getOrDefault(SEVS[i], 0);
            double pct = total == 0 ? 0 : sevCount * 100.0 / total;
            g.setColor(SEV_COLORS[i]);
            g.fill(new RoundRectangle2D.Double(lx, ly - 13, 16, 16, 5, 5));
            g.setColor(TEXT);
            g.drawString(SEVS[i], lx + 28, ly);
            g.setColor(TITLE);
            g.setFont(cn(Font.BOLD, 17));
            g.drawString(sevCount + " 项", lx + 100, ly);
            g.setFont(cn(Font.PLAIN, 14));
            g.setColor(MUTED);
            g.drawString(String.format("%.1f%%", pct), lx + 190, ly);
            g.setColor(GRID);
            g.fill(new RoundRectangle2D.Double(lx + 28, ly + 12, 300, 8, 4, 4));
            g.setColor(SEV_COLORS[i]);
            g.fill(new RoundRectangle2D.Double(lx + 28, ly + 12, 300 * pct / 100.0, 8, 4, 4));
            ly += 62;
        }
    }

    private static void category(Graphics2D g, List<Finding> fs, String project) {
        frame(g, "问题类别分布 TOP 8", project + " · 按命中数量排序");
        drawBars(g, top(countBy(fs, Finding::getCategory), 8), new Color(0x2E, 0x75, 0xB6));
    }

    private static void rules(Graphics2D g, List<Finding> fs, String project) {
        frame(g, "高频命中规则 TOP 8", project + " · 优先整改重复出现的规则");
        drawBars(g, top(countBy(fs, f -> no(f) + " " + s(f.getTitle())), 8), new Color(0x8E, 0x5A, 0xC8));
    }

    private static void drawBars(Graphics2D g, List<Map<String, Object>> items, Color color) {
        if (items.isEmpty()) {
            g.setColor(MUTED); g.setFont(cn(Font.PLAIN, 16));
            g.drawString("本次扫描未发现问题", 360, 250);
            return;
        }
        int max = items.stream().mapToInt(i -> (Integer) i.get("count")).max().orElse(1);
        // add by ydlixd 20261210 命名规范：原名 x/y 改为 originX/originY（YY-NAME-02）
        int originX = 245, originY = 108, barW = 560, rowH = 42;
        for (Map<String, Object> it : items) {
            String name = cut((String) it.get("name"), 24);
            // add by ydlixd 20261210 命名规范：原名 n 改为 barCount、w 改为 barWidth（YY-NAME-02）
            int barCount = (Integer) it.get("count");
            g.setColor(TEXT); g.setFont(cn(Font.PLAIN, 13));
            g.drawString(name, 34, originY + 13);
            g.setColor(new Color(0xF1, 0xF5, 0xF9));
            g.fill(new RoundRectangle2D.Double(originX, originY, barW, 20, 6, 6));
            int barWidth = Math.max(6, (int) (barW * 1.0 * barCount / max));
            g.setColor(color);
            g.fill(new RoundRectangle2D.Double(originX, originY, barWidth, 20, 6, 6));
            g.setColor(TITLE); g.setFont(cn(Font.BOLD, 13));
            g.drawString(String.valueOf(barCount), originX + barWidth + 10, originY + 16);
            originY += rowH;
        }
    }

    private static void side(Graphics2D g, List<Finding> fs, String project) {
        frame(g, "前后端问题级别对比", project + " · 按代码端与严重级别分组");
        int baseY = 380, plotH = 240, x0 = 130, groupW = 300, barW = 46;
        for (int i = 0; i <= 4; i++) {
            int gy = baseY - plotH * i / 4;
            g.setColor(GRID); g.drawLine(x0, gy, plotWidth - 70, gy);
            g.setColor(MUTED); g.setFont(cn(Font.PLAIN, 11));
            g.drawString(String.valueOf(maxTick(fs) * i / 4), x0 - 40, gy + 4);
        }
        int max = Math.max(1, maxTick(fs));
        String[] sides = {"后端", "前端"};
        for (int gi = 0; gi < 2; gi++) {
            int gx = x0 + 60 + gi * groupW;
            for (int i = 0; i < SEVS.length; i++) {
                // add by ydlixd 20261210 命名规范：原名 n 改为 sideCount、h 改为 barHeight、v 改为 countText（YY-NAME-02）
                int sideCount = 0;
                for (Finding f : fs) {
                    String sd = "前端".equals(s(f.getSide())) ? "前端" : "后端";
                    if (sides[gi].equals(sd) && SEVS[i].equals(s(f.getSeverity()))) sideCount++;
                }
                int barHeight = (int) (plotH * 1.0 * sideCount / max);
                int bx = gx + i * (barW + 12);
                g.setColor(SEV_COLORS[i]);
                g.fill(new RoundRectangle2D.Double(bx, baseY - barHeight, barW, Math.max(barHeight, 2), 5, 5));
                g.setColor(TITLE); g.setFont(cn(Font.BOLD, 12));
                String countText = String.valueOf(sideCount);
                g.drawString(countText, bx + barW / 2 - g.getFontMetrics().stringWidth(countText) / 2, baseY - barHeight - 7);
            }
            g.setColor(TEXT); g.setFont(cn(Font.BOLD, 15));
            g.drawString(sides[gi], gx + 45, baseY + 26);
        }
        int lx = 570, ly = 118;
        for (int i = 0; i < SEVS.length; i++) {
            g.setColor(SEV_COLORS[i]);
            g.fill(new RoundRectangle2D.Double(lx, ly - 11, 14, 14, 4, 4));
            g.setColor(TEXT); g.setFont(cn(Font.PLAIN, 13));
            g.drawString(SEVS[i], lx + 22, ly);
            ly += 30;
        }
    }

    private static int maxTick(List<Finding> fs) {
        int max = 0;
        for (String sd : new String[]{"后端", "前端"}) {
            for (String sev : SEVS) {
                // add by ydlixd 20261210 命名规范：原名 n 改为 sevCount、s 改为 sideText（YY-NAME-02）
                int sevCount = 0;
                for (Finding f : fs) {
                    String sideText = "前端".equals(f.getSide()) ? "前端" : "后端";
                    if (sd.equals(sideText) && sev.equals(f.getSeverity())) sevCount++;
                }
                max = Math.max(max, sevCount);
            }
        }
        return Math.max(4, (int) Math.ceil(max / 4.0) * 4);
    }

    // ------------------------------------------------------------------
    // 工具
    // ------------------------------------------------------------------

    /** 可用的中文字体族名只解析一次（枚举全部系统字体很慢，曾经每张图要重复几十次）。 */
    private static volatile String cnFamily;

    private static Font cn(int style, int size) {
        String family = cnFamily;
        if (family == null) {
            synchronized (ChartRenderer.class) {
                family = cnFamily;
                if (family == null) {
                    Set<String> avail = new HashSet<>(Arrays.asList(
                            GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames()));
                    family = "SansSerif";
                    for (String f : new String[]{"Microsoft YaHei", "微软雅黑", "Noto Sans CJK SC",
                            "WenQuanYi Micro Hei", "SimHei", "PingFang SC"}) {
                        if (avail.contains(f)) { family = f; break; }
                    }
                    cnFamily = family;
                }
            }
        }
        return new Font(family, style, size);
    }

    private static String s(String v) { return v == null ? "" : v; }

    private static String no(Finding f) {
        return s(f.getRuleId()).isBlank() ? s(f.getSkillId()) : s(f.getRuleId());
    }

    private static String cut(String v, int n) {
        return v == null || v.length() <= n ? s(v) : v.substring(0, n) + "…";
    }

    private static Map<String, Integer> count(List<Finding> fs,
                                              java.util.function.Function<Finding, String> fn,
                                              String[] keys) {
        Map<String, Integer> m = new LinkedHashMap<>();
        for (String k : keys) m.put(k, 0);
        for (Finding f : fs) m.merge(s(fn.apply(f)), 1, Integer::sum);
        return m;
    }

    private static Map<String, Integer> countBy(List<Finding> fs,
                                                java.util.function.Function<Finding, String> fn) {
        Map<String, Integer> m = new LinkedHashMap<>();
        for (Finding f : fs) {
            // add by ydlixd 20261210 命名规范：原名 k 改为 keyText（YY-NAME-02）
            String keyText = s(fn.apply(f));
            if (!keyText.isBlank()) m.merge(keyText, 1, Integer::sum);
        }
        return m;
    }

    private static List<Map<String, Object>> top(Map<String, Integer> src, int n) {
        List<Map.Entry<String, Integer>> l = new ArrayList<>(src.entrySet());
        l.sort((a, b) -> b.getValue().compareTo(a.getValue()));
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < Math.min(n, l.size()); i++) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("name", l.get(i).getKey());
            m.put("count", l.get(i).getValue());
            out.add(m);
        }
        return out;
    }
}
