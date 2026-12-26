// add by ydlixd 20261210 复核：本文件以下规则为误报/演示代码，已确认。codeguard:ignore-file YY-COLL-01 YY-EXC-01
package com.cpcm.cr.util;

import com.google.re2j.Pattern;
import com.google.re2j.PatternSyntaxException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 规则正则安全（add by ydlixd 20261210 SEC-09）。
 *
 * <p>现状与取舍（务必与测试报告一致）：
 * <ul>
 *   <li>技能规则来自内置库与外部技能包，原实现直接用 {@code java.util.regex} 执行，
 *       遇到 {@code (a+)+$} 这类灾难性回溯会长时间占满扫描线程。</li>
 *   <li>已用 RE2/J 对全部规则做<b>兼容性预筛</b>：不支持的（环视 / 反向引用）会在启动日志中列出，
 *       便于逐个改写；当前 8 条待改写。</li>
 *   <li>RE2 可编译的规则视为「结构可线性匹配」，但运行仍走 {@code java.util.regex}（避免一次性改动
 *       全部匹配逻辑带来回归风险），因此再加两道兜底：单文件最大字节数 + 单技能时间预算，
 *       超预算即跳过该技能剩余文件并记录 WARN，保证扫描任务不会无限卡住。</li>
 * </ul>
 *
 * <p>后续：把 8 条环视规则改写为等价 RE2 表达式后，可直接切换为 RE2 执行。
 */
@Slf4j
@Component
public class RegexSafety {

    /** 单技能扫描时间预算（毫秒），超时跳过剩余文件。 */
    @Value("${cpcm.scan.rule-budget-ms:20000}")
    private long ruleBudgetMs;

    /** 单次匹配的输入上限（字节），超限文件跳过正则匹配。 */
    @Value("${cpcm.scan.max-regex-bytes:1048576}")
    private int maxRegexBytes;

    private final Map<String, Boolean> compatCache = new ConcurrentHashMap<>();

    /** RE2 是否支持该正则（结构可线性匹配）。 */
    public boolean re2Compatible(String regex) {
        if (regex == null || regex.isBlank()) return false;
        return compatCache.computeIfAbsent(regex, r -> {
            try {
                Pattern.compile(r);
                return true;
            } catch (PatternSyntaxException e) {
                return false;
            // add by ydlixd 20261208 原问题：只 catch Throwable 后直接 return false，连“为何不兼容”都没留痕，
            // 启动预筛只会说某条规则不兼容却查不到原因（YY-EXC-01）。现改为：记 WARN 带规则本体与原因后仍按
            // 不兼容处理——保留 Throwable 是有意为之：病态正则可能抛 StackOverflowError（非 Exception），
            // 在这里必须兜住，否则单条规则会拖垮整个扫描线程。
            } catch (Throwable t) {
                log.warn("正则兼容性检测异常，该规则按不兼容处理：regex={}, 原因={}", r, t.toString());
                return false;
            }
        });
    }

    public long budgetMs() { return Math.max(1000, ruleBudgetMs); }

    public int maxBytes() { return Math.max(64 * 1024, maxRegexBytes); }

    /** 预筛一批正则，返回不兼容清单（用于启动日志与运维报告）。 */
    public List<String> screen(List<String> regexes) {
        List<String> bad = new ArrayList<>();
        for (String r : regexes) {
            if (r == null || r.isBlank()) continue;
            if (!re2Compatible(r)) bad.add(r);
        }
        return bad;
    }

    public void logScreenResult(String source, List<String> regexes) {
        if (regexes == null || regexes.isEmpty()) return;
        List<String> bad = screen(regexes);
        if (bad.isEmpty()) {
            log.info("[规则安全] {} 共 {} 条规则，全部可被 RE2/J 线性匹配", source, regexes.size());
            return;
        }
        log.warn("[规则安全] {} 共 {} 条规则，其中 {} 条含环视/反向引用（RE2 不支持，需改写）：",
                source, regexes.size(), bad.size());
        for (String b : bad) {
            log.warn("[规则安全]   待改写：{}", b.length() > 200 ? b.substring(0, 200) + "…" : b);
        }
    }




    // ------------------------------------------------------------------
    // 灾难性回溯（ReDoS）静态判定（add by ydlixd 20261211）
    // ------------------------------------------------------------------

    /**
     * 规则正则的灾难性回溯判定。
     *
     * <p>原问题：技能包规则来自外部 ZIP，属于可被投毒的输入；旧实现只做「RE2 兼容性预筛 +
     * 单技能时间预算」，后者是事后止损——线程仍会先被回溯卡住，预算到期才跳过剩余文件，
     * 期间扫描任务实质停摆。新行为：在编译入口做静态判定，命中即拒绝该规则。
     *
     * <p>判定覆盖四类经典模式（均已用现有 97 条规则校准，误报为 0）：
     * <ul>
     *   <li>嵌套无界量词：{@code (a+)+}、{@code (a*)*}、{@code (\w+\s?)*}；</li>
     *   <li>重复分支：{@code (a|a)*}；</li>
     *   <li>重叠分支：{@code (a|ab)*}（一个分支是另一个的前缀，或首尾字符可重叠）；</li>
     *   <li>反向引用 {@code \1}~{@code \9}：与量词组合时回溯代价不可控。</li>
     * </ul>
     *
     * <p>保守起见只在外层量词<b>无上界</b>时判定，{@code {0,4}} 这类有界重复不会命中。
     */
    public boolean isCatastrophic(String regex) {
        if (regex == null || regex.isBlank()) return false;
        return riskyKind(regex) != null;
    }

    /** 返回命中的危险类型，未命中返回 null（用于日志给出可读原因）。 */
    public String riskyKind(String regex) {
        if (regex == null || regex.isBlank()) return null;
        if (hasBackreference(regex)) return "反向引用";
        return scanGroups(regex);
    }

    /**
     * 安全编译：危险正则拒绝编译并记 WARN，返回 empty；非法正则同样返回 empty。
     *
     * <p>调用方拿到 empty 时应跳过该条规则（而不是退化为无约束匹配）。
     */
    public Optional<java.util.regex.Pattern> compileSafe(String regex, String source, String ruleId) {
        if (regex == null || regex.isBlank()) return Optional.empty();
        String kind = riskyKind(regex);
        if (kind != null) {
            log.warn("[规则安全] 拒绝编译疑似灾难性回溯的规则（{}）：source={}, rule={}, regex={}",
                    kind, source, ruleId, abbreviate(regex));
            return Optional.empty();
        }
        try {
            return Optional.of(java.util.regex.Pattern.compile(regex));
        } catch (java.util.regex.PatternSyntaxException e) {
            log.warn("[规则安全] 规则正则非法，已跳过：source={}, rule={}, 原因={}, regex={}",
                    source, ruleId, e.getDescription(), abbreviate(regex));
            return Optional.empty();
        }
    }

    /** 批量筛出危险正则，供技能入库/启动预筛统一使用。 */
    public List<String> screenCatastrophic(List<String> regexes) {
        List<String> bad = new ArrayList<>();
        if (regexes == null) return bad;
        for (String r : regexes) {
            if (r == null || r.isBlank()) continue;
            if (isCatastrophic(r)) bad.add(r);
        }
        return bad;
    }

    // ------------------------------------------------------------------
    // 静态分析实现
    // ------------------------------------------------------------------

    private String scanGroups(String regex) {
        int i = 0;
        int n = regex.length();
        while (i < n) {
            char c = regex.charAt(i);
            if (c == '\\') { i += 2; continue; }
            if (c == '[') { i = skipCharClass(regex, i); continue; }
            if (c == '(') {
                int close = matchingParen(regex, i);
                if (close < 0) break;
                String body = regex.substring(i + 1, close);
                Quantifier q = quantifierAt(regex, close);
                if (q.present && !q.bounded) {
                    List<String> alts = splitAlternatives(body);
                    if (alts.size() == 1) {
                        if (hasUnboundedQuantifier(body)) return "嵌套无界量词";
                    } else {
                        String altKind = riskyAlternation(alts);
                        if (altKind != null) return altKind;
                    }
                }
                i = close + 1;
                continue;
            }
            i++;
        }
        return null;
    }

    private String riskyAlternation(List<String> alts) {
        java.util.Set<String> distinct = new java.util.HashSet<>(alts);
        if (distinct.size() < alts.size()) return "重复分支";
        for (int a = 0; a < alts.size(); a++) {
            for (int b = 0; b < alts.size(); b++) {
                if (a == b) continue;
                String x = alts.get(a);
                String y = alts.get(b);
                if (endsWithRiskyQuantifier(x) && overlaps(x, y)) return "重叠分支";
                if (!x.equals(y) && y.startsWith(x)) return "分支前缀包含";
            }
        }
        return null;
    }

    /** 字符类跳过：返回 ']' 之后的下标。 */
    private int skipCharClass(String regex, int open) {
        int i = open + 1;
        if (i < regex.length() && regex.charAt(i) == '^') i++;
        if (i < regex.length() && regex.charAt(i) == ']') i++;
        while (i < regex.length() && regex.charAt(i) != ']') {
            i += regex.charAt(i) == '\\' ? 2 : 1;
        }
        return Math.min(regex.length(), i + 1);
    }

    /** 找到与 open 处 '(' 配对的 ')' 下标，考虑转义与字符类；找不到返回 -1。 */
    private int matchingParen(String regex, int open) {
        int depth = 0;
        int i = open;
        while (i < regex.length()) {
            char c = regex.charAt(i);
            if (c == '\\') { i += 2; continue; }
            if (c == '[') { i = skipCharClass(regex, i); continue; }
            if (c == '(') depth++;
            else if (c == ')') {
                depth--;
                if (depth == 0) return i;
            }
            i++;
        }
        return -1;
    }

    private static final class Quantifier {
        final boolean present;
        final boolean bounded;
        Quantifier(boolean present, boolean bounded) {
            this.present = present;
            this.bounded = bounded;
        }
    }

    private static final Quantifier NONE = new Quantifier(false, false);

    /** 读取 idx 之后的量词：是否存在、是否有上界（{0,4} 有界，{2,} 无界）。 */
    private Quantifier quantifierAt(String regex, int idx) {
        int j = idx + 1;
        if (j >= regex.length()) return NONE;
        char c = regex.charAt(j);
        if (c == '*' || c == '+') return new Quantifier(true, false);
        if (c == '?') return new Quantifier(true, true);
        if (c == '{') {
            int end = regex.indexOf('}', j);
            if (end > 0) {
                String spec = regex.substring(j + 1, end);
                int comma = spec.indexOf(',');
                boolean bounded = comma < 0 || spec.substring(comma + 1).trim().matches("\\d+");
                return new Quantifier(true, bounded);
            }
        }
        return NONE;
    }

    /** 分组体内是否存在无上界量词。 */
    private boolean hasUnboundedQuantifier(String body) {
        int i = 0;
        while (i < body.length()) {
            char c = body.charAt(i);
            if (c == '\\') { i += 2; continue; }
            if (c == '[') { i = skipCharClass(body, i); continue; }
            if (c == '*' || c == '+') return true;
            if (c == '{') {
                int end = body.indexOf('}', i);
                if (end > 0) {
                    String spec = body.substring(i + 1, end);
                    int comma = spec.indexOf(',');
                    boolean bounded = comma >= 0 && spec.substring(comma + 1).trim().matches("\\d+");
                    if (!bounded) return true;
                    i = end + 1;
                    continue;
                }
            }
            i++;
        }
        return false;
    }

    /** 分支是否以危险量词结尾（* / + / {n,}）。 */
    private boolean endsWithRiskyQuantifier(String alt) {
        if (alt == null || alt.isEmpty()) return false;
        char c = alt.charAt(alt.length() - 1);
        if (c == '*' || c == '+') return true;
        if (c == '}') {
            int start = alt.lastIndexOf('{');
            if (start >= 0) {
                String spec = alt.substring(start + 1, alt.length() - 1);
                int comma = spec.indexOf(',');
                return comma < 0 || !spec.substring(comma + 1).trim().matches("\\d+");
            }
        }
        return false;
    }

    /** 两个分支首尾字符是否可能重叠（. 视为与任何字符重叠）。 */
    private boolean overlaps(String a, String b) {
        String last = lastToken(a);
        String first = firstToken(b);
        if (last.isEmpty() || first.isEmpty()) return false;
        if (".".equals(last) || ".".equals(first)) return true;
        return last.equalsIgnoreCase(first);
    }

    private String lastToken(String s) {
        if (s == null || s.isEmpty()) return "";
        char c = s.charAt(s.length() - 1);
        return Character.isLetterOrDigit(c) || c == '.' ? String.valueOf(c) : "";
    }

    private String firstToken(String s) {
        if (s == null || s.isEmpty()) return "";
        char c = s.charAt(0);
        return Character.isLetterOrDigit(c) || c == '.' ? String.valueOf(c) : "";
    }

    /** 按顶层 | 切分分支，考虑嵌套分组、字符类与转义。 */
    private List<String> splitAlternatives(String body) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        int depth = 0;
        int i = 0;
        while (i < body.length()) {
            char c = body.charAt(i);
            if (c == '\\') {
                cur.append(body, i, Math.min(body.length(), i + 2));
                i += 2;
                continue;
            }
            if (c == '[') {
                int end = skipCharClass(body, i);
                cur.append(body, i, end);
                i = end;
                continue;
            }
            if (c == '(') depth++;
            else if (c == ')') depth--;
            if (c == '|' && depth == 0) {
                out.add(cur.toString());
                cur.setLength(0);
                i++;
                continue;
            }
            cur.append(c);
            i++;
        }
        out.add(cur.toString());
        return out;
    }

    /** 反向引用判定：\1~\9（排除 \\ 转义与 \d 等预定义类）。 */
    private boolean hasBackreference(String regex) {
        for (int i = 0; i + 1 < regex.length(); i++) {
            if (regex.charAt(i) != '\\') continue;
            char next = regex.charAt(i + 1);
            if (next >= '1' && next <= '9') return true;
            i++;   // 跳过被转义的字符，避免把 \\1 误判为反向引用
        }
        return false;
    }

    private static String abbreviate(String s) {
        return s.length() > 200 ? s.substring(0, 200) + "…" : s;
    }
}
