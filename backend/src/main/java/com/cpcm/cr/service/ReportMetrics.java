package com.cpcm.cr.service;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import lombok.extern.slf4j.Slf4j;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 报告的代码度量与 Git 提交统计（add by ydlixd 20261211）。
 *
 * <p><b>原问题</b>：{@code ReportService} 约 1100 行，既负责 Excel 8 个工作表的版式，
 * 又负责「遍历源码统计行数/风险计数」和「解析 .git/logs/HEAD 统计提交规范」，
 * 改版式与改度量口径互相牵扯，且这两块统计逻辑无法单独测试。
 *
 * <p><b>新行为</b>：度量统计独立成类，{@link Metrics} 与 {@link Git} 的定义、
 * 字段名与计算口径<b>逐字保持不变</b>（报告快照 JSON 依赖字段名，改名会导致
 * 历史任务重新生成报告时统计归零）。ReportService 通过 import 继续使用同名类型。
 */
@Slf4j
public final class ReportMetrics {

    private ReportMetrics() { }

    // ------------------------------------------------------------------
    // 代码度量
    // ------------------------------------------------------------------

    @JsonAutoDetect(fieldVisibility = JsonAutoDetect.Visibility.ANY)
    public static final class Metrics {
        public long totalFiles, totalLines, javaFiles, javaLines, xmlFiles, xmlLines;
        public long jsFiles, jsLines, tsFiles, tsLines, vueFiles, vueLines, otherFiles, otherLines;
        public long testClasses, testFiles, controllers, transactional, rollbackFor, bigdecimal;
        public long dollarPlaceholder, ifnull, selectStar, systemOut, printStackTrace, emptyCatch;
        public long todo, hardIp, debugger, console, looseEq, varDecl, bigFiles;
        public boolean eslint;
        public List<Mod> modules = new ArrayList<>();
        /** 模板「三、后端模块分布」：仅统计 Java/XML 源码 */
        public List<Mod> backendModules = new ArrayList<>();
        /** 模板「四、前端仓库分布」：仅统计 JS/TS/Vue 源码 */
        public List<Mod> frontendModules = new ArrayList<>();
        /** 模板「五、前端超大文件 TOP10」：{顶层目录, 相对路径, 行数} */
        public List<String[]> bigFilesTop = new ArrayList<>();

        @JsonAutoDetect(fieldVisibility = JsonAutoDetect.Visibility.ANY)
        public static final class Mod {
            public String name, ratio;
            public long files, lines;
            public Mod() { }
            Mod(String name, long files, long lines, double total) {
                this.name = name; this.files = files; this.lines = lines;
                this.ratio = total <= 0 ? "0.0%" : String.format("%.1f%%", 100.0 * lines / total);
            }
        }

        static Metrics scan(File root) {
            Metrics m = new Metrics();
            Map<String, long[]> dirs = new TreeMap<>(Comparator.comparingInt(String::length).thenComparing(Comparator.naturalOrder()));
            Map<String, long[]> backendDirs = new TreeMap<>();
            Map<String, long[]> frontendDirs = new TreeMap<>();
            List<String[]> bigFiles = new ArrayList<>();
            List<File> files = new ArrayList<>();
            collect(root.toPath().toAbsolutePath().normalize(), root, files, 0);
            for (File f : files) {
                String name = f.getName().toLowerCase();
                String text = "";
                try {
                    if (f.length() > 3_000_000L) continue;
                    text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
                } catch (Exception ignored) { continue; }
                long lines = text.isEmpty() ? 0 : text.split("\\R", -1).length;
                m.totalFiles++; m.totalLines += lines;
                boolean java = name.endsWith(".java"), xml = name.endsWith(".xml"),
                        js = name.endsWith(".js") || name.endsWith(".jsx"),
                        ts = name.endsWith(".ts") || name.endsWith(".tsx"),
                        vue = name.endsWith(".vue");
                if (java) { m.javaFiles++; m.javaLines += lines; }
                else if (xml) { m.xmlFiles++; m.xmlLines += lines; }
                else if (js) { m.jsFiles++; m.jsLines += lines; }
                else if (ts) { m.tsFiles++; m.tsLines += lines; }
                else if (vue) { m.vueFiles++; m.vueLines += lines; }
                else { m.otherFiles++; m.otherLines += lines; }
                if (lines >= 1000) m.bigFiles++;
                if (name.contains("test") || f.getAbsolutePath().contains("src" + File.separator + "test")) m.testFiles++;
                if (java && f.getAbsolutePath().contains("src" + File.separator + "test")) m.testClasses++;
                count(m, text);
                String rel = root.toPath().relativize(f.toPath()).toString().replace('\\', '/');
                String top = rel.contains("/") ? rel.substring(0, rel.indexOf('/')) : "(根目录)";
                long[] acc = dirs.computeIfAbsent(top, k -> new long[]{0, 0});
                acc[0]++; acc[1] += lines;
                if (java || xml) {
                    long[] a = backendDirs.computeIfAbsent(top, k -> new long[]{0, 0});
                    a[0]++; a[1] += lines;
                }
                if (js || ts || vue) {
                    long[] a = frontendDirs.computeIfAbsent(top, k -> new long[]{0, 0});
                    a[0]++; a[1] += lines;
                }
                if (lines >= 1000) bigFiles.add(new String[]{top, rel, String.valueOf(lines)});
                if (name.equals(".eslintrc") || name.startsWith(".eslintrc") || name.equals("eslint.config.js")) m.eslint = true;
            }
            List<Map.Entry<String, long[]>> list = new ArrayList<>(dirs.entrySet());
            list.sort((a, b) -> Long.compare(b.getValue()[1], a.getValue()[1]));
            for (Map.Entry<String, long[]> e : list) {
                if (m.modules.size() >= 15) break;
                m.modules.add(new Mod(e.getKey(), e.getValue()[0], e.getValue()[1], m.totalLines));
            }
            fillModules(m.backendModules, backendDirs, m.javaLines + m.xmlLines, 15);
            fillModules(m.frontendModules, frontendDirs, m.jsLines + m.tsLines + m.vueLines, 15);
            bigFiles.sort((a, b) -> Long.compare(Long.parseLong(b[2]), Long.parseLong(a[2])));
            for (int i = 0; i < Math.min(10, bigFiles.size()); i++) m.bigFilesTop.add(bigFiles.get(i));
            return m;
        }

        private static void fillModules(List<Mod> out, Map<String, long[]> src, double total, int limit) {
            List<Map.Entry<String, long[]>> list = new ArrayList<>(src.entrySet());
            list.sort((a, b) -> Long.compare(b.getValue()[1], a.getValue()[1]));
            for (Map.Entry<String, long[]> e : list) {
                if (out.size() >= limit) break;
                out.add(new Mod(e.getKey(), e.getValue()[0], e.getValue()[1], total));
            }
        }

        private static void count(Metrics m, String t) {
            m.controllers += occ(t, "(@RestController|@Controller)\\b");
            m.transactional += occ(t, "@Transactional");
            m.rollbackFor += occ(t, "rollbackFor\\s*=");
            m.bigdecimal += occ(t, "\\bBigDecimal\\b");
            m.dollarPlaceholder += occ(t, "\\$\\{[^}]+\\}");
            m.ifnull += occ(t, "(?i)\\bIFNULL\\s*\\(");
            m.selectStar += occ(t, "(?i)select\\s+\\*");
            m.systemOut += occ(t, "System\\.out\\.|System\\.err\\.");
            m.printStackTrace += occ(t, "\\.printStackTrace\\s*\\(");
            m.emptyCatch += occ(t, "catch\\s*\\([^)]*\\)\\s*\\{\\s*\\}");
            m.todo += occ(t, "(TODO|FIXME)");
            m.hardIp += occ(t, "\\b\\d{1,3}(\\.\\d{1,3}){3}\\b");
            m.debugger += occ(t, "\\bdebugger\\b");
            m.console += occ(t, "console\\.(log|warn|error|info)");
            m.looseEq += occ(t, "[^=!<>][=]{2}[^=]");
            m.varDecl += occ(t, "(^|\\s|;|\\{)var\\s+\\w+");
        }

        private static long occ(String text, String regex) {
            Matcher x = Pattern.compile(regex, Pattern.MULTILINE).matcher(text);
            // add by ydlixd 20261210 命名规范：原名 n 改为 occurrenceCount（YY-NAME-02）
            long occurrenceCount = 0;
            while (x.find() && occurrenceCount < 100000) occurrenceCount++;
            return occurrenceCount;
        }

        private static void collect(java.nio.file.Path root, File dir, List<File> out, int depth) {
            if (depth > 30 || out.size() > 20000 || !dir.isDirectory()) return;
            File[] ch = dir.listFiles();
            if (ch == null) return;
            for (File f : ch) {
                if (f.isDirectory()) {
                    // 与扫描引擎同一套排除规则：构建产物 + 平台运行时数据目录（避免把别的任务的源码副本计入度量）
                    if (!com.cpcm.cr.util.PathRules.isExcludedDir(root, f)) collect(root, f, out, depth + 1);
                } else out.add(f);
            }
        }
    }

    // ------------------------------------------------------------------
    // Git 元数据统计
    // ------------------------------------------------------------------

    @JsonAutoDetect(fieldVisibility = JsonAutoDetect.Visibility.ANY)
    public static final class Git {
        public boolean available;
        public int count, conventional;
        public Set<String> authors = new LinkedHashSet<>();
        public Map<String, Integer> types = new LinkedHashMap<>();
        public Map<String, Integer> months = new TreeMap<>();
        public String span = "—";

        static Git scan(File root) {
            Git g = new Git();
            File logs = new File(root, ".git/logs/HEAD");
            if (!logs.isFile()) {
                File alt = new File(root.getParentFile(), ".git/logs/HEAD");
                if (alt.isFile()) logs = alt;
            }
            if (!logs.isFile()) return g;
            try {
                List<String> lines = Files.readAllLines(logs.toPath(), StandardCharsets.UTF_8);
                String first = "", last = "";
                for (String line : lines) {
                    if (line.isBlank()) continue;
                    g.count++;
                    Matcher am = Pattern.compile("\\s+<[^>]+>\\s+(\\d+)\\s+[+-]\\d{4}").matcher(line);
                    String ts = "";
                    if (am.find()) {
                        long epoch = Long.parseLong(am.group(1)) * 1000L;
                        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyy-MM");
                        f.setTimeZone(java.util.TimeZone.getTimeZone("Asia/Shanghai"));
                        ts = f.format(new java.util.Date(epoch));
                        g.months.merge(ts, 1, Integer::sum);
                    }
                    String[] parts = line.split("\\t");
                    String msg = parts.length > 1 ? parts[parts.length - 1].trim() : "";
                    Matcher person = Pattern.compile("^(?:[0-9a-f]{40}\\s+){2}([^<]+?)\\s+<").matcher(line);
                    if (person.find()) g.authors.add(person.group(1).trim());
                    Matcher tm = Pattern.compile("^(feat|fix|chore|refactor|revert|docs|style|test|perf|build)(\\(|:|\\s)").matcher(msg);
                    if (tm.find()) {
                        g.conventional++;
                        g.types.merge(tm.group(1), 1, Integer::sum);
                    } else g.types.merge("其他/无类型前缀", 1, Integer::sum);
                    if (first.isEmpty()) first = ts;
                    last = ts;
                }
                g.span = first.isEmpty() ? "—" : first + " ~ " + last;
                g.available = true;
            // add by ydlixd 20261208 原问题：解析 .git/logs/HEAD 失败被空 catch 吞掉，报告里“提交规范”章节直接显示不可用，
            // 读报告的人无法判断是仓库没有日志还是解析出错；现改为：记 DEBUG 带根目录与原因，返回的统计对象结构不变。
            } catch (Exception e) {
                log.debug("解析 .git/logs/HEAD 提交日志失败，该仓库提交统计标记为不可用：root={}, 原因={}", root, e.toString());
            }
            return g;
        }
    }
}
