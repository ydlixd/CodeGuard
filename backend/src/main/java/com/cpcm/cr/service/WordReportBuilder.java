// add by ydlixd 20261210 复核：报告表格的行标签文案，非可执行 SQL（未改逻辑）
package com.cpcm.cr.service;

import com.cpcm.cr.entity.Finding;
import com.cpcm.cr.service.ReportService.Ctx;
import com.cpcm.cr.service.ReportMetrics.Metrics;
import lombok.extern.slf4j.Slf4j;
import org.apache.poi.util.Units;
import org.apache.poi.wp.usermodel.HeaderFooterType;
import org.apache.poi.xwpf.usermodel.*;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.*;
import org.springframework.stereotype.Component;

import java.io.*;
import java.math.BigInteger;
import java.util.*;

import static com.cpcm.cr.service.ReportService.*;

/**
 * Word 报告构建器：严格按《XX系统代码审计报告_20261204.docx》模板。
 * 封面 → 文档信息 → 目录 → 第 1~9 章 → 附录 A/B → 报告完。
 * 字体微软雅黑、深蓝标题（1F4E79）、蓝底白字表头（2E75B6）、严重级别单元格配色。
 *
 * <p>add by ydlixd 20261208 说明（QA-03 超大文件）：本文件较长（近 700 行，QA-03 提示级），本次不做拆分以免改动
 * 报告版式与调用链；后续可考虑按章节拆为 封面与文档信息 / 第1~3章（概览与模块分布）/ 第4~6章（问题明细）/
 * 第7~9章（整改与结论）/ 附录 等独立构建器，公共的 title/table/heading 样式方法抽到工具类复用。
 */
// add by ydlixd 20261208 原问题：类上无日志门面，插图失败只能靠代码注释表达；现改为：补 @Slf4j（行为不变）。
@Slf4j
@Component
public class WordReportBuilder {

    private final com.cpcm.cr.config.AppMeta meta;

    public WordReportBuilder(com.cpcm.cr.config.AppMeta meta) {
        this.meta = meta;
    }

    // add by ydlixd 20261210 命名规范：原名 BLUE 改为 blueHex（YY-NAME-02）
    private static final String blueHex = "1F4E79";
    // add by ydlixd 20261210 命名规范：原名 RED 改为 redHex（YY-NAME-02）
    private static final String redHex = "C00000";
    // add by ydlixd 20261210 命名规范：原名 GRAY 改为 grayHex（YY-NAME-02）
    private static final String grayHex = "595959";
    // add by ydlixd 20261210 命名规范：原名 HEADER_BG 改为 headerBgColor（YY-NAME-02）
    private static final String headerBgColor = "2E75B6";
    // add by ydlixd 20261210 命名规范：原名 SECTION_BG 改为 sectionBgColor（YY-NAME-02）
    private static final String sectionBgColor = "DDEBF7";
    // add by ydlixd 20261210 命名规范：原名 BORDER 改为 borderColor（YY-NAME-02）
    private static final String borderColor = "BFBFBF";

    private static final String[] ISSUE_HEADERS = {"编号", "级别", "问题标题", "证据位置（文件:行）", "整改建议", "属性"};
    private static final double[] ISSUE_WIDTHS = {1.7, 1.1, 3.4, 4.2, 4.2, 1.4};

    public void build(Ctx c, String outPath) throws IOException {
        try (XWPFDocument doc = new XWPFDocument()) {
            setup(doc, c);
            cover(doc, c);
            info(doc, c);
            toc(doc);
            ch1(doc, c);
            ch2(doc, c);
            ch3(doc, c);
            issueChapter(doc, "第 4 章  后端问题清单", 4, c.backend, Ctx.BACKEND_CHECKS, c);
            issueChapter(doc, "第 5 章  前端问题清单", 5, c.frontend, Ctx.FRONTEND_CHECKS, c);
            ch6(doc, c);
            ch6_1(doc, c);
            ch7(doc, c);
            ch8(doc, c);
            ch9(doc, c);
            appendix(doc, c);
            // 先写临时文件再原子替换：避免中途异常（磁盘满、进程被杀）留下可被下载的截断 docx
            File out = new File(outPath);
            File parent = out.getParentFile();
            if (parent != null) java.nio.file.Files.createDirectories(parent.toPath());
            File tmp = new File(parent, out.getName() + ".tmp");
            // 64KB 缓冲 + 显式 flush：docx 内部是 zip 流，缓冲写入可显著减少 IO 次数
        try (OutputStream os = new BufferedOutputStream(new FileOutputStream(tmp), 1 << 16)) {
            doc.write(os);
            os.flush();
        }
            try {
                java.nio.file.Files.move(tmp.toPath(), out.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                java.nio.file.Files.move(tmp.toPath(), out.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } finally {
                java.nio.file.Files.deleteIfExists(tmp.toPath());
            }
        }
    }

    // ------------------------------------------------------------------
    // 页面设置
    // ------------------------------------------------------------------

    private void setup(XWPFDocument doc, Ctx c) {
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
        run(p, "第 ", 9, false, grayHex);
        CTSimpleField fld = p.getCTP().addNewFldSimple();
        fld.setInstr("PAGE");
        run(p, " 页    " + c.project + "代码审计报告（" + c.version + "）　|　"
                + meta.getName() + " " + meta.displayVersion() + "　|　" + meta.getCopyright(), 9, false, grayHex);
    }

    // ------------------------------------------------------------------
    // 封面 / 文档信息 / 目录
    // ------------------------------------------------------------------

    private void cover(XWPFDocument doc, Ctx c) {
        for (int i = 0; i < 4; i++) doc.createParagraph();
        para(doc, c.project + "代码审计报告", 24, true, blueHex, ParagraphAlignment.CENTER, 18);
        para(doc, c.subtitle(), 11.5, false, grayHex, ParagraphAlignment.CENTER, 10);
        para(doc, "代码审计报告", 20, true, blueHex, ParagraphAlignment.CENTER, 24);
        para(doc, "审查模式：" + c.mode + "　|　版本：" + c.version + "　|　日期：" + c.date,
                12, false, null, ParagraphAlignment.CENTER, 30);
        kvTable(doc, new String[][]{
                {"审查对象：", c.project},
                {"代码包：", c.pkg},
                {c.incremental ? "基线代码规模：" : "代码规模：", String.format("%,d 个文件 / %,d 行", c.m.totalFiles, c.m.totalLines)},
                {"审查日期：", c.date},
                {"审查方式：", c.scopeText + "（" + c.mode + "）"},
                {"报告版本：", c.version}
        });
        para(doc, "本报告仅用于内部代码质量评估，请勿外传", 9, false, "808080", ParagraphAlignment.CENTER, 0);
        pageBreak(doc);
    }

    private void info(XWPFDocument doc, Ctx c) {
        heading(doc, "文档信息", 1);
        heading(doc, "修订记录", 2);
        table(doc, new String[]{"版本", "日期", "修订说明", "编制/修订"},
                Collections.<String[]>singletonList(new String[]{c.version, c.date, "首次编制，基于上传代码包自动扫描结果", "代码审计小组"}),
                new double[]{2, 3, 8, 3}, -1, false);
        heading(doc, "审查基本信息", 2);
        kvTable(doc, new String[][]{
                {"项目名称", c.project},
                {"审查对象", c.pkg},
                {"扫描模式", c.mode},
                {"AI 复审", c.aiReviewText()},
                {"代码规模", String.format("%,d 个文件 / %,d 行", c.m.totalFiles, c.m.totalLines)},
                {"报告版本", c.version},
                {"审查日期", c.date},
                {"审查依据", "Java / 前端开发规范 + 平台开发约定 + OWASP Top 10"},
                {"审查方法", c.incremental ? "按提交增量规则扫描 + 关键链路复核" : "全量规则扫描 + 关键链路复核"},
                {"问题总数", String.valueOf(c.findings.size())},
                {"编制单位", "代码审计小组"}
        });
        para(doc, "说明：本报告由 " + meta.getName() + " " + meta.displayVersion()
                + " 自动生成，规则基线可在技能管理中通过技能包扩充；"
                + "静态扫描结论需结合业务上下文人工复核后作为最终修复依据。", 9, false, null, null, 6);
        pageBreak(doc);
    }

    private void toc(XWPFDocument doc) {
        heading(doc, "目  录", 1);
        String[][] lines = {
                {"第 1 章  审查概述", "1.1  审查背景与目标|1.2  审查范围|1.3  审查依据|1.4  审查方法与统计口径"},
                {"第 2 章  总体结论", "2.1  问题分布|2.2  主要结论"},
                {"第 3 章  代码度量统计", "3.1  后端总体规模|3.2  前端总体规模|3.3  模块与仓库分布"},
                {"第 4 章  后端问题清单", "4.1  安全合规|4.2  架构分层|4.3  事务一致性|4.4  异常与日志|4.5  数据库与 SQL|4.6  并发与资源|4.7  代码质量|4.8  平台约定"},
                {"第 5 章  前端问题清单", "5.1  安全合规|5.2  依赖治理|5.3  工程化|5.4  代码质量|5.5  提交规范"},
                {"第 6 章  安全问题专项", ""},
                {"第 7 章  开发规范符合性评估", "7.1  后端平台规范|7.2  前端开发规范"},
                {"第 8 章  Git 提交规范分析", "8.1  提交分析|8.2  提交规范问题"},
                {"第 9 章  整改建议与计划", "9.1  整改原则|9.2  整改计划|9.3  长效机制建议"},
                {"附录 A  关键证据代码摘录", ""},
                {"附录 B  扫描口径与数据来源", ""}
        };
        for (String[] g : lines) {
            para(doc, g[0], 11, true, null, null, 2);
            if (!g[1].isEmpty()) for (String sub : g[1].split("\\|")) para(doc, "   " + sub, 10, false, null, null, 2);
        }
        pageBreak(doc);
    }

    // ------------------------------------------------------------------
    // 第 1~3 章
    // ------------------------------------------------------------------

    private void ch1(XWPFDocument doc, Ctx c) {
        heading(doc, "第 1 章  审查概述", 1);
        heading(doc, "1.1  审查背景与目标", 2);
        para(doc, "本次审查对象为 " + c.project + "，以 " + c.date + " 交付的代码包为基准，"
                + "目标是识别代码中存在的安全漏洞、架构与设计偏差、事务与并发隐患、规范性缺陷，"
                + "并给出可落地的整改建议，为质量门禁与后续迭代提供依据。", 10.5, false, null, null, 4);
        heading(doc, "1.2  审查范围", 2);
        kvTable(doc, new String[][]{
                {"审查对象", c.pkg},
                {c.incremental ? "基线代码规模" : "代码规模", String.format("共 %,d 个源码文件，%,d 行代码", c.m.totalFiles, c.m.totalLines)},
                {"后端", String.format("%,d 个 Java 文件 / %,d 行；XML %,d 个", c.m.javaFiles, c.m.javaLines, c.m.xmlFiles)},
                {"前端", String.format("%,d 个 JS/TS/Vue 文件 / %,d 行", c.m.jsFiles + c.m.tsFiles + c.m.vueFiles, c.m.jsLines + c.m.tsLines + c.m.vueLines)},
                {"审查依据", "Java / 前端开发规范 + 平台开发约定 + OWASP Top 10"},
                {"审查方法", c.incremental ? "按提交增量规则扫描 + 关键链路复核" : "全量规则扫描 + 关键链路复核"},
                {"不在范围", "运行期渗透测试、数据库实库验证、第三方依赖内部实现、浏览器兼容性实测"}
        });
        heading(doc, "1.3  审查依据", 2);
        for (String line : Ctx.BASIS) {
            XWPFParagraph p = doc.createParagraph();
            p.setStyle("List Bullet");
            run(p, line, 10.5, false, null);
            p.setSpacingAfter(2);
        }
        para(doc, "上述规范中，Java 开发手册、平台开发约定与前端开发规范为本次判定的主要依据；"
                + "OWASP Top 10 用于安全类问题定级；Conventional Commits 用于提交信息规范评估。",
                9, false, null, null, 4);
        heading(doc, "1.4  审查方法与统计口径", 2);
        if (c.ignoredExcluded > 0) {
            para(doc, "统计口径：已排除审计状态为「已忽略」的问题 " + c.ignoredExcluded + " 条（含 AI 复审判定疑似误报）。",
                    10.5, false, null, null, 4);
        }
        // add by ydlixd 20261214：按提交增量时只扫所选提交改动的文件，报告表述必须与真实扫描范围一致
        para(doc, (c.incremental
                        ? "审查采用“按提交增量扫描 + 关键链路复核”的方式：先对所选提交改动的文件执行规则化扫描（关键字、正则、结构统计），"
                          + "未改动的文件不在本次范围内；再对关键链路逐项复核上下文。"
                        : "审查采用“全量扫描 + 关键链路复核”的方式：先对全部源码执行规则化扫描（关键字、正则、结构统计），"
                          + "形成候选问题集；再对关键链路逐项复核上下文。")
                + "扫描前排除 .git、.svn、node_modules、target、build、dist 等非源码目录。"
                + (c.mode != null && c.mode.startsWith("联网")
                        ? "联网模式：先执行技能管理中的本地规则扫描，再把「中危及以上」问题连同代码上下文交大模型逐条复核，"
                          + "复核结论与修复建议写回原问题（仅相关问题片段发送至配置的模型端点）。"
                        : "离线模式：全部规则在本机执行，被审代码不出内网。"), 10.5, false, null, null, 4);
        para(doc, "问题级别分为高、中、低、提示四级：高对应需立即处置的安全或高风险缺陷；中对应违反开发规范、"
                + "可能引发故障的问题；低为可维护性问题；提示为改进建议。属性按代码包内变更时间划分：近期变更标记为“本期”，其余为“存量”。",
                10.5, false, null, null, 4);
    }

    private void ch2(XWPFDocument doc, Ctx c) {
        heading(doc, "第 2 章  总体结论", 1);
        heading(doc, "2.1  问题分布", 2);
        List<String[]> rows = new ArrayList<>();
        String[] cats = {"安全合规", "架构分层", "事务一致性", "异常与日志", "数据库与 SQL", "并发与资源",
                "代码质量", "平台约定", "提交规范", "依赖治理", "工程化"};
        for (String cat : cats) {
            int hi = 0, mid = 0, low = 0, tip = 0, sum = 0;
            for (Finding f : c.findings) {
                if (!cat.equals(f.getCategory())) continue;
                sum++;
                switch (s(f.getSeverity())) {
                    case "高" -> hi++; case "中" -> mid++; case "低" -> low++; default -> tip++;
                }
            }
            if (sum == 0) continue;
            rows.add(new String[]{cat, String.valueOf(hi), String.valueOf(mid), String.valueOf(low), String.valueOf(tip), String.valueOf(sum)});
        }
        rows.add(new String[]{"合计", String.valueOf(c.countSev("高")), String.valueOf(c.countSev("中")),
                String.valueOf(c.countSev("低")), String.valueOf(c.countSev("提示")), String.valueOf(c.findings.size())});
        table(doc, new String[]{"类别", "高", "中", "低", "提示", "小计"}, rows,
                new double[]{4, 1.6, 1.6, 1.6, 1.6, 1.6}, -1, true);
        para(doc, "本次共识别问题 " + c.findings.size() + " 项（后端 " + c.backend.size() + " 项、前端 " + c.frontend.size()
                + " 项），其中高 " + c.countSev("高") + " 项、中 " + c.countSev("中") + " 项、低 " + c.countSev("低")
                + " 项、提示 " + c.countSev("提示") + " 项。", 10.5, false, null, null, 4);
        heading(doc, "2.2  主要结论", 2);
        // add by ydlixd 20261210 命名规范：原名 i 改为 listNo（YY-NAME-02）
        int listNo = 0;
        for (String line : c.conclusions()) {
            para(doc, (++listNo) + ". " + line.replaceFirst("^\\d+\\.\\s*", ""), 10.5, listNo == c.conclusions().size(),
                    null, null, 3);
        }
        heading(doc, "2.3  图形化分析", 2);
        para(doc, "以下图表从严重级别、问题类别、前后端对比与高频命中规则四个维度展示本次扫描结果；"
                        + "完整问题明细见后续章节与 Excel 报告，也可在系统内在线预览或下载到本地查看。",
                9.5, false, null, null, 4);
        chartImages(doc, c);
    }

    /** 在 Word 报告中插入与前端、Excel 完全相同的 4 张分析图。 */
    private void chartImages(XWPFDocument doc, Ctx c) {
        String[] order = {"severity", "category", "side", "rules"};
        String[] names = {"图 2-1  问题严重级别分布", "图 2-2  问题类别分布 TOP 8",
                "图 2-3  前后端问题级别对比", "图 2-4  高频命中规则 TOP 8"};
        for (int i = 0; i < order.length; i++) {
            byte[] png = c.charts.get(order[i]);
            if (png == null) continue;
            XWPFParagraph cap = doc.createParagraph();
            cap.setAlignment(ParagraphAlignment.CENTER);
            cap.setSpacingBefore(6);
            run(cap, names[i], 9, true, grayHex);
            XWPFParagraph p = doc.createParagraph();
            p.setAlignment(ParagraphAlignment.CENTER);
            p.setSpacingAfter(8);
            try {
                XWPFRun r = p.createRun();
                r.addPicture(new ByteArrayInputStream(png), XWPFDocument.PICTURE_TYPE_PNG,
                        "chart-" + order[i] + ".png", Units.toEMU(430), Units.toEMU(220));
            // add by ydlixd 20261208 原问题：图片插入失败只剩一句代码注释，报告缺图时无法定位是哪张图、为什么失败；
            // 现改为：记 DEBUG 带图序号与原因，报告主体仍照常生成（原有的“不影响主体”降级保持不变）。
            } catch (Exception e) {
                log.debug("Word 报告插图失败，跳过该图继续生成：idx={}, 原因={}", order[i], e.toString());
            }
        }
    }

    private void ch3(XWPFDocument doc, Ctx c) {
        heading(doc, "第 3 章  代码度量统计", 1);
        Metrics m = c.m;
        heading(doc, "3.1  后端总体规模", 2);
        table(doc, new String[]{"指标", "数值", "口径/规范要求", "评价"}, List.of(
                new String[]{"Java 源文件", num(m.javaFiles), "—", "规模统计"},
                new String[]{"Java 代码行", num(m.javaLines), "—", "规模统计"},
                new String[]{"XML 文件 / 行数", m.xmlFiles + " / " + num(m.xmlLines), "—", m.xmlFiles > 0 ? "SQL 集中在 XML" : "—"},
                new String[]{"src/test 测试类", num(m.testClasses), "核心链路应有单元/集成测试", m.testClasses < 10 ? "严重不足" : "符合"},
                new String[]{"Controller 类", num(m.controllers), "仅做参数校验与编排", "需核查分层"},
                new String[]{"@Transactional", num(m.transactional) + "（显式 rollbackFor " + m.rollbackFor + "）", "写操作应声明 rollbackFor=Exception.class", "需核查"},
                new String[]{"BigDecimal 使用", num(m.bigdecimal), "金额禁用 double/float", "较规范"},
                new String[]{"XML 中 ${} 占位", num(m.dollarPlaceholder), "禁止 ${} 拼接外部输入", "需逐项核查"},
                // add by ydlixd 20261210：SQL-02（IFNULL）/ SQL-01（SELECT *）命中说明——下面两行是 Word 报告
                // 「指标 / 口径要求」列的纯文案字符串，不参与任何 SQL 执行；规则按关键字文本命中，属误报，保留原文。
                new String[]{"IFNULL", num(m.ifnull), "SQL 须兼容多数据库", "方言风险"},
                new String[]{"SELECT *", num(m.selectStar), "显式列清单", "可维护性差"},
                new String[]{"System.out / printStackTrace", num(m.systemOut) + " / " + num(m.printStackTrace), "统一 SLF4J 日志", "需治理"},
                new String[]{"Git 提交总数", num(c.git.count), "提交信息应含类型前缀", "—"}),
                new double[]{4.2, 3.8, 5.2, 2.8}, -1, false);
        heading(doc, "3.2  前端总体规模", 2);
        table(doc, new String[]{"指标", "数值", "口径/规范要求", "评价"}, List.of(
                new String[]{"前端源文件", num(m.jsFiles + m.tsFiles + m.vueFiles), "—", "—"},
                new String[]{"前端代码行", num(m.jsLines + m.tsLines + m.vueLines), "—", "—"},
                new String[]{"JS/TS/Vue 文件", (m.jsFiles + m.tsFiles) + " / " + m.vueFiles, "—", "—"},
                new String[]{"超大文件 ≥1000 行", num(m.bigFiles), "单文件宜控制在 500 行内", "可维护性差"},
                new String[]{"debugger", num(m.debugger), "生产代码禁止 debugger", m.debugger > 0 ? "不合规" : "—"},
                new String[]{"console 输出", num(m.console), "统一日志封装并构建期移除", m.console > 0 ? "不合规" : "—"},
                new String[]{"松散相等 ==", num(m.looseEq), "使用 ===", m.looseEq > 0 ? "不合规" : "—"},
                new String[]{"ESLint 配置", m.eslint ? "已发现" : "未发现", "必须有 ESLint 配置", m.eslint ? "—" : "需补齐"}),
                new double[]{4.2, 3.8, 5.2, 2.8}, -1, false);
        heading(doc, "3.3  模块与仓库分布", 2);
        List<String[]> backRows = new ArrayList<>();
        for (Metrics.Mod mod : m.backendModules) {
            backRows.add(new String[]{mod.name, num(mod.files), num(mod.lines), mod.ratio});
        }
        if (backRows.isEmpty()) backRows.add(new String[]{"未检出后端源码目录", "0", "0", "0.0%"});
        table(doc, new String[]{"后端模块", "Java 文件数", "代码行数", "占比（行）"}, backRows,
                new double[]{5.5, 2.5, 3, 2}, -1, false);
        List<String[]> frontRows = new ArrayList<>();
        for (Metrics.Mod mod : m.frontendModules) {
            frontRows.add(new String[]{mod.name, num(mod.files), num(mod.lines), mod.ratio});
        }
        if (frontRows.isEmpty()) frontRows.add(new String[]{"未检出前端源码目录", "0", "0", "0.0%"});
        table(doc, new String[]{"前端仓库", "应用层文件数", "代码行数", "占比（行）"}, frontRows,
                new double[]{5.5, 2.5, 3, 2}, -1, false);
        para(doc, "占比按各端源码物理行数统计；公共能力重复出现在多个目录时，建议收敛为共享包以降低维护成本。",
                9.5, false, null, null, 4);
    }

    // ------------------------------------------------------------------
    // 第 4 / 5 章：问题清单
    // ------------------------------------------------------------------

    private void issueChapter(XWPFDocument doc, String title, int no, List<Finding> items,
                               String[][] checks, Ctx c) {
        heading(doc, title, 1);
        para(doc, "本章按类别列出问题；表格中“属性”标注问题归属（本期/存量）。"
                + "完整字段（含规范依据与详细描述）见 Excel 报告对应工作表。", 9.5, false, null, null, 4);
        LinkedHashSet<String> cats = new LinkedHashSet<>();
        for (String[] ck : checks) cats.add(ck[1]);
        for (Finding f : items) cats.add(s(f.getCategory()));
        int idx = 0;
        for (String cat : cats) {
            List<Finding> sub = new ArrayList<>();
            for (Finding f : items) if (cat.equals(f.getCategory())) sub.add(f);
            if (sub.isEmpty()) continue;
            idx++;
            heading(doc, no + "." + idx + "  " + cat, 2);
            para(doc, "本类共 " + sub.size() + " 项，按级别由高到低排列；高危项建议优先处置。", 9.5, false, null, null, 3);
            table(doc, ISSUE_HEADERS, issueRows(sub), ISSUE_WIDTHS, 1, false);
        }
        if (idx == 0) para(doc, "本次扫描未发现该端问题。", 10.5, false, null, null, 4);
    }

    private List<String[]> issueRows(List<Finding> items) {
        List<String[]> out = new ArrayList<>();
        for (Finding f : items) {
            out.add(new String[]{no(f), s(f.getSeverity()), s(f.getTitle()),
                    cut(s(f.getEvidence()), 180), cut(s(f.getRemediation()), 180),
                    f.getAttribute() == null ? "存量" : f.getAttribute()});
        }
        return out;
    }

    // ------------------------------------------------------------------
    // 第 6~9 章
    // ------------------------------------------------------------------

    private void ch6(XWPFDocument doc, Ctx c) {
        heading(doc, "第 6 章  安全问题专项", 1);
        para(doc, "本章集中呈现双端安全类问题。高危问题需在 1 周内完成处置；处置前建议限制相关接口、运维页面与看板地址的网络访问。",
                9.5, false, null, null, 4);
        for (String side : new String[]{"后端", "前端"}) {
            heading(doc, ("后端".equals(side) ? "6.1  " : "6.2  ") + side + "安全合规问题", 2);
            List<Finding> sub = new ArrayList<>();
            for (Finding f : c.findings) if ("安全合规".equals(f.getCategory()) && side.equals(sideOf(f))) sub.add(f);
            if (sub.isEmpty()) para(doc, "未发现该类问题。", 10.5, false, null, null, 4);
            else table(doc, ISSUE_HEADERS, issueRows(sub), ISSUE_WIDTHS, 1, false);
        }
        para(doc, "攻击链提示：对外暴露的调试/运维入口与硬编码凭据可能形成完整攻击链，建议同步收敛接口权限与配置外置。",
                9.5, true, redHex, null, 4);
    }

    /**
     * 6.3 组件漏洞专项（SCA）：列出组件名、当前版本、建议版本、CVE 与漏洞详情、依赖路径。
     * 仅当本次扫描存在组件类问题（结构化字段非空）时输出。
     */
    private void ch6_1(XWPFDocument doc, Ctx c) {
        List<Finding> items = new ArrayList<>();
        for (Finding f : c.findings) {
            if (f.getComponentName() != null && !f.getComponentName().isBlank()) items.add(f);
        }
        if (items.isEmpty()) return;
        heading(doc, "6.3  组件漏洞专项（离线 SCA）", 2);
        para(doc, "依据本地离线组件漏洞库（NVD 基线快照）对真实依赖树比对，共命中 " + items.size()
                + " 个存在已知漏洞的组件。下表给出组件、当前版本、建议升级版本与漏洞详情；"
                + "传递依赖来自 package-lock.json 或 mvn dependency:tree。", 9.5, false, null, null, 4);
        List<String[]> rows = new ArrayList<>();
        // add by ydlixd 20261210 命名规范：原名 i 改为 listNo（YY-NAME-02）
        int listNo = 0;
        for (Finding f : items) {
            listNo++;
            rows.add(new String[]{String.valueOf(listNo), s(f.getSeverity()), s(f.getComponentName()),
                    s(f.getComponentVersion()), s(f.getFixVersion()), s(f.getCveId()),
                    cut(s(f.getDescription()), 220), depPathOf(f)});
        }
        table(doc, new String[]{"序号", "级别", "组件", "当前版本", "建议版本", "CVE 编号", "漏洞详情", "依赖路径"},
                rows, new double[]{0.9, 0.9, 3.2, 1.7, 1.9, 2.6, 5.4, 4.0}, 1, false);
        para(doc, "提示：命中表示声明/解析出的版本落在已知问题区间，是否可利用需结合实际调用路径评估；"
                + "升级到建议版本后请回归相关功能并复扫确认。", 9, true, redHex, null, 4);
    }

    /** 从证据里提取依赖路径行。 */
    private static String depPathOf(Finding f) {
        String ev = s(f.getEvidence());
        for (String line : ev.split("\n")) {
            if (line.startsWith("依赖路径：")) return line.substring("依赖路径：".length()).trim();
        }
        return s(f.getFilePath());
    }

    private void ch7(XWPFDocument doc, Ctx c) {
        heading(doc, "第 7 章  开发规范符合性评估", 1);
        compliance(doc, "7.1  后端平台规范", "后端", Ctx.BACKEND_CHECKS, c);
        compliance(doc, "7.2  前端开发规范", "前端", Ctx.FRONTEND_CHECKS, c);
    }

    private void compliance(XWPFDocument doc, String title, String side, String[][] checks, Ctx c) {
        heading(doc, title, 2);
        para(doc, "依据平台开发通用约定与前端工程实践，对 " + checks.length + " 项关键规范逐项评估：", 10.5, false, null, null, 4);
        List<String[]> rows = new ArrayList<>();
        int ok = 0, partial = 0, bad = 0;
        for (String[] ck : checks) {
            List<Finding> sub = new ArrayList<>();
            for (Finding f : c.findings) if (ck[1].equals(f.getCategory()) && side.equals(sideOf(f))) sub.add(f);
            boolean high = sub.stream().anyMatch(f -> "高".equals(f.getSeverity()));
            String conclusion = high ? "不符合" : (sub.isEmpty() ? "符合" : "部分符合");
            if ("不符合".equals(conclusion)) bad++; else if ("部分符合".equals(conclusion)) partial++; else ok++;
            List<String> ts = new ArrayList<>();
            for (Finding f : sub) if (ts.size() < 3) ts.add(s(f.getTitle()));
            rows.add(new String[]{ck[0], conclusion, ts.isEmpty() ? "本次扫描未发现该类问题" : String.join("；", ts)});
        }
        table(doc, new String[]{"检查项", "结论", "说明与证据"}, rows, new double[]{4.5, 2.5, 9}, 1, false);
        para(doc, side + "评估结论：符合 " + ok + " 项、部分符合 " + partial + " 项、不符合 " + bad + " 项。",
                10.5, true, null, null, 4);
    }

    private void ch8(XWPFDocument doc, Ctx c) {
        heading(doc, "第 8 章  Git 提交规范分析", 1);
        heading(doc, "8.1  后端提交分析", 2);
        table(doc, new String[]{"指标", "数值"}, List.of(
                new String[]{"提交总数", num(c.git.count)},
                new String[]{"提交人", num(c.git.authors.size())},
                new String[]{"时间跨度", c.git.span},
                new String[]{"符合 Conventional Commits", num(c.git.conventional)},
                new String[]{"其他/无类型前缀", num(c.git.count - c.git.conventional)},
                new String[]{"数据源", c.git.available ? ".git/logs/HEAD" : "代码包未包含 .git 元数据"}),
                new double[]{5, 11}, -1, false);
        heading(doc, "8.2  前端提交分析", 2);
        table(doc, new String[]{"指标", "数值"}, List.of(
                new String[]{"提交总数", num(c.git.count)},
                new String[]{"提交人", num(c.git.authors.size())},
                new String[]{"时间跨度", c.git.span},
                new String[]{"符合 Conventional Commits", num(c.git.conventional)},
                new String[]{"其他/无类型前缀", num(c.git.count - c.git.conventional)},
                new String[]{"数据源", c.git.available ? ".git/logs/HEAD" : "代码包未包含 .git 元数据"}),
                new double[]{5, 11}, -1, false);
        table(doc, new String[]{"类型", "数量"}, c.git.types.isEmpty()
                        ? Collections.<String[]>singletonList(new String[]{"未发现提交记录", "0"})
                        : c.git.types.entrySet().stream().map(e -> new String[]{e.getKey(), String.valueOf(e.getValue())}).toList(),
                new double[]{5, 11}, -1, false);
        heading(doc, "8.3  提交规范问题", 2);
        List<Finding> git = new ArrayList<>();
        for (Finding f : c.findings) if ("提交规范".equals(f.getCategory())) git.add(f);
        if (git.isEmpty()) {
            para(doc, c.git.available
                    ? "本次扫描未发现提交规范类问题。"
                    : "本次代码包未包含 .git 元数据，未执行提交规范分析。建议在导出代码包时保留 .git 目录以启用该项检查。",
                    10.5, false, null, null, 4);
        } else {
            table(doc, ISSUE_HEADERS, issueRows(git), ISSUE_WIDTHS, 1, false);
        }
        para(doc, "建议统一接入 commitlint 与提交模板，新提交强制类型前缀；一次提交只做一件事，并在 CI 中校验提交信息。",
                10.5, false, null, null, 4);
    }

    private void ch9(XWPFDocument doc, Ctx c) {
        heading(doc, "第 9 章  整改建议与计划", 1);
        heading(doc, "9.1  整改原则", 2);
        for (String line : new String[]{
                "先止血：P0 高危项 1 周内完成，处置前限制相关接口与页面访问。",
                "再治理：按安全、事务、SQL、异常、前端工程化主线消减 P1/P2。",
                "后固化：通过 commitlint、ESLint、IDE 规约检查、静态扫描与 CI 门禁固化规范。",
                "可验证：每项整改明确验收口径，整改后以重新扫描结果复核。"}) {
            XWPFParagraph p = doc.createParagraph();
            p.setStyle("List Bullet");
            run(p, line, 10.5, false, null);
            p.setSpacingAfter(2);
        }
        heading(doc, "9.2  整改计划", 2);
        List<Finding> sorted = new ArrayList<>(c.findings);
        Map<String, Integer> order = Map.of("高", 0, "中", 1, "低", 2, "提示", 3);
        sorted.sort(Comparator.comparingInt(f -> order.getOrDefault(f.getSeverity(), 9)));
        List<String[]> rows = new ArrayList<>();
        for (Finding f : sorted) {
            String pri = pri(f.getSeverity());
            String due = "P0".equals(pri) ? "1 周内" : "P1".equals(pri) ? "1 个月内" : "P2".equals(pri) ? "一季度内" : "择机处理";
            rows.add(new String[]{pri, no(f), cut(s(f.getRemediation()), 100), due, "重新扫描该规则不再命中"});
        }
        if (rows.isEmpty()) rows.add(new String[]{"—", "—", "本次未发现问题", "—", "—"});
        table(doc, new String[]{"优先级", "关联编号", "整改措施", "建议完成", "验收口径"}, rows,
                new double[]{1.5, 2, 6.5, 2.2, 3.8}, 0, false);
        heading(doc, "9.3  长效机制建议", 2);
        para(doc, "建立企业版开发规范并纳入新人培训与代码评审清单；在 CI 中启用本系统的静态扫描，"
                + "按技能包管理规则基线；定期复扫并跟踪问题趋势。", 10.5, false, null, null, 4);
    }

    private void appendix(XWPFDocument doc, Ctx c) {
        pageBreak(doc);
        heading(doc, "附录 A  关键证据代码摘录", 1);
        para(doc, "以下摘录仅用于说明问题，已省略无关代码；涉及凭据的内容已截断或脱敏。", 9.5, false, null, null, 4);
        // add by ydlixd 20261210 命名规范：原名 n 改为 evidenceCount（YY-NAME-02）
        int evidenceCount = 0;
        for (Finding f : c.findings) {
            if (evidenceCount++ >= 9) break;
            para(doc, no(f) + " " + s(f.getTitle()), 10, true, blueHex, null, 2);
            String snippet = s(f.getSnippet());
            if (snippet.isBlank()) snippet = "证据位置：" + s(f.getEvidence());
            codeTable(doc, cut(snippet, 400));
        }
        heading(doc, "附录 B  扫描口径与数据来源", 1);
        for (String line : new String[]{
                "扫描范围：代码来源 " + c.pkg + " 对应的源码文件（压缩包解压或仓库按分支/路径导出），排除 .git、.svn、node_modules、target、build、dist 等非源码目录。",
                "扫描方式：" + c.mode + "；规则技能由技能管理统一启用，命中技能共 "
                        + c.findings.stream().map(ReportService::no).distinct().count() + " 项。",
                "统计方法：文件数与物理行数由遍历统计；违规点通过关键字与正则匹配形成候选集，再按上下文汇总。"
                        + "仅出现在注释中的命中按当前口径不产出问题（注释掉的代码不参与检测）。",
                "数据文件：H2 内置库中的扫描任务、问题清单、扫描日志与进度事件；报告由系统自动生成。",
                "局限性：静态扫描无法覆盖运行期配置、数据库实库行为、第三方 SDK 与 node_modules 内部实现；问题级别依据代码上下文判断，最终修复优先级可结合业务影响调整。"}) {
            para(doc, line, 9.5, false, null, null, 4);
        }
        para(doc, "—— 报告完 ——", 10, false, null, ParagraphAlignment.CENTER, 0);
    }

    // ------------------------------------------------------------------
    // 通用排版工具
    // ------------------------------------------------------------------

    private void font(XWPFRun r, double size, boolean bold, String color) {
        r.setFontFamily(reportFont);
        r.setFontSize(size);
        r.setBold(bold);
        if (color != null) r.setColor(color);
        CTR ctr = r.getCTR();
        CTRPr pr = ctr.isSetRPr() ? ctr.getRPr() : ctr.addNewRPr();
        CTFonts rf = pr.sizeOfRFontsArray() > 0 ? pr.getRFontsArray(0) : pr.addNewRFonts();
        rf.setEastAsia(reportFont);
        rf.setAscii(reportFont);
        rf.setHAnsi(reportFont);
    }

    private void run(XWPFParagraph p, String text, double size, boolean bold, String color) {
        XWPFRun r = p.createRun();
        font(r, size, bold, color);
        r.setText(text);
    }

    private XWPFParagraph para(XWPFDocument doc, String text, double size, boolean bold, String color,
                               ParagraphAlignment align, int spaceAfter) {
        XWPFParagraph p = doc.createParagraph();
        run(p, text, size, bold, color);
        if (align != null) p.setAlignment(align);
        p.setSpacingAfter(spaceAfter);
        return p;
    }

    private void heading(XWPFDocument doc, String text, int level) {
        XWPFParagraph p = doc.createParagraph();
        p.setStyle(level == 1 ? "Heading1" : "Heading2");
        run(p, text, level == 1 ? 16 : 13, true, blueHex);
        p.setSpacingBefore(level == 1 ? 12 : 8);
        p.setSpacingAfter(6);
    }

    private void pageBreak(XWPFDocument doc) {
        XWPFRun r = doc.createParagraph().createRun();
        r.addBreak(BreakType.PAGE);
    }

    private void shade(XWPFTableCell cell, String hex) {
        CTTc tc = cell.getCTTc();
        CTTcPr pr = tc.isSetTcPr() ? tc.getTcPr() : tc.addNewTcPr();
        CTShd shd = pr.isSetShd() ? pr.getShd() : pr.addNewShd();
        shd.setVal(STShd.CLEAR);
        shd.setFill(hex);
    }

    private void borders(XWPFTable t, double[] widths) {
        CTTbl tbl = t.getCTTbl();
        // 显式补齐 <w:tblGrid>：POI 的 createTable 不保证生成该节点，
        // 缺失时 python-docx 访问 table.columns 会抛 InvalidXmlError，
        // Word 也会丢失固定列宽布局。tblGrid 必须位于 tblPr 之后、tr 之前。
        int cols = t.getRow(0).getTableCells().size();
        CTTblGrid grid = tbl.getTblGrid() != null ? tbl.getTblGrid() : tbl.addNewTblGrid();
        for (int i = grid.sizeOfGridColArray(); i < cols; i++) {
            grid.addNewGridCol().setW(BigInteger.valueOf(gridColWidth(i, cols, widths)));
        }
        for (int i = 0; i < grid.sizeOfGridColArray(); i++) {
            grid.getGridColArray(i).setW(BigInteger.valueOf(gridColWidth(i, cols, widths)));
        }
        CTTblPr pr = tbl.getTblPr() != null ? tbl.getTblPr() : tbl.addNewTblPr();
        CTTblBorders bs = pr.isSetTblBorders() ? pr.getTblBorders() : pr.addNewTblBorders();
        List<CTBorder> list = new ArrayList<>();
        list.add(bs.isSetTop() ? bs.getTop() : bs.addNewTop());
        list.add(bs.isSetLeft() ? bs.getLeft() : bs.addNewLeft());
        list.add(bs.isSetBottom() ? bs.getBottom() : bs.addNewBottom());
        list.add(bs.isSetRight() ? bs.getRight() : bs.addNewRight());
        list.add(bs.isSetInsideH() ? bs.getInsideH() : bs.addNewInsideH());
        list.add(bs.isSetInsideV() ? bs.getInsideV() : bs.addNewInsideV());
        for (CTBorder b : list) {
            b.setVal(STBorder.SINGLE);
            b.setSz(BigInteger.valueOf(4));
            b.setColor(borderColor);
        }
    }

    /** 列宽（twips）：优先使用调用方给定的 cm 宽，未给定时按 16cm 均分。 */
    private static long gridColWidth(int i, int cols, double[] widths) {
        double cm = (widths != null && i < widths.length) ? widths[i] : 16.0 / Math.max(1, cols);
        return Math.round(cm * 567);
    }

    private void cellWidth(XWPFTableCell cell, double cm) {
        CTTc tc = cell.getCTTc();
        CTTcPr pr = tc.isSetTcPr() ? tc.getTcPr() : tc.addNewTcPr();
        CTTblWidth w = pr.isSetTcW() ? pr.getTcW() : pr.addNewTcW();
        w.setW(BigInteger.valueOf(Math.round(cm * 567)));
        w.setType(STTblWidth.DXA);
    }

    private void table(XWPFDocument doc, String[] headers, List<String[]> rows, double[] widths,
                       int sevCol, boolean shadeFirstCol) {
        XWPFTable t = doc.createTable(1, headers.length);
        borders(t, widths);
        t.getRow(0).setRepeatHeader(true);
        for (int i = 0; i < headers.length; i++) {
            XWPFTableCell c = t.getRow(0).getCell(i);
            shade(c, headerBgColor);
            XWPFParagraph p = c.getParagraphs().get(0);
            p.setAlignment(ParagraphAlignment.CENTER);
            run(p, headers[i], 9, true, "FFFFFF");
            if (widths != null && i < widths.length) cellWidth(c, widths[i]);
        }
        for (String[] data : rows) {
            XWPFTableRow tr = t.createRow();
            for (int i = 0; i < headers.length; i++) {
                XWPFTableCell c = tr.getCell(i);
                XWPFParagraph p = c.getParagraphs().get(0);
                p.setSpacingAfter(0);
                run(p, i < data.length ? (data[i] == null ? "" : data[i]) : "", 8.5, false, null);
                if (i == sevCol && i < data.length && data[i] != null && SEV_FILL.containsKey(data[i])) {
                    shade(c, SEV_FILL.get(data[i]));
                } else if (shadeFirstCol && i == 0) shade(c, sectionBgColor);
                if (widths != null && i < widths.length) cellWidth(c, widths[i]);
            }
        }
        doc.createParagraph().setSpacingAfter(2);
    }

    private void kvTable(XWPFDocument doc, String[][] rows) {
        XWPFTable t = doc.createTable(rows.length, 2);
        borders(t, new double[]{3.6, 12.4});
        for (int ri = 0; ri < rows.length; ri++) {
            String[] kv = rows[ri];
            XWPFTableRow tr = t.getRow(ri);
            XWPFTableCell a = tr.getCell(0), b = tr.getCell(1);
            shade(a, sectionBgColor);
            run(a.getParagraphs().get(0), kv[0], 9.5, true, null);
            run(b.getParagraphs().get(0), kv[1], 9.5, false, null);
            cellWidth(a, 3.6);
            cellWidth(b, 12.4);
        }
        doc.createParagraph();
    }

    private void codeTable(XWPFDocument doc, String text) {
        XWPFTable t = doc.createTable(1, 1);
        borders(t, new double[]{16});
        XWPFTableCell c = t.getRow(0).getCell(0);
        XWPFParagraph p = c.getParagraphs().get(0);
        p.setSpacingAfter(0);
        run(p, text, 8.5, false, "333333");
        cellWidth(c, 16);
        doc.createParagraph().setSpacingAfter(6);
    }

    private static String cut(String v, int n) {
        if (v == null) return "";
        return v.length() <= n ? v : v.substring(0, n) + "…";
    }

    private static String num(long n) { return String.format("%,d", n); }
}
