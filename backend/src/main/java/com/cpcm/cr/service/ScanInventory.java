package com.cpcm.cr.service;

import com.cpcm.cr.util.PathRules;
import lombok.extern.slf4j.Slf4j;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * 扫描根目录清单：供「目录/文件缺失」「Git 提交规范」这类结构性规则使用。
 *
 * <p>此前引擎只实现了 {@code large_file} 一种非正则 kind，其余 kind
 * （{@code missing_dir} / {@code missing_file} / {@code git_commit}）都被当成普通正则规则，
 * 用 {@code pattern:"."} 对每个源文件匹配一次，导致 GIT-01 给每个文件都生成一条
 * 「提交信息不符合规范」的虚假命中（单任务最多 200 条），严重污染报告统计。
 */
// add by ydlixd 20261208 原问题：类上无日志门面，读取 Git 日志失败时只能静默；现改为：补 @Slf4j（行为不变）。
@Slf4j
public final class ScanInventory {

    /** 全部文件相对路径（不限扩展名，缺失文件类规则需要看到 .mjs/.eslintrc 等）。 */
    public final List<String> files = new ArrayList<>();
    /** 全部目录相对路径。 */
    public final List<String> dirs = new ArrayList<>();
    /** .git/logs/HEAD 的行（无 Git 元数据时为空）。 */
    public final List<String> gitLog = new ArrayList<>();

    // add by ydlixd 20261210 命名规范：原名 MAX_ENTRIES_VALUE 改为 maxScanEntries（YY-NAME-02）
    private static final int maxScanEntries = 200_000;

    public static ScanInventory of(Path root) {
        ScanInventory inv = new ScanInventory();
        Path abs = root.toAbsolutePath().normalize();
        walk(abs, abs.toFile(), inv, 0);
        // add by ydlixd 20261208：原局部变量名 log 与 @Slf4j 生成的日志字段同名会互相遮蔽，
        // 这里改名为 gitHeadLog（仅方法内局部变量，调用方无感知）。
        File gitHeadLog = new File(abs.toFile(), ".git/logs/HEAD");
        if (!gitHeadLog.isFile()) {
            File parent = abs.getParent() == null ? null : new File(abs.getParent().toFile(), ".git/logs/HEAD");
            if (parent != null && parent.isFile()) gitHeadLog = parent;
        }
        if (gitHeadLog.isFile()) {
            try {
                inv.gitLog.addAll(Files.readAllLines(gitHeadLog.toPath(), StandardCharsets.UTF_8));
            // add by ydlixd 20261208 原问题：读 .git/logs/HEAD 失败被空 catch 吞掉，GIT-01 类规则会因为“没有提交记录”而误判；
            // 现改为：记 DEBUG 带路径与原因，gitLog 保持为空列表（后续规则行为不变）。
            } catch (IOException e) {
                log.debug("读取 .git/logs/HEAD 失败，Git 提交规范类规则将无提交记录可用：path={}, 原因={}", gitHeadLog, e.toString());
            }
        }
        return inv;
    }

    private static void walk(Path root, File dir, ScanInventory inv, int depth) {
        if (depth > 30 || inv.files.size() >= maxScanEntries || !dir.isDirectory()) return;
        File[] children = dir.listFiles();
        if (children == null) return;
        Arrays.sort(children, Comparator.comparing(File::getName));
        for (File f : children) {
            if (f.isDirectory()) {
                if (PathRules.isExcludedDir(root, f)) continue;
                inv.dirs.add(PathRules.relPath(root, f));
                walk(root, f, inv, depth + 1);
            } else if (inv.files.size() < maxScanEntries) {
                inv.files.add(PathRules.relPath(root, f));
            }
        }
    }

    public boolean hasFileMatching(java.util.regex.Pattern p) {
        for (String f : files) if (p.matcher(f).find()) return true;
        return false;
    }

    public boolean hasDirMatching(java.util.regex.Pattern p) {
        for (String d : dirs) if (p.matcher(d).find()) return true;
        return false;
    }
}
