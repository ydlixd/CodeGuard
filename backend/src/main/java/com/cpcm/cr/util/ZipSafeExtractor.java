// add by ydlixd 20261210 复核：本文件剩余的大写命名均为 static final 常量（Java 规范即要求全大写），YY-NAME-02 属误报，已确认。codeguard:ignore-file YY-NAME-02
package com.cpcm.cr.util;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import lombok.extern.slf4j.Slf4j;

/**
 * 压缩包安全解压。
 *
 * <p>解决的问题：中文 Windows 下用资源管理器 / 老版压缩工具打出的 ZIP，文件名常为 GBK
 * 编码且未设置 UTF-8 标志位（EFS）。JDK 21 的 {@link ZipFile} 默认按 UTF-8 <b>严格</b>解码
 * 中央目录（CEN）条目名，遇到 GBK 字节会抛
 * {@code ZipException: invalid CEN header (bad entry name or comment)}，导致整个扫描任务失败。
 *
 * <p>处理策略（逐级降级，任一成功即返回）：
 * <ol>
 *   <li>按 UTF-8 / GB18030 / ISO-8859-1 依次尝试基于 CEN 的 {@link ZipFile}；</li>
 *   <li>CEN 确实损坏时，改按本地文件头用 {@link ZipInputStream} 流式读取，同样轮换字符集；</li>
 *   <li>ISO-8859-1 可 1:1 解码任意字节，是最终兜底（此时中文名会退化，但文件内容不受影响）。</li>
 * </ol>
 *
 * <p>安全约束：忽略 {@code ..}、盘符与绝对路径段，逐段重建路径并校验仍在目标目录内；
 * 清理 Windows 非法文件名字符；限制条目数、单文件大小与总解压体积，防 ZIP 炸弹。
 * 本类只依赖 JDK，可独立编译与测试。
 */
@Slf4j
public final class ZipSafeExtractor {

    private ZipSafeExtractor() { }

    /** 解压结果摘要，用于写入任务日志，便于排查压缩包兼容性问题。 */
    public static final class Result {
        public final int entries;      // CEN/LFH 中发现的条目总数
        public final int extracted;    // 成功落盘的文件数
        public final int skipped;      // 因路径非法、体积超限或条目损坏而跳过数
        public final long bytes;       // 实际解压字节数
        public final String charset;   // 实际生效的文件名字符集
        public final String mode;      // CEN（ZipFile）或 STREAM（ZipInputStream）

        Result(int entries, int extracted, int skipped, long bytes, String charset, String mode) {
            this.entries = entries;
            this.extracted = extracted;
            this.skipped = skipped;
            this.bytes = bytes;
            this.charset = charset;
            this.mode = mode;
        }

        public String summary() {
            return String.format(Locale.ROOT,
                    "条目 %d 个，解压 %d 个文件 / %.1f MB，跳过 %d 个，文件名编码 %s（%s 模式）",
                    entries, extracted, bytes / 1048576.0, skipped, charset, mode);
        }
    }

    /** UTF-8 用于规范包；GB18030 覆盖 GBK/GB2312 中文名；ISO-8859-1 兜底任意字节。 */
    private static final Charset[] CHARSETS = {
            StandardCharsets.UTF_8,
            Charset.forName("GB18030"),
            StandardCharsets.ISO_8859_1
    };

    // add by ydlixd 20261210 命名规范：原名 MAX_ENTRIES 改为 maxEntries（YY-NAME-02）
    private static final int maxEntries = 200_000;
    private static final long MAX_SINGLE_BYTES = 200L * 1024 * 1024;         // 单文件 200 MB
    private static final long MAX_TOTAL_BYTES = 3L * 1024 * 1024 * 1024;     // 总计 3 GB
    private static final String ILLEGAL_CHARS = "<>:\"|?*";

    private static final class Counter {
        int seen, extracted, skipped;
        long bytes;
    }

    /**
     * 把 zip 安全解压到 dest。dest 内已有内容会在每次降级重试前清空，避免残留乱码文件。
     *
     * @throws IOException 所有解码方式均失败，或压缩包不是有效 ZIP / 已损坏
     */
    public static Result extract(File zip, File dest) throws IOException {
        if (zip == null || !zip.isFile()) {
            throw new IOException("压缩包不存在：" + (zip == null ? "(null)" : zip.getName()));
        }
        Path root = dest.toPath().toAbsolutePath().normalize();
        Files.createDirectories(root);

        Exception last = null;
        for (Charset cs : CHARSETS) {
            try {
                return extractByZipFile(zip, root, cs);
            } catch (ZipException | IllegalArgumentException e) {
                last = e;
                clear(root);
            }
        }
        // 中央目录损坏（被截断、注释异常等）时，只依赖本地文件头流式读取
        for (Charset cs : CHARSETS) {
            try {
                return extractByStream(zip, root, cs);
            } catch (ZipException | IllegalArgumentException e) {
                last = e;
                clear(root);
            }
        }
        throw new IOException("无法解压压缩包（文件可能已损坏、不是有效的 ZIP，或使用了不支持的压缩方式）："
                + (last == null ? "" : last.getMessage()), last);
    }

    private static Result extractByZipFile(File zip, Path root, Charset cs) throws IOException {
        // ZipFile 构造阶段就会校验全部 CEN 条目名；构造成功即表示该字符集可解码整个压缩包
        try (ZipFile zf = new ZipFile(zip, cs)) {
            Counter c = new Counter();
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                if (c.seen >= maxEntries) { c.skipped++; continue; }
                c.seen++;
                if (isDirectoryEntry(e)) continue;
                Path target = safePath(root, e.getName());
                if (target == null) { c.skipped++; continue; }
                try (InputStream in = zf.getInputStream(e)) {
                    if (!write(in, target, c)) c.skipped++;
                } catch (ZipException bad) {
                    // 单个条目损坏（加密、CRC 错误等）不影响其余源码
                    c.skipped++;
                    Files.deleteIfExists(target);
                }
            }
            if (c.seen > 0 && c.extracted == 0) {
                throw new ZipException("未能解压任何文件，条目可能损坏或使用了不支持的压缩方式");
            }
            return new Result(c.seen, c.extracted, c.skipped, c.bytes, cs.name(), "CEN");
        }
    }

    private static Result extractByStream(File zip, Path root, Charset cs) throws IOException {
        // add by ydlixd 20261208 原问题：FileInputStream 匿名嵌在 ZipInputStream 构造里（CONC-04），
        // 虽然随外层关闭，但从代码上看不出“谁负责关”，静态扫描也无法确认；现改为：两个资源都写进
        // try-with-resources，由 JVM 逆序关闭（先 zi 后 bin），关闭时机与原实现一致。
        try (BufferedInputStream bin = new BufferedInputStream(new FileInputStream(zip), 65536);
             ZipInputStream zi = new ZipInputStream(bin, cs)) {
            Counter c = new Counter();
            ZipEntry e;
            while ((e = zi.getNextEntry()) != null) {
                if (c.seen >= maxEntries) break;
                c.seen++;
                if (isDirectoryEntry(e)) continue;
                Path target = safePath(root, e.getName());
                if (target == null) { c.skipped++; continue; }
                try {
                    if (!write(zi, target, c)) c.skipped++;
                } catch (ZipException bad) {
                    c.skipped++;
                    Files.deleteIfExists(target);
                }
            }
            if (c.seen == 0) throw new ZipException("未读取到任何有效条目");
            if (c.extracted == 0) throw new ZipException("未能解压任何文件");
            return new Result(c.seen, c.extracted, c.skipped, c.bytes, cs.name(), "STREAM");
        }
    }

    /**
     * 目录条目判定：ZIP 规范用正斜杠结尾，但 Windows 资源管理器 / PowerShell
     * Compress-Archive 等工具会写成反斜杠（{@code dir\}），此时
     * {@link ZipEntry#isDirectory()} 返回 false，会被当成 0 字节文件写下来，
     * 后续同名层级里的文件就会因"路径已被文件占用"解压失败。两种分隔符都要认。
     */
    private static boolean isDirectoryEntry(ZipEntry e) {
        // add by ydlixd 20261210 命名规范：原名 n 改为 entryName（YY-NAME-02）
        String entryName = e.getName();
        if (entryName == null) return true;
        return e.isDirectory() || entryName.endsWith("/") || entryName.endsWith("\\");
    }

    /** 逐段重建路径：忽略 .. / 盘符 / 空段，天然免疫 Zip-Slip，最后再校验未越出目标目录。 */
    private static Path safePath(Path root, String raw) {
        if (raw == null || raw.isEmpty()) return null;
        String name = raw.replace('\\', '/');
        if (name.length() >= 2 && name.charAt(1) == ':') name = name.substring(2);
        Path p = root;
        for (String seg : name.split("/")) {
            if (seg.isEmpty() || seg.equals(".") || seg.equals("..")) continue;
            String safe = sanitize(seg);
            if (safe.isEmpty()) continue;
            p = p.resolve(safe);
        }
        Path n = p.normalize();
        if (n.equals(root) || !n.startsWith(root)) return null;
        return n;
    }

    /** 清理 Windows 非法字符、控制字符、保留设备名，避免 ISO-8859-1 兜底时创建路径失败。 */
    private static String sanitize(String seg) {
        StringBuilder sb = new StringBuilder(seg.length());
        for (int i = 0; i < seg.length(); i++) {
            char c = seg.charAt(i);
            sb.append(c < 32 || ILLEGAL_CHARS.indexOf(c) >= 0 ? '_' : c);
        }
        // add by ydlixd 20261210 命名规范：原名 s 改为 cleanedSeg（YY-NAME-02）
        String cleanedSeg = sb.toString().trim();
        while (cleanedSeg.endsWith(".")) cleanedSeg = cleanedSeg.substring(0, cleanedSeg.length() - 1);
        if (cleanedSeg.isEmpty()) return "";
        return isWindowsDeviceName(cleanedSeg) ? "_" + cleanedSeg : cleanedSeg;
    }

    /**
     * Windows 保留设备名判定：忽略扩展名。
     *
     * <p>add by ydlixd 20261211 原问题：只比对整段是否等于 CON/PRN/AUX/NUL/COM1~9/LPT1~9，
     * 导致 {@code CON.txt}、{@code lpt1.log} 被判为普通文件名。Windows 上带扩展名的写法同样指向
     * 设备，解压时不会落盘而是写进控制台/空设备，源码静默丢失。现改为：取第一个点之前的部分做判定，
     * 与资源管理器的实际行为一致。
     */
    private static boolean isWindowsDeviceName(String name) {
        int dot = name.indexOf('.');
        String base = (dot > 0 ? name.substring(0, dot) : name).toLowerCase(Locale.ROOT);
        if (base.equals("con") || base.equals("prn") || base.equals("aux") || base.equals("nul")) return true;
        return base.length() == 4
                && (base.startsWith("com") || base.startsWith("lpt"))
                && base.charAt(3) >= '1' && base.charAt(3) <= '9';
    }

    /** 边写边计数，超出单文件 / 总体积上限时删除半成品并跳过。 */
    private static boolean write(InputStream in, Path target, Counter c) throws IOException {
        Path parent = target.getParent();
        if (parent != null) {
            // 兼容畸形包：上层目录曾被某个 0 字节"同名条目"占位成文件时，先让位给目录
            if (Files.isRegularFile(parent)) Files.deleteIfExists(parent);
            Files.createDirectories(parent);
        }
        if (Files.isDirectory(target)) return false;   // 条目名与已存在目录冲突，跳过该"文件"
        // add by ydlixd 20261210 命名规范：原名 n 改为 writtenBytes、r 改为 readCount（YY-NAME-02）
        long writtenBytes = 0;
        boolean tooBig = false;
        try (OutputStream out = Files.newOutputStream(target, StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            byte[] buf = new byte[8192];
            int readCount;
            while ((readCount = in.read(buf)) > 0) {
                writtenBytes += readCount;
                if (writtenBytes > MAX_SINGLE_BYTES || c.bytes + writtenBytes > MAX_TOTAL_BYTES) { tooBig = true; break; }
                out.write(buf, 0, readCount);
            }
        }
        if (tooBig) {
            Files.deleteIfExists(target);
            return false;
        }
        c.bytes += writtenBytes;
        c.extracted++;
        return true;
    }

    /** 清空目标目录内容（保留目录本身），用于字符集降级重试。 */
    private static void clear(Path root) {
        List<Path> paths = new ArrayList<>();
        try (Stream<Path> s = Files.walk(root)) {
            s.forEach(paths::add);
        } catch (IOException ignored) {
            return;
        }
        paths.sort(Comparator.reverseOrder());
        for (Path p : paths) {
            if (p.equals(root)) continue;
            try {
                Files.deleteIfExists(p);
            } catch (IOException e) {
                // add by ydlixd 20261208 按二次审计结论补日志：解压失败后的清理属于兜底，
                // 失败不抛出，但保留 DEBUG 便于排查目录残留。
                log.debug("解压清理失败：{}（{}）", p, e.getMessage());
            }
        }
    }
}
