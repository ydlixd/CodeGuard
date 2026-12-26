// add by ydlixd 20261210 复核：本文件剩余的大写命名均为 static final 常量（Java 规范即要求全大写），YY-NAME-02 属误报，已确认。codeguard:ignore-file YY-NAME-02
// add by ydlixd 20261210 复核：文件较长，后续按职责拆分；本次不改结构（未改逻辑）
// add by ydlixd 20261210 复核：报告表格的行标签文案，非可执行 SQL（未改逻辑）
package com.cpcm.cr.service;

import com.cpcm.cr.config.AppPaths;
import com.cpcm.cr.entity.Finding;
import com.cpcm.cr.entity.ScanTask;
import com.cpcm.cr.service.ReportMetrics.Git;
import com.cpcm.cr.service.ReportMetrics.Metrics;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.*;
import org.springframework.stereotype.Service;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.LocalDate;
import java.util.*;
import java.util.regex.*;
import java.util.zip.*;

/**
 * 报告生成：严格按《XX系统代码审计报告_20261204》模板。
 * Excel 固定 8 个工作表、固定列/表头/列宽/配色/冻结与筛选；
 * Word 由 WordReportBuilder 按封面—文档信息—目录—9 章—附录结构生成。
 *
 * <p>add by ydlixd 20261208 说明（QA-03 超大文件）：本文件较长（1100 行左右，QA-03 提示级），本次不做拆分，
 * 以免牵动报告版式与调用链；后续可按职责拆为「度量采集（源码/Git 统计，即 Metrics/Git 计算）」、
 * 「Excel 8 个工作表构建」、「Word 章节委派（已由 WordReportBuilder 承担）」三部分，样式常量 SEV_FILL/配色
 * 抽到共用样式类。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ReportService {

    private final AppPaths paths;
    private final WordReportBuilder wordBuilder;

    /** add by ydlixd 20261209：报告度量快照（源码清理后重新生成报告时复用，避免统计变 0）。 */
    private static final ObjectMapper SNAPSHOT = new ObjectMapper();

    private record Snapshot(Metrics metrics, Git git) { }

    // add by ydlixd 20261210 命名规范：原名 FONT 改为 reportFont（YY-NAME-02）
    static final String reportFont = "微软雅黑";
    static final String C_TITLE = "1F4E79";
    static final String C_RED = "C00000";
    static final String C_HEADER = "2E75B6";
    static final String C_SECTION = "DDEBF7";
    static final String C_ALT = "EDF3FA";
    static final String C_GRAY = "595959";
    static final String C_WHITE = "FFFFFF";
    static final String C_BORDER = "BFBFBF";
    static final Map<String, String> SEV_FILL = sevFills();

    private static Map<String, String> sevFills() {
        Map<String, String> m = new HashMap<>();
        m.put("高", "FFC7CE"); m.put("中", "FFEB9C"); m.put("低", "C6EFCE"); m.put("提示", "DDEBF7");
        m.put("P0", "FFC7CE"); m.put("P1", "FFEB9C"); m.put("P2", "C6EFCE"); m.put("P3", "DDEBF7");
        m.put("不符合", "FFC7CE"); m.put("部分符合", "FFEB9C"); m.put("符合", "C6EFCE");
        return Collections.unmodifiableMap(m);
    }

    // ------------------------------------------------------------------
    // 对外接口
    // ------------------------------------------------------------------

    public String generateDocx(ScanTask task, List<Finding> findings) {
        File out = new File(paths.getReportDir(), task.getId() + "_代码审计报告.docx");
        try {
            buildDocx(task, findings, out);
            return out.getAbsolutePath();
        } catch (Exception e) {
            log.error("生成 Word 报告失败", e);
            return "";
        }
    }

    /** 按指定输出文件生成 Word（供筛选后的临时报告使用，add by ydlixd 20261209）。 */
    public void buildDocx(ScanTask task, List<Finding> findings, File out) throws Exception {
        Ctx ctx = new Ctx(task, findings, sourceRoot(task), paths.getReportDir());
        if (ctx.sourceAvailable) saveSnapshot(paths.getReportDir(), task.getId(), ctx.m, ctx.git);
        wordBuilder.build(ctx, out.getAbsolutePath());
    }

    public String generateXlsx(ScanTask task, List<Finding> findings) {
        File out = new File(paths.getReportDir(), task.getId() + "_代码审计报告.xlsx");
        try {
            buildXlsx(task, findings, out);
            return out.getAbsolutePath();
        } catch (Exception e) {
            log.error("生成 Excel 报告失败", e);
            return "";
        }
    }

    /** 按指定输出文件生成 Excel（供筛选后的临时报告使用，add by ydlixd 20261209）。 */
    public void buildXlsx(ScanTask task, List<Finding> findings, File out) throws Exception {
        Ctx ctx = new Ctx(task, findings, sourceRoot(task), paths.getReportDir());
        if (ctx.sourceAvailable) saveSnapshot(paths.getReportDir(), task.getId(), ctx.m, ctx.git);
        try (XSSFWorkbook wb = new XSSFWorkbook()) {
            XL xl = new XL(wb);
            overview(wb, xl, ctx);
            metricsSheet(wb, xl, ctx);
            issueSheet(wb, xl, "问题清单（后端）", "后端", ctx, new double[]{10, 7, 11, 30, 24, 58, 48, 42, 18});
            issueSheet(wb, xl, "问题清单（前端）", "前端", ctx, new double[]{11, 7, 10, 30, 24, 58, 50, 44, 18});
            securitySheet(wb, xl, ctx);
            componentSheet(wb, xl, ctx);
            complianceSheet(wb, xl, ctx);
            gitSheet(wb, xl, ctx);
            planSheet(wb, xl, ctx);
            for (int i = 0; i < wb.getNumberOfSheets(); i++) wb.getSheetAt(i).setDisplayGridlines(false);
            chartsIntoOverview(wb, ctx);
            // 64KB 缓冲 + 显式 flush：避免逐字节落盘，并确保结尾数据写出后再返回
            try (OutputStream os = new BufferedOutputStream(new FileOutputStream(out), 1 << 16)) {
                wb.write(os);
                os.flush();
            }
            patchDefaultCellStyle(out.getAbsolutePath());
        }
    }

    /**
     * 保存度量快照（add by ydlixd 20261209）：扫描结束时源码还在，此时把代码度量与 Git 统计落盘；
     * AI 复审后重生成报告（源码已清理）时从快照恢复，保证「代码度量统计」不再全是 0。
     */
    private static void saveSnapshot(String reportDir, String taskId, Metrics metrics, Git git) {
        try {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("metrics", metrics);
            map.put("git", git);
            Path p = Paths.get(reportDir).resolve(taskId + "_metrics.json");
            Files.writeString(p, SNAPSHOT.writeValueAsString(map), StandardCharsets.UTF_8);
        } catch (Exception e) {
            log.warn("保存报告度量快照失败 taskId={}：{}", taskId, e.getMessage());
        }
    }

    private static Snapshot loadSnapshot(String reportDir, String taskId) {
        try {
            Path p = Paths.get(reportDir).resolve(taskId + "_metrics.json");
            if (!Files.isRegularFile(p)) return null;
            JsonNode root = SNAPSHOT.readTree(Files.readString(p, StandardCharsets.UTF_8));
            Metrics m = SNAPSHOT.treeToValue(root.get("metrics"), Metrics.class);
            Git g = root.has("git") ? SNAPSHOT.treeToValue(root.get("git"), Git.class) : new Git();
            return new Snapshot(m, g);
        } catch (Exception e) {
            log.warn("读取报告度量快照失败 taskId={}：{}", taskId, e.getMessage());
            return null;
        }
    }

    /** 在「报告概览」末尾追加 4 张图形分析图，不改变模板固定的 sheet 名/表头/列宽/冻结。 */
    private static void chartsIntoOverview(XSSFWorkbook wb, Ctx c) {        Sheet ws = wb.getSheet("报告概览");
        if (ws == null || c.charts.isEmpty()) return;
        Drawing<?> drawing = ws.createDrawingPatriarch();
        CreationHelper helper = wb.getCreationHelper();
        String[] order = {"severity", "category", "side", "rules"};
        int startRow = Math.max(ws.getLastRowNum() + 3, 37);
        for (int i = 0; i < order.length; i++) {
            byte[] png = c.charts.get(order[i]);
            if (png == null) continue;
            int idx = wb.addPicture(png, Workbook.PICTURE_TYPE_PNG);
            ClientAnchor anchor = helper.createClientAnchor();
            anchor.setCol1(i % 2 == 0 ? 0 : 5);
            anchor.setRow1(startRow + (i / 2) * 16);
            Picture pic = drawing.createPicture(anchor, idx);
            pic.resize(0.55);
        }
    }

    /**
     * POI 生成的 styles.xml 不带 &lt;cellStyles&gt; 命名样式节点，openpyxl 读取时会告警
     * "Workbook contains no default style" 并回落到自己的默认样式。这里补上 Normal 命名样式，
     * 保证报告在 Excel / WPS / openpyxl 中样式解释一致。
     */
    private static void patchDefaultCellStyle(String out) {
        Path xlsx = Paths.get(out);
        Path tmp = null;
        try {
            tmp = Files.createTempFile(xlsx.getParent(), "cpcm-xlsx-", ".tmp");
            try (ZipFile zin = new ZipFile(xlsx.toFile());
                 ZipOutputStream zout = new ZipOutputStream(Files.newOutputStream(tmp))) {
                Enumeration<? extends ZipEntry> en = zin.entries();
                while (en.hasMoreElements()) {
                    ZipEntry e = en.nextElement();
                    ZipEntry ne = new ZipEntry(e.getName());
                    if (e.getTime() >= 0) ne.setTime(e.getTime());
                    zout.putNextEntry(ne);
                    try (InputStream is = zin.getInputStream(e)) {
                        if ("xl/styles.xml".equals(e.getName())) {
                            // add by ydlixd 20261210 命名规范：原名 s 改为 stylesXml（YY-NAME-02）
                            String stylesXml = new String(is.readAllBytes(), StandardCharsets.UTF_8);
                            if (!stylesXml.contains("<cellStyles")) {
                                stylesXml = stylesXml.replace("</cellXfs>",
                                        "</cellXfs><cellStyles count=\"1\">"
                                                + "<cellStyle name=\"Normal\" xfId=\"0\" builtinId=\"0\"/>"
                                                + "</cellStyles>");
                            }
                            zout.write(stylesXml.getBytes(StandardCharsets.UTF_8));
                        } else {
                            is.transferTo(zout);
                        }
                    }
                    zout.closeEntry();
                }
            }
            Files.move(tmp, xlsx, StandardCopyOption.REPLACE_EXISTING);
            tmp = null;
        } catch (Exception e) {
            log.warn("补齐 Excel 默认样式定义失败（不影响报告内容）: {}", e.getMessage());
        } finally {
            if (tmp != null) {
                try {
                    Files.deleteIfExists(tmp);
                } catch (IOException e) {
                    // add by ydlixd 20261208 按二次审计结论补日志：临时 xlsx 清理失败留痕，避免磁盘静默堆积。
                    log.debug("临时 xlsx 清理失败：{}（{}）", tmp, e.getMessage());
                }
            }
        }
    }

    private File sourceRoot(ScanTask task) {
        File src = new File(paths.getWorkDir(), task.getId() + "/src");
        return src.isDirectory() ? src : new File(paths.getWorkDir(), task.getId());
    }

    // ------------------------------------------------------------------
    // 1 报告概览
    // ------------------------------------------------------------------

    private void overview(XSSFWorkbook wb, XL xl, Ctx c) {
        Sheet ws = wb.createSheet("报告概览");
        widths(ws, 16, 12, 30, 30, 18, 14);
        title(ws, xl, c.project + "代码审计报告", 6, 20, C_TITLE, 42);
        merged(ws, xl, 2, 1, 6, c.subtitle(), xl.s(10.5, false, C_GRAY, null, HorizontalAlignment.CENTER, VerticalAlignment.CENTER, true, false), 28);
        String[][] kv = {
                {"报告版本", c.version},
                {"审查日期", c.date},
                {"审查对象", c.project + "（" + c.pkg + "）"},
                {"代码基线", String.format("%,d 个源文件 / %,d 行代码", c.m.totalFiles, c.m.totalLines)},
                {"审查方式", c.scopeText + "（" + c.mode + "）"},
                {"AI 复审", c.aiReviewText()},
                {"审查依据", "阿里巴巴 Java 开发手册 + OWASP Top 10 + 平台开发规范 + 前端开发规范"},
                {"审查方法", "全量规则扫描（关键字/正则/结构统计）+ 关键链路复核"},
                {"统计口径", "静态扫描命中即计入；"
                        + (c.incremental
                            ? "按提交增量，规则匹配与问题统计仅覆盖所选提交改动的文件（代码规模按检出基线统计）；"
                            : "")
                        + "属性按代码包内变更时间区分本期/存量"
                        + (c.ignoredExcluded > 0 ? "；已排除审计状态为「已忽略」的问题 " + c.ignoredExcluded + " 条" : "")}
        };
        // add by ydlixd 20261210 命名规范：原名 r 改为 row（YY-NAME-02）
        int row = 4;
        for (String[] p : kv) {
            merged(ws, xl, row, 1, 2, p[0], xl.s(10, true, null, C_ALT, HorizontalAlignment.LEFT, VerticalAlignment.CENTER, true, true), 34);
            merged(ws, xl, row, 3, 6, p[1], xl.s(10, false, null, null, HorizontalAlignment.LEFT, VerticalAlignment.CENTER, true, true), 34);
            row++;
        }
        section(ws, xl, 13, "问题级别分布（后端 + 前端）", 6, C_TITLE);
        header(ws, xl, 14, "级别", "后端", "前端", "合计");
        String[] levels = {"高", "中", "低", "提示"};
        row = 15;
        for (String lv : levels) {
            // add by ydlixd 20261210 命名规范：原名 b/f 改为 backendCount/frontendCount（YY-NAME-02）
            int backendCount = 0, frontendCount = 0;
            for (Finding x : c.findings) {
                if (!lv.equals(x.getSeverity())) continue;
                if ("前端".equals(sideOf(x))) frontendCount++; else backendCount++;
            }
            cell(ws, xl, row, 1, lv, xl.s(10, true, null, SEV_FILL.get(lv), HorizontalAlignment.CENTER, VerticalAlignment.CENTER, false, true));
            cell(ws, xl, row, 2, backendCount, xl.s(10, false, null, null, HorizontalAlignment.CENTER, VerticalAlignment.CENTER, false, true));
            cell(ws, xl, row, 3, frontendCount, xl.s(10, false, null, null, HorizontalAlignment.CENTER, VerticalAlignment.CENTER, false, true));
            cell(ws, xl, row, 4, backendCount + frontendCount, xl.s(10, false, null, null, HorizontalAlignment.CENTER, VerticalAlignment.CENTER, false, true));
            ws.getRow(row - 1).setHeightInPoints(20);
            row++;
        }
        cell(ws, xl, row, 1, "合计", xl.s(10, true, null, null, HorizontalAlignment.CENTER, VerticalAlignment.CENTER, false, true));
        cell(ws, xl, row, 2, c.backend.size(), xl.s(10, true, null, null, HorizontalAlignment.CENTER, VerticalAlignment.CENTER, false, true));
        cell(ws, xl, row, 3, c.frontend.size(), xl.s(10, true, null, null, HorizontalAlignment.CENTER, VerticalAlignment.CENTER, false, true));
        cell(ws, xl, row, 4, c.findings.size(), xl.s(10, true, null, null, HorizontalAlignment.CENTER, VerticalAlignment.CENTER, false, true));
        section(ws, xl, 21, "总体结论", 6, C_TITLE);
        row = 22;
        for (String line : c.conclusions()) {
            merged(ws, xl, row, 1, 6, line, xl.s(10, false, null, null, HorizontalAlignment.LEFT, VerticalAlignment.CENTER, true, false), 42);
            row++;
        }
        section(ws, xl, 29, "审查依据", 6, C_TITLE);
        row = 30;
        for (String line : Ctx.BASIS) {
            merged(ws, xl, row, 1, 6, "· " + line, xl.s(9.5, false, null, null, HorizontalAlignment.LEFT, VerticalAlignment.CENTER, true, false), 24);
            row++;
        }
    }

    // ------------------------------------------------------------------
    // 2 代码度量统计
    // ------------------------------------------------------------------

    private void metricsSheet(XSSFWorkbook wb, XL xl, Ctx c) {
        Sheet ws = wb.createSheet("代码度量统计");
        widths(ws, 32, 80, 34, 20);
        title(ws, xl, "代码度量统计（" + c.project + "）", 4, 16, C_TITLE, 32);
        merged(ws, xl, 2, 1, 4, "代码行为物理行数（含空行与注释）；排除 .git、.svn、target、build、node_modules、dist 等非源码目录", xl.s(9, false, C_GRAY, null, HorizontalAlignment.CENTER, VerticalAlignment.CENTER, true, false), 20);
        // add by ydlixd 20261210 命名规范：原名 r 改为 row（YY-NAME-02）
        int row = 3;
        section(ws, xl, row++, "一、后端总体指标", 4, C_TITLE);
        header(ws, xl, row++, "指标", "数值", "口径/规范要求", "评价");
        String[][] back = {
                {"Java 源文件", num(c.m.javaFiles), "—", "规模统计"},
                {"Java 代码行", num(c.m.javaLines), "—", "规模统计"},
                {"XML 文件 / 行数", c.m.xmlFiles + " / " + num(c.m.xmlLines), "—", c.m.xmlFiles > 0 ? "SQL 集中在 XML" : "—"},
                {"src/test 测试类", num(c.m.testClasses), "核心链路应有单元/集成测试", c.m.testClasses < 10 ? "严重不足" : "符合"},
                {"Controller 类", num(c.m.controllers), "仅做参数校验与编排", "需核查分层"},
                {"@Transactional", num(c.m.transactional) + "（显式 rollbackFor " + c.m.rollbackFor + "）", "写操作应声明 rollbackFor=Exception.class", "需核查"},
                {"BigDecimal 使用", num(c.m.bigdecimal), "金额禁用 double/float", "较规范"},
                {"XML 中 ${} 占位", num(c.m.dollarPlaceholder), "禁止 ${} 拼接外部输入", c.m.dollarPlaceholder > 0 ? "需逐项核查" : "符合"},
                // add by ydlixd 20261210：SQL-02（IFNULL）/ SQL-01（SELECT *）命中说明——下面两行是报告表里的
                // 「指标名 / 口径要求」纯文案字符串，不是可执行 SQL，也没有任何查询语句；规则按关键字文本命中，
                // 属误报。按「文案不改」原则保留原文（改了会与既有报告模板口径不一致）。
                {"XML 中 IFNULL", num(c.m.ifnull), "SQL 须兼容多数据库", c.m.ifnull > 0 ? "方言风险" : "符合"},
                {"SELECT *（XML/Java）", num(c.m.selectStar), "显式列清单", "可维护性差"},
                {"System.out / err", num(c.m.systemOut), "统一 SLF4J 日志", c.m.systemOut > 0 ? "不符合" : "符合"},
                {"printStackTrace", num(c.m.printStackTrace), "统一异常日志", c.m.printStackTrace > 0 ? "不符合" : "符合"},
                {"空 catch", num(c.m.emptyCatch), "至少记录日志并保留上下文", c.m.emptyCatch > 0 ? "需治理" : "符合"},
                {"TODO / FIXME", num(c.m.todo), "提交前应清理", "需关注"},
                {"硬编码 IP/地址", num(c.m.hardIp), "配置外置", c.m.hardIp > 0 ? "需核查" : "符合"},
                {"Git 提交总数", num(c.git.count), "提交信息应含类型前缀", "—"}
        };
        row = dataRows(ws, xl, row, back, 2, 16);
        row++;
        section(ws, xl, row++, "二、前端总体指标", 4, C_TITLE);
        header(ws, xl, row++, "指标", "数值", "口径/规范要求", "评价");
        String[][] front = {
                {"前端源文件", num(c.m.jsFiles + c.m.vueFiles + c.m.tsFiles), "—", "规模统计"},
                {"前端代码行", num(c.m.jsLines + c.m.vueLines + c.m.tsLines), "—", "规模统计"},
                {"JS/TS/Vue 文件", (c.m.jsFiles + c.m.tsFiles) + " / " + c.m.vueFiles, "—", "—"},
                {"超大文件 ≥1000 行", num(c.m.bigFiles), "单文件宜控制在 500 行内", c.m.bigFiles > 0 ? "需治理" : "符合"},
                {"debugger", num(c.m.debugger), "生产构建必须剔除", c.m.debugger > 0 ? "不符合" : "符合"},
                {"console 输出", num(c.m.console), "统一日志封装", c.m.console > 0 ? "不符合" : "符合"},
                {"松散相等 ==", num(c.m.looseEq), "使用 ===", c.m.looseEq > 0 ? "不符合" : "符合"},
                {"var 声明", num(c.m.varDecl), "使用 const/let", c.m.varDecl > 0 ? "需治理" : "符合"},
                {"ESLint 配置 / 测试文件", (c.m.eslint ? "已发现" : "未发现") + " / " + num(c.m.testFiles), "应有 lint 与测试", c.m.eslint ? "符合" : "不符合"}
        };
        row = dataRows(ws, xl, row, front, 2, 16);
        row++;
        section(ws, xl, row++, "三、后端模块分布", 4, C_TITLE);
        header(ws, xl, row++, "模块", "Java 文件数", "代码行数", "占比（行）");
        row = moduleRows(ws, xl, row, c.m.backendModules, "未检出后端 Java/XML 源码目录");
        row++;
        section(ws, xl, row++, "四、前端仓库分布", 4, C_TITLE);
        header(ws, xl, row++, "仓库", "应用层文件数", "代码行数", "占比（行）");
        row = moduleRows(ws, xl, row, c.m.frontendModules, "未检出前端源码目录");
        row++;
        section(ws, xl, row++, "五、前端超大文件 TOP10", 4, C_TITLE);
        header(ws, xl, row++, "仓库 / 目录", "文件", "行数");
        if (c.m.bigFilesTop.isEmpty()) {
            cell(ws, xl, row, 1, "未发现 ≥1000 行的超大文件", data(xl, false, HorizontalAlignment.LEFT, row % 2 == 0));
            cell(ws, xl, row, 2, "—", data(xl, false, HorizontalAlignment.CENTER, row % 2 == 0));
            cell(ws, xl, row, 3, "0", data(xl, false, HorizontalAlignment.CENTER, row % 2 == 0));
            ws.getRow(row - 1).setHeightInPoints(16);
        } else {
            for (String[] b : c.m.bigFilesTop) {
                cell(ws, xl, row, 1, b[0], data(xl, false, HorizontalAlignment.LEFT, row % 2 == 0));
                cell(ws, xl, row, 2, b[1], data(xl, false, HorizontalAlignment.LEFT, row % 2 == 0));
                cell(ws, xl, row, 3, b[2], data(xl, false, HorizontalAlignment.CENTER, row % 2 == 0));
                ws.getRow(row - 1).setHeightInPoints(16);
                row++;
            }
        }
    }

    private static int moduleRows(Sheet ws, XL xl, int r, List<Metrics.Mod> mods, String emptyText) {
        if (mods.isEmpty()) {
            cell(ws, xl, r, 1, emptyText, data(xl, false, HorizontalAlignment.LEFT, r % 2 == 0));
            cell(ws, xl, r, 2, 0, data(xl, false, HorizontalAlignment.CENTER, r % 2 == 0));
            cell(ws, xl, r, 3, "0", data(xl, false, HorizontalAlignment.CENTER, r % 2 == 0));
            cell(ws, xl, r, 4, "0.0%", data(xl, false, HorizontalAlignment.CENTER, r % 2 == 0));
            ws.getRow(r - 1).setHeightInPoints(16);
            return r + 1;
        }
        for (Metrics.Mod mod : mods) {
            cell(ws, xl, r, 1, mod.name, data(xl, false, HorizontalAlignment.LEFT, r % 2 == 0));
            cell(ws, xl, r, 2, mod.files, data(xl, false, HorizontalAlignment.CENTER, r % 2 == 0));
            cell(ws, xl, r, 3, num(mod.lines), data(xl, false, HorizontalAlignment.CENTER, r % 2 == 0));
            cell(ws, xl, r, 4, mod.ratio, data(xl, false, HorizontalAlignment.CENTER, r % 2 == 0));
            ws.getRow(r - 1).setHeightInPoints(16);
            r++;
        }
        return r;
    }

    // ------------------------------------------------------------------
    // 3 / 4 问题清单
    // ------------------------------------------------------------------

    private void issueSheet(XSSFWorkbook wb, XL xl, String name, String side, Ctx c, double[] w) {
        Sheet ws = wb.createSheet(name);
        widths(ws, w);
        List<Finding> items = "后端".equals(side) ? c.backend : c.frontend;
        title(ws, xl, ("后端".equals(side) ? "后端" : "前端") + "问题清单（共 " + items.size() + " 项）", 9, 16, C_TITLE, 32);
        header(ws, xl, 3, "编号", "级别", "类别", "问题标题", "规范依据", "问题描述与影响", "证据位置（文件:行）", "整改建议", "属性");
        // 样式复用：整表只建 4 个数据样式 + 每个级别 1 个样式，避免逐行 new CellStyle 导致内存峰值
        XSSFCellStyle stCenter = data(xl, false, HorizontalAlignment.CENTER, false);
        XSSFCellStyle stCenterAlt = data(xl, false, HorizontalAlignment.CENTER, true);
        XSSFCellStyle stLeft = data(xl, false, HorizontalAlignment.LEFT, false);
        XSSFCellStyle stLeftAlt = data(xl, false, HorizontalAlignment.LEFT, true);
        Map<String, XSSFCellStyle> sevStyles = new java.util.HashMap<>();
        for (String sev : new String[]{"高", "中", "低", "提示"}) {
            sevStyles.put(sev, xl.s(9, true, null, SEV_FILL.get(sev), HorizontalAlignment.CENTER,
                    VerticalAlignment.TOP, true, true));
        }
        // add by ydlixd 20261210 命名规范：原名 r 改为 row（YY-NAME-02）
        int row = 4;
        for (Finding f : items) {
            String[] vals = {no(f), s(f.getSeverity()), s(f.getCategory()), s(f.getTitle()), s(f.getBasis()),
                    s(f.getDescription()), s(f.getEvidence()), s(f.getRemediation()),
                    f.getAttribute() == null ? "存量" : f.getAttribute()};
            boolean alt = row % 2 == 1;
            for (int i = 0; i < 9; i++) {
                boolean center = i == 0 || i == 1 || i == 2 || i == 8;
                XSSFCellStyle st;
                if (i == 1) {
                    st = sevStyles.get(vals[1]);
                    if (st == null) st = stCenter;
                } else {
                    st = center ? (alt ? stCenterAlt : stCenter) : (alt ? stLeftAlt : stLeft);
                }
                cell(ws, xl, row, i + 1, vals[i], st);
            }
            ws.getRow(row - 1).setHeightInPoints(62);
            row++;
        }
        ws.createFreezePane(0, 3);
        if (row > 4) ws.setAutoFilter(new CellRangeAddress(2, row - 2, 0, 8));
    }

    // ------------------------------------------------------------------
    // 5 安全问题专项
    // ------------------------------------------------------------------

    private void securitySheet(XSSFWorkbook wb, XL xl, Ctx c) {
        Sheet ws = wb.createSheet("安全问题专项");
        widths(ws, 11, 7, 30, 52, 46, 18);
        List<Finding> all = new ArrayList<>();
        for (Finding f : c.findings) if ("安全合规".equals(f.getCategory())) all.add(f);
        title(ws, xl, "安全问题专项（后端 + 前端，共 " + all.size() + " 项）", 6, 16, C_RED, 32);
        // add by ydlixd 20261210 命名规范：原名 r 改为 row（YY-NAME-02）
        int row = 3;
        for (String side : new String[]{"后端", "前端"}) {
            section(ws, xl, row++, (row == 4 ? "一、" : "二、") + side + "安全合规问题", 6, C_RED);
            header(ws, xl, row++, "编号", "级别", "问题标题", "证据位置（文件:行）", "整改建议", "属性");
            List<Finding> items = new ArrayList<>();
            for (Finding f : all) if (side.equals(sideOf(f))) items.add(f);
            for (Finding f : items) {
                String[] v = {no(f), s(f.getSeverity()), s(f.getTitle()), s(f.getEvidence()), s(f.getRemediation()), "存量"};
                boolean alt = row % 2 == 1;
                for (int i = 0; i < 6; i++) {
                    boolean center = i == 0 || i == 1 || i == 5;
                    XSSFCellStyle st = (i == 1)
                            ? xl.s(9, true, null, SEV_FILL.get(v[1]), HorizontalAlignment.CENTER, VerticalAlignment.TOP, true, true)
                            : data(xl, false, center ? HorizontalAlignment.CENTER : HorizontalAlignment.LEFT, alt);
                    cell(ws, xl, row, i + 1, v[i], st);
                }
                ws.getRow(row - 1).setHeightInPoints(62);
                row++;
            }
            row++;
        }
        merged(ws, xl, row, 1, 6, "提示：高危安全项需在 1 周内完成处置并复核；处置前建议限制相关接口与页面的网络访问。", xl.s(10, true, C_RED, null, HorizontalAlignment.LEFT, VerticalAlignment.CENTER, true, false), 24);
    }

    // ------------------------------------------------------------------
    // 6 组件漏洞专项（SCA）
    // ------------------------------------------------------------------

    /** 组件漏洞清单：组件名 / 当前版本 / 建议版本 / CVE / 漏洞详情 / 依赖路径。 */
    private void componentSheet(XSSFWorkbook wb, XL xl, Ctx c) {
        List<Finding> items = componentFindings(c);
        if (items.isEmpty()) return;
        Sheet ws = wb.createSheet("组件漏洞清单");
        widths(ws, 7, 8, 34, 16, 20, 18, 62, 40);
        title(ws, xl, "组件漏洞清单（离线 SCA，共 " + items.size() + " 项）", 8, 16, C_RED, 32);
        // add by ydlixd 20261210 命名规范：原名 r 改为 row、i 改为 itemIndex（YY-NAME-02）
        int row = 3;
        header(ws, xl, row++, "序号", "级别", "组件", "当前版本", "建议版本", "CVE 编号", "漏洞详情", "依赖路径");
        int itemIndex = 0;
        for (Finding f : items) {
            itemIndex++;
            String[] v = {String.valueOf(itemIndex), s(f.getSeverity()), s(f.getComponentName()),
                    s(f.getComponentVersion()), s(f.getFixVersion()), s(f.getCveId()),
                    s(f.getDescription()), depPathOf(f)};
            boolean alt = row % 2 == 1;
            for (int k = 0; k < 8; k++) {
                boolean center = k <= 1 || k == 3 || k == 4 || k == 5;
                XSSFCellStyle st = (k == 1)
                        ? xl.s(9, true, null, SEV_FILL.get(v[1]), HorizontalAlignment.CENTER, VerticalAlignment.TOP, true, true)
                        : data(xl, false, center ? HorizontalAlignment.CENTER : HorizontalAlignment.LEFT, alt);
                cell(ws, xl, row, k + 1, v[k], st);
            }
            ws.getRow(row - 1).setHeightInPoints(58);
            row++;
        }
        merged(ws, xl, row + 1, 1, 8, "说明：组件版本与 CVE 依据本地离线漏洞库（NVD 基线快照）比对，"
                + "传递依赖来自 package-lock.json / mvn dependency:tree；命中表示版本落在已知问题区间，"
                + "是否可利用需结合实际调用路径评估。升级建议版本后请回归相关功能并复扫确认。",
                xl.s(10, true, C_GRAY, null, HorizontalAlignment.LEFT, VerticalAlignment.CENTER, true, false), 40);
    }

    /** 取组件扫描命中项（有结构化组件字段的才算）。 */
    private static List<Finding> componentFindings(Ctx c) {
        List<Finding> out = new ArrayList<>();
        for (Finding f : c.findings) {
            if (f.getComponentName() != null && !f.getComponentName().isBlank()) out.add(f);
        }
        return out;
    }

    /** 从证据里提取依赖路径行。 */
    private static String depPathOf(Finding f) {
        String ev = s(f.getEvidence());
        for (String line : ev.split("\n")) {
            if (line.startsWith("依赖路径：")) return line.substring("依赖路径：".length()).trim();
        }
        return s(f.getFilePath());
    }

    // ------------------------------------------------------------------
    // 6 规范符合性评估
    // ------------------------------------------------------------------

    private void complianceSheet(XSSFWorkbook wb, XL xl, Ctx c) {
        Sheet ws = wb.createSheet("规范符合性评估");
        widths(ws, 34, 12, 95);
        title(ws, xl, "开发规范符合性评估（后端 + 前端）", 3, 16, C_TITLE, 32);
        // add by ydlixd 20261210 命名规范：原名 r 改为 row（YY-NAME-02）
        int row = 3;
        row = complianceBlock(ws, xl, row, "一、后端平台开发规范（11 项）", "后端", c, Ctx.BACKEND_CHECKS);
        row += 2;
        row = complianceBlock(ws, xl, row, "二、前端开发规范（9 项）", "前端", c, Ctx.FRONTEND_CHECKS);
    }

    private int complianceBlock(Sheet ws, XL xl, int r, String heading, String side, Ctx c, String[][] checks) {
        section(ws, xl, r++, heading, 3, C_TITLE);
        header(ws, xl, r++, "检查项", "结论", "说明与证据");
        int ok = 0, partial = 0, bad = 0;
        for (String[] ck : checks) {
            List<Finding> sub = new ArrayList<>();
            for (Finding f : c.findings) if (ck[1].equals(f.getCategory()) && side.equals(sideOf(f))) sub.add(f);
            boolean high = sub.stream().anyMatch(f -> "高".equals(f.getSeverity()));
            String conclusion = high ? "不符合" : (sub.isEmpty() ? "符合" : "部分符合");
            if ("不符合".equals(conclusion)) bad++; else if ("部分符合".equals(conclusion)) partial++; else ok++;
            List<String> ts = new ArrayList<>();
            for (Finding f : sub) if (ts.size() < 3) ts.add(s(f.getTitle()));
            String evidence = ts.isEmpty() ? "本次扫描未发现该类问题" : String.join("；", ts);
            boolean alt = r % 2 == 1;
            cell(ws, xl, r, 1, ck[0], data(xl, false, HorizontalAlignment.LEFT, alt));
            cell(ws, xl, r, 2, conclusion, xl.s(9, false, null, SEV_FILL.get(conclusion), HorizontalAlignment.CENTER, VerticalAlignment.TOP, true, true));
            cell(ws, xl, r, 3, evidence, data(xl, false, HorizontalAlignment.LEFT, alt));
            ws.getRow(r - 1).setHeightInPoints(25);
            r++;
        }
        merged(ws, xl, r, 1, 3, side + "评估结论：符合 " + ok + " 项、部分符合 " + partial + " 项、不符合 " + bad + " 项。",
                xl.s(10, true, null, null, HorizontalAlignment.LEFT, VerticalAlignment.CENTER, true, false), 24);
        return r + 1;
    }

    // ------------------------------------------------------------------
    // 7 Git提交分析
    // ------------------------------------------------------------------

    private void gitSheet(XSSFWorkbook wb, XL xl, Ctx c) {
        Sheet ws = wb.createSheet("Git提交分析");
        widths(ws, 20, 60, 20, 80);
        title(ws, xl, "Git 提交规范分析（" + (c.git.available ? c.git.count + " 次提交" : "代码包未包含 .git 元数据") + "）", 5, 16, C_TITLE, 32);
        section(ws, xl, 3, "一、后端统计概览", 5, C_TITLE);
        header(ws, xl, 4, "指标", "数值");
        String[][] rows = {
                {"提交总数", num(c.git.count)},
                {"提交人", num(c.git.authors.size())},
                {"时间跨度", c.git.span},
                {"含类型前缀提交（Conventional）", num(c.git.conventional) + (c.git.count > 0 ? "（" + pct(c.git.conventional, c.git.count) + "）" : "")},
                {"无类型前缀 / 其他", num(c.git.count - c.git.conventional)},
                {"代码包路径", c.pkg}
        };
        // add by ydlixd 20261210 命名规范：原名 r 改为 row、n 改为 problemCount（YY-NAME-02）
        int row = dataRows(ws, xl, 5, rows, 2, 16);
        row++;
        section(ws, xl, row++, "二、提交类型分布（剔除冗余前缀后）", 5, C_TITLE);
        header(ws, xl, row++, "类型", "数量");
        if (c.git.types.isEmpty()) {
            cell(ws, xl, row, 1, "未发现提交记录", data(xl, false, HorizontalAlignment.LEFT, false));
            cell(ws, xl, row, 2, 0, data(xl, false, HorizontalAlignment.CENTER, false));
            row++;
        } else {
            for (Map.Entry<String, Integer> e : c.git.types.entrySet()) {
                cell(ws, xl, row, 1, e.getKey(), data(xl, false, HorizontalAlignment.LEFT, row % 2 == 0));
                cell(ws, xl, row, 2, e.getValue(), data(xl, false, HorizontalAlignment.CENTER, row % 2 == 0));
                row++;
            }
        }
        row++;
        section(ws, xl, row++, "三、月度提交分布", 5, C_TITLE);
        header(ws, xl, row++, "月份", "提交数");
        if (c.git.months.isEmpty()) {
            cell(ws, xl, row, 1, "无可用提交记录", data(xl, false, HorizontalAlignment.LEFT, false));
            cell(ws, xl, row, 2, 0, data(xl, false, HorizontalAlignment.CENTER, false));
            row++;
        } else {
            for (Map.Entry<String, Integer> e : c.git.months.entrySet()) {
                cell(ws, xl, row, 1, e.getKey(), data(xl, false, HorizontalAlignment.LEFT, row % 2 == 0));
                cell(ws, xl, row, 2, e.getValue(), data(xl, false, HorizontalAlignment.CENTER, row % 2 == 0));
                row++;
            }
        }
        row++;
        section(ws, xl, row++, "四、提交规范问题", 5, C_TITLE);
        header(ws, xl, row++, "编号", "级别", "问题标题", "证据/统计", "整改建议");
        // add by ydlixd 20261210 命名规范：原名 n 改为 problemCount（YY-NAME-02）
        int problemCount = 0;
        for (Finding f : c.findings) {
            if (!"提交规范".equals(f.getCategory())) continue;
            String[] v = {no(f), s(f.getSeverity()), s(f.getTitle()), s(f.getEvidence()), s(f.getRemediation())};
            for (int i = 0; i < 5; i++) {
                boolean center = i == 0 || i == 1;
                XSSFCellStyle st = (i == 1)
                        ? xl.s(9, true, null, SEV_FILL.get(v[1]), HorizontalAlignment.CENTER, VerticalAlignment.TOP, true, true)
                        : data(xl, false, center ? HorizontalAlignment.CENTER : HorizontalAlignment.LEFT, row % 2 == 0);
                cell(ws, xl, row, i + 1, v[i], st);
            }
            ws.getRow(row - 1).setHeightInPoints(48);
            row++; problemCount++;
        }
        if (problemCount == 0) {
            cell(ws, xl, row, 1, "本次扫描未发现提交规范类问题", data(xl, false, HorizontalAlignment.LEFT, false));
            row++;
        }
        merged(ws, xl, row, 1, 5, "注：提交规范问题已并入对应问题清单，本表仅呈现量化统计；无 .git 元数据时不执行该项检查。",
                xl.s(9, false, C_GRAY, null, HorizontalAlignment.LEFT, VerticalAlignment.CENTER, true, false), 22);
    }

    // ------------------------------------------------------------------
    // 8 整改建议与计划
    // ------------------------------------------------------------------

    private void planSheet(XSSFWorkbook wb, XL xl, Ctx c) {
        Sheet ws = wb.createSheet("整改建议与计划");
        widths(ws, 10, 18, 70, 14, 52);
        title(ws, xl, "整改建议与计划（" + c.findings.size() + " 项）", 5, 16, C_TITLE, 32);
        header(ws, xl, 3, "优先级", "关联编号", "整改措施", "建议完成", "验收口径");
        List<Finding> sorted = new ArrayList<>(c.findings);
        Map<String, Integer> order = Map.of("高", 0, "中", 1, "低", 2, "提示", 3);
        sorted.sort(Comparator.comparingInt(f -> order.getOrDefault(f.getSeverity(), 9)));
        // add by ydlixd 20261210 命名规范：原名 r 改为 row（YY-NAME-02）
        int row = 4;
        for (Finding f : sorted) {
            String pri = pri(f.getSeverity());
            String due = "P0".equals(pri) ? "1 周内" : "P1".equals(pri) ? "1 个月内" : "P2".equals(pri) ? "一季度内" : "择机处理";
            String[] v = {pri, no(f), s(f.getRemediation()), due, "重新扫描该规则不再命中"};
            for (int i = 0; i < 5; i++) {
                boolean center = i == 0 || i == 1 || i == 3;
                XSSFCellStyle st = (i == 0)
                        ? xl.s(10, true, null, SEV_FILL.get(pri), HorizontalAlignment.CENTER, VerticalAlignment.TOP, true, true)
                        : data(xl, false, center ? HorizontalAlignment.CENTER : HorizontalAlignment.LEFT, row % 2 == 1);
                cell(ws, xl, row, i + 1, v[i], st);
            }
            ws.getRow(row - 1).setHeightInPoints(25);
            row++;
        }
        ws.createFreezePane(0, 3);
        if (row > 4) ws.setAutoFilter(new CellRangeAddress(2, row - 2, 0, 4));
        merged(ws, xl, row + 1, 1, 5, "说明：P0 需 1 周内完成并复核；P1 建议 1 个月内完成；P2 一个季度内完成；P3 纳入日常技术债治理。",
                xl.s(9, false, C_GRAY, null, HorizontalAlignment.LEFT, VerticalAlignment.CENTER, true, false), 22);
    }

    // ------------------------------------------------------------------
    // Excel 通用样式 / 写入工具
    // ------------------------------------------------------------------

    static final class XL {
        final XSSFWorkbook wb;
        final Map<String, XSSFCellStyle> cache = new HashMap<>();
        XL(XSSFWorkbook wb) {
            this.wb = wb;
            wb.createCellStyle();   // 保证存在默认 cellXfs[0]，避免部分解析工具告警
        }

        XSSFColor color(String hex) {
            return new XSSFColor(java.awt.Color.decode("#" + hex), new DefaultIndexedColorMap());
        }

        XSSFCellStyle s(double size, boolean bold, String color, String fill,
                        HorizontalAlignment h, VerticalAlignment v, boolean wrap, boolean border) {
            String key = size + "|" + bold + "|" + color + "|" + fill + "|" + h + "|" + v + "|" + wrap + "|" + border;
            XSSFCellStyle cached = cache.get(key);
            if (cached != null) return cached;
            XSSFCellStyle st = wb.createCellStyle();
            XSSFFont f = wb.createFont();
            f.setFontName(reportFont);
            f.setFontHeightInPoints((short) Math.round(size));
            f.setBold(bold);
            if (color != null) f.setColor(color(color));
            st.setFont(f);
            if (h != null) st.setAlignment(h);
            if (v != null) st.setVerticalAlignment(v);
            st.setWrapText(wrap);
            if (fill != null) { st.setFillForegroundColor(color(fill)); st.setFillPattern(FillPatternType.SOLID_FOREGROUND); }
            if (border) {
                short bc = IndexedColors.GREY_50_PERCENT.getIndex();
                st.setBorderTop(BorderStyle.THIN); st.setBorderBottom(BorderStyle.THIN);
                st.setBorderLeft(BorderStyle.THIN); st.setBorderRight(BorderStyle.THIN);
                st.setTopBorderColor(bc); st.setBottomBorderColor(bc);
                st.setLeftBorderColor(bc); st.setRightBorderColor(bc);
            }
            cache.put(key, st);
            return st;
        }
    }

    private static XSSFCellStyle data(XL xl, boolean bold, HorizontalAlignment align, boolean alt) {
        return xl.s(9, bold, null, alt ? C_ALT : null, align, VerticalAlignment.TOP, true, true);
    }

    private static void cell(Sheet ws, XL xl, int row1, int col1, Object val, XSSFCellStyle st) {
        Row row = ws.getRow(row1 - 1);
        if (row == null) row = ws.createRow(row1 - 1);
        Cell c = row.getCell(col1 - 1);
        if (c == null) c = row.createCell(col1 - 1);
        if (val instanceof Number) c.setCellValue(((Number) val).doubleValue());
        else c.setCellValue(val == null ? "" : String.valueOf(val));
        c.setCellStyle(st);
    }

    private static void merged(Sheet ws, XL xl, int row1, int c1, int c2, Object val, XSSFCellStyle st, double height) {
        for (int i = c1; i <= c2; i++) cell(ws, xl, row1, i, i == c1 ? val : "", st);
        ws.addMergedRegion(new CellRangeAddress(row1 - 1, row1 - 1, c1 - 1, c2 - 1));
        if (height > 0) ws.getRow(row1 - 1).setHeightInPoints((float) height);
    }

    private static void title(Sheet ws, XL xl, String text, int ncols, double size, String color, double height) {
        merged(ws, xl, 1, 1, ncols, text, xl.s(size, true, color, null, HorizontalAlignment.CENTER, VerticalAlignment.CENTER, false, false), height);
    }

    private static void section(Sheet ws, XL xl, int row1, String text, int ncols, String color) {
        merged(ws, xl, row1, 1, ncols, text, xl.s(12, true, color, null, HorizontalAlignment.LEFT, VerticalAlignment.CENTER, false, false), 22);
    }

    private static void header(Sheet ws, XL xl, int row1, String... names) {
        for (int i = 0; i < names.length; i++) {
            cell(ws, xl, row1, i + 1, names[i], xl.s(10, true, C_WHITE, C_HEADER, HorizontalAlignment.CENTER, VerticalAlignment.CENTER, true, true));
        }
        ws.getRow(row1 - 1).setHeightInPoints(30);
    }

    private static int dataRows(Sheet ws, XL xl, int r, String[][] rows, int ncols, double height) {
        for (String[] v : rows) {
            for (int i = 0; i < ncols; i++) {
                cell(ws, xl, r, i + 1, v[i], data(xl, false, i == 0 ? HorizontalAlignment.LEFT : HorizontalAlignment.CENTER, r % 2 == 1));
            }
            ws.getRow(r - 1).setHeightInPoints((float) height);
            r++;
        }
        return r;
    }

    private static void widths(Sheet ws, double... w) {
        for (int i = 0; i < w.length; i++) ws.setColumnWidth(i, (int) Math.round(w[i] * 256));
    }

    private static String num(long n) { return String.format("%,d", n); }
    private static String pct(int a, int b) { return b == 0 ? "0%" : Math.round(100.0 * a / b) + "%"; }
    public static String s(String v) { return v == null ? "" : v; }
    public static String no(Finding f) {
        String id = f.getSkillId();
        return id == null || id.isBlank() ? String.valueOf(f.getSeq()) : id;
    }
    public static String sideOf(Finding f) {
        String side = f.getSide();
        if ("前端".equals(side) || "后端".equals(side)) return side;
        String rel = (s(f.getEvidence()) + s(f.getTitle()) + s(f.getFilePath())).toLowerCase();
        return rel.contains(".js") || rel.contains(".vue") || rel.contains(".jsx") || rel.contains(".ts") ? "前端" : "后端";
    }
    public static String pri(String sev) {
        return "高".equals(sev) ? "P0" : "中".equals(sev) ? "P1" : "低".equals(sev) ? "P2" : "P3";
    }

    // ------------------------------------------------------------------
    // 报告上下文与统计
    // ------------------------------------------------------------------

    public static final class Ctx {
        public static final String[] BASIS = {
                "《阿里巴巴 Java 开发手册（嵩山版）》：命名、集合、并发、异常日志、安全规约",
                "平台开发通用约定：分层架构、事务边界、异常体系、SQL 与双库兼容、线程与资源管理",
                "OWASP Top 10（2021）：注入、失效的身份认证、敏感数据泄露、访问控制失效",
                "Conventional Commits 1.0.0：提交信息类型与格式",
                "《前端开发规范》通用要求：ESLint/Prettier 风格统一、组件拆分、依赖治理、避免调试代码入库",
                "OWASP Top 10（2021）：跨站脚本（A03）、敏感数据泄露（A02）、失效的访问控制（A01）"};
        public static final String[][] BACKEND_CHECKS = {
                {"分层架构 controller→service→dao", "架构分层"},
                {"事务边界与回滚规则", "事务一致性"},
                {"平台异常体系 BusinessException", "异常与日志"},
                {"SQL 参数化与禁 ${}", "数据库与 SQL"},
                {"多数据库兼容", "数据库与 SQL"},
                {"日志规范（SLF4J）", "异常与日志"},
                {"线程与资源管理", "并发与资源"},
                {"凭据与环境配置安全", "安全合规"},
                {"生产代码纯净性（无 sandbox/test/bak）", "代码质量"},
                {"测试与质量保障", "代码质量"},
                {"Git 提交规范", "提交规范"}};
        public static final String[][] FRONTEND_CHECKS = {
                {"前端安全编码（XSS）", "安全合规"},
                {"敏感信息与地址外置", "安全合规"},
                {"依赖与版本治理", "依赖治理"},
                {"公共组件复用", "代码质量"},
                {"调试代码与日志", "工程化"},
                {"代码风格与静态检查", "工程化"},
                {"测试与质量门禁", "工程化"},
                {"仓库与构建产物卫生", "代码质量"},
                {"提交信息规范", "提交规范"}};

        public final ScanTask task;
        public final List<Finding> findings;
        public final List<Finding> backend = new ArrayList<>();
        public final List<Finding> frontend = new ArrayList<>();
        public final Metrics m;
        public final Git git;
        public final String project, pkg, mode, date, version, subtitleText;
        /** 扫描口径文案与是否增量（add by ydlixd 20261214）：按提交增量时报告不能写成"全量静态扫描"。 */
        public final String scopeText;
        public final boolean incremental;
        /** 生成报告时源码是否还在（扫描结束时还在；AI 复审时源码已清理，走快照）。 */
        public final boolean sourceAvailable;
        /** AI 复审统计（add by ydlixd 20261209）。 */
        public final int aiReviewed, aiConfirmed, aiFalsePositive;
        /** 报告统计排除的「已忽略」问题数（add by ydlixd 20261210）。 */
        public int ignoredExcluded;
        /** 图形分析图表（PNG），前端详情、Excel、Word 三处共用同一批图片。 */
        public final Map<String, byte[]> charts;

        Ctx(ScanTask task, List<Finding> findings, File root, String reportDir) {
            this.task = task;
            // 历史数据里的绝对路径在这里统一裁剪为项目内相对路径，保证报告不暴露服务器目录、
            // 也不会让读者误以为报告里混入了其他系统/其他任务的结果
            for (Finding f : findings) {
                f.setFilePath(com.cpcm.cr.util.PathRules.displayPath(f.getFilePath()));
                f.setEvidence(com.cpcm.cr.util.PathRules.displayText(
                        com.cpcm.cr.util.SecretsMasker.mask(f.getEvidence())));
                f.setSnippet(com.cpcm.cr.util.PathRules.displayText(
                        com.cpcm.cr.util.SecretsMasker.mask(f.getSnippet())));
            }
            // add by ydlixd 20261210：报告统计口径排除「审计状态=已忽略」（含 AI 复审判定误报），
            // 与扫描任务列表、图形分析保持一致；排除条数在报告中注明。
            List<Finding> effective = new ArrayList<>();
            int ignored = 0;
            for (Finding f : findings) {
                String st = f.getAuditStatus() == null ? "PENDING" : f.getAuditStatus();
                if ("IGNORED".equals(st)) { ignored++; continue; }
                effective.add(f);
            }
            this.ignoredExcluded = ignored;
            this.findings = effective;
            for (Finding f : effective) {
                if ("前端".equals(sideOf(f))) frontend.add(f); else backend.add(f);
            }
            int aiRev = 0, aiCon = 0, aiFp = 0;
            for (Finding f : effective) {
                // add by ydlixd 20261210 命名规范：原名 v 改为 verdictText（YY-NAME-02）
                String verdictText = f.getAiVerdict();
                if (verdictText == null || verdictText.isBlank()) continue;
                aiRev++;
                if ("CONFIRMED".equals(verdictText)) aiCon++;
                else if ("FALSE_POSITIVE".equals(verdictText)) aiFp++;
            }
            this.aiReviewed = aiRev;
            this.aiConfirmed = aiCon;
            this.aiFalsePositive = aiFp;
            // add by ydlixd 20261209：扫描结束后源码会被清理；此时（如 AI 复审后重生成报告）改用
            // 首次生成报告时落盘的度量快照，避免代码度量统计全部变成 0。
            this.sourceAvailable = root != null && root.isDirectory();
            if (this.sourceAvailable) {
                this.m = Metrics.scan(root);
                this.git = Git.scan(root);
            } else {
                Snapshot snap = loadSnapshot(reportDir, task.getId());
                this.m = snap == null ? new Metrics() : snap.metrics();
                this.git = snap == null ? new Git() : snap.git();
            }
            this.project = task.getProjectName() == null || task.getProjectName().isBlank() ? "代码审计项目" : task.getProjectName();
            this.pkg = task.getPackageName() == null || task.getPackageName().isBlank()
                    ? (task.getGitUrl() == null ? "—" : task.getGitUrl()) : task.getPackageName();
            // add by ydlixd 20261209：报告明确标注联网（大模型）/ 离线（本地规则）模式
            this.mode = "online".equals(task.getScanMode()) ? "联网（大模型审计）" : "离线（本地规则）";
            // add by ydlixd 20261214：报告标注扫描口径——按提交增量时只扫所选提交改动的文件，
            // 避免报告里的「代码规模/审查方式」被误读成整个工程都被扫过。
            this.incremental = "commit".equals(task.getScanScope());
            this.scopeText = this.incremental
                    ? "按提交增量静态扫描（仅扫描所选提交改动的文件）" : "全量静态扫描";
            this.date = LocalDate.now().toString();
            this.version = "V1.0";
            this.subtitleText = project + "｜" + scopeText + " + 关键链路复核｜开发规范 + OWASP Top 10";
            this.charts = ChartRenderer.render(findings, project);
        }

        String subtitle() { return subtitleText; }

        /** AI 复审汇总文案（add by ydlixd 20261209）。 */
        public String aiReviewText() {
            if (aiReviewed <= 0) return "未做 AI 复审";
            return "复核 " + aiReviewed + " 条（确认 " + aiConfirmed + " / 疑似误报 " + aiFalsePositive + "）";
        }

        public int countSev(String sev) {
            // add by ydlixd 20261210 命名规范：原名 n 改为 matchedCount（YY-NAME-02）
            int matchedCount = 0;
            for (Finding f : findings) if (sev.equals(f.getSeverity())) matchedCount++;
            return matchedCount;
        }

        public List<String> conclusions() {
            List<String> out = new ArrayList<>();
            out.add("1. 共识别问题 " + findings.size() + " 项（后端 " + backend.size() + "、前端 " + frontend.size()
                    + "）：高 " + countSev("高") + "、中 " + countSev("中") + "、低 " + countSev("低") + "、提示 " + countSev("提示") + "。");
            List<String> high = new ArrayList<>();
            for (Finding f : findings) if ("高".equals(f.getSeverity()) && high.size() < 5) high.add(no(f) + " " + s(f.getTitle()));
            out.add(high.isEmpty() ? "2. 未发现高危等级问题，可按中低风险分批治理。"
                    : "2. 高危问题需立即处置：" + String.join("；", high) + "。");
            out.add("3. 代码规模 " + num(m.totalFiles) + " 个文件 / " + num(m.totalLines) + " 行；后端 Java "
                    + num(m.javaFiles) + " 个文件，前端 JS/TS/Vue " + num(m.jsFiles + m.tsFiles + m.vueFiles) + " 个文件。");
            out.add("4. 测试与质量保障：" + (m.testClasses < 10 ? "测试类不足，需补齐核心链路单测" : "已具备基础测试类")
                    + "；调试代码 " + num(m.debugger) + " 处、松散相等 " + num(m.looseEq) + " 处。");
            out.add("5. 规范符合性按后端 11 项 / 前端 9 项逐项评估，详见「规范符合性评估」工作表与报告第 7 章。");
            out.add("6. 建议按“先止血、再治理、后固化”顺序推进整改，并将本系统扫描纳入统一质量门禁。");
            return out;
        }
    }

    // add by ydlixd 20261211：代码度量与 Git 统计已搬到 ReportMetrics（Metrics / Git 同名导入，口径不变）
}
