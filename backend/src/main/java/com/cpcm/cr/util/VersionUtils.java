package com.cpcm.cr.util;

import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 版本号比较与区间匹配（组件扫描用，纯本地计算，无外部依赖）。
 *
 * <p>支持 Maven 风格（{@code 5.3.17}、{@code 2.17.1}、{@code 2.0.0.RELEASE}、{@code 1.2.3-SNAPSHOT}）
 * 与 npm 语义化版本（{@code ^4.17.20}、{@code ~3.1.9}、{@code 4.18.2}）。
 *
 * <p>区间语法：
 * <ul>
 *   <li>{@code *} 任意版本；</li>
 *   <li>{@code [a,b)}、{@code (a,b]}、{@code [a,b]}、{@code (a,b)} 标准区间；</li>
 *   <li>{@code <a}、{@code <=a}、{@code >a}、{@code >=a}、{@code =a}；</li>
 *   <li>{@code [a,)}、{@code (,b)} 单边区间。</li>
 * </ul>
 */
// add by ydlixd 20261208 原问题：类上无日志门面，数字段解析失败时只能静默降级；现改为：补 @Slf4j（行为不变）。
@Slf4j
public final class VersionUtils {

    private VersionUtils() { }

    /** 去掉版本前缀修饰符与常见后缀，便于比较。 */
    public static String clean(String v) {
        if (v == null) return "";
        // add by ydlixd 20261210 命名规范：原名 s 改为 normalized（YY-NAME-02）
        String normalized = v.trim().toLowerCase(Locale.ROOT);
        while (normalized.startsWith("^") || normalized.startsWith("~") || normalized.startsWith(">") || normalized.startsWith("<")
                || normalized.startsWith("=") || normalized.startsWith("v") || normalized.startsWith(" ")) {
            normalized = normalized.substring(1);
        }
        // 去掉范围/通配后缀
        if (normalized.endsWith(".x") || normalized.endsWith(".*")) normalized = normalized.substring(0, normalized.length() - 2);
        int plus = normalized.indexOf('+');          // 构建元数据不参与比较
        if (plus > 0) normalized = normalized.substring(0, plus);
        return normalized.trim();
    }

    /** 版本比较：a>b 返回 1，a<b 返回 -1，相等返回 0。 */
    public static int compare(String a, String b) {
        List<Object> ta = tokens(clean(a));
        List<Object> tb = tokens(clean(b));
        // add by ydlixd 20261210 命名规范：原名 n 改为 segCount、x/y 改为 tokenA/tokenB、c 改为 diff（YY-NAME-02）
        int segCount = Math.max(ta.size(), tb.size());
        for (int i = 0; i < segCount; i++) {
            Object tokenA = i < ta.size() ? ta.get(i) : null;
            Object tokenB = i < tb.size() ? tb.get(i) : null;
            int diff = cmpToken(tokenA, tokenB);
            if (diff != 0) return diff;
        }
        return 0;
    }

    /** 判断版本是否落在给定区间表达式内。 */
    public static boolean inRange(String version, String expr) {
        if (expr == null || expr.isBlank()) return false;
        // add by ydlixd 20261210 命名规范：原名 e 改为 exprText、v 改为 versionText（YY-NAME-02）
        String exprText = expr.trim();
        if ("*".equals(exprText) || "any".equalsIgnoreCase(exprText)) return true;
        String versionText = clean(version);
        if (versionText.isEmpty()) return false;
        try {
            char first = exprText.charAt(0);
            if (first == '[' || first == '(') {
                char last = exprText.charAt(exprText.length() - 1);
                if (last != ']' && last != ')') return false;
                boolean incLow = first == '[';
                boolean incHigh = last == ']';
                String body = exprText.substring(1, exprText.length() - 1);
                int comma = body.indexOf(',');
                if (comma < 0) {                                    // [1.0] 单点
                    return compare(versionText, body.trim()) == 0;
                }
                String lo = body.substring(0, comma).trim();
                String hi = body.substring(comma + 1).trim();
                if (!lo.isEmpty()) {
                    // add by ydlixd 20261210 命名规范：原名 c 改为 cmpResult（YY-NAME-02）
                    int cmpResult = compare(versionText, lo);
                    if (cmpResult < 0 || (cmpResult == 0 && !incLow)) return false;
                }
                if (!hi.isEmpty()) {
                    // add by ydlixd 20261210 命名规范：原名 c 改为 cmpResult（YY-NAME-02）
                    int cmpResult = compare(versionText, hi);
                    if (cmpResult > 0 || (cmpResult == 0 && !incHigh)) return false;
                }
                return true;
            }
            if (exprText.startsWith("<=")) return compare(versionText, exprText.substring(2).trim()) <= 0;
            if (exprText.startsWith(">=")) return compare(versionText, exprText.substring(2).trim()) >= 0;
            if (exprText.startsWith("<")) return compare(versionText, exprText.substring(1).trim()) < 0;
            if (exprText.startsWith(">")) return compare(versionText, exprText.substring(1).trim()) > 0;
            if (exprText.startsWith("=")) return compare(versionText, exprText.substring(1).trim()) == 0;
            return compare(versionText, exprText) == 0;
        } catch (Exception ex) {
            return false;
        }
    }

    /** 区间数组，任一命中即算受影响。 */
    public static boolean inAnyRange(String version, List<String> exprs) {
        if (exprs == null || exprs.isEmpty()) return false;
        for (String e : exprs) if (inRange(version, e)) return true;
        return false;
    }

    // ------------------------------------------------------------------

    private static final List<String> QUALIFIERS = List.of(
            "alpha", "beta", "milestone", "m", "rc", "cr", "preview", "pre", "snapshot", "dev", "", "ga", "final", "release", "sp");

    private static List<Object> tokens(String v) {
        List<Object> out = new ArrayList<>();
        if (v.isEmpty()) return out;
        StringBuilder cur = new StringBuilder();
        Boolean numeric = null;
        for (int i = 0; i < v.length(); i++) {
            char ch = v.charAt(i);
            boolean sep = ch == '.' || ch == '-' || ch == '_' || ch == '+';
            if (sep) {
                flush(out, cur, numeric);
                cur.setLength(0);
                numeric = null;
                continue;
            }
            boolean digit = Character.isDigit(ch);
            if (numeric != null && numeric != digit) {
                flush(out, cur, numeric);
                cur.setLength(0);
            }
            numeric = digit;
            cur.append(ch);
        }
        flush(out, cur, numeric);
        // 去掉尾部 0，使 1.2.0 == 1.2
        while (!out.isEmpty() && out.get(out.size() - 1) instanceof Long l && l == 0L) {
            out.remove(out.size() - 1);
        }
        return out;
    }

    private static void flush(List<Object> out, StringBuilder cur, Boolean numeric) {
        if (cur.length() == 0) return;
        // add by ydlixd 20261210 命名规范：原名 s 改为 segment（YY-NAME-02）
        String segment = cur.toString();
        if (Boolean.TRUE.equals(numeric)) {
            try {
                out.add(Long.parseLong(segment));
                return;
            // add by ydlixd 20261208 原问题：纯数字段解析溢出（如超长版本号）被空 catch 吞掉，版本比较会静默退化；
            // 现改为：记 DEBUG 说明该段按字符串比较，返回值与比较语义不变。
            } catch (Exception e) {
                log.debug("版本号数字段解析失败，该段按字符串参与比较：segment={}, 原因={}", segment, e.toString());
            }
        }
        out.add(segment);
    }

    /** 逐段比较：数字按数值，字符串按限定词优先级，缺失段按 0 / 空限定词处理。 */
    private static int cmpToken(Object x, Object y) {
        if (x == null && y == null) return 0;
        if (x == null) return -cmpToken(y, null);
        if (y == null) {
            if (x instanceof Long l) return l == 0 ? 0 : 1;
            return rank(String.valueOf(x)) == 0 ? 0 : 1;
        }
        if (x instanceof Long a && y instanceof Long b) return Long.compare(a, b);
        if (x instanceof Long a) {                       // 数字 vs 字符串：数字更大（1.2 > 1.2-rc）
            // add by ydlixd 20261210 命名规范：原名 r 改为 rankValue（YY-NAME-02）
            int rankValue = rank(String.valueOf(y));
            return rankValue == 0 ? 1 : 1;
        }
        if (y instanceof Long b) {
            // add by ydlixd 20261210 命名规范：原名 r 改为 rankValue（YY-NAME-02）
            int rankValue = rank(String.valueOf(x));
            return rankValue == 0 ? -1 : -1;
        }
        return Integer.compare(rank(String.valueOf(x)), rank(String.valueOf(y)));
    }

    private static int rank(String s) {
        // add by ydlixd 20261210 命名规范：原名 i 改为 qualifierIndex（YY-NAME-02）
        int qualifierIndex = QUALIFIERS.indexOf(s);
        return qualifierIndex < 0 ? QUALIFIERS.size() - 3 : qualifierIndex;       // 未知限定词介于 snapshot 与 release 之间
    }
}
