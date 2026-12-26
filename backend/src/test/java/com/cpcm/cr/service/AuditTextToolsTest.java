package com.cpcm.cr.service;

import com.cpcm.cr.entity.Finding;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 审计文本工具测试（add by ydlixd 20261211）。
 *
 * <p>这些方法直接决定「模型给的片段能否安全替换回源码」：定位错行会改错位置，
 * 唯一匹配失效会误改同名代码，注释样式选错会让文件编译失败。全部固化为断言。
 */
class AuditTextToolsTest {

    private static Finding finding(String evidence, Integer lineNo) {
        Finding f = new Finding();
        f.setEvidence(evidence);
        f.setLineNo(lineNo);
        return f;
    }

    // ------------------------------------------------------------------
    // locationLine
    // ------------------------------------------------------------------

    @Test
    @DisplayName("行号优先取证据文本里的真实位置")
    void prefersLineFromEvidence() {
        assertEquals(123, AuditTextTools.locationLine(finding("src/A.java:123 password=1", 1)));
    }

    @Test
    @DisplayName("证据里没有行号时退回 Finding.lineNo")
    void fallsBackToFindingLineNo() {
        assertEquals(42, AuditTextTools.locationLine(finding("no line info", 42)));
        assertEquals(7, AuditTextTools.locationLine(finding(null, 7)));
    }

    @Test
    @DisplayName("行号缺失或非法时返回 1，不抛异常")
    void defaultsToOne() {
        assertEquals(1, AuditTextTools.locationLine(null));
        assertEquals(1, AuditTextTools.locationLine(finding(null, null)));
        assertEquals(1, AuditTextTools.locationLine(finding(null, 0)));
        assertEquals(1, AuditTextTools.locationLine(finding(null, -5)));
    }

    @Test
    @DisplayName("证据里的 0 行号不被采用")
    void ignoresZeroLineInEvidence() {
        assertEquals(9, AuditTextTools.locationLine(finding("A.java:0 x", 9)));
    }

    // ------------------------------------------------------------------
    // windowOf
    // ------------------------------------------------------------------

    @Test
    @DisplayName("窗口取目标行前后各 N 行")
    void takesContextWindow() {
        String content = "l1\nl2\nl3\nl4\nl5";
        String w = AuditTextTools.windowOf(content, 3, 1);
        assertEquals("l2\nl3\nl4\n", w);
    }

    @Test
    @DisplayName("窗口在文件首尾自动收窄，不越界")
    void clampsAtBoundaries() {
        String content = "l1\nl2\nl3";
        assertEquals("l1\nl2\n", AuditTextTools.windowOf(content, 1, 1));
        assertEquals("l2\nl3\n", AuditTextTools.windowOf(content, 3, 1));
    }

    @Test
    @DisplayName("越界行号被夹到有效范围")
    void clampsOutOfRangeLine() {
        String content = "a\nb";
        assertTrue(AuditTextTools.windowOf(content, 999, 5).contains("b"));
        assertTrue(AuditTextTools.windowOf(content, -5, 5).contains("a"));
    }

    @Test
    @DisplayName("空内容返回空串")
    void windowOfNull() {
        assertEquals("", AuditTextTools.windowOf(null, 1, 1));
    }

    // ------------------------------------------------------------------
    // indexOfUnique
    // ------------------------------------------------------------------

    @Test
    @DisplayName("唯一命中返回精确位置")
    void findsUniqueMatch() {
        String content = "aaa\nbbb\nccc";
        assertEquals(4, AuditTextTools.indexOfUnique(content, "bbb"));
    }

    @Test
    @DisplayName("多处命中返回 -1（不允许猜位置）")
    void rejectsAmbiguousMatch() {
        String content = "x = 1;\ny = 2;\nx = 1;";
        assertEquals(-1, AuditTextTools.indexOfUnique(content, "x = 1;"));
    }

    @Test
    @DisplayName("行尾空白与换行差异可通过归一化匹配")
    void matchesAfterNormalization() {
        String content = "line1   \r\nline2\t\r\n";
        int pos = AuditTextTools.indexOfUnique(content, "line1\nline2");
        assertTrue(pos >= 0, "归一化后应能唯一定位");
    }

    @Test
    @DisplayName("不存在的内容返回 -1")
    void returnsMinusOneWhenMissing() {
        assertEquals(-1, AuditTextTools.indexOfUnique("abc", "zzz"));
    }

    @Test
    @DisplayName("空输入安全返回 -1")
    void handlesBlankInputs() {
        assertEquals(-1, AuditTextTools.indexOfUnique(null, "a"));
        assertEquals(-1, AuditTextTools.indexOfUnique("a", null));
        assertEquals(-1, AuditTextTools.indexOfUnique("a", ""));
    }

    // ------------------------------------------------------------------
    // normalizeText
    // ------------------------------------------------------------------

    @Test
    @DisplayName("归一化：统一换行、去行首尾空白与行尾制表/空格")
    void normalizesText() {
        assertEquals("a\nb", AuditTextTools.normalizeText("  a  \r\n\tb\t\r\n"));
        assertEquals("", AuditTextTools.normalizeText(null));
        assertEquals("", AuditTextTools.normalizeText("   "));
    }

    // ------------------------------------------------------------------
    // insertFixComment
    // ------------------------------------------------------------------

    @Test
    @DisplayName("Java 文件插入 // 注释，缩进与改动行对齐")
    void insertsSlashCommentWithIndent() {
        String before = "class A {\n    int x = 1;\n}";
        String after = "class A {\n    int x = 2;\n}";

        String out = AuditTextTools.insertFixComment("A.java", before, after, List.of(), "admin",
                "2026-12-11 10:00", "S-1", "qwen");

        assertTrue(out.contains("// 码盾（CodeGuard）修复点"));
        assertTrue(out.contains("修复人：admin"));
        assertTrue(out.contains("审计会话 S-1"));
        assertTrue(out.contains("    // "), "注释应与改动行同缩进");
    }

    @Test
    @DisplayName("XML 文件使用 <!-- -->，SQL 用 --，YAML 用 #")
    void usesLanguageSpecificCommentStyle() {
        String before = "a\nb";
        String after = "a\nc";

        assertTrue(AuditTextTools.insertFixComment("x.xml", before, after, List.of(), "u", "t", "s", "m")
                .contains("<!-- 码盾"));
        assertTrue(AuditTextTools.insertFixComment("x.sql", before, after, List.of(), "u", "t", "s", "m")
                .contains("-- 码盾"));
        assertTrue(AuditTextTools.insertFixComment("x.yml", before, after, List.of(), "u", "t", "s", "m")
                .contains("# 码盾"));
    }

    @Test
    @DisplayName("内容未变化时不插入注释")
    void skipsWhenUnchanged() {
        String same = "a\nb";
        assertEquals(same, AuditTextTools.insertFixComment("A.java", same, same, List.of(), "u", "t", "s", "m"));
    }

    @Test
    @DisplayName("注释里包含规则号与修复建议，且去重")
    void includesRulesAndRemediation() {
        Finding f1 = new Finding();
        f1.setRuleId("SEC-01");
        f1.setTitle("明文凭据");
        f1.setRemediation("改用配置中心");
        Finding f2 = new Finding();
        f2.setRuleId("SEC-01");
        Finding f3 = new Finding();
        f3.setSkillId("QA-03");

        String out = AuditTextTools.insertFixComment("A.java", "a\nb", "a\nc", List.of(f1, f2, f3),
                "admin", "t", "S", "m");

        assertTrue(out.contains("规则：SEC-01、QA-03"), "规则号应去重：" + out);
        assertTrue(out.contains("建议：改用配置中心"));
        assertTrue(out.contains("明文凭据"));
    }

    @Test
    @DisplayName("末尾追加改动时注释插在新增行之前（与原有行为一致）")
    void appendsBeforeNewLine() {
        String before = "line1";
        String after = "line1\nline2";

        String out = AuditTextTools.insertFixComment("A.java", before, after, List.of(), "u", "t", "s", "m");

        assertTrue(out.startsWith("line1\n"), "原有内容应保持不变");
        assertTrue(out.contains("// 码盾"));
        assertTrue(out.indexOf("// 码盾") < out.indexOf("line2"), "注释应位于新增行之前");
    }

    @Test
    @DisplayName("after 为 null 时原样返回")
    void handlesNullAfter() {
        assertEquals(null, AuditTextTools.insertFixComment("A.java", "a", null, List.of(), "u", "t", "s", "m"));
    }

    // ------------------------------------------------------------------
    // commentStyle
    // ------------------------------------------------------------------

    @Test
    @DisplayName("注释样式覆盖常见前后端与配置语言")
    void commentStyleCoverage() {
        assertEquals("xml", AuditTextTools.commentStyle("a.xml"));
        assertEquals("xml", AuditTextTools.commentStyle("a.jsp"));
        assertEquals("xml", AuditTextTools.commentStyle("a.vue"));
        assertEquals("xml", AuditTextTools.commentStyle("a.ftl"));
        assertEquals("hash", AuditTextTools.commentStyle("a.yml"));
        assertEquals("hash", AuditTextTools.commentStyle("a.properties"));
        assertEquals("hash", AuditTextTools.commentStyle("a.sh"));
        assertEquals("hash", AuditTextTools.commentStyle("a.toml"));
        assertEquals("sql", AuditTextTools.commentStyle("a.sql"));
        assertEquals("slash", AuditTextTools.commentStyle("a.java"));
        assertEquals("slash", AuditTextTools.commentStyle(null));
        assertFalse(AuditTextTools.commentStyle("a.md").equals("xml"), "md 不在原有 xml 列表内");
    }

    // ------------------------------------------------------------------
    // 模型回复代码提取 / 路径规范化（add by ydlixd 20261211 从 AuditService 迁入）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("代码提取：优先取第一个围栏代码块，忽略语言标记")
    void extractCodeFromFencedBlock() {
        String reply = "说明文字\n```java\nint a = 1;\n```\n补充说明";
        assertEquals("int a = 1;\n", AuditTextTools.extractCode(reply));
    }

    @Test
    @DisplayName("代码提取：回复本身就是围栏代码时去掉首尾围栏")
    void extractCodeFromBareFence() {
        String reply = "```\nint a = 1;\n```";
        assertEquals("int a = 1;\n", AuditTextTools.extractCode(reply));
    }

    @Test
    @DisplayName("代码提取：无围栏时整段作为源码；空白回复返回 null")
    void extractCodeWithoutFence() {
        assertEquals("int a = 1;", AuditTextTools.extractCode("  int a = 1;  "));
        assertNull(AuditTextTools.extractCode(null));
        assertNull(AuditTextTools.extractCode("   "));
    }

    @Test
    @DisplayName("路径规范化：绝对路径取 src 之后的相对路径，统一正斜杠并去掉前导斜杠")
    void normalizeRelAbsolutePath() {
        assertEquals("main/java/A.java", AuditTextTools.normalizeRel("D:\\proj\\src\\main\\java\\A.java"));
        assertEquals("main/java/A.java", AuditTextTools.normalizeRel("/proj/src/main/java/A.java"));
        assertEquals("A.java", AuditTextTools.normalizeRel("A.java"));
    }

    @Test
    @DisplayName("路径规范化：含 .. 的路径视为非法返回空串")
    void normalizeRelRejectsTraversal() {
        assertEquals("", AuditTextTools.normalizeRel("../../etc/passwd"));
        assertEquals("", AuditTextTools.normalizeRel("src/../../secret.txt"));
    }
}
