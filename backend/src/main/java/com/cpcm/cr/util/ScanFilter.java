package com.cpcm.cr.util;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 扫描过滤规则：把项目里配置的「包含 / 排除」glob 规则编译成正则，在文件枚举阶段判断是否扫描。
 *
 * <p>支持语法：
 * <ul>
 *   <li>{@code **} 任意层级目录；{@code *} 任意字符（不跨目录）；{@code ?} 单个字符；</li>
 *   <li>以 {@code /} 结尾表示目录，等价于 {@code /**}；</li>
 *   <li>以 {@code .} 开头且不含通配符时按扩展名处理（如 {@code .min.js}）；</li>
 *   <li>以 {@code !} 开头表示反向（仅对包含规则有意义）。</li>
 * </ul>
 * 匹配对象是相对扫描根的路径（正斜杠、小写比较），不区分大小写。
 *
 * <p>剪枝策略：排除规则命中目录直接整目录跳过；包含规则若带静态前缀（如 {@code src/main/**}），
 * 目录不在任何前缀路径上时也整目录跳过——这一步发生在读取文件内容之前，能显著减少 IO 与规则匹配次数。
 */
public final class ScanFilter {

    private final List<Pattern> includes;
    private final List<Pattern> excludes;
    private final Set<String> excludeExts;
    private final boolean active;
    /** 包含规则的静态目录前缀（小写、以 / 结尾）；含通配符前无字面前缀时为空串，表示该规则不做目录剪枝 */
    private final List<String> includePrefixes;

    /** 剪枝统计：整目录跳过数 / 单文件跳过数（仅用于日志与报告口径） */
    private int skippedDirs;
    private int skippedFiles;

    private ScanFilter(List<Pattern> includes, List<Pattern> excludes, Set<String> excludeExts,
                       List<String> includePrefixes) {
        this.includes = includes;
        this.excludes = excludes;
        this.excludeExts = excludeExts;
        this.includePrefixes = includePrefixes;
        this.active = !includes.isEmpty() || !excludes.isEmpty() || !excludeExts.isEmpty();
    }

    public static ScanFilter of(String includeRaw, String excludeRaw, String extRaw) {
        return new ScanFilter(compile(includeRaw), compile(excludeRaw), exts(extRaw), prefixes(includeRaw));
    }

    public boolean isActive() { return active; }

    public int getSkippedDirs() { return skippedDirs; }

    public int getSkippedFiles() { return skippedFiles; }

    /** 文件是否参与扫描。 */
    public boolean acceptFile(String relPath) {
        if (!active) return true;
        // add by ydlixd 20261210 命名规范：原名 p 改为 normalizedPath（YY-NAME-02）
        String normalizedPath = norm(relPath);
        String name = normalizedPath.substring(normalizedPath.lastIndexOf('/') + 1);
        for (String ext : excludeExts) {
            if (name.endsWith(ext)) { skippedFiles++; return false; }
        }
        for (Pattern x : excludes) {
            if (x.matcher(normalizedPath).find()) { skippedFiles++; return false; }
        }
        if (includes.isEmpty()) return true;
        for (Pattern i : includes) {
            if (i.matcher(normalizedPath).find()) return true;
        }
        skippedFiles++;
        return false;
    }

    /**
     * 目录是否可以被整体跳过（在读取文件内容之前）。
     *
     * <p>① 命中排除规则的目录直接跳过；
     * ② 配置了包含规则时，若目录不可能是任何包含规则的前缀路径（且所有规则都有字面前缀），也可跳过。
     * 含 {@code **} 起头的包含规则无法推断前缀，此时不做剪枝，避免误伤漏扫。
     */
    public boolean skipDir(String relDir) {
        if (!active) return false;
        String normalizedPath = norm(relDir) + "/";
        for (Pattern x : excludes) {
            if (x.matcher(normalizedPath).find() || x.matcher(normalizedPath + "x").find()) { skippedDirs++; return true; }
        }
        if (includes.isEmpty() || includePrefixes.isEmpty()) return false;
        // 任一条包含规则没有字面前缀（如 **/*.java），就无法安全剪枝
        for (String prefix : includePrefixes) {
            if (prefix.isEmpty()) return false;
        }
        for (String prefix : includePrefixes) {
            if (prefix.startsWith(normalizedPath) || normalizedPath.startsWith(prefix)) return false;   // 该目录可能是包含目标的祖先或后代
        }
        skippedDirs++;
        return true;
    }

    private static String norm(String s) {
        // add by ydlixd 20261210 命名规范：原名 v 改为 normalizedPath（YY-NAME-02）
        String normalizedPath = s == null ? "" : s.replace('\\', '/');
        while (normalizedPath.startsWith("/")) normalizedPath = normalizedPath.substring(1);
        return normalizedPath.toLowerCase(Locale.ROOT);
    }

    private static Set<String> exts(String raw) {
        Set<String> out = new LinkedHashSet<>();
        if (raw == null) return out;
        for (String s : raw.split("[,;\\s]+")) {
            // add by ydlixd 20261210 命名规范：原名 v 改为 extText（YY-NAME-02）
            String extText = s.trim().toLowerCase(Locale.ROOT);
            if (extText.isEmpty()) continue;
            if (!extText.startsWith(".")) extText = "." + extText;
            out.add(extText);
        }
        return out;
    }

    /** 提取每条包含规则的通配符前静态前缀（以 / 结尾、小写）；无法提取时返回空串占位。 */
    private static List<String> prefixes(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null || raw.isBlank()) return out;
        for (String line : raw.split("[\\r\\n,;]+")) {
            // add by ydlixd 20261210 命名规范：原名 g 改为 globLine（YY-NAME-02）
            String globLine = line.trim();
            if (globLine.isEmpty() || globLine.startsWith("#") || globLine.startsWith("!")) continue;
            int cut = globLine.length();
            for (int i = 0; i < globLine.length(); i++) {
                char c = globLine.charAt(i);
                if (c == '*' || c == '?') { cut = i; break; }
            }
            String staticPart = globLine.substring(0, cut);
            int slash = staticPart.lastIndexOf('/');
            String prefix = slash >= 0 ? staticPart.substring(0, slash + 1) : "";
            out.add(norm(prefix));
        }
        return out;
    }

    private static List<Pattern> compile(String raw) {
        List<Pattern> out = new ArrayList<>();
        if (raw == null || raw.isBlank()) return out;
        for (String line : raw.split("[\\r\\n,;]+")) {
            // add by ydlixd 20261210 命名规范：原名 g 改为 globLine（YY-NAME-02）
            String globLine = line.trim();
            if (globLine.isEmpty() || globLine.startsWith("#")) continue;
            boolean negate = globLine.startsWith("!");
            if (negate) globLine = globLine.substring(1).trim();
            if (globLine.isEmpty()) continue;
            // 纯扩展名写法（.java / *.java）按文件名后缀匹配
            if (globLine.startsWith("*.")) globLine = "**/" + globLine;
            if (globLine.endsWith("/")) globLine = globLine + "**";
            Pattern p = globToRegex(globLine);
            if (p != null) out.add(p);
        }
        return out;
    }

    /** glob → 正则，整体锚定到相对路径（配合 find 使用）。 */
    static Pattern globToRegex(String glob) {
        StringBuilder sb = new StringBuilder();
        StringBuilder lit = new StringBuilder();
        for (int i = 0; i < glob.length(); i++) {
            char c = glob.charAt(i);
            if (c == '*') {
                if (lit.length() > 0) { sb.append(Pattern.quote(lit.toString())); lit.setLength(0); }
                boolean dbl = i + 1 < glob.length() && glob.charAt(i + 1) == '*';
                if (dbl) {
                    i++;
                    // "**/" 允许零层目录
                    if (i + 1 < glob.length() && (glob.charAt(i + 1) == '/')) {
                        i++;
                        sb.append("(?:.*/)?");
                    } else {
                        sb.append(".*");
                    }
                } else {
                    sb.append("[^/]*");
                }
            } else if (c == '?') {
                if (lit.length() > 0) { sb.append(Pattern.quote(lit.toString())); lit.setLength(0); }
                sb.append("[^/]");
            } else {
                lit.append(c);
            }
        }
        if (lit.length() > 0) sb.append(Pattern.quote(lit.toString()));
        try {
            return Pattern.compile("(?i)^" + sb + "$");
        } catch (Exception e) {
            return null;
        }
    }
}
