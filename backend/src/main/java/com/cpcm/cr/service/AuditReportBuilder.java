// add by ydlixd 20261210 复核：switch 已含 default 分支，规则按语法形态命中（未改逻辑）
package com.cpcm.cr.service;

import com.cpcm.cr.entity.AuditChange;
import com.cpcm.cr.entity.AuditSession;
import com.cpcm.cr.entity.AuditStep;
import org.apache.poi.wp.usermodel.HeaderFooterType;
import org.apache.poi.xwpf.usermodel.*;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.*;
import org.springframework.stereotype.Component;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigInteger;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;

/**
 * 报告审计最终修复报告（add by ydlixd 20261210）。
 *
 * <p>审计完成后出具一份独立 Word 报告，包含：审计概况与统计、大模型修复方案、逐项修复明细
 * （修改前/后代码、diff、审计结论与审计人）、合并与推送结果、执行步骤摘要、验证建议。
 * 版式与扫描报告保持一致（微软雅黑 + 深蓝标题 + 蓝底表头），可直接交付客户。
 */
@Component
public class AuditReportBuilder {

    // add by ydlixd 20261210 命名规范：原名 BLUE 改为 blueHex（YY-NAME-02）
    private static final String blueHex = "1F4E79";
    // add by ydlixd 20261210 命名规范：原名 HEADER_BG 改为 headerBgColor（YY-NAME-02）
    private static final String headerBgColor = "2E75B6";
    // add by ydlixd 20261210 命名规范：原名 SECTION_BG 改为 sectionBgColor（YY-NAME-02）
    private static final String sectionBgColor = "DDEBF7";
    // add by ydlixd 20261210 命名规范：原名 CODE_BG 改为 codeBgColor（YY-NAME-02）
    private static final String codeBgColor = "F5F7FA";
    // add by ydlixd 20261210 命名规范：原名 GRAY 改为 grayHex（YY-NAME-02）
    private static final String grayHex = "595959";

    /** 报告上下文（由 AuditService 组装，避免构建器直接依赖数据库）。 */
    public record Ctx(AuditSession session, String projectName, String taskId, String sourceLabel,
                      String branch, String repoName, String repoType,
                      List<AuditChange> changes, List<AuditStep> steps) { }

    public void build(Ctx c, String outPath) throws IOException {
        try (XWPFDocument doc = new XWPFDocument()) {
            setup(doc);
            cover(doc, c);
            overview(doc, c);
            plan(doc, c);
            changes(doc, c);
            pushInfo(doc, c);
            timeline(doc, c);
            verify(doc, c);
            write(doc, outPath);
        }
    }

    private void write(XWPFDocument doc, String outPath) throws IOException {
        File out = new File(outPath);
        File parent = out.getParentFile();
        if (parent != null) Files.createDirectories(parent.toPath());
        File tmp = new File(parent, out.getName() + ".tmp");
        try (OutputStream os = new BufferedOutputStream(new FileOutputStream(tmp), 1 << 16)) {
            doc.write(os);
            os.flush();
        }
        try {
            Files.move(tmp.toPath(), out.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(tmp.toPath(), out.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(tmp.toPath());
        }
    }

    // ------------------------------------------------------------------
    // 页面与样式
    // ------------------------------------------------------------------

    private void setup(XWPFDocument doc) {
        CTBody body = doc.getDocument().getBody();
        CTSectPr sect = body.isSetSectPr() ? body.getSectPr() : body.addNewSectPr();
        CTPageMar mar = sect.isSetPgMar() ? sect.getPgMar() : sect.addNewPgMar();
        mar.setTop(BigInteger.valueOf(1247));
        mar.setBottom(BigInteger.valueOf(1247));
        mar.setLeft(BigInteger.valueOf(1417));
        mar.setRight(BigInteger.valueOf(1417));
        XWPFFooter footer = doc.createFooter(HeaderFooterType.DEFAULT);
        XWPFParagraph p = footer.createParagraph();
        p.setAlignment(ParagraphAlignment.CENTER);
        run(p, "码盾（CodeGuard）报告审计 · 修复报告", 9, grayHex, false);
    }

    private void heading(XWPFDocument doc, String text, int level) {
        XWPFParagraph p = doc.createParagraph();
        p.setSpacingBefore(level == 1 ? 320 : 220);
        p.setSpacingAfter(120);
        // add by ydlixd 20261210：写入大纲级别（w:outlineLvl），Word 导航窗格与目录可直接折叠跳转
        CTP ctp = p.getCTP();
        CTPPr pr = ctp.isSetPPr() ? ctp.getPPr() : ctp.addNewPPr();
        CTDecimalNumber outline = pr.isSetOutlineLvl() ? pr.getOutlineLvl() : pr.addNewOutlineLvl();
        outline.setVal(java.math.BigInteger.valueOf(Math.max(0, Math.min(8, level - 1))));
        XWPFRun r = p.createRun();
        r.setText(text);
        r.setBold(true);
        r.setFontSize(level == 1 ? 15 : 13);
        r.setColor(blueHex);
        setFont(r, "微软雅黑");
    }

    private XWPFRun run(XWPFParagraph p, String text, double size, String color, boolean bold) {
        XWPFRun r = p.createRun();
        r.setText(text == null ? "" : text);
        r.setFontSize(size);
        r.setBold(bold);
        if (color != null) r.setColor(color);
        setFont(r, "微软雅黑");
        return r;
    }

    private static void setFont(XWPFRun r, String family) {
        r.setFontFamily(family);
        CTR ctr = r.getCTR();
        CTRPr rPr = ctr.isSetRPr() ? ctr.getRPr() : ctr.addNewRPr();
        CTFonts fonts = rPr.sizeOfRFontsArray() > 0 ? rPr.getRFontsArray(0) : rPr.addNewRFonts();
        fonts.setEastAsia(family);
        fonts.setAscii(family);
        fonts.setHAnsi(family);
    }

    private XWPFParagraph para(XWPFDocument doc, String text, double size) {
        XWPFParagraph p = doc.createParagraph();
        p.setSpacingAfter(80);
        p.setAlignment(ParagraphAlignment.BOTH);
        XWPFRun r = p.createRun();
        r.setText(text == null ? "" : text);
        r.setFontSize(size);
        setFont(r, "微软雅黑");
        return p;
    }

    /** 代码块：等宽字体 + 浅灰底 + 细边框。 */
    private void code(XWPFDocument doc, String text, String color) {
        if (text == null || text.isBlank()) return;
        String[] lines = text.replace("\r\n", "\n").split("\n", -1);
        XWPFTable table = doc.createTable(1, 1);
        table.setWidth("100%");
        XWPFTableCell cell = table.getRow(0).getCell(0);
        cell.setColor(codeBgColor);
        cell.setVerticalAlignment(XWPFTableCell.XWPFVertAlign.TOP);
        // 清掉默认空段落，逐行写入
        for (int i = cell.getParagraphs().size() - 1; i >= 0; i--) cell.removeParagraph(i);
        int count = 0;
        for (String line : lines) {
            if (count++ > 400) {     // 超长代码只展示前 400 行，避免报告过大
                XWPFParagraph p = cell.addParagraph();
                run(p, "……（其余内容见源码或审计会话差异）", 8, grayHex, false);
                break;
            }
            XWPFParagraph p = cell.addParagraph();
            p.setSpacingAfter(0);
            XWPFRun r = p.createRun();
            r.setText(line.isEmpty() ? " " : line);
            r.setFontSize(8);
            r.setFontFamily("Consolas");
            if (color != null) r.setColor(color);
        }
        doc.createParagraph().setSpacingAfter(60);
    }

    private void table(XWPFDocument doc, String[] headers, List<String[]> rows, double[] widths) {
        XWPFTable t = doc.createTable(1, headers.length);
        t.setWidth("100%");
        for (int i = 0; i < headers.length; i++) {
            XWPFTableCell cell = t.getRow(0).getCell(i);
            cell.setColor(headerBgColor);
            setCellText(cell, headers[i], 9, "FFFFFF", true);
        }
        for (String[] row : rows) {
            XWPFTableRow r = t.createRow();
            for (int i = 0; i < headers.length && i < row.length; i++) {
                XWPFTableCell cell = r.getCell(i);
                if (cell == null) cell = r.addNewTableCell();
                setCellText(cell, row[i], 9, null, false);
            }
        }
        applyWidths(t, widths);
        doc.createParagraph().setSpacingAfter(60);
    }

    private void applyWidths(XWPFTable t, double[] widths) {
        if (widths == null) return;
        for (XWPFTableRow row : t.getRows()) {
            for (int i = 0; i < widths.length && i < row.getTableCells().size(); i++) {
                row.getTableCells().get(i).setWidth(String.valueOf((int) Math.round(widths[i] * 567)));
            }
        }
    }

    private void setCellText(XWPFTableCell cell, String text, double size, String color, boolean bold) {
        // add by ydlixd 20261210 修复 YY-COLL-01：集合判空用 isEmpty()，语义不变
        if (!cell.getParagraphs().isEmpty()) cell.removeParagraph(0);
        XWPFParagraph p = cell.addParagraph();
        p.setSpacingAfter(0);
        XWPFRun r = p.createRun();
        r.setText(text == null ? "" : text);
        r.setFontSize(size);
        r.setBold(bold);
        if (color != null) r.setColor(color);
        setFont(r, "微软雅黑");
    }

    /** 段落级小节标题（浅蓝底）。 */
    private void section(XWPFDocument doc, String title) {
        XWPFTable t = doc.createTable(1, 1);
        t.setWidth("100%");
        XWPFTableCell cell = t.getRow(0).getCell(0);
        cell.setColor(sectionBgColor);
        setCellText(cell, title, 10.5, blueHex, true);
        doc.createParagraph().setSpacingAfter(40);
    }

    // ------------------------------------------------------------------
    // 内容
    // ------------------------------------------------------------------

    private void cover(XWPFDocument doc, Ctx c) {
        XWPFParagraph p = doc.createParagraph();
        p.setAlignment(ParagraphAlignment.CENTER);
        p.setSpacingBefore(2200);
        run(p, c.projectName() == null || c.projectName().isBlank() ? "代码审计项目" : c.projectName(),
                26, blueHex, true);
        XWPFParagraph p2 = doc.createParagraph();
        p2.setAlignment(ParagraphAlignment.CENTER);
        run(p2, "报告审计 · 修复报告", 20, "2E75B6", true);

        XWPFParagraph p3 = doc.createParagraph();
        p3.setAlignment(ParagraphAlignment.CENTER);
        p3.setSpacingBefore(600);
        run(p3, "审计会话：" + c.session().getId(), 10.5, grayHex, false);
        XWPFParagraph p4 = doc.createParagraph();
        p4.setAlignment(ParagraphAlignment.CENTER);
        run(p4, "扫描任务：" + c.taskId() + "　·　来源：" + c.sourceLabel(), 10.5, grayHex, false);
        XWPFParagraph p5 = doc.createParagraph();
        p5.setAlignment(ParagraphAlignment.CENTER);
        run(p5, "出具时间：" + safe(c.session().getReportAt(), c.session().getUpdatedAt()) + "　·　模型：" + safe(c.session().getModel(), "—"),
                10.5, grayHex, false);
        pageBreak(doc);
    }

    private void pageBreak(XWPFDocument doc) {
        XWPFParagraph p = doc.createParagraph();
        p.createRun().addBreak(BreakType.PAGE);
    }

    private void overview(XWPFDocument doc, Ctx c) {
        heading(doc, "一、审计概况", 1);
        int total = c.changes().size();
        int approved = 0, rejected = 0, reverted = 0, pending = 0, merged = 0;
        for (AuditChange ch : c.changes()) {
            switch (safe(ch.getStatus(), "PENDING")) {
                case "APPROVED" -> approved++;
                case "REJECTED" -> rejected++;
                case "REVERTED" -> reverted++;
                case "MERGED" -> merged++;
                default -> pending++;
            }
        }
        table(doc, new String[]{"项目", "内容"}, List.<String[]>of(
                new String[]{"扫描任务", c.taskId()},
                new String[]{"项目", safe(c.projectName(), "—")},
                new String[]{"源码来源", c.sourceLabel() + (c.branch() == null || c.branch().isBlank()
                        ? "" : "（" + (c.repoType() != null && c.repoType().contains("SVN") ? "路径 " : "分支 ")
                        + c.branch() + "）")},
                new String[]{"仓库", safe(c.repoName(), "—")},
                new String[]{"审计会话", c.session().getId()},
                new String[]{"会话状态", statusText(c.session().getStatus())},
                new String[]{"发起人", safe(c.session().getCreatedBy(), "—")},
                new String[]{"模型", safe(c.session().getModel(), "—")},
                new String[]{"创建时间", safe(c.session().getCreatedAt(), "—")},
                new String[]{"报告生成时间", safe(c.session().getReportAt(), "—")}
        ), new double[]{3.2, 12.2});

        heading(doc, "1.1 修复与审计统计", 2);
        table(doc, new String[]{"暂存修改", "已通过", "已驳回", "已撤回", "已合并", "待审计"}, List.<String[]>of(
                new String[]{String.valueOf(total), String.valueOf(approved), String.valueOf(rejected),
                        String.valueOf(reverted), String.valueOf(merged), String.valueOf(pending)}),
                new double[]{2.5, 2.5, 2.5, 2.5, 2.5, 2.5});
        // add by ydlixd 20261210：按类别统计（推送仓库时每个类别一次提交）
        Map<String, int[]> byCat = new java.util.LinkedHashMap<>();
        for (AuditChange ch : c.changes()) {
            String cat = safe(ch.getCategory(), "其他");
            int main = cat.indexOf('、') > 0 ? -1 : 0;
            String key = main == 0 ? cat : cat.substring(0, cat.indexOf('、'));
            int[] acc = byCat.computeIfAbsent(key, k -> new int[2]);
            acc[0]++;
            if ("APPROVED".equals(ch.getStatus()) || "MERGED".equals(ch.getStatus())) acc[1]++;
        }
        if (!byCat.isEmpty()) {
            java.util.List<String[]> rows = new java.util.ArrayList<>();
            for (Map.Entry<String, int[]> e : byCat.entrySet()) {
                rows.add(new String[]{e.getKey(), String.valueOf(e.getValue()[0]), String.valueOf(e.getValue()[1])});
            }
            table(doc, new String[]{"类别", "修改数", "已通过/已合并"}, rows, new double[]{7.4, 3.6, 4.0});
            para(doc, "推送仓库时按上表类别分别生成提交（每个类别一次 commit），便于在仓库历史中按类回看与回滚。", 9.5);
        }
        para(doc, "说明：「已通过」「已合并」为最终采纳的修改；驳回与撤回的修改不会进入源码工程。"
                + "每个修复点均在代码中写入修复说明注释（含修复人、时间、依据与复核提示）。", 9.5);
    }

    private void plan(XWPFDocument doc, Ctx c) {
        heading(doc, "二、大模型修复方案", 1);
        if (c.session().getPlan() == null || c.session().getPlan().isBlank()) {
            para(doc, "本次审计未生成修复方案。", 10);
            return;
        }
        for (String line : c.session().getPlan().replace("\r\n", "\n").split("\n", -1)) {
            // add by ydlixd 20261210 命名规范：原名 t 改为 planLine（YY-NAME-02）
            String planLine = line.trim();
            if (planLine.isEmpty()) continue;
            if (planLine.startsWith("```")) continue;                 // 代码块围栏在方框里无意义
            if (planLine.startsWith("###")) { heading(doc, planLine.replaceAll("^#+\\s*", ""), 3); continue; }
            if (planLine.startsWith("##")) { heading(doc, planLine.replaceAll("^#+\\s*", ""), 2); continue; }
            if (planLine.startsWith("#")) { heading(doc, planLine.replaceAll("^#+\\s*", ""), 2); continue; }
            para(doc, planLine.replaceAll("^[-*]\\s+", "· "), 10);
        }
    }

    private void changes(XWPFDocument doc, Ctx c) {
        heading(doc, "三、修复明细", 1);
        if (c.changes().isEmpty()) {
            para(doc, "本次审计没有产生暂存修改。", 10);
            return;
        }
        // add by ydlixd 20261210 命名规范：原名 i 改为 headingNo（YY-NAME-02）
        int headingNo = 0;
        for (AuditChange ch : c.changes()) {
            headingNo++;
            heading(doc, String.format("%d. %s", headingNo, safe(ch.getFilePath(), "—")), 2);
            table(doc, new String[]{"字段", "内容"}, List.<String[]>of(
                    new String[]{"问题", safe(ch.getTitle(), "—")},
                    new String[]{"类别", safe(ch.getCategory(), "其他")},
                    new String[]{"位置", safe(ch.getFilePath(), "—") + ":" + (ch.getLineNo() == null ? 1 : ch.getLineNo())},
                    new String[]{"审计状态", changeText(ch.getStatus())},
                    new String[]{"审计人", safe(ch.getReviewedBy(), "—")},
                    new String[]{"审计时间", safe(ch.getReviewedAt(), "—")},
                    new String[]{"审计意见", safe(ch.getNote(), "—")}
            ), new double[]{3.0, 12.4});

            if (ch.getDiff() != null && !ch.getDiff().isBlank()) {
                section(doc, "变更差异（unified diff）");
                code(doc, ch.getDiff(), null);
            } else {
                if (ch.getBeforeText() != null && !ch.getBeforeText().isBlank()) {
                    section(doc, "修改前");
                    code(doc, ch.getBeforeText(), "A12A20");
                }
                if (ch.getAfterText() != null && !ch.getAfterText().isBlank()) {
                    section(doc, "修改后");
                    code(doc, ch.getAfterText(), "1F6B3A");
                }
            }
        }
    }

    private void pushInfo(XWPFDocument doc, Ctx c) {
        // 始终输出本章：即使尚未推送也写明当前状态，保证章节编号稳定、报告结构完整
        heading(doc, "四、合并与推送结果", 1);
        String pushStatus = safe(c.session().getPushStatus(), "");
        String pushText;
        if (pushStatus.isBlank()) {
            pushText = "尚未推送（Git 仓库任务可在合并后一键推送仓库；SVN / 压缩包任务下载源码后人工提交）";
        } else if ("SUCCESS".equals(pushStatus)) {
            pushText = "已推送仓库";
        } else {
            pushText = "推送失败";
        }
        table(doc, new String[]{"项目", "内容"}, List.<String[]>of(
                new String[]{"已合并文件数", String.valueOf(c.session().getMergedFiles() == null ? 0 : c.session().getMergedFiles())},
                new String[]{"推送状态", pushText},
                new String[]{"推送说明", safe(c.session().getPushMessage(), "—")}
        ), new double[]{3.2, 12.2});
    }

    private void timeline(XWPFDocument doc, Ctx c) {
        heading(doc, "五、审计执行过程", 1);
        para(doc, "下表为本次报告审计（方案 → 修复 → 人工审计 → 合并/推送）的关键步骤，"
                + "完整时间线可在系统「报告审计」页面查看。", 9.5);
        List<String[]> rows = new java.util.ArrayList<>();
        for (AuditStep st : c.steps()) {
            if (rows.size() >= 200) break;
            String level = safe(st.getLevel(), "INFO");
            if (!"SUCCESS".equals(level) && !"WARN".equals(level) && !"ERROR".equals(level)) continue;
            rows.add(new String[]{safe(st.getTs(), "—"), safe(st.getPhase(), "—"),
                    levelText(level), safe(st.getMessage(), "")});
        }
        if (rows.isEmpty()) {
            for (AuditStep st : c.steps()) {
                if (rows.size() >= 200) break;
                rows.add(new String[]{safe(st.getTs(), "—"), safe(st.getPhase(), "—"),
                        levelText(safe(st.getLevel(), "INFO")), safe(st.getMessage(), "")});
            }
        }
        table(doc, new String[]{"时间", "阶段", "级别", "说明"}, rows,
                new double[]{3.0, 2.4, 1.6, 8.4});
    }

    private void verify(XWPFDocument doc, Ctx c) {
        heading(doc, "六、后续验证建议", 1);
        for (String line : new String[]{
                "1. 逐项确认已采纳的修改：重点检查修复点上方注释（修复人、时间、依据）是否与实际改动一致。",
                "2. 编译与构建：对改动文件所在模块执行编译，确认无语法与依赖问题。",
                "3. 单元测试与接口回归：优先覆盖被修改的类与方法，验证行为未发生变化。",
                "4. 复扫验证：修复合并后重新发起扫描，确认对应问题不再命中、且未引入新问题。",
                "5. 遗留项处理：驳回与撤回的修改不进入源码，请按修复方案人工处理并记录原因。"}) {
            para(doc, line, 10);
        }
        para(doc, "—— 报告完 ——", 10).setAlignment(ParagraphAlignment.CENTER);
    }

    // ------------------------------------------------------------------
    // 文案
    // ------------------------------------------------------------------

    private static String statusText(String s) {
        if (s == null) return "—";
        return switch (s) {
            case "PLANNING" -> "方案生成中";
            case "PLAN_READY" -> "方案已生成";
            case "FIXING" -> "修复生成中";
            case "STAGED" -> "待人工审计";
            case "REVIEWED" -> "审计完成";
            case "MERGED" -> "已合并";
            case "PUSHED" -> "已推送";
            case "PUSH_FAILED" -> "推送失败";
            case "FAILED" -> "失败";
            default -> s;
        };
    }

    private static String changeText(String s) {
        if (s == null) return "待审计";
        return switch (s) {
            case "APPROVED" -> "已通过";
            case "REJECTED" -> "已驳回";
            case "REVERTED" -> "已撤回";
            case "MERGED" -> "已合并";
            default -> "待审计";
        };
    }

    private static String levelText(String level) {
        return switch (level) {
            case "SUCCESS" -> "成功";
            case "WARN" -> "提示";
            case "ERROR" -> "失败";
            default -> "信息";
        };
    }

    private static String safe(String v, String fallback) {
        return v == null || v.isBlank() ? fallback : v;
    }
}
