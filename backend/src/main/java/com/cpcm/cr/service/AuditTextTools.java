package com.cpcm.cr.service;

import com.cpcm.cr.entity.Finding;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 审计修复的文本处理工具（add by ydlixd 20261211）。
 *
 * <p><b>原问题</b>：{@code AuditService} 已到 1400 余行，其中「行号定位、上下文窗口、
 * 唯一匹配、注释插入、代码块提取、路径规范化」这些纯文本逻辑混在审计编排里，
 * 既无法单测，改动时也容易误伤模型调用与推送链路。
 *
 * <p><b>新行为</b>：抽成无状态工具类，行为完全不变。所有方法都是纯函数，
 * 不依赖 Spring 容器与数据库，可直接单测。
 */
public final class AuditTextTools {

    /** 证据文本里的行号形如「路径:123 代码片段」。 */
    private static final Pattern EVIDENCE_LINE = Pattern.compile(":(\\d{1,7})(?=\\s|$)");

    /** 模型回复里的 ``` 代码块（可带语言标记）。 */
    private static final Pattern CODE_BLOCK =
            Pattern.compile("```[a-zA-Z0-9_+\\-]*[ \\t]*\\r?\\n(.*?)```", Pattern.DOTALL);

    /** 片段搜索时单次拼接的最大行数，防止超长文件把窗口撑爆。 */
    private static final int MAX_WINDOW_LINES = 400;

    /** 归一化后长度差超过该值时提前放弃，避免无谓的二次归一化。 */
    private static final int NORMALIZE_SLACK = 64;

    private AuditTextTools() { }

    /**
     * 问题的真实位置行。
     *
     * <p>技能级命中入库时 {@code line_no} 常记为 1，真正的行号在证据文本里
     * （形如 {@code 路径:123 代码片段}）。片段修复必须按真实行号取窗口，
     * 否则大文件会取到文件开头，模型根本看不到问题代码。
     */
    public static int locationLine(Finding f) {
        if (f == null) return 1;
        String ev = f.getEvidence();
        if (ev != null && !ev.isBlank()) {
            Matcher m = EVIDENCE_LINE.matcher(ev);
            if (m.find()) {
                try {
                    int line = Integer.parseInt(m.group(1));
                    if (line > 0) return line;
                } catch (NumberFormatException ignored) {
                    // 解析失败不影响主流程：下面退回 Finding.lineNo
                }
            }
        }
        return f.getLineNo() == null || f.getLineNo() <= 0 ? 1 : f.getLineNo();
    }

    /** 取问题行前后若干行的上下文窗口。 */
    public static String windowOf(String content, int line, int ctxLines) {
        if (content == null) return "";
        String[] lines = content.split("\n", -1);
        if (lines.length == 0) return "";
        int center = Math.max(0, Math.min(lines.length - 1, line - 1));
        int from = Math.max(0, center - ctxLines);
        int to = Math.min(lines.length, center + ctxLines + 1);
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < to; i++) sb.append(lines[i]).append('\n');
        return sb.toString();
    }

    /**
     * 原文唯一命中位置：先精确匹配，再退化为「去行尾空白 + 统一换行」匹配；多处命中返回 -1。
     *
     * <p>返回 -1 表示「无法唯一定位」，调用方应放弃该处替换而不是猜一个位置。
     */
    public static int indexOfUnique(String content, String needle) {
        if (content == null || needle == null || needle.isEmpty()) return -1;
        int first = content.indexOf(needle);
        if (first >= 0 && content.indexOf(needle, first + 1) < 0) return first;

        String normalizedNeedle = normalizeText(needle);
        if (normalizedNeedle.isBlank()) return -1;

        String[] lines = content.split("\n", -1);
        int hit = -1;
        int hitCount = 0;
        for (int i = 0; i < lines.length; i++) {
            StringBuilder sb = new StringBuilder();
            for (int j = i; j < Math.min(lines.length, i + MAX_WINDOW_LINES); j++) {
                sb.append(lines[j]).append('\n');
                String candidate = sb.toString();
                if (normalizeText(candidate).equals(normalizedNeedle)) {
                    int offset = 0;
                    for (int k = 0; k < i; k++) offset += lines[k].length() + 1;
                    hit = offset;
                    hitCount++;
                    break;
                }
                if (candidate.length() > normalizedNeedle.length() + NORMALIZE_SLACK) break;
            }
        }
        return hitCount == 1 ? hit : -1;
    }

    /** 归一化：统一换行、去掉行首尾空白与行尾制表/空格。 */
    public static String normalizeText(String s) {
        if (s == null) return "";
        String[] lines = s.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
        StringBuilder sb = new StringBuilder();
        for (String l : lines) sb.append(l.replaceAll("[ \\t]+$", "").trim()).append('\n');
        return sb.toString().trim();
    }

    /**
     * 从模型回复中提取代码（add by ydlixd 20261211，行为与 AuditService 原实现一致）。
     *
     * <p>优先取第一个 ``` 代码块的内容；回复本身以 ``` 开头时去掉围栏；
     * 其余情况按「整段回复即源码」处理。空白回复返回 {@code null}。
     */
    public static String extractCode(String reply) {
        if (reply == null) return null;
        Matcher m = CODE_BLOCK.matcher(reply);
        if (m.find()) return m.group(1);
        String t = reply.trim();
        if (t.startsWith("```")) {
            int nl = t.indexOf('\n');
            if (nl > 0) t = t.substring(nl + 1);
            if (t.endsWith("```")) t = t.substring(0, t.length() - 3);
            return t;
        }
        // 没有代码块时，若内容看起来是完整源码则直接使用
        return t.isBlank() ? null : t;
    }

    /**
     * 规范化问题文件路径（add by ydlixd 20261211，行为与 AuditService 原实现一致）：
     * 转成展示用相对路径、统一正斜杠、去掉前导斜杠；含 {@code ..} 的路径视为非法返回空串。
     */
    public static String normalizeRel(String path) {
        String rel = com.cpcm.cr.util.PathRules.displayPath(path == null ? "" : path)
                .replace('\\', '/').trim();
        while (rel.startsWith("/")) rel = rel.substring(1);
        if (rel.contains("..")) return "";
        return rel;
    }

    /**
     * 在首个改动位置插入修复说明注释。
     *
     * <p>注释按语言选择写法，内容包含：修复内容、规则/问题、修复人、时间、依据与复核提醒，
     * 缩进与目标行对齐。仅在改动确实存在时插入（{@code after} 与 {@code before} 相同则原样返回）。
     */
    public static String insertFixComment(String rel, String before, String after, List<Finding> fs,
                                          String operator, String fixTime, String sessionId, String model) {
        if (after == null || after.equals(before)) return after;
        String[] b = (before == null ? "" : before).split("\n", -1);
        String[] a = after.split("\n", -1);
        int firstDiff = -1;
        int max = Math.min(b.length, a.length);
        for (int i = 0; i < max; i++) {
            if (!b[i].equals(a[i])) {
                firstDiff = i;
                break;
            }
        }
        if (firstDiff < 0) firstDiff = Math.min(a.length, max);   // 仅在末尾追加时
        if (firstDiff < 0) return after;

        String indent = "";
        String target = firstDiff < a.length ? a[firstDiff] : "";
        for (int i = 0; i < target.length() && (target.charAt(i) == ' ' || target.charAt(i) == '\t'); i++) {
            indent += target.charAt(i);
        }

        String style = commentStyle(rel);
        String title = fs == null || fs.isEmpty() ? "按审计方案修复" : s(fs.get(0).getTitle());
        StringBuilder rule = new StringBuilder();
        if (fs != null) {
            for (Finding f : fs) {
                String r = s(f.getRuleId()).isBlank() ? s(f.getSkillId()) : s(f.getRuleId());
                if (r.isBlank() || rule.indexOf(r) >= 0) continue;
                if (rule.length() > 0) rule.append('、');
                rule.append(r);
            }
        }
        String basis = fs == null || fs.isEmpty() ? ""
                : cut(s(fs.get(0).getRemediation()).replaceAll("\\s+", " "), 120);

        List<String> lines = new ArrayList<>();
        lines.add("码盾（CodeGuard）修复点：" + cut(title == null ? "" : title.replaceAll("\\s+", " "), 120));
        lines.add("修复人：" + operator + "　修复时间：" + fixTime + "　模型：" + (model == null ? "—" : model));
        lines.add("修复依据：审计会话 " + sessionId + (rule.length() > 0 ? "　规则：" + rule : "")
                + (basis.isBlank() ? "" : "　建议：" + basis));
        lines.add("复核提示：改动处于暂存待审状态，合并入源码前请人工确认并执行回归验证");

        StringBuilder block = new StringBuilder();
        for (String line : lines) {
            switch (style) {
                case "xml" -> block.append(indent).append("<!-- ").append(line).append(" -->\n");
                case "hash" -> block.append(indent).append("# ").append(line).append('\n');
                case "sql" -> block.append(indent).append("-- ").append(line).append('\n');
                default -> block.append(indent).append("// ").append(line).append('\n');
            }
        }

        StringBuilder out = new StringBuilder();
        for (int i = 0; i < a.length; i++) {
            if (i == firstDiff) out.append(block);
            out.append(a[i]);
            if (i < a.length - 1) out.append('\n');
        }
        // 仅在文件末尾追加时，插到末尾（上面循环不会命中 firstDiff）
        if (firstDiff >= a.length) {
            if (out.length() > 0 && out.charAt(out.length() - 1) != '\n') out.append('\n');
            out.append(block);
        }
        return out.toString();
    }

    /** 按文件类型选择注释写法（与 AuditService 原实现逐字一致，避免注释样式漂移）。 */
    static String commentStyle(String rel) {
        String p = rel == null ? "" : rel.toLowerCase(java.util.Locale.ROOT);
        if (p.endsWith(".xml") || p.endsWith(".html") || p.endsWith(".htm") || p.endsWith(".jsp")
                || p.endsWith(".vue") || p.endsWith(".ftl") || p.endsWith(".wxml") || p.endsWith(".xsl")) {
            return "xml";
        }
        if (p.endsWith(".py") || p.endsWith(".sh") || p.endsWith(".bash") || p.endsWith(".rb")
                || p.endsWith(".yml") || p.endsWith(".yaml") || p.endsWith(".properties")
                || p.endsWith(".conf") || p.endsWith(".ini") || p.endsWith(".toml")) {
            return "hash";
        }
        if (p.endsWith(".sql")) return "sql";
        return "slash";
    }

    private static String s(String v) {
        return v == null ? "" : v;
    }

    private static String cut(String v, int n) {
        if (v == null) return "";
        return v.length() <= n ? v : v.substring(0, n);
    }
}
