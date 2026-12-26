package com.cpcm.cr.util;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 注释识别（add by ydlixd 20261210）。
 *
 * <p>用户要求：扫描时被注释掉的代码不需要检测，直接放行。原实现对所有文件内容做正则匹配，
 * 不管命中出现在代码里还是注释里——大量"注释掉的旧代码"因此被报成问题，干扰整改。
 *
 * <p>做法：按文件类型识别注释区间（行注释、块注释、XML/HTML 注释），再判断正则命中位置是否落在
 * 注释区间内；只在注释里的命中不产出问题。字符串字面量用轻量状态机跳过，
 * 避免把字符串里的 {@code "http://..."}、{@code "#tag"} 当成注释。
 *
 * <p>局限（有意为之）：不做完整语法分析，只处理常见注释写法；语言无法识别时返回空区间（行为与升级前一致）。
 */
public final class CommentFilter {

    /** 语言注释规则。 */
    private static final class Lang {
        final List<String> lineMarkers;
        final List<String[]> blockMarkers;
        final Set<Character> quotes;
        final boolean remMarker;

        Lang(List<String> lineMarkers, List<String[]> blockMarkers, Set<Character> quotes, boolean remMarker) {
            this.lineMarkers = lineMarkers;
            this.blockMarkers = blockMarkers;
            this.quotes = quotes;
            this.remMarker = remMarker;
        }
    }

    private static final Set<Character> C_QUOTES = Set.of('\'', '"', '`');
    private static final Set<Character> PLAIN_QUOTES = Set.of('\'', '"');
    private static final Set<Character> SQL_QUOTES = Set.of('\'', '"');

    /** 斜杠系语言（Java/JS/TS/Go/C 系…）：// 与 /* *&#47;。 */
    private static final Lang SLASH = new Lang(List.of("//"), List.<String[]>of(new String[]{"/*", "*/"}), C_QUOTES, false);
    /** CSS 系：只有块注释（SCSS/LESS 另加 //）。 */
    private static final Lang CSS = new Lang(List.of(), List.<String[]>of(new String[]{"/*", "*/"}), PLAIN_QUOTES, false);
    private static final Lang SCSS = new Lang(List.of("//"), List.<String[]>of(new String[]{"/*", "*/"}), PLAIN_QUOTES, false);
    /** HTML/XML/Vue：<!-- -->；Vue 内联脚本还要 // 与块注释。 */
    private static final Lang MARKUP = new Lang(List.of(), List.<String[]>of(new String[]{"<!--", "-->"}), PLAIN_QUOTES, false);
    private static final Lang VUE = new Lang(List.of("//"),
            List.<String[]>of(new String[]{"<!--", "-->"}, new String[]{"/*", "*/"}), C_QUOTES, false);
    /** 井号系语言（Python/Shell/YAML/Ruby/Properties…）。 */
    private static final Lang HASH = new Lang(List.of("#"), List.of(), PLAIN_QUOTES, false);
    /** SQL：-- 与块注释。 */
    private static final Lang SQL = new Lang(List.of("--"), List.<String[]>of(new String[]{"/*", "*/"}), SQL_QUOTES, false);
    /** Windows 批处理：REM 与 ::。 */
    private static final Lang BAT = new Lang(List.of("::"), List.of(), PLAIN_QUOTES, true);
    /** 无注释或注释语义不同（Markdown/JSON 等）：保持升级前行为（不忽略任何命中）。 */
    private static final Lang NONE = new Lang(List.of(), List.of(), PLAIN_QUOTES, false);

    private CommentFilter() { }

    /** 单文件的注释区间表；按位置二分查找是否落在注释内。 */
    public static final class CommentMap {
        private final int[] starts;
        private final int[] ends;

        CommentMap(int[] starts, int[] ends) {
            this.starts = starts;
            this.ends = ends;
        }

        public boolean isEmpty() { return starts.length == 0; }

        /** pos 指向的字符是否位于注释内（含行注释的整行尾部与块注释整体）。 */
        public boolean isCommented(int pos) {
            if (starts.length == 0 || pos < 0) return false;
            int lo = 0, hi = starts.length - 1, idx = -1;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                if (starts[mid] <= pos) { idx = mid; lo = mid + 1; }
                else hi = mid - 1;
            }
            return idx >= 0 && pos < ends[idx];
        }
    }

    private static final CommentMap EMPTY = new CommentMap(new int[0], new int[0]);

    /** 按文件路径（扩展名）与内容建立注释区间表。 */
    public static CommentMap of(String path, String content) {
        if (content == null || content.isEmpty()) return EMPTY;
        Lang lang = langOf(path);
        if (lang.lineMarkers.isEmpty() && lang.blockMarkers.isEmpty()) return EMPTY;
        return scan(content, lang);
    }

    /**
     * add by ydlixd 20261210：把注释字符替换为空格（保留换行与字符偏移），
     * 供「未使用代码」分析等需要“只看真实代码”的场景使用。
     * 这样正则命中的位置与原始文件完全一致，行号可以直接复用。
     */
    public static String strip(String path, String content) {
        if (content == null || content.isEmpty()) return content;
        CommentMap map = of(path, content);
        if (map.isEmpty()) return content;
        char[] chars = content.toCharArray();
        for (int k = 0; k < map.starts.length; k++) {
            int end = Math.min(map.ends[k], chars.length);
            for (int i = Math.max(0, map.starts[k]); i < end; i++) {
                if (chars[i] != '\n' && chars[i] != '\r') chars[i] = ' ';
            }
        }
        return new String(chars);
    }

    static Lang langOf(String path) {
        // add by ydlixd 20261210 命名规范：原名 p 改为 lowerPath（YY-NAME-02）
        String lowerPath = path == null ? "" : path.toLowerCase(Locale.ROOT);
        int dot = lowerPath.lastIndexOf('.');
        String ext = dot >= 0 ? lowerPath.substring(dot) : "";
        switch (ext) {
            case ".java": case ".kt": case ".kts": case ".groovy": case ".scala":
            case ".js": case ".jsx": case ".ts": case ".tsx": case ".mjs": case ".cjs":
            case ".c": case ".h": case ".cc": case ".cpp": case ".cxx": case ".hpp":
            case ".cs": case ".go": case ".rs": case ".swift": case ".dart": case ".php":
            case ".m": case ".mm": case ".proto": case ".gradle":
                return SLASH;
            case ".css":
                return CSS;
            case ".scss": case ".less": case ".sass":
                return SCSS;
            case ".vue":
                return VUE;
            case ".html": case ".htm": case ".xhtml": case ".xml": case ".xsl": case ".xsd":
            case ".jsp": case ".ftl": case ".wxml": case ".svg":
                return MARKUP;
            case ".py": case ".pyw": case ".sh": case ".bash": case ".zsh": case ".rb":
            case ".yml": case ".yaml": case ".properties": case ".conf": case ".ini": case ".toml":
            case ".env": case ".mk": case ".pl": case ".r":
                return HASH;
            case ".sql":
                return SQL;
            case ".bat": case ".cmd":
                return BAT;
            default:
                return NONE;
        }
    }

    /** 单次前向扫描：记录所有注释区间（start 升序）。 */
    private static CommentMap scan(String s, Lang lang) {
        List<int[]> spans = new ArrayList<>();
        // add by ydlixd 20261210 命名规范：原名 n 改为 textLength、i 改为 cursor（YY-NAME-02）
        int textLength = s.length();
        int cursor = 0;
        char quote = 0;
        while (cursor < textLength) {
            char c = s.charAt(cursor);
            if (quote != 0) {
                if (c == '\\') { cursor += 2; continue; }
                if (c == quote) quote = 0;
                cursor++;
                continue;
            }
            if (lang.quotes.contains(c)) { quote = c; cursor++; continue; }

            boolean handled = false;
            for (String[] pair : lang.blockMarkers) {
                if (s.startsWith(pair[0], cursor)) {
                    int close = s.indexOf(pair[1], cursor + pair[0].length());
                    int end = close < 0 ? textLength : close + pair[1].length();
                    spans.add(new int[]{cursor, end});
                    cursor = end;
                    handled = true;
                    break;
                }
            }
            if (handled) continue;

            for (String marker : lang.lineMarkers) {
                if (s.startsWith(marker, cursor) && (!"::".equals(marker) || atLineStart(s, cursor))) {
                    int end = s.indexOf('\n', cursor);
                    if (end < 0) end = textLength;
                    spans.add(new int[]{cursor, end});
                    cursor = end;
                    handled = true;
                    break;
                }
            }
            if (handled) continue;

            // Windows 批处理：REM 只在行首（允许前导空白）才算注释
            if (lang.remMarker && atLineStart(s, cursor) && s.regionMatches(true, cursor, "REM", 0, 3)
                    && (cursor + 3 >= textLength || Character.isWhitespace(s.charAt(cursor + 3)))) {
                int end = s.indexOf('\n', cursor);
                if (end < 0) end = textLength;
                spans.add(new int[]{cursor, end});
                cursor = end;
                continue;
            }
            cursor++;
        }
        int[] starts = new int[spans.size()];
        int[] ends = new int[spans.size()];
        for (int k = 0; k < spans.size(); k++) {
            starts[k] = spans.get(k)[0];
            ends[k] = spans.get(k)[1];
        }
        return new CommentMap(starts, ends);
    }

    private static boolean atLineStart(String s, int i) {
        for (int k = i - 1; k >= 0; k--) {
            char c = s.charAt(k);
            if (c == '\n') return true;
            if (!Character.isWhitespace(c)) return false;
        }
        return true;
    }
}
