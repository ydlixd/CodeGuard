package com.cpcm.cr.util;

import com.cpcm.cr.entity.Finding;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;

/**
 * 源码按批装载（add by ydlixd 20261211）。
 *
 * <p><b>原问题</b>：扫描把全部可扫描文件（上限 20000 个）一次性读入 {@code Map<File,String>} 常驻内存，
 * 峰值约为源码总字节的 2~3 倍（{@code String} 按 UTF-16 存储），大工程容易 OOM 或触发长 GC。
 *
 * <p><b>新行为</b>：按「字节预算」切批装载，一批扫完即可释放；同时提供流式行数统计与
 * 「只读命中文件」的按需读取。这三件事都与扫描业务无关，抽成工具类后便于单测。
 */
public final class SourceBatchLoader {

    /** 一批装载结果：文件内容 + 下一个待处理下标（保证严格递增，避免死循环）。 */
    public record Batch(Map<File, String> contents, int nextIndex) { }

    private SourceBatchLoader() { }

    /**
     * 按字节预算装载一批源码。
     *
     * <p>至少装载一个文件（否则单个超大文件会让批次永远无法推进）；单文件大小上限由规则侧
     * 的 {@code RegexSafety.maxBytes()} 控制，这里不做二次截断，保持原有扫描口径。
     *
     * <p>读取失败的文件直接跳过（与原先「读取失败不计入扫描文件数」一致），但批次下标仍会前进。
     *
     * @param files      可扫描文件清单
     * @param from       起始下标
     * @param byteBudget 单批字节上限，小于等于 0 时按 1 处理
     */
    public static Batch load(List<File> files, int from, long byteBudget) {
        Map<File, String> batch = new LinkedHashMap<>();
        if (files == null || from < 0 || from >= files.size()) {
            return new Batch(batch, Math.max(0, from));
        }
        long limit = Math.max(1, byteBudget);
        long used = 0;
        int i = from;
        while (i < files.size()) {
            File f = files.get(i);
            long size;
            try {
                size = Files.size(f.toPath());
            } catch (Exception e) {
                i++;
                continue;
            }
            if (!batch.isEmpty() && used + size > limit) break;
            try {
                batch.put(f, new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
                used += size;
            } catch (Exception e) {
                // 单个文件读不出来不影响同批其它文件；失败不计数，与原有统计口径一致
            }
            i++;
        }
        return new Batch(batch, Math.max(i, from + 1));
    }

    /**
     * 流式统计行数（add by ydlixd 20261211）。
     *
     * <p>替代「读入全文再 {@code split("\\R", -1)}」，避免为了统计把内容留在内存里。
     * 口径与 {@code split} 保持一致：末尾换行也算一行（{@code "a\nb\n"} 为 3 行），
     * 空文件按 1 行计。
     */
    public static int countLines(File f) throws IOException {
        int lines = 1;
        boolean pendingCr = false;
        try (BufferedReader r = Files.newBufferedReader(f.toPath(), StandardCharsets.UTF_8)) {
            int ch;
            while ((ch = r.read()) != -1) {
                if (ch == '\r') {
                    lines++;
                    pendingCr = true;
                } else if (ch == '\n') {
                    // \r\n 只算一次换行：紧跟的 \n 不再重复计数
                    if (!pendingCr) lines++;
                    pendingCr = false;
                } else {
                    pendingCr = false;
                }
            }
        }
        return Math.max(lines, 1);
    }

    /**
     * 只读取命中涉及的文件（add by ydlixd 20261211）。
     *
     * <p>抑制标记（{@code codeguard:ignore}）过滤只需要「有命中的文件」，原实现复用全量
     * {@code contents}，等于为了这一步把全部源码留在内存里。路径会做规范化与越界校验。
     */
    public static Map<File, String> readFindingsSources(Path root, List<Finding> findings) {
        Map<File, String> map = new LinkedHashMap<>();
        if (root == null || findings == null || findings.isEmpty()) return map;
        Path base = root.toAbsolutePath().normalize();
        Set<String> seen = new HashSet<>();
        for (Finding f : findings) {
            String rel = f == null ? null : f.getFilePath();
            if (rel == null || rel.isBlank()) continue;
            rel = rel.replace('\\', '/');
            while (rel.startsWith("/")) rel = rel.substring(1);
            if (!seen.add(rel)) continue;
            try {
                Path p = base.resolve(rel).normalize();
                if (!p.startsWith(base) || !Files.isRegularFile(p)) continue;
                map.put(p.toFile(), new String(Files.readAllBytes(p), StandardCharsets.UTF_8));
            } catch (Exception e) {
                // 单个文件读不出来只影响该文件的抑制标记判断，不影响其它命中
            }
        }
        return map;
    }
}
