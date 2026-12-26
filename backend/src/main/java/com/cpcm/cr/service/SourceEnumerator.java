package com.cpcm.cr.service;

import com.cpcm.cr.util.PathRules;
import com.cpcm.cr.util.ScanFilter;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 可扫描文件的枚举（add by ydlixd 20261211）。
 *
 * <p><b>原问题</b>：文件枚举、扩展名白名单、构建产物排除、项目级包含/排除规则都写在
 * {@code ScanService} 的私有方法里，和任务编排混在一起，既无法单测，也没法在别处复用。
 *
 * <p><b>新行为</b>：抽成无状态工具类，行为完全不变：
 * <ul>
 *   <li>深度上限 30，文件数上限 = max(1000, 配置上限)；</li>
 *   <li>目录按名称排序后遍历，保证结果稳定可复现；</li>
 *   <li>跳过构建产物、平台运行时数据目录、修复样例文件（{@link PathRules}）；</li>
 *   <li>扩展名白名单见 {@link #SCAN_EXT}；项目级规则命中时在枚举阶段剪枝。</li>
 * </ul>
 */
public final class SourceEnumerator {

    /** 可扫描的源码类扩展名（刻意不含二进制与压缩包）。 */
    public static final Set<String> SCAN_EXT = Set.of(".java", ".xml", ".properties", ".yml", ".yaml", ".sql",
            ".js", ".jsx", ".ts", ".tsx", ".vue", ".html", ".css", ".scss", ".less", ".json", ".py", ".go",
            ".php", ".cs", ".c", ".cpp", ".h", ".rb", ".sh", ".bat", ".md");

    /** 目录递归深度上限，防止符号链接成环或异常深的目录结构。 */
    static final int MAX_DEPTH = 30;

    /** 文件数下限：即使配置很小的上限，也至少允许枚举 1000 个文件。 */
    static final int MIN_FILE_LIMIT = 1000;

    private SourceEnumerator() { }

    /**
     * 枚举根目录下的可扫描文件。
     *
     * @param root     扫描根目录（用于计算相对路径、判定构建产物与样例文件）
     * @param dir      当前遍历目录
     * @param out      结果列表（按遍历顺序追加）
     * @param depth    当前深度
     * @param maxFiles 配置的文件数上限
     * @param filter   项目级包含/排除规则，可为 null
     */
    public static void collect(File root, File dir, List<File> out, int depth, int maxFiles, ScanFilter filter) {
        if (depth > MAX_DEPTH || out.size() > Math.max(MIN_FILE_LIMIT, maxFiles) || !dir.isDirectory()) return;
        Path rootPath = root.toPath();
        File[] children = dir.listFiles();
        if (children == null) return;
        // 排序保证同一工程多次扫描的遍历顺序一致，便于结果对比与复现
        Arrays.sort(children, Comparator.comparing(File::getName));
        for (File f : children) {
            String rel = PathRules.relPath(rootPath, f);
            if (f.isDirectory()) {
                // 排除构建产物与平台自身的运行时数据目录（避免把其他任务的源码副本算进本次报告）
                if (PathRules.isExcludedDir(rootPath, f)) continue;
                // 项目级排除规则命中整目录时直接跳过，减少遍历
                if (filter != null && filter.skipDir(rel)) continue;
                collect(root, f, out, depth + 1, maxFiles, filter);
            } else {
                // 修复引擎的样例与知识库文件是故意写的危险代码片段，纳入扫描会产生稳定误报
                if (PathRules.isFixtureFile(rootPath, f)) continue;
                if (!hasScanExtension(f.getName())) continue;
                if (filter != null && !filter.acceptFile(rel)) continue;
                out.add(f);
            }
        }
    }

    /** 便捷重载：从根目录开始枚举。 */
    public static List<File> collectAll(File root, int maxFiles, ScanFilter filter) {
        List<File> out = new ArrayList<>();
        if (root != null) collect(root, root, out, 0, maxFiles, filter);
        return out;
    }

    /**
     * 只枚举给定相对路径清单中真实存在、且符合扫描口径的文件（add by ydlixd 20261214 按提交增量扫描）。
     *
     * <p><b>原问题</b>：勾选 Git 提交后扫描根目录仍按整棵树递归枚举，扫描范围等于整个工程，
     * 用户选了「只改了两个文件的提交」也会扫全量代码，耗时与问题数都不真实反映本次改动。
     *
     * <p><b>新行为</b>：按提交变更清单逐个解析为文件，过滤口径与 {@link #collect} 完全一致
     * （构建产物目录、平台运行时目录、修复样例、扩展名白名单、项目级包含/排除规则、文件数上限），
     * 从而保证「增量扫描」与「全量扫描」对同一文件的可扫描判定不会漂移。
     *
     * <p>安全：清单来自 Git 输出，仍按不可信输入处理——统一正斜杠、拒绝空段/{@code ..}/盘符/绝对路径，
     * 解析结果必须落在扫描根内，否则丢弃。
     *
     * @param root     扫描根目录
     * @param relPaths 相对扫描根的文件路径集合（可为 Git 变更清单 + 提交前缀）
     * @param maxFiles 配置的文件数上限
     * @param filter   项目级包含/排除规则，可为 null
     * @return 可扫描文件，按相对路径排序，结果稳定可复现
     */
    public static List<File> collectPaths(File root, Collection<String> relPaths, int maxFiles, ScanFilter filter) {
        List<File> out = new ArrayList<>();
        if (root == null || relPaths == null || relPaths.isEmpty()) return out;
        // 扫描根统一为规范化绝对路径：后续 startsWith 判断才不会被 ".." / 相对路径绕过
        Path rootPath = root.toPath().toAbsolutePath().normalize();
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        for (String raw : relPaths) {
            // add by ydlixd 20261214 命名规范：新增局部变量按 YY-NAME-02 语义命名
            String rel = normalizeRelPath(raw);
            if (rel != null) normalized.add(rel);
        }
        // 排序保证同一提交多次扫描的遍历顺序一致，便于结果对比（与 collect 的排序口径一致）
        List<String> ordered = new ArrayList<>(normalized);
        Collections.sort(ordered);
        int limit = Math.max(MIN_FILE_LIMIT, maxFiles);
        for (String rel : ordered) {
            if (out.size() >= limit) break;
            Path file = rootPath.resolve(rel).normalize();
            if (!file.startsWith(rootPath) || !Files.isRegularFile(file)) continue;   // 已删除 / 非文件
            if (excludedByAncestor(rootPath, file, filter)) continue;
            File f = file.toFile();
            if (PathRules.isFixtureFile(rootPath, f)) continue;
            if (!hasScanExtension(f.getName())) continue;
            if (filter != null && !filter.acceptFile(rel)) continue;
            out.add(f);
        }
        return out;
    }

    /** 规范化 Git 输出的相对路径；非法（绝对路径、盘符、上跳段、空段）时返回 null。 */
    static String normalizeRelPath(String raw) {
        if (raw == null) return null;
        String rel = raw.trim().replace('\\', '/');
        if (rel.isEmpty()) return null;
        while (rel.startsWith("./")) rel = rel.substring(2);
        while (rel.startsWith("/")) rel = rel.substring(1);
        if (rel.isEmpty() || rel.indexOf('\u0000') >= 0) return null;
        if (rel.matches("^[A-Za-z]:.*")) return null;
        for (String segment : rel.split("/", -1)) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) return null;
        }
        return rel;
    }

    /** 任一祖先目录命中构建产物/运行时目录/项目排除规则时，该文件不参与扫描。 */
    private static boolean excludedByAncestor(Path rootPath, Path file, ScanFilter filter) {
        Path dir = file.getParent();
        while (dir != null && dir.startsWith(rootPath) && !dir.equals(rootPath)) {
            if (PathRules.isExcludedDir(rootPath, dir.toFile())) return true;
            if (filter != null && filter.skipDir(PathRules.relPath(rootPath, dir.toFile()))) return true;
            dir = dir.getParent();
        }
        return false;
    }

    /** 扩展名是否在可扫描白名单内（大小写不敏感）。 */
    public static boolean hasScanExtension(String fileName) {
        if (fileName == null || fileName.isEmpty()) return false;
        String lower = fileName.toLowerCase(Locale.ROOT);
        for (String ext : SCAN_EXT) {
            if (lower.endsWith(ext)) return true;
        }
        return false;
    }
}
