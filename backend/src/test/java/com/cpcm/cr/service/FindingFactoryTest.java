package com.cpcm.cr.service;

import com.cpcm.cr.entity.Finding;
import com.cpcm.cr.util.CommentFilter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 问题明细构造测试（add by ydlixd 20261211）。
 *
 * <p>从 ScanService 抽出 FindingFactory 后，这几条不变量必须保持：
 * 证据脱敏、长度截断、行号口径、片段取行、注释命中过滤。
 */
class FindingFactoryTest {

    // ------------------------------------------------------------------
    // 构造与脱敏
    // ------------------------------------------------------------------

    @Test
    @DisplayName("构造：字段完整写入，属性固定为「存量」")
    void buildsFindingWithAllFields() {
        Finding f = FindingFactory.of("T1", "SEC-01", "R0", "高", "安全合规", "后端",
                "明文凭据", "CWE-798", "描述", "src/A.java", 12, "password=abc", "改用配置中心");

        assertEquals("T1", f.getTaskId());
        assertEquals("SEC-01", f.getSkillId());
        assertEquals("R0", f.getRuleId());
        assertEquals("高", f.getSeverity());
        assertEquals("安全合规", f.getCategory());
        assertEquals("后端", f.getSide());
        assertEquals("明文凭据", f.getTitle());
        assertEquals("CWE-798", f.getBasis());
        assertEquals("描述", f.getDescription());
        assertEquals("src/A.java", f.getFilePath());
        assertEquals(12, f.getLineNo());
        assertEquals("改用配置中心", f.getRemediation());
        assertEquals("存量", f.getAttribute());
    }

    @Test
    @DisplayName("证据入库前必须脱敏：明文口令不得原样落库")
    void masksEvidence() {
        Finding f = FindingFactory.of("T1", "SEC-01", "R0", "高", "安全合规", "后端",
                "t", "b", "d", "A.java", 1, "db.password=SuperSecret123", "r");

        assertFalse(f.getEvidence().contains("SuperSecret123"), "证据不得包含明文口令：" + f.getEvidence());
        assertFalse(f.getSnippet().contains("SuperSecret123"), "片段不得包含明文口令：" + f.getSnippet());
    }

    @Test
    @DisplayName("证据超过 4000 字截断，片段超过 2000 字截断")
    void truncatesLongEvidence() {
        String longText = "x".repeat(6000);
        Finding f = FindingFactory.of("T1", "S", "R", "低", "c", "后端", "t", "b", "d", "A.java", 1, longText, "r");

        assertEquals(FindingFactory.MAX_EVIDENCE, f.getEvidence().length());
        assertEquals(FindingFactory.MAX_SNIPPET, f.getSnippet().length());
    }

    @Test
    @DisplayName("证据为 null 时按空串处理，不抛异常")
    void handlesNullEvidence() {
        Finding f = FindingFactory.of("T1", "S", "R", "低", "c", "后端", "t", "b", "d", "A.java", 1, null, "r");
        assertEquals("", f.getEvidence());
        assertEquals("", f.getSnippet());
    }

    // ------------------------------------------------------------------
    // 行号与片段
    // ------------------------------------------------------------------

    @Test
    @DisplayName("行号：从 1 开始，只按 \\n 计数")
    void computesLineNumber() {
        String content = "line1\nline2\nline3";
        assertEquals(1, FindingFactory.lineOf(content, 0));
        assertEquals(1, FindingFactory.lineOf(content, 4));
        assertEquals(2, FindingFactory.lineOf(content, 6));
        assertEquals(3, FindingFactory.lineOf(content, 12));
    }

    @Test
    @DisplayName("行号：CRLF 不额外加行（与原先口径一致）")
    void crlfCountsAsOneLineBreak() {
        String content = "a\r\nb\r\nc";
        assertEquals(1, FindingFactory.lineOf(content, 0));
        assertEquals(2, FindingFactory.lineOf(content, 3));
        assertEquals(3, FindingFactory.lineOf(content, 6));
    }

    @Test
    @DisplayName("行号：空内容与越界位置返回 1，不抛异常")
    void handlesEmptyAndOutOfRange() {
        assertEquals(1, FindingFactory.lineOf(null, 0));
        assertEquals(1, FindingFactory.lineOf("", 5));
        assertEquals(1, FindingFactory.lineOf("abc", 999));
    }

    @Test
    @DisplayName("片段：取命中所在整行并去空白")
    void extractsSnippet() {
        String content = "class A {\n    int x = 1;   \n}";
        assertEquals("int x = 1;", FindingFactory.snippet(content, 15));
        assertEquals("class A {", FindingFactory.snippet(content, 0));
        assertEquals("}", FindingFactory.snippet(content, content.length() - 1));
    }

    @Test
    @DisplayName("片段：超长行截断到 200 字")
    void truncatesLongLine() {
        String content = "y".repeat(500);
        assertEquals(FindingFactory.MAX_LINE_SNIPPET, FindingFactory.snippet(content, 0).length());
    }

    @Test
    @DisplayName("片段：空内容返回空串")
    void snippetOfEmptyContent() {
        assertEquals("", FindingFactory.snippet(null, 0));
        assertEquals("", FindingFactory.snippet("", 0));
    }

    // ------------------------------------------------------------------
    // 注释区间
    // ------------------------------------------------------------------

    @Test
    @DisplayName("忽略注释关闭时返回 null")
    void returnsNullWhenIgnoreCommentsOff() {
        assertNull(FindingFactory.commentMap(new HashMap<>(), new File("A.java"), "A.java", "// x", false));
    }

    @Test
    @DisplayName("忽略注释开启时按文件缓存，同一文件只计算一次")
    void cachesCommentMapPerFile() {
        Map<File, CommentFilter.CommentMap> cache = new HashMap<>();
        File f = new File("A.java");

        CommentFilter.CommentMap first = FindingFactory.commentMap(cache, f, "A.java", "// x", true);
        CommentFilter.CommentMap second = FindingFactory.commentMap(cache, f, "A.java", "// y", true);

        assertNotNull(first);
        assertTrue(first == second, "同一文件必须复用缓存实例");
        assertEquals(1, cache.size());
    }

    @Test
    @DisplayName("忽略注释开启但缓存为 null 时仍能返回结果")
    void worksWithoutCache() {
        assertNotNull(FindingFactory.commentMap(null, new File("A.java"), "A.java", "// x", true));
    }

    // ------------------------------------------------------------------
    // 注释命中过滤
    // ------------------------------------------------------------------

    @Test
    @DisplayName("注释中的命中被跳过，返回代码区的第一个命中")
    void skipsCommentedMatches() {
        String content = "// password=1\nString p = password;";
        Matcher m = Pattern.compile("password").matcher(content);
        CommentFilter.CommentMap comments = CommentFilter.of("A.java", content);
        AtomicInteger skipped = new AtomicInteger();

        int hit = FindingFactory.firstCodeMatch(m, comments, skipped);

        assertTrue(hit > 0, "应命中代码区而不是注释区");
        assertTrue(skipped.get() >= 1, "注释区的命中应被计数");
    }

    @Test
    @DisplayName("全部命中都在注释里时返回 -1")
    void returnsMinusOneWhenAllCommented() {
        String content = "// password=1\n// password=2";
        Matcher m = Pattern.compile("password").matcher(content);
        CommentFilter.CommentMap comments = CommentFilter.of("A.java", content);
        AtomicInteger skipped = new AtomicInteger();

        assertEquals(-1, FindingFactory.firstCodeMatch(m, comments, skipped));
        assertEquals(2, skipped.get());
    }

    @Test
    @DisplayName("无注释信息时按普通匹配返回第一个命中")
    void matchesWithoutCommentInfo() {
        Matcher m = Pattern.compile("abc").matcher("xxabcxx");
        assertEquals(2, FindingFactory.firstCodeMatch(m, null, null));
    }
}
