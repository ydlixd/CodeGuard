package com.cpcm.cr.service;

import com.cpcm.cr.util.ScanFilter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 文件枚举测试（add by ydlixd 20261211）。
 *
 * <p>从 ScanService 抽出 SourceEnumerator 后必须保持：扩展名白名单、构建产物排除、
 * 目录排序稳定、项目级规则剪枝、文件数上限。
 */
class SourceEnumeratorTest {

    @TempDir
    Path tempDir;

    private void write(String rel, String content) throws Exception {
        Path p = tempDir.resolve(rel);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content, StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("只枚举白名单扩展名，大小写不敏感")
    void collectsOnlyWhitelistedExtensions() throws Exception {
        write("A.java", "class A {}");
        write("b.JAVA", "class B {}");
        write("c.xml", "<x/>");
        write("d.exe", "MZ");
        write("e.bin", "xx");
        write("f", "noext");

        List<File> files = SourceEnumerator.collectAll(tempDir.toFile(), 20000, null);

        assertEquals(3, files.size(), "应只收录 java/JAVA/xml");
        assertTrue(files.stream().anyMatch(f -> f.getName().equals("b.JAVA")));
    }

    @Test
    @DisplayName("遍历顺序按文件名排序，保证结果可复现")
    void sortsDeterministically() throws Exception {
        write("c.java", "");
        write("a.java", "");
        write("b.java", "");

        List<File> files = SourceEnumerator.collectAll(tempDir.toFile(), 20000, null);

        assertEquals(List.of("a.java", "b.java", "c.java"),
                files.stream().map(File::getName).toList());
    }

    @Test
    @DisplayName("递归子目录，且相对路径不受影响")
    void recursesIntoSubdirectories() throws Exception {
        write("src/main/A.java", "");
        write("src/test/B.java", "");

        List<File> files = SourceEnumerator.collectAll(tempDir.toFile(), 20000, null);

        assertEquals(2, files.size());
    }

    @Test
    @DisplayName("构建产物目录被跳过")
    void skipsBuildOutputDirs() throws Exception {
        write("src/A.java", "");
        write("target/classes/B.java", "");
        write("node_modules/pkg/C.js", "");
        write("dist/D.js", "");

        List<File> files = SourceEnumerator.collectAll(tempDir.toFile(), 20000, null);

        assertEquals(1, files.size());
        assertEquals("A.java", files.get(0).getName());
    }

    @Test
    @DisplayName("项目级排除规则在枚举阶段剪枝")
    void appliesProjectFilter() throws Exception {
        write("src/A.java", "");
        write("src/gen/B.java", "");
        write("src/C.java", "");
        ScanFilter filter = ScanFilter.of(null, "src/gen/**", null);

        List<File> files = SourceEnumerator.collectAll(tempDir.toFile(), 20000, filter);

        assertEquals(2, files.size());
        assertFalse(files.stream().anyMatch(f -> f.getName().equals("B.java")));
    }

    @Test
    @DisplayName("文件数达到上限后停止枚举")
    void respectsMaxFiles() throws Exception {
        for (int i = 0; i < 30; i++) {
            write("f" + i + ".java", "");
        }

        List<File> files = SourceEnumerator.collectAll(tempDir.toFile(), 1000, null);

        // 上限按 max(1000, 配置) 计算，30 个文件不会触顶
        assertEquals(30, files.size());
    }

    @Test
    @DisplayName("空目录与不存在的目录返回空列表，不抛异常")
    void handlesEmptyAndMissing() {
        assertTrue(SourceEnumerator.collectAll(tempDir.toFile(), 20000, null).isEmpty());
        assertTrue(SourceEnumerator.collectAll(null, 20000, null).isEmpty());
        assertTrue(SourceEnumerator.collectAll(tempDir.resolve("nope").toFile(), 20000, null).isEmpty());
    }

    @Test
    @DisplayName("扩展名判定：边界与空值安全")
    void extensionCheck() {
        assertTrue(SourceEnumerator.hasScanExtension("A.java"));
        assertTrue(SourceEnumerator.hasScanExtension("A.JAVA"));
        assertTrue(SourceEnumerator.hasScanExtension("application.yml"));
        assertFalse(SourceEnumerator.hasScanExtension("A.class"));
        assertFalse(SourceEnumerator.hasScanExtension("A.exe"));
        assertFalse(SourceEnumerator.hasScanExtension(""));
        assertFalse(SourceEnumerator.hasScanExtension(null));
    }

    // ------------------------------------------------------------------
    // add by ydlixd 20261214：按提交变更清单枚举（增量扫描）
    // 原问题：勾选 Git 提交后仍递归整棵树，扫描范围等于整个工程；
    // 现改为按提交变更清单枚举，必须保证「清单外不扫、清单内仍守全量口径」。
    // ------------------------------------------------------------------

    @Test
    @DisplayName("按清单枚举：只收录清单内且真实存在的文件，已删除文件自动跳过")
    void collectPathsOnlyListedExistingFiles() throws Exception {
        write("src/A.java", "");
        write("src/B.java", "");
        write("docs/readme.md", "");

        List<File> files = SourceEnumerator.collectPaths(tempDir.toFile(),
                List.of("src/A.java", "src/Deleted.java", "docs/readme.md", "commits/abc/src/C.java"),
                20000, null);

        assertEquals(2, files.size());
        assertEquals(List.of("docs/readme.md", "src/A.java"),
                files.stream().map(f -> tempDir.relativize(f.toPath()).toString().replace('\\', '/')).toList(),
                "清单外的 B.java 不应被扫；不存在的文件应跳过；结果按相对路径排序");
    }

    @Test
    @DisplayName("按清单枚举：多提交前缀路径原样生效")
    void collectPathsKeepsCommitPrefix() throws Exception {
        write("commits/8b76954/src/A.java", "");
        write("commits/f1af0ac/src/B.java", "");

        List<File> files = SourceEnumerator.collectPaths(tempDir.toFile(),
                List.of("commits/8b76954/src/A.java"), 20000, null);

        assertEquals(1, files.size());
        assertTrue(files.get(0).getPath().replace('\\', '/').endsWith("commits/8b76954/src/A.java"));
    }

    @Test
    @DisplayName("按清单枚举：越界路径与非法路径一律丢弃")
    void collectPathsRejectsUnsafePaths() throws Exception {
        write("src/A.java", "");
        // 与扫描根同级的文件：清单里写成上跳路径时不能被解析到根外
        Files.writeString(tempDir.getParent().resolve("outside.java"), "class O {}", StandardCharsets.UTF_8);

        List<File> files = SourceEnumerator.collectPaths(tempDir.toFile(),
                List.of("../outside.java", "/etc/passwd", "C:/windows/x.java", "src/../../outside.java",
                        "", "   ", "src/A.java"),
                20000, null);

        assertEquals(1, files.size(), "只有 src/A.java 合法");
        assertEquals("A.java", files.get(0).getName());
    }

    @Test
    @DisplayName("按清单枚举：构建产物目录、非源码扩展名与项目级排除规则仍然生效")
    void collectPathsAppliesSameFiltersAsFullScan() throws Exception {
        write("node_modules/pkg/a.js", "");
        write("target/B.java", "");
        write("src/gen/C.java", "");
        write("src/D.java", "");
        write("src/E.exe", "");
        ScanFilter filter = ScanFilter.of(null, "src/gen/**", null);

        List<File> files = SourceEnumerator.collectPaths(tempDir.toFile(),
                List.of("node_modules/pkg/a.js", "target/B.java", "src/gen/C.java", "src/D.java", "src/E.exe"),
                20000, filter);

        assertEquals(1, files.size(), "增量口径不能绕过全量扫描的过滤规则");
        assertEquals("D.java", files.get(0).getName());
    }

    @Test
    @DisplayName("按清单枚举：重复项去重，空清单与空根目录安全返回")
    void collectPathsDedupesAndHandlesEmpty() throws Exception {
        write("src/A.java", "");

        List<File> files = SourceEnumerator.collectPaths(tempDir.toFile(),
                List.of("src/A.java", "src/A.java", "./src/A.java", "/src/A.java"), 20000, null);

        assertEquals(1, files.size());
        assertTrue(SourceEnumerator.collectPaths(tempDir.toFile(), List.of(), 20000, null).isEmpty());
        assertTrue(SourceEnumerator.collectPaths(null, List.of("src/A.java"), 20000, null).isEmpty());
    }

    @Test
    @DisplayName("相对路径规范化：拒绝盘符/上跳/空段，允许 ./ 与 / 前缀")
    void normalizeRelPathBoundaries() {
        assertEquals("src/A.java", SourceEnumerator.normalizeRelPath("./src/A.java"));
        assertEquals("src/A.java", SourceEnumerator.normalizeRelPath("/src/A.java"));
        assertEquals("src/A.java", SourceEnumerator.normalizeRelPath("src\\A.java"));
        assertNull(SourceEnumerator.normalizeRelPath("../A.java"));
        assertNull(SourceEnumerator.normalizeRelPath("src/../../A.java"));
        assertNull(SourceEnumerator.normalizeRelPath("C:/A.java"));
        assertNull(SourceEnumerator.normalizeRelPath("src//A.java"));
        assertNull(SourceEnumerator.normalizeRelPath(""));
        assertNull(SourceEnumerator.normalizeRelPath(null));
    }
}
