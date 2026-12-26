package com.cpcm.cr.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 压缩包安全解压测试。
 *
 * <p>add by ydlixd 20261211：原问题——被审代码以 ZIP 上传，解压是唯一「外部字节直接落盘」的入口，
 * 却零测试。Zip-Slip、Windows 保留设备名、畸形目录条目三类问题一旦回归就是任意写文件或解压失败。
 * 现用真实 ZIP 字节固化这些边界，不依赖任何外部文件。
 */
class ZipSafeExtractorTest {

    @TempDir
    Path tempDir;

    // ------------------------------------------------------------------
    // 正常解压
    // ------------------------------------------------------------------

    @Test
    @DisplayName("正常 ZIP 解压：保留目录结构并统计条目数")
    void extractsNormalZip() throws Exception {
        Path zip = zipOf(
                entry("src/main/java/A.java", "class A {}"),
                entry("src/main/resources/app.yml", "a: 1"));

        ZipSafeExtractor.Result r = ZipSafeExtractor.extract(zip.toFile(), tempDir.resolve("out").toFile());

        assertEquals(2, r.extracted);
        assertTrue(Files.exists(tempDir.resolve("out/src/main/java/A.java")));
        assertEquals("class A {}", Files.readString(tempDir.resolve("out/src/main/java/A.java")));
        assertEquals(0, r.skipped);
    }

    @Test
    @DisplayName("目录条目（含反斜杠写法）不被当成 0 字节文件写出")
    void ignoresDirectoryEntries() throws Exception {
        Path zip = zipOf(
                entry("src/", ""),
                entry("src\\main\\", ""),
                entry("src/main/A.java", "class A {}"));

        ZipSafeExtractor.Result r = ZipSafeExtractor.extract(zip.toFile(), tempDir.resolve("out").toFile());

        assertEquals(1, r.extracted);
        assertTrue(Files.isDirectory(tempDir.resolve("out/src/main")));
    }

    // ------------------------------------------------------------------
    // Zip-Slip
    // ------------------------------------------------------------------

    @Test
    @DisplayName("Zip-Slip：../ 段被剥离，文件只能落在目标目录内")
    void blocksZipSlipTraversal() throws Exception {
        Path out = tempDir.resolve("out");
        Path zip = zipOf(
                entry("../../escaped.txt", "pwned"),
                entry("ok.txt", "fine"));

        ZipSafeExtractor.Result r = ZipSafeExtractor.extract(zip.toFile(), out.toFile());

        // 不得写到目标目录的父级
        assertFalse(Files.exists(tempDir.resolve("escaped.txt")), "不得写到目标目录之外");
        // 剥离 .. 后文件名本身仍保留，但被限制在 out 内部
        assertTrue(Files.exists(out.resolve("escaped.txt")));
        assertTrue(Files.exists(out.resolve("ok.txt")));
        assertEquals(2, r.extracted);
    }

    @Test
    @DisplayName("Zip-Slip：绝对路径与盘符前缀被剥离，不写到系统路径")
    void stripsAbsoluteAndDrivePrefix() throws Exception {
        Path out = tempDir.resolve("out");
        Path zip = zipOf(
                entry("/etc/passwd", "root"),
                entry("C:\\Windows\\evil.dll", "x"),
                entry("ok.txt", "fine"));

        ZipSafeExtractor.Result r = ZipSafeExtractor.extract(zip.toFile(), out.toFile());

        // 绝对路径被降级为相对路径，全部限制在 out 内
        assertTrue(Files.exists(out.resolve("etc/passwd")), "绝对路径应被限制在目标目录内");
        assertTrue(Files.exists(out.resolve("Windows/evil.dll")), "盘符应被剥离，文件留在目标目录内");
        assertTrue(Files.exists(out.resolve("ok.txt")));
        assertEquals(3, r.extracted);
    }

    @Test
    @DisplayName("只有 .. 段的条目被完全跳过，不产生空文件")
    void skipsPureTraversalEntry() throws Exception {
        Path out = tempDir.resolve("out");
        Path zip = zipOf(entry("..", ""), entry("../..", ""), entry("a.txt", "a"));

        ZipSafeExtractor.Result r = ZipSafeExtractor.extract(zip.toFile(), out.toFile());

        assertEquals(1, r.extracted);
        assertTrue(Files.exists(out.resolve("a.txt")));
    }

    // ------------------------------------------------------------------
    // 非法文件名
    // ------------------------------------------------------------------

    @Test
    @DisplayName("Windows 非法字符与保留设备名被清洗")
    void sanitizesIllegalNames() throws Exception {
        Path out = tempDir.resolve("out");
        Path zip = zipOf(
                entry("a<b>c.txt", "1"),
                entry("CON.txt", "2"),
                entry("dir/lpt1.log", "3"));

        ZipSafeExtractor.Result r = ZipSafeExtractor.extract(zip.toFile(), out.toFile());

        assertEquals(3, r.extracted);
        assertTrue(Files.exists(out.resolve("a_b_c.txt")));
        assertTrue(Files.exists(out.resolve("_CON.txt")));
        assertTrue(Files.exists(out.resolve("dir/_lpt1.log")));
    }

    // ------------------------------------------------------------------
    // 非法输入
    // ------------------------------------------------------------------

    @Test
    @DisplayName("非 ZIP 文件抛 IOException")
    void rejectsNonZip() throws Exception {
        Path notZip = tempDir.resolve("not.zip");
        Files.writeString(notZip, "this is not a zip");

        IOException ex = assertThrows(IOException.class,
                () -> ZipSafeExtractor.extract(notZip.toFile(), tempDir.resolve("out").toFile()));
        assertNotNull(ex.getMessage());
    }

    @Test
    @DisplayName("压缩包不存在时抛 IOException")
    void rejectsMissingFile() {
        assertThrows(IOException.class,
                () -> ZipSafeExtractor.extract(tempDir.resolve("nope.zip").toFile(), tempDir.resolve("out").toFile()));
    }

    // ------------------------------------------------------------------

    private record Entry(String name, byte[] data) { }

    private static Entry entry(String name, String content) {
        return new Entry(name, content.getBytes(StandardCharsets.UTF_8));
    }

    private Path zipOf(Entry... entries) throws IOException {
        Path zip = tempDir.resolve("in-" + System.nanoTime() + ".zip");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zip))) {
            for (Entry e : entries) {
                zos.putNextEntry(new ZipEntry(e.name()));
                zos.write(e.data());
                zos.closeEntry();
            }
        }
        return zip;
    }
}
