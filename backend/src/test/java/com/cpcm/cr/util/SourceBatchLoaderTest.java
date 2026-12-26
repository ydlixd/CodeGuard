package com.cpcm.cr.util;

import com.cpcm.cr.entity.Finding;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 源码按批装载测试（add by ydlixd 20261211）。
 *
 * <p>原问题：扫描把全部文件一次性读入内存，峰值随工程总字节线性增长；分批改造最容易出
 * 三类问题——批次推进死循环、跨批漏文件、行数统计口径漂移。这里把这三条固化。
 */
class SourceBatchLoaderTest {

    @TempDir
    Path tempDir;

    private File write(String name, String content) throws Exception {
        Path p = tempDir.resolve(name);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content, StandardCharsets.UTF_8);
        return p.toFile();
    }

    // ------------------------------------------------------------------
    // 分批装载
    // ------------------------------------------------------------------

    @Test
    @DisplayName("按字节预算切批：每批不超预算，且所有文件恰好遍历一次")
    void splitsByBudgetWithoutLosingFiles() throws Exception {
        List<File> files = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            files.add(write("f" + i + ".java", "x".repeat(100)));
        }

        List<String> seen = new ArrayList<>();
        int from = 0;
        int batches = 0;
        while (from < files.size()) {
            SourceBatchLoader.Batch b = SourceBatchLoader.load(files, from, 250);
            assertTrue(b.nextIndex() > from, "批次下标必须严格前进，否则会死循环");
            // 每批最多 2 个 100 字节文件（250 字节预算）
            assertTrue(b.contents().size() <= 2, "单批不得超过字节预算");
            b.contents().keySet().forEach(f -> seen.add(f.getName()));
            from = b.nextIndex();
            batches++;
        }

        assertEquals(10, seen.size(), "所有文件都必须被装载一次");
        assertEquals(5, batches, "10 个 100 字节文件按 250 字节预算应切 5 批");
    }

    @Test
    @DisplayName("单个超大文件：批次仍能推进，不会卡死")
    void advancesOnOversizedSingleFile() throws Exception {
        List<File> files = List.of(write("huge.java", "x".repeat(5000)), write("small.java", "y"));

        SourceBatchLoader.Batch b = SourceBatchLoader.load(files, 0, 100);

        assertEquals(1, b.contents().size(), "预算不足时也至少装载一个文件");
        assertTrue(b.contents().containsKey(files.get(0)));
        assertEquals(1, b.nextIndex());
    }

    @Test
    @DisplayName("起始下标越界或列表为空时返回空批且不抛异常")
    void handlesEmptyAndOutOfRange() {
        assertTrue(SourceBatchLoader.load(null, 0, 100).contents().isEmpty());
        assertTrue(SourceBatchLoader.load(List.of(), 0, 100).contents().isEmpty());
        List<File> files = List.of(new File("a"));
        SourceBatchLoader.Batch b = SourceBatchLoader.load(files, 5, 100);
        assertTrue(b.contents().isEmpty());
        assertEquals(5, b.nextIndex());
    }

    @Test
    @DisplayName("预算为 0 或负数时按 1 字节处理，仍保证至少装载一个文件")
    void treatsNonPositiveBudgetAsOne() throws Exception {
        List<File> files = List.of(write("a.java", "hello"), write("b.java", "world"));

        SourceBatchLoader.Batch zero = SourceBatchLoader.load(files, 0, 0);
        assertEquals(1, zero.contents().size());

        SourceBatchLoader.Batch negative = SourceBatchLoader.load(files, 0, -100);
        assertEquals(1, negative.contents().size());
    }

    @Test
    @DisplayName("读取失败的文件被跳过，不影响同批其它文件")
    void skipsUnreadableFile() throws Exception {
        File ok = write("ok.java", "ok");
        File missing = tempDir.resolve("missing.java").toFile();

        SourceBatchLoader.Batch b = SourceBatchLoader.load(List.of(missing, ok), 0, 1024);

        assertTrue(b.contents().containsKey(ok));
        assertFalse(b.contents().containsKey(missing));
        assertEquals(2, b.nextIndex(), "下标仍需前进到列表末尾");
    }

    @Test
    @DisplayName("装载内容是 UTF-8 解码后的原文")
    void decodesUtf8() throws Exception {
        File f = write("cn.java", "// 中文注释\nclass A {}");
        SourceBatchLoader.Batch b = SourceBatchLoader.load(List.of(f), 0, 1024);
        assertEquals("// 中文注释\nclass A {}", b.contents().get(f));
    }

    // ------------------------------------------------------------------
    // 行数统计
    // ------------------------------------------------------------------

    @Test
    @DisplayName("行数口径与 split(\"\\\\R\", -1) 一致")
    void countsLinesLikeSplit() throws Exception {
        assertEquals(3, SourceBatchLoader.countLines(write("a.txt", "a\nb\n")), "末尾换行也算一行");
        assertEquals(2, SourceBatchLoader.countLines(write("b.txt", "a\nb")));
        assertEquals(1, SourceBatchLoader.countLines(write("c.txt", "")), "空文件按 1 行");
        assertEquals(3, SourceBatchLoader.countLines(write("d.txt", "a\r\nb\r\n")), "CRLF 只算一次");
        assertEquals(2, SourceBatchLoader.countLines(write("e.txt", "a\rb")), "单独的 CR 也是换行");
        assertEquals(1, SourceBatchLoader.countLines(write("f.txt", "single")));
    }

    // ------------------------------------------------------------------
    // 按需读取命中文件
    // ------------------------------------------------------------------

    @Test
    @DisplayName("只读取命中涉及的文件，且忽略重复路径")
    void readsOnlyFindingFiles() throws Exception {
        write("src/A.java", "class A {}");
        write("src/B.java", "class B {}");
        write("src/Other.java", "class Other {}");
        Path root = tempDir.resolve("src");

        Finding a1 = new Finding();
        a1.setFilePath("A.java");
        Finding a2 = new Finding();
        a2.setFilePath("./A.java".replace("./", ""));
        Finding b = new Finding();
        b.setFilePath("B.java");

        Map<File, String> map = SourceBatchLoader.readFindingsSources(root, List.of(a1, a2, b));

        assertEquals(2, map.size(), "重复路径只读一次");
        assertTrue(map.values().contains("class A {}"));
        assertTrue(map.values().contains("class B {}"));
    }

    @Test
    @DisplayName("路径越界（../）与不存在的文件被拒绝")
    void rejectsTraversalAndMissing() throws Exception {
        write("src/A.java", "class A {}");
        write("secret.txt", "secret");
        Path root = tempDir.resolve("src");

        Finding escape = new Finding();
        escape.setFilePath("../secret.txt");
        Finding missing = new Finding();
        missing.setFilePath("Nope.java");
        Finding ok = new Finding();
        ok.setFilePath("A.java");

        Map<File, String> map = SourceBatchLoader.readFindingsSources(root, List.of(escape, missing, ok));

        assertEquals(1, map.size(), "只应读到目录内的 A.java");
        assertFalse(map.values().contains("secret"));
    }

    @Test
    @DisplayName("根目录为空或清单为空时返回空 Map")
    void handlesEmptyFindings() {
        assertTrue(SourceBatchLoader.readFindingsSources(null, List.of()).isEmpty());
        assertTrue(SourceBatchLoader.readFindingsSources(tempDir, null).isEmpty());
        assertTrue(SourceBatchLoader.readFindingsSources(tempDir, List.of()).isEmpty());
    }

    @Test
    @DisplayName("反斜杠与前置斜杠路径都能正确解析")
    void normalizesSeparators() throws Exception {
        write("src/pkg/A.java", "class A {}");
        Path root = tempDir.resolve("src");

        Finding backslash = new Finding();
        backslash.setFilePath("pkg\\A.java");
        Finding leadingSlash = new Finding();
        leadingSlash.setFilePath("/pkg/A.java");

        Map<File, String> map = SourceBatchLoader.readFindingsSources(
                root, List.of(backslash, leadingSlash));

        assertEquals(1, map.size());
        assertNotNull(map.values().iterator().next());
    }
}
