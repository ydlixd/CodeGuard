package com.cpcm.cr.util;

import lombok.extern.slf4j.Slf4j;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * 工作目录清理（add by ydlixd 20261211）。
 *
 * <p><b>原问题</b>：{@code ScanService}、{@code AuditService}、{@code FixService} 各写了一份
 * 「递归删除目录」的实现，三份的异常处理与日志级别还不完全一致（DEBUG / WARN 混用），
 * 排查「工作区残留」时要按服务分别看日志。
 *
 * <p><b>新行为</b>：统一到本类。语义保持不变——<b>尽力而为</b>：删除失败不抛出，
 * 只记 DEBUG（单个文件常见原因是仍被占用），遍历本身失败记 WARN（说明清理未完成）。
 * 调用方不需要 try/catch，也不会因为清理失败影响主流程收尾。
 * 只读属性（Linux chmod 444/555、Windows 只读）在删除前统一放开。
 */
@Slf4j
public final class WorkspaceCleaner {

    private WorkspaceCleaner() { }

    /**
     * 递归删除目录及其内容。
     *
     * @param dir 待删除目录；为 {@code null} 或不存在时直接返回
     */
    public static void deleteTree(Path dir) {
        if (dir == null || !Files.exists(dir)) return;
        try (Stream<Path> walk = Files.walk(dir)) {
            // 先完整收集再删除：Windows 上遍历期间持有目录句柄，边遍历边删会因占用失败
            //（表现为「文件删了、空目录留着」）。
            List<Path> all = walk.sorted(Comparator.reverseOrder()).toList();
            for (Path p : all) {
                try {
                    // 只读文件/目录（Linux chmod 444/555、Windows 只读属性）先去掉只读；
                    // 符号链接本身不能 chmod（会作用于目标），直接删除链接即可。
                    if (!Files.isSymbolicLink(p)) {
                        File f = p.toFile();
                        if (f.exists() && !f.canWrite() && !f.setWritable(true)) {
                            log.debug("清理前去掉只读属性失败（删除可能失败）：path={}", p);
                        }
                    }
                    Files.deleteIfExists(p);
                } catch (IOException ex) {
                    // 单个条目删不掉（文件被占用）不影响其余条目继续删除
                    log.debug("删除工作区条目失败（已跳过）：path={}, 原因={}", p, ex.toString());
                }
            }
            if (Files.exists(dir)) log.warn("目录未完全清理（可能有条目被占用）：dir={}", dir);
        } catch (IOException ex) {
            // 遍历目录本身失败（权限/句柄占用）：调用方以为已清空，必须留 WARN
            log.warn("遍历待删除目录失败，清理未完成：dir={}, 原因={}", dir, ex.toString());
        }
    }

    /** 静默删除单个文件（临时包、凭据文件等），失败只留 DEBUG。 */
    public static void deleteQuietly(Path file) {
        if (file == null) return;
        try {
            Files.deleteIfExists(file);
        } catch (Exception ex) {
            log.debug("静默删除失败：path={}, 原因={}", file, ex.toString());
        }
    }
}
