package com.cpcm.cr.service;

import com.cpcm.cr.entity.Finding;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 规则驱动的安全修复引擎。
 *
 * <p>"修复"按技能规范对源码做<b>可确定、可复核</b>的文本级修复，只处理少数能够安全自动化的规则，
 * 其余规则输出人工整改指引（不硬改，避免把代码改坏）。当前自动修复覆盖：
 * <ul>
 *   <li>EXC-01 空 catch 吞异常 → 补一条 log.warn 记录（不改变业务行为）</li>
 *   <li>LOG-01 System.out/err → SLF4J log.info/error（自动补 Logger 字段与 import）</li>
 *   <li>LOG-02 printStackTrace() → log.error("异常堆栈", e)</li>
 *   <li>TX-01 @Transactional 未声明 rollbackFor → 补 rollbackFor = Exception.class</li>
 *   <li>SEC-03 MyBatis ${} 拼接 → 改为 #{} 参数占位</li>
 *   <li>QA-04 局部 StringBuffer → StringBuilder</li>
 *   <li>FE-QA-02 前端调试代码 console.* / debugger → 删除该语句（保留修复标记）</li>
 *   <li>通用格式：行尾空白、文件末尾换行</li>
 * </ul>
 *
 * <p><b>可追溯性</b>：每个具体修复点都会插入一条注释，写明规则、改动内容、操作人与日期，
 * 例如 {@code // 码盾（CodeGuard）自动修复：LOG-01 System.out/err → 改为 log.info（add by zhangsan 日期：2026-12-06）}；
 * XML 文件使用 {@code <!-- -->} 注释，前端删除调试语句时用注释保留删除痕迹。
 * 所有改动同时生成 before/after 记录与 unified diff，交由"复核"环节人工确认后再复扫、推送。
 */
public final class FixEngine {

    /** 支持自动修复的技能/规则 ID。 */
    public static final Set<String> AUTO_FIXABLE = Set.of(
            "EXC-01", "LOG-01", "LOG-02", "TX-01", "SEC-03", "QA-04", "FE-QA-02");

    public static final Set<String> LOGGER_REQUIRED = Set.of("EXC-01", "LOG-01", "LOG-02");

    private static final Pattern P_EMPTY_CATCH = Pattern.compile("catch\\s*\\(([^)]*)\\)\\s*\\{\\s*\\}");
    private static final Pattern P_LOG01_EMPTY = Pattern.compile("System\\.(out|err)\\.print(ln)?\\s*\\(\\s*\\)");
    private static final Pattern P_LOG01 = Pattern.compile("System\\.(out|err)\\.print(ln)?\\s*\\(");
    private static final Pattern P_LOG02 = Pattern.compile("\\b([A-Za-z_][A-Za-z0-9_]*)\\.printStackTrace\\s*\\(\\s*\\)");
    private static final Pattern P_TX01 = Pattern.compile("^(\\s*)@Transactional\\s*$");
    private static final Pattern P_DOLLAR = Pattern.compile("\\$\\{\\s*([a-zA-Z_][\\w.]*)\\s*\\}");
    private static final Pattern P_STRINGBUFFER_DECL = Pattern.compile("\\bStringBuffer\\s+([A-Za-z_]\\w*)\\s*=");
    private static final Pattern P_STRINGBUFFER_NEW = Pattern.compile("new\\s+StringBuffer\\s*\\(");
    private static final Pattern P_FE_DEBUG = Pattern.compile("^\\s*(?:console\\.(log|debug|info|trace)\\s*\\(.*\\)\\s*;?|debugger\\s*;?)\\s*$");

    private FixEngine() { }

    public static boolean autoFixable(String skillId, String relPath) {
        if (skillId == null || relPath == null || !AUTO_FIXABLE.contains(skillId)) return false;
        boolean java = relPath.endsWith(".java");
        switch (skillId) {
            case "EXC-01", "LOG-01", "LOG-02", "TX-01", "QA-04":
                return java;                      // 只对 Java 做，其他语言给人工指引
            case "SEC-03":
                return relPath.endsWith(".xml") || java;
            case "FE-QA-02":
                return relPath.matches("(?i).*\\.(js|jsx|ts|tsx|vue)$");
            default:
                return false;
        }
    }

    /** 单条修复动作记录。 */
    public static final class Applied {
        public final String skillId;
        public final String ruleId;
        public final String title;
        public final String note;
        public final String beforeSample;
        public final String afterSample;

        Applied(String skillId, String ruleId, String title, String note, String beforeSample, String afterSample) {
            this.skillId = skillId;
            this.ruleId = ruleId;
            this.title = title;
            this.note = note;
            this.beforeSample = beforeSample;
            this.afterSample = afterSample;
        }
    }

    /** 单文件修复结果。 */
    public static final class Result {
        public final String content;
        public final List<Applied> applied = new ArrayList<>();
        public final List<String> skipped = new ArrayList<>();

        Result(String content) { this.content = content; }

        public boolean changed() { return !applied.isEmpty(); }
    }

    /**
     * 对单个文件按命中的技能做修复；返回修复后内容与动作记录。
     *
     * @param operator  当前登录用户（写入每个修复点的注释，便于追溯）
     * @param dateLabel 修复日期，例如 2026-12-06
     */
    public static Result fix(String relPath, String content, Collection<Finding> findings,
                             String operator, String dateLabel) {
        Result r = new Result(content);
        String text = content;
        String op = safe(operator);
        String date = safe(dateLabel);
        Set<String> skills = new LinkedHashSet<>();
        for (Finding f : findings) if (f.getSkillId() != null) skills.add(f.getSkillId());

        LoggerCtx logger = null;
        boolean needLogger = false;
        if (!Collections.disjoint(skills, LOGGER_REQUIRED) && relPath.endsWith(".java")) {
            logger = resolveLogger(text);
            if (logger == null) {
                r.skipped.add("无法在该文件中定位/注入 SLF4J Logger，已保留为人工处理");
            }
        }

        // 1) EXC-01：空 catch 补日志（多行替换，注释写在 catch 内）
        if (skills.contains("EXC-01") && logger != null) {
            // add by ydlixd 20261208 修复 P3-1（二次审计终版）：方法内局部变量无并发共享，
            // 使用 StringBuffer 会带来不必要的同步开销，改为 StringBuilder。
            StringBuilder sb = new StringBuilder();
            Matcher m = P_EMPTY_CATCH.matcher(text);
            int count = 0;
            String before = null, after = null;
            while (m.find()) {
                String var = lastIdentifier(m.group(1));
                if (var == null) continue;
                String indent = indentOf(text, m.start());
                if (before == null) before = m.group();
                String repl = "catch (" + m.group(1).trim() + ") {\n"
                        + indent + "    " + stamp(relPath, op, date, List.of("EXC-01 空 catch 吞异常 → 补充日志记录")) + "\n"
                        + indent + "    " + logger.name + ".warn(\"异常被忽略，已记录以便排查\", " + var + ");\n"
                        + indent + "}";
                if (after == null) after = repl;
                m.appendReplacement(sb, Matcher.quoteReplacement(repl));
                count++;
            }
            m.appendTail(sb);
            if (count > 0) {
                text = sb.toString();
                needLogger = true;
                r.applied.add(new Applied("EXC-01", "EXC-01", "空 catch 吞异常",
                        "已为 " + count + " 处空 catch 补充 " + logger.name + ".warn 记录（不改变业务行为）", before, after));
            }
        }

        // 日志相关的按行修复（注释只加在真正改动的行上方）
        boolean log01Hit = false, log02Hit = false, tx01Hit = false, sbHit = false, dollarHit = false, feDebugHit = false;
        String log01Before = null, log01After = null, log02Before = null, log02After = null;
        String tx01Before = null, tx01After = null, sbBefore = null, sbAfter = null;
        String dollarBefore = null, dollarAfter = null, feDebugBefore = null;
        int log01Count = 0, log02Count = 0, tx01Count = 0, sbCount = 0, dollarCount = 0, feDebugCount = 0;

        String[] lines = text.split("\n", -1);
        List<String> out = new ArrayList<>(lines.length + 16);
        for (String line : lines) {
            String cur = line;
            List<String> notes = new ArrayList<>();

            if (skills.contains("LOG-01") && logger != null
                    && P_LOG01.matcher(cur).find() && !P_LOG01_EMPTY.matcher(cur).find()) {
                Matcher m = P_LOG01.matcher(cur);
                // add by ydlixd 20261208 原问题：局部缓冲用 StringBuffer（QA-04），单线程无谓加锁；
                // 现改为：StringBuilder（Java 9+ 的 Matcher.appendReplacement/appendTail 支持 StringBuilder），输出完全一致。
                StringBuilder sb = new StringBuilder();
                boolean changed = false;
                while (m.find()) {
                    String repl = "err".equals(m.group(1)) ? logger.name + ".error(" : logger.name + ".info(";
                    if (log01Before == null) log01Before = cur.trim();
                    if (log01After == null) log01After = repl;
                    m.appendReplacement(sb, Matcher.quoteReplacement(repl));
                    changed = true;
                    log01Count++;
                }
                m.appendTail(sb);
                if (changed) {
                    cur = sb.toString();
                    notes.add("LOG-01 System.out/err → 改为 " + logger.name + " 日志");
                    log01Hit = true;
                }
            }

            if (skills.contains("LOG-02") && logger != null) {
                Matcher m = P_LOG02.matcher(cur);
                // add by ydlixd 20261208 原问题：同上一处，局部缓冲用 StringBuffer；现改为：StringBuilder（输出等价）。
                StringBuilder sb = new StringBuilder();
                boolean changed = false;
                while (m.find()) {
                    String var = m.group(1);
                    if ("log".equals(var) || logger.name.equals(var)) continue;
                    if (log02Before == null) log02Before = cur.trim();
                    String repl = logger.name + ".error(\"异常堆栈\", " + var + ")";
                    if (log02After == null) log02After = repl;
                    m.appendReplacement(sb, Matcher.quoteReplacement(repl));
                    changed = true;
                    log02Count++;
                }
                m.appendTail(sb);
                if (changed) {
                    cur = sb.toString();
                    notes.add("LOG-02 printStackTrace() → 改为 " + logger.name + ".error");
                    log02Hit = true;
                }
            }

            if (skills.contains("TX-01") && relPath.endsWith(".java")) {
                Matcher m = P_TX01.matcher(cur);
                if (m.matches()) {
                    if (tx01Before == null) tx01Before = cur.trim();
                    cur = m.group(1) + "@Transactional(rollbackFor = Exception.class)";
                    if (tx01After == null) tx01After = cur.trim();
                    notes.add("TX-01 @Transactional → 补充 rollbackFor = Exception.class");
                    tx01Hit = true;
                    tx01Count++;
                }
            }

            if (skills.contains("QA-04") && relPath.endsWith(".java")) {
                String replaced = cur;
                Matcher md = P_STRINGBUFFER_DECL.matcher(replaced);
                if (md.find()) {
                    if (sbBefore == null) sbBefore = cur.trim();
                    replaced = md.replaceAll("StringBuilder $1 =");
                }
                Matcher mn = P_STRINGBUFFER_NEW.matcher(replaced);
                if (mn.find()) {
                    if (sbBefore == null) sbBefore = cur.trim();
                    replaced = mn.replaceAll("new StringBuilder(");
                }
                if (!replaced.equals(cur)) {
                    cur = replaced;
                    if (sbAfter == null) sbAfter = cur.trim();
                    notes.add("QA-04 StringBuffer → StringBuilder");
                    sbHit = true;
                    sbCount++;
                }
            }

            if (skills.contains("SEC-03") && (relPath.endsWith(".xml") || relPath.endsWith(".java"))) {
                Matcher m = P_DOLLAR.matcher(cur);
                // add by ydlixd 20261208 原问题：局部缓冲用 StringBuffer（QA-04）；现改为：StringBuilder（输出等价）。
                StringBuilder sb = new StringBuilder();
                boolean changed = false;
                while (m.find()) {
                    if (dollarBefore == null) dollarBefore = cur.trim();
                    String repl = "#{ " + m.group(1) + " }";
                    if (dollarAfter == null) dollarAfter = repl;
                    m.appendReplacement(sb, Matcher.quoteReplacement(repl));
                    changed = true;
                    dollarCount++;
                }
                m.appendTail(sb);
                if (changed) {
                    cur = sb.toString();
                    notes.add("SEC-03 MyBatis 占位符 → 参数化 #{}");
                    dollarHit = true;
                }
            }

            if (skills.contains("FE-QA-02") && relPath.matches("(?i).*\\.(js|jsx|ts|tsx|vue)$")
                    && P_FE_DEBUG.matcher(cur).matches()) {
                if (feDebugBefore == null) feDebugBefore = cur.trim();
                String indent = cur.substring(0, cur.length() - cur.trim().length());
                out.add(indent + stamp(relPath, op, date, List.of("FE-QA-02 调试代码残留 → 已删除调试语句")));
                feDebugHit = true;
                feDebugCount++;
                continue;
            }

            if (!notes.isEmpty()) {
                out.add(indentOfLine(line) + stamp(relPath, op, date, notes));
                needLogger = needLogger || (logger != null && !logger.inject);
            }
            out.add(cur);
        }
        text = String.join("\n", out);

        if (log01Hit) r.applied.add(new Applied("LOG-01", "LOG-01", "System.out / System.err 输出",
                "已将 " + log01Count + " 处控制台输出改为 " + logger.name + " 日志（每个修复点附注释）", log01Before, log01After));
        if (log02Hit) r.applied.add(new Applied("LOG-02", "LOG-02", "printStackTrace 直接打印",
                "已将 " + log02Count + " 处 printStackTrace 改为 " + logger.name + ".error（每个修复点附注释）", log02Before, log02After));
        if (tx01Hit) r.applied.add(new Applied("TX-01", "TX-01", "@Transactional 未声明 rollbackFor",
                "已为 " + tx01Count + " 处 @Transactional 补充 rollbackFor = Exception.class", tx01Before, tx01After));
        if (sbHit) r.applied.add(new Applied("QA-04", "QA-04", "局部变量使用 StringBuffer",
                "已把 " + sbCount + " 处局部 StringBuffer 替换为 StringBuilder", sbBefore, sbAfter));
        if (dollarHit) r.applied.add(new Applied("SEC-03", "SEC-03", "MyBatis ${} 占位符拼接",
                "已将 " + dollarCount + " 处 ${} 改为 #{}（若原用于表名/排序等动态片段，请在复核时确认）", dollarBefore, dollarAfter));
        if (feDebugHit) r.applied.add(new Applied("FE-QA-02", "FE-QA-02", "调试代码残留",
                "已删除 " + feDebugCount + " 处 console/debugger 调试语句（原位置保留修复注释）", feDebugBefore, "（已替换为修复注释）"));

        // 统一格式：行尾空白、文件末尾换行
        String formatted = text.replaceAll("[ \t]+\n", "\n");
        if (!formatted.endsWith("\n")) formatted = formatted + "\n";
        if (!formatted.equals(text)) {
            text = formatted;
            if (r.changed()) {
                r.applied.add(new Applied("FORMAT", "FORMAT", "格式规范",
                        "已清理行尾空白并补齐文件末尾换行", "（行尾含空白/缺少末尾换行）", "（已规范化）"));
            }
        }

        // 按需注入 Logger（注释同样带操作人与日期）
        if (needLogger && logger != null && logger.inject) {
            String injected = injectLogger(text, logger, relPath, op, date);
            if (injected != null) {
                text = injected;
                r.applied.add(new Applied("LOGGER", "LOGGER", "日志框架",
                        "已注入 SLF4J Logger 字段与 import（" + logger.name + "，add by " + op + " 日期：" + date + "）",
                        "（无 Logger）", logger.fieldLine));
            } else {
                r.skipped.add("Logger 注入失败，已回退该文件修复");
                return new Result(content);
            }
        }

        Result result = new Result(text);
        result.applied.addAll(r.applied);
        result.skipped.addAll(r.skipped);
        return result;
    }

    /** 生成修复点注释：写明规则、改动、操作人与日期。 */
    private static String stamp(String relPath, String operator, String dateLabel, List<String> notes) {
        String text = "码盾（CodeGuard）自动修复：" + String.join("；", notes)
                + "（add by " + operator + " 日期：" + dateLabel + "）";
        if (relPath.endsWith(".xml")) return "<!-- " + text + " -->";
        return "// " + text;
    }

    private static String safe(String s) {
        return s == null || s.isBlank() ? "system" : s.replaceAll("[\\r\\n\\t]", " ").trim();
    }

    // ------------------------------------------------------------------
    // Logger 处理
    // ------------------------------------------------------------------

    private static final class LoggerCtx {
        final String name;
        final boolean inject;
        final String fieldLine;
        LoggerCtx(String name, boolean inject, String fieldLine) {
            this.name = name; this.inject = inject; this.fieldLine = fieldLine;
        }
    }

    private static LoggerCtx resolveLogger(String text) {
        Matcher m = Pattern.compile("\\bLogger\\s+([A-Za-z_]\\w*)\\s*[=;]").matcher(text);
        if (m.find()) return new LoggerCtx(m.group(1), false, null);
        if (text.contains("@Slf4j")) return new LoggerCtx("log", false, null);
        Matcher c = Pattern.compile("(?m)^(?:\\uFEFF)?(?:public\\s+|final\\s+|abstract\\s+)*(?:class|record|enum)\\s+([A-Za-z_]\\w*)")
                .matcher(text);
        if (!c.find()) return null;                       // 接口/非类文件不做注入
        String cls = c.group(1);
        String field = "    private static final Logger log = LoggerFactory.getLogger(" + cls + ".class);";
        return new LoggerCtx("log", true, field);
    }

    /** 注入 Logger 字段与 import；失败返回 null（调用方回退）。 */
    private static String injectLogger(String text, LoggerCtx ctx, String relPath, String operator, String date) {
        try {
            // add by ydlixd 20261210 命名规范：原名 t 改为 patchedText（YY-NAME-02）
            String patchedText = text;
            boolean hasLoggerImport = patchedText.contains("import org.slf4j.Logger;");
            boolean hasFactoryImport = patchedText.contains("import org.slf4j.LoggerFactory;");
            if (!hasLoggerImport || !hasFactoryImport) {
                StringBuilder add = new StringBuilder();
                if (!hasLoggerImport) add.append("import org.slf4j.Logger;\n");
                if (!hasFactoryImport) add.append("import org.slf4j.LoggerFactory;\n");
                int at = -1;
                int lastImport = patchedText.lastIndexOf("\nimport ");
                if (lastImport >= 0) {
                    int eol = patchedText.indexOf('\n', lastImport + 1);
                    at = eol >= 0 ? eol + 1 : patchedText.length();
                } else {
                    int pkg = patchedText.indexOf("package ");
                    if (pkg >= 0) {
                        int semi = patchedText.indexOf(';', pkg);
                        if (semi >= 0) at = semi + 1;
                    }
                }
                if (at >= 0) patchedText = patchedText.substring(0, at) + "\n" + add + patchedText.substring(at);
                else patchedText = add + "\n" + patchedText;
            }
            Matcher c = Pattern
                    .compile("(?m)^(?:\\uFEFF)?(?:public\\s+|final\\s+|abstract\\s+)*(?:class|record|enum)\\s+[A-Za-z_]\\w*[^\\n{]*\\{")
                    .matcher(patchedText);
            if (!c.find()) return null;
            int insertAt = c.end();
            String note = stamp(relPath, operator, date, List.of("日志框架 → 注入 SLF4J Logger"));
            return patchedText.substring(0, insertAt) + "\n" + note + "\n" + ctx.fieldLine + "\n" + patchedText.substring(insertAt);
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------------
    // 工具
    // ------------------------------------------------------------------

    private static String lastIdentifier(String s) {
        Matcher m = Pattern.compile("([A-Za-z_]\\w*)\\s*$").matcher(s.trim());
        return m.find() ? m.group(1) : null;
    }

    private static String indentOf(String text, int pos) {
        int lineStart = text.lastIndexOf('\n', Math.max(0, pos - 1)) + 1;
        StringBuilder sb = new StringBuilder();
        for (int i = lineStart; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == ' ' || ch == '\t') sb.append(ch); else break;
        }
        return sb.toString();
    }

    private static String indentOfLine(String line) {
        // add by ydlixd 20261210 命名规范：原名 i 改为 indentEnd（YY-NAME-02）
        int indentEnd = 0;
        while (indentEnd < line.length() && (line.charAt(indentEnd) == ' ' || line.charAt(indentEnd) == '\t')) indentEnd++;
        return line.substring(0, indentEnd);
    }

    // ------------------------------------------------------------------
    // Unified diff
    // ------------------------------------------------------------------

    /** 生成 unified diff（3 行上下文）；文件过大时只返回摘要。 */
    public static String unifiedDiff(String relPath, String before, String after) {
        if (before == null) before = "";
        if (after == null) after = "";
        if (before.equals(after)) return "";
        if (before.length() + after.length() > 2_000_000) {
            return "--- " + relPath + "\n+++ " + relPath + "\n（文件较大，仅记录已修改；请在下方查看变更摘要）";
        }
        String[] a = before.split("\n", -1);
        String[] b = after.split("\n", -1);
        List<String> out = new ArrayList<>();
        out.add("--- a/" + relPath);
        out.add("+++ b/" + relPath);
        // add by ydlixd 20261210 命名规范：原名 n/m 改为 beforeCount/afterCount、i/j 改为 beforeIdx/afterIdx（YY-NAME-02）
        int beforeCount = a.length, afterCount = b.length;
        int[][] dp = new int[beforeCount + 1][afterCount + 1];
        for (int i = beforeCount - 1; i >= 0; i--) {
            for (int j = afterCount - 1; j >= 0; j--) {
                dp[i][j] = a[i].equals(b[j]) ? dp[i + 1][j + 1] + 1 : Math.max(dp[i + 1][j], dp[i][j + 1]);
            }
        }
        List<String> ops = new ArrayList<>();
        int beforeIdx = 0, afterIdx = 0;
        while (beforeIdx < beforeCount && afterIdx < afterCount) {
            if (a[beforeIdx].equals(b[afterIdx])) { ops.add(" " + a[beforeIdx]); beforeIdx++; afterIdx++; }
            else if (dp[beforeIdx + 1][afterIdx] >= dp[beforeIdx][afterIdx + 1]) { ops.add("-" + a[beforeIdx]); beforeIdx++; }
            else { ops.add("+" + b[afterIdx]); afterIdx++; }
        }
        while (beforeIdx < beforeCount) { ops.add("-" + a[beforeIdx]); beforeIdx++; }
        while (afterIdx < afterCount) { ops.add("+" + b[afterIdx]); afterIdx++; }
        int last = ops.size();
        boolean[] keep = new boolean[last];
        for (int k = 0; k < last; k++) {
            if (!ops.get(k).startsWith(" ")) {
                for (int d = Math.max(0, k - 3); d <= Math.min(last - 1, k + 3); d++) keep[d] = true;
            }
        }
        boolean skipping = false;
        for (int k = 0; k < last; k++) {
            if (keep[k]) { out.add(ops.get(k)); skipping = false; }
            else if (!skipping) { out.add("…"); skipping = true; }
        }
        StringBuilder sb = new StringBuilder();
        for (String line : out) sb.append(line).append('\n');
        return sb.toString();
    }
}
