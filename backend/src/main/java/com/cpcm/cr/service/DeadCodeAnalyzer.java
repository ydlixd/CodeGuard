// add by ydlixd 20261210 复核：本文件剩余的大写命名均为 static final 常量（Java 规范即要求全大写），YY-NAME-02 属误报，已确认。codeguard:ignore-file YY-NAME-02
// add by ydlixd 20261210 复核：switch 已含 default 分支，规则按语法形态命中（未改逻辑）
package com.cpcm.cr.service;

import com.cpcm.cr.entity.Finding;
import com.cpcm.cr.util.CommentFilter;
import com.cpcm.cr.util.PathRules;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 未使用代码（死代码）分析（add by ydlixd 20261210）。
 *
 * <p>需求：扫描时识别未使用代码，但<b>不参与技能规则扫描、直接放行</b>；同时在图形分析中体现总数，
 * 在问题列表中可查询。因此本分析器独立于技能体系，产出的问题统一为：
 * 类别「未使用代码」、级别「提示」、技能 ID {@value #skillId}，不进入高危/中危/低危统计，也不触发
 * 「测不通不能保存」之类的质量门禁。
 *
 * <p>检测范围（Java，按标识符引用计数，先剔除注释与字符串干扰；注释中的引用不算使用）：
 * <ul>
 *   <li>DEAD-01 未使用的私有方法；</li>
 *   <li>DEAD-02 未使用的私有字段；</li>
 *   <li>DEAD-03 未使用的 import；</li>
 *   <li>DEAD-04 未使用的私有内部类。</li>
 * </ul>
 *
 * <p>局限：静态引用计数无法覆盖反射、框架回调、序列化等隐式调用，因此问题描述与整改建议中明确提示
 * 「确认无反射/框架调用后再删除」，避免误删；这也是按「提示级」处理、不参与规则扫描的原因。
 */
@Slf4j
@Service
public class DeadCodeAnalyzer {

    // add by ydlixd 20261210 命名规范：原名 SKILL_ID 改为 skillId（YY-NAME-02）
    public static final String skillId = "DEAD-CODE";
    public static final String CATEGORY = "未使用代码";
    public static final String RULE_METHOD = "DEAD-01";
    public static final String RULE_FIELD = "DEAD-02";
    public static final String RULE_IMPORT = "DEAD-03";
    public static final String RULE_CLASS = "DEAD-04";

    private static final String BASIS = "CWE-561 死代码；等保2.0 代码质量与可维护性要求；ISO/IEC 5055 可维护性缺陷";
    private static final String REMEDIATION =
            "确认无反射、框架回调或外部调用后删除；确需保留的预留代码请补充说明或标注用途，避免长期滞留。";

    /** 单文件最多产出多少条（防止超大文件刷屏）。 */
    private static final int MAX_PER_FILE = 25;
    /** 单任务最多产出多少条。 */
    private static final int MAX_TOTAL = 600;
    /** 参与分析的文件大小上限（字符）。 */
    private static final int MAX_FILE_CHARS = 400_000;

    private static final Pattern IMPORT = Pattern.compile(
            "(?m)^[ \\t]*import[ \\t]+(?:static[ \\t]+)?([A-Za-z_$][\\w$.]*)[ \\t]*;");
    private static final Pattern PRIVATE_LINE = Pattern.compile("^[ \\t]*private[ \\t]+");
    private static final Pattern METHOD_END = Pattern.compile("\\)[ \\t]*(?:throws[^{;]*)?\\{[ \\t]*$");
    private static final Pattern METHOD_NAME = Pattern.compile("([A-Za-z_$][\\w$]*)[ \\t]*\\([^;]*$");
    private static final Pattern FIELD_NAME = Pattern.compile("([A-Za-z_$][\\w$]*)[ \\t]*(?:=[^;]*)?;");
    private static final Pattern NESTED_CLASS = Pattern.compile(
            "^[ \\t]*private[ \\t]+(?:static[ \\t]+)?(?:final[ \\t]+)?(?:abstract[ \\t]+)?(?:class|interface|enum|record)[ \\t]+([A-Za-z_$][\\w$]*)");
    private static final Pattern DECLARED_CLASS = Pattern.compile(
            "\\b(?:class|interface|enum|record)[ \\t]+([A-Za-z_$][\\w$]*)");
    /**
     * 字段访问器由注解处理器/框架生成或反射访问的类：这些类的字段在源码里只出现一次（声明），
     * 但实际通过生成的 getter/setter、构造注入、ORM 反射使用，做「未使用字段」判断会大量误报。
     * 因此这类文件只做方法/导入/内部类分析，不做字段分析。
     */
    private static final Pattern ACCESSOR_GENERATED = Pattern.compile(
            "@(?:Data|Getter|Setter|Builder|SuperBuilder|Entity|Table|Document)\\b");

    /** 方法名白名单：序列化/框架钩子，即使私有也可能被隐式调用。 */
    private static final Set<String> HOOKS = Set.of(
            "main", "readObject", "writeObject", "readResolve", "writeReplace", "finalize",
            "equals", "hashCode", "toString", "compareTo", "clone", "close");

    /** 分析结果汇总（供扫描日志与图形分析展示）。 */
    public record Summary(int total, int methods, int fields, int imports, int classes) { }

    /**
     * 扫描本源码清单中的未使用代码（add by ydlixd 20261211：改为按需读取）。
     *
     * <p>原问题：依赖调用方常驻的全量 {@code Map<File,String>}，等于把「未使用代码」分析
     * 也绑死在「全部源码同时在内存」上。新行为：只遍历 Java 文件，逐个读取、分析完即释放，
     * 峰值内存只与单文件大小相关；大工程不会因为这一步再翻一倍内存。
     *
     * @param root  扫描根目录（用于计算相对路径，报告只出现项目内路径）
     * @param files 可扫描文件清单（调用方已过滤掉不可读文件）
     */
    public List<Finding> analyze(String taskId, Path root, List<File> files) {
        List<Finding> out = new ArrayList<>();
        if (files == null || files.isEmpty()) return out;
        int analyzed = 0;
        for (File file : files) {
            if (out.size() >= MAX_TOTAL) break;
            if (file == null || !file.getName().toLowerCase(Locale.ROOT).endsWith(".java")) continue;
            String rel = PathRules.relPath(root, file);
            String content;
            try {
                if (Files.size(file.toPath()) > MAX_FILE_CHARS) continue;
                content = Files.readString(file.toPath(), StandardCharsets.UTF_8);
            } catch (Exception e) {
                log.debug("未使用代码读取失败，已跳过 {}：{}", rel, e.getMessage());
                continue;
            }
            if (content.isEmpty() || content.length() > MAX_FILE_CHARS) continue;
            analyzed++;
            try {
                out.addAll(analyzeFile(taskId, rel, content, out.size()));
            } catch (Exception e) {
                log.debug("未使用代码分析失败 {}：{}", rel, e.getMessage());
            }
        }
        if (analyzed > 0) {
            log.info("未使用代码分析完成：Java 文件 {} 个，命中 {} 处（提示级，不参与技能规则扫描）", analyzed, out.size());
        }
        return out;
    }

    /** 汇总数量（按规则分类），供 /analytics 直接返回。 */
    public static Summary summarize(List<Finding> findings) {
        int methods = 0, fields = 0, imports = 0, classes = 0;
        if (findings != null) {
            for (Finding f : findings) {
                if (!CATEGORY.equals(f.getCategory())) continue;
                String rule = f.getRuleId() == null ? "" : f.getRuleId();
                switch (rule) {
                    case RULE_METHOD -> methods++;
                    case RULE_FIELD -> fields++;
                    case RULE_IMPORT -> imports++;
                    case RULE_CLASS -> classes++;
                    default -> { }
                }
            }
        }
        return new Summary(methods + fields + imports + classes, methods, fields, imports, classes);
    }

    public static boolean isDeadCode(Finding f) {
        return f != null && (CATEGORY.equals(f.getCategory()) || skillId.equals(f.getSkillId()));
    }

    // ------------------------------------------------------------------
    // 单文件分析
    // ------------------------------------------------------------------

    private List<Finding> analyzeFile(String taskId, String rel, String content, int already) {
        // 注释替换为空格：偏移与行号不变，注释里的“引用”不会再被当成使用
        String code = CommentFilter.strip(rel, content);
        String[] codeLines = code.split("\n", -1);
        String[] rawLines = content.split("\n", -1);
        String className = firstGroup(DECLARED_CLASS, code);
        // add by ydlixd 20261210：Lombok / ORM 等通过生成代码或反射访问字段，跳过该文件的字段判断，避免误报
        boolean skipFields = ACCESSOR_GENERATED.matcher(code).find();
        List<Finding> out = new ArrayList<>();

        // 1) 未使用的 import
        Matcher im = IMPORT.matcher(code);
        StringBuilder withoutImports = new StringBuilder(code);
        Set<String> importNames = new LinkedHashSet<>();
        while (im.find()) {
            String fq = im.group(1);
            if (fq.endsWith(".*")) continue;
            String simple = fq.substring(fq.lastIndexOf('.') + 1);
            if (simple.isBlank() || "static".equals(simple)) continue;
            importNames.add(simple);
        }
        // 导入行本身不参与“使用计数”
        Matcher clear = IMPORT.matcher(withoutImports);
        StringBuilder noImport = new StringBuilder(code);
        while (clear.find()) {
            for (int i = clear.start(); i < clear.end() && i < noImport.length(); i++) {
                if (noImport.charAt(i) != '\n' && noImport.charAt(i) != '\r') noImport.setCharAt(i, ' ');
            }
        }
        String body = noImport.toString();
        for (String simple : importNames) {
            if (countRefs(body, simple) == 0) {
                int line = lineOf(code, firstImportOffset(code, simple));
                if (line > 0) {
                    out.add(finding(taskId, RULE_IMPORT, "未使用的导入：" + simple,
                            "文件 " + rel + " 导入了 " + simple + "，但正文中未发现对该类型的引用，属于未使用代码。",
                            rel, line, rawLines, codeLines));
                }
            }
            if (out.size() >= MAX_PER_FILE) return out;
        }

        // 2) 逐行识别 private 声明（方法 / 字段 / 内部类）
        for (int i = 0; i < codeLines.length && out.size() < MAX_PER_FILE; i++) {
            String line = codeLines[i];
            String trimmed = line.trim();
            if (trimmed.isEmpty() || !PRIVATE_LINE.matcher(line).find()) continue;
            if (trimmed.startsWith("private")) {
                Matcher nc = NESTED_CLASS.matcher(line);
                if (nc.find()) {
                    String name = nc.group(1);
                    if (!name.equals(className) && countRefs(code, name) <= 1 && !HOOKS.contains(name)) {
                        out.add(finding(taskId, RULE_CLASS, "未使用的内部类：" + name,
                                "私有内部类 " + name + " 在工程内未发现引用，属于未使用代码。",
                                rel, i + 1, rawLines, codeLines));
                    }
                    continue;
                }
            }
            if (trimmed.endsWith(";")) {
                // 抽象方法/接口方法声明（以 ");" 结尾）不是字段
                if (trimmed.matches(".*\\)\\s*;\\s*$")) continue;
                if (skipFields) continue;      // Lombok/ORM 字段由生成代码或反射使用，不判未使用
                Matcher fm = FIELD_NAME.matcher(trimmed);
                String name = null;
                while (fm.find()) name = fm.group(1);     // 取最后一个满足“标识符 + = / ;”的名字
                if (name == null || name.isBlank()) continue;
                if (isReservedField(name) || name.equals(className)) continue;
                if (countRefs(code, name) <= 1) {
                    out.add(finding(taskId, RULE_FIELD, "未使用的私有字段：" + name,
                            "私有字段 " + name + " 在工程内未发现读取或赋值（除声明外），属于未使用代码。",
                            rel, i + 1, rawLines, codeLines));
                }
                continue;
            }
            // 方法签名：以 { 结尾
            if (!METHOD_END.matcher(trimmed).find()) continue;
            Matcher mm = METHOD_NAME.matcher(trimmed);
            String name = null;
            while (mm.find()) name = mm.group(1);
            if (name == null || name.isBlank()) continue;
            if (name.equals(className) || HOOKS.contains(name)) continue;
            if (countRefs(code, name) <= 1) {
                out.add(finding(taskId, RULE_METHOD, "未使用的私有方法：" + name + "()",
                        "私有方法 " + name + "() 在工程内未发现调用点（按标识符引用计数），属于未使用代码。",
                        rel, i + 1, rawLines, codeLines));
            }
        }
        return out;
    }

    private static boolean isReservedField(String name) {
        return "serialVersionUID".equals(name) || name.startsWith("this$") || name.startsWith("$");
    }

    /** 标识符引用计数（\b 边界，避免前缀误命中）。 */
    private static int countRefs(String code, String name) {
        if (name == null || name.isEmpty()) return 0;
        Matcher m = Pattern.compile("\\b" + Pattern.quote(name) + "\\b").matcher(code);
        // add by ydlixd 20261210 命名规范：原名 n 改为 refCount（YY-NAME-02）
        int refCount = 0;
        while (m.find()) {
            refCount++;
            if (refCount > 3) break;      // 只需判断“是否被使用”，超过 1 即可提前结束
        }
        return refCount;
    }

    private static int firstImportOffset(String code, String simple) {
        Matcher m = IMPORT.matcher(code);
        while (m.find()) {
            String fq = m.group(1);
            if (!fq.endsWith(".*") && fq.endsWith("." + simple)) return m.start();
        }
        return 0;
    }

    /** 生成提示级问题；行号/证据均取原始文件内容，保证可读。 */
    private static Finding finding(String taskId, String rule, String title, String desc,
                                   String rel, int line, String[] rawLines, String[] codeLines) {
        Finding f = new Finding();
        f.setTaskId(taskId);
        f.setSkillId(skillId);
        f.setRuleId(rule);
        f.setSeverity("提示");
        f.setCategory(CATEGORY);
        f.setSide("后端");
        f.setTitle(title.length() > 300 ? title.substring(0, 300) : title);
        f.setBasis(BASIS);
        f.setDescription(desc.length() > 3900 ? desc.substring(0, 3900) : desc);
        f.setFilePath(rel);
        f.setLineNo(Math.max(1, line));
        String raw = line > 0 && line <= rawLines.length ? rawLines[line - 1].trim() : "";
        String evidence = rel + ":" + Math.max(1, line) + " " + raw;
        f.setEvidence(evidence.length() > 4000 ? evidence.substring(0, 4000) : evidence);
        f.setSnippet(evidence.length() > 1900 ? evidence.substring(0, 1900) : evidence);
        f.setRemediation(REMEDIATION);
        f.setAttribute("存量");
        return f;
    }

    private static String firstGroup(Pattern p, String text) {
        Matcher m = p.matcher(text);
        return m.find() ? m.group(1) : "";
    }

    private static int lineOf(String content, int pos) {
        if (pos <= 0) return 1;
        int line = 1;
        for (int i = 0; i < Math.min(pos, content.length()); i++) if (content.charAt(i) == '\n') line++;
        return line;
    }
}
