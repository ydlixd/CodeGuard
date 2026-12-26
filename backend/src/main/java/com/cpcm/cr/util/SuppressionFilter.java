package com.cpcm.cr.util;

import com.cpcm.cr.entity.Finding;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 行内豁免标记过滤（add by ydlixd 20261211）。
 *
 * <p><b>原问题</b>：抑制逻辑内嵌在 {@code ScanService} 里，只返回过滤后的命中，
 * 被豁免了什么、豁免了谁批准的，日志里只有一句 DEBUG 计数——豁免机制很容易变成
 * 「永久性静默盲区」，事后无法回答「这条规则为什么从来没报过」。
 *
 * <p><b>新行为</b>：抽成无状态工具类，返回「保留的命中 + 被豁免清单」。
 * 调用方（扫描主流程）负责把清单写进扫描日志，形成可追溯的审计记录。
 *
 * <p>行级豁免按<b>证据行</b>逐条比对（add by ydlixd 20261211）：技能级问题记录的
 * {@code lineNo} 是证据首行，真正命中的行都列在 {@code evidence} 里
 * （{@code 相对路径:行号 片段}，多行以换行分隔）。只比对 {@code lineNo} 会让写在
 * 命中行上的标记永远不生效；反过来「一处豁免吞掉整个文件」又会漏报其余真实命中。
 * 因此这里逐条剔除被豁免的证据行，只保留其余命中；证据里解析不出行号时
 * （missing_dir 类问题、历史数据）退回按 {@code lineNo} 判定，口径与旧实现一致。
 *
 * <p>支持的标记（写在被审代码的注释里）：
 * <pre>
 *   int x = ...;   //  codeguard:ignore SEC-04          只豁免该行的 SEC-04
 *   // codeguard:ignore-file QA-03                    豁免该文件内所有 QA-03
 *   // codeguard:ignore                               不写规则名时豁免全部规则
 * </pre>
 */
public final class SuppressionFilter {

    /** 豁免标记：{@code codeguard:ignore} / {@code codeguard:ignore-file} + 规则名列表。 */
    private static final Pattern IGNORE_MARK = Pattern.compile(
            "codeguard:ignore(-file)?\\b([^\\r\\n]*?)(?:-->|\\*/|$)", Pattern.CASE_INSENSITIVE);

    /** 标记后面的规则名（大写标识符）。 */
    private static final Pattern RULE_TOKEN = Pattern.compile("[A-Z][A-Z0-9_-]{1,40}");

    private SuppressionFilter() { }

    /** 一条被豁免的命中：文件、行号（文件级为 null）、命中的规则号。 */
    public record Suppressed(String filePath, Integer lineNo, String ruleId) { }

    /** 过滤结果：保留的命中 + 被豁免清单（顺序与命中顺序一致）。 */
    public record Result(List<Finding> kept, List<Suppressed> suppressed) { }

    /**
     * 按文件内容里的豁免标记过滤命中。
     *
     * @param found    待过滤命中（不修改原列表）
     * @param contents 命中文件的内容（只需命中文件，调用方按需读取）
     * @param root     扫描根目录，用于把文件换算成报告里的相对路径
     */
    public static Result apply(List<Finding> found, Map<File, String> contents, java.nio.file.Path root) {
        List<Finding> all = found == null ? new ArrayList<>() : found;
        if (all.isEmpty()) return new Result(all, new ArrayList<>());

        Map<String, Set<String>> fileIgnores = new HashMap<>();
        Map<String, Set<String>> lineIgnores = new HashMap<>();
        if (contents != null) {
            for (Map.Entry<File, String> e : contents.entrySet()) {
                collect(e.getKey(), e.getValue(), root, fileIgnores, lineIgnores);
            }
        }
        if (fileIgnores.isEmpty() && lineIgnores.isEmpty()) {
            return new Result(all, new ArrayList<>());
        }

        List<Finding> kept = new ArrayList<>(all.size());
        List<Suppressed> suppressed = new ArrayList<>();
        for (Finding f : all) {
            String rel = f.getFilePath();
            String rule = f.getRuleId() == null ? "" : f.getRuleId().toUpperCase(Locale.ROOT);
            Set<String> file = fileIgnores.get(rel);
            if (file != null && (file.contains("*") || file.contains(rule))) {
                suppressed.add(new Suppressed(rel, null, rule));
                continue;
            }
            List<String> rows = evidenceRows(f);
            List<Integer> exempted = new ArrayList<>();
            List<String> remain = new ArrayList<>();
            boolean anyParsed = false;
            for (String row : rows) {
                Integer line = evidenceLine(row, rel);
                if (line == null) {
                    remain.add(row);
                    continue;
                }
                anyParsed = true;
                if (isLineIgnored(lineIgnores, rel, line, rule)) {
                    exempted.add(line);
                } else {
                    remain.add(row);
                }
            }
            if (!anyParsed) {
                // 解析不出行号（missing_dir 类问题、历史数据或被改写过）时退回 lineNo，口径与旧实现一致
                if (isLineIgnored(lineIgnores, rel, f.getLineNo(), rule)) {
                    suppressed.add(new Suppressed(rel, f.getLineNo(), rule));
                } else {
                    kept.add(f);
                }
                continue;
            }
            if (exempted.isEmpty()) {
                kept.add(f);
            } else if (remain.isEmpty()) {
                suppressed.add(new Suppressed(rel, exempted.get(0), rule));
            } else {
                // 部分命中被豁免：问题保留，证据只留未被豁免的行，行号跟随第一条剩余证据；
                // 被剔除的行同样进豁免明细，审计日志才能回答「这一条为什么没报」。
                String evidence = String.join("\n", remain);
                f.setEvidence(evidence);
                f.setSnippet(evidence);
                Integer firstLine = evidenceLine(remain.get(0), rel);
                if (firstLine != null) f.setLineNo(firstLine);
                for (Integer line : exempted) suppressed.add(new Suppressed(rel, line, rule));
                kept.add(f);
            }
        }
        return new Result(kept, suppressed);
    }

    /** 证据按行拆分（空证据返回空列表）。 */
    private static List<String> evidenceRows(Finding f) {
        String evidence = f.getEvidence();
        if (evidence == null || evidence.isEmpty()) return new ArrayList<>();
        List<String> rows = new ArrayList<>();
        for (String row : evidence.split("\\R")) {
            if (!row.isEmpty()) rows.add(row);
        }
        return rows;
    }

    /** 该行是否写了针对此规则的豁免标记（不写规则名记为 *，豁免全部规则）。 */
    private static boolean isLineIgnored(Map<String, Set<String>> lineIgnores, String rel,
                                         Integer lineNo, String rule) {
        if (lineNo == null) return false;
        Set<String> line = lineIgnores.get(rel + "#" + lineNo);
        return line != null && (line.contains("*") || line.contains(rule));
    }

    /**
     * 从一条证据里解析命中行号。证据格式为 {@code 相对路径:行号 片段}；
     * 前缀不匹配（例如 missing_dir 类的「（项目根目录）:1」）时返回 null，不影响其余证据。
     */
    private static Integer evidenceLine(String row, String rel) {
        if (row == null || rel == null || rel.isEmpty()) return null;
        String prefix = rel + ":";
        if (!row.startsWith(prefix)) return null;
        int i = prefix.length();
        int start = i;
        while (i < row.length() && Character.isDigit(row.charAt(i))) i++;
        if (i == start) return null;
        try {
            return Integer.valueOf(row.substring(start, i));
        } catch (NumberFormatException e) {
            // 行号超出 int 范围时忽略该条证据
            return null;
        }
    }

    /** 解析单个文件里的豁免标记，写入「文件级」「行级」两张表。 */
    private static void collect(File file, String content, java.nio.file.Path root,
                                Map<String, Set<String>> fileIgnores,
                                Map<String, Set<String>> lineIgnores) {
        if (file == null || content == null || content.isEmpty()) return;
        if (content.toLowerCase(Locale.ROOT).indexOf("codeguard:ignore") < 0) return;
        String rel = PathRules.relPath(root, file);
        String[] lines = content.split("\\R", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (line.toLowerCase(Locale.ROOT).indexOf("codeguard:ignore") < 0) continue;
            Matcher m = IGNORE_MARK.matcher(line);
            while (m.find()) {
                boolean fileLevel = m.group(1) != null;
                Set<String> rules = new HashSet<>();
                Matcher t = RULE_TOKEN.matcher(m.group(2));
                while (t.find()) rules.add(t.group().toUpperCase(Locale.ROOT));
                if (rules.isEmpty()) rules.add("*");
                if (fileLevel) {
                    fileIgnores.computeIfAbsent(rel, k -> new HashSet<>()).addAll(rules);
                } else {
                    lineIgnores.computeIfAbsent(rel + "#" + (i + 1), k -> new HashSet<>()).addAll(rules);
                }
            }
        }
    }
}
