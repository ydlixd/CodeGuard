package com.cpcm.cr.util;

import com.cpcm.cr.entity.Finding;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 行内豁免标记测试（add by ydlixd 20261211）。
 *
 * <p>抽离后必须保证三件事：
 * ① 过滤口径与原实现一致（行级只豁免本行、文件级豁免整文件、不写规则名豁免全部）；
 * ② 被豁免的命中要能拿到明细（文件 / 行号 / 规则号），供扫描日志留档；
 * ③ 未命中豁免标记的文件不产生任何开销与副作用。
 */
class SuppressionFilterTest {

    private static Finding finding(String rel, int line, String rule) {
        Finding f = new Finding();
        f.setFilePath(rel);
        f.setLineNo(line);
        f.setRuleId(rule);
        return f;
    }

    /** 带证据的命中：正则技能一条问题可能覆盖同文件多处命中，行号只记证据首行。 */
    private static Finding findingWithEvidence(String rel, String rule, String evidence) {
        Finding f = finding(rel, 1, rule);
        f.setEvidence(evidence);
        f.setSnippet(evidence);
        return f;
    }

    private static Map<File, String> contents(String rel, String text) {
        Map<File, String> map = new HashMap<>();
        map.put(new File(rel), text);
        return map;
    }

    @Test
    @DisplayName("行级标记只豁免本行、只豁免指定规则")
    void lineLevelOnlyAffectsSameLineAndRule() {
        List<Finding> found = List.of(
                finding("A.java", 2, "SEC-04"),
                finding("A.java", 3, "SEC-04"),
                finding("A.java", 2, "QA-03"));
        Map<File, String> map = contents("A.java", "line1\nint x = 1; // codeguard:ignore SEC-04\nline3\n");

        SuppressionFilter.Result r = SuppressionFilter.apply(found, map, Path.of("."));

        assertEquals(2, r.kept().size());
        assertEquals(1, r.suppressed().size());
        SuppressionFilter.Suppressed s = r.suppressed().get(0);
        assertEquals(2, s.lineNo());
        assertEquals("SEC-04", s.ruleId());
    }

    @Test
    @DisplayName("文件级标记豁免整文件内指定规则，行号记为 null")
    void fileLevelSuppressesWholeFile() {
        List<Finding> found = List.of(
                finding("A.java", 10, "QA-03"),
                finding("A.java", 20, "QA-03"),
                finding("A.java", 30, "SEC-04"));
        Map<File, String> map = contents("A.java", "// codeguard:ignore-file QA-03\ncode\n");

        SuppressionFilter.Result r = SuppressionFilter.apply(found, map, Path.of("."));

        assertEquals(1, r.kept().size());
        assertEquals("SEC-04", r.kept().get(0).getRuleId());
        assertEquals(2, r.suppressed().size());
        assertNull(r.suppressed().get(0).lineNo(), "文件级豁免不绑定具体行号");
    }

    @Test
    @DisplayName("不写规则名时豁免该行全部规则")
    void rulelessMarkSuppressesAllRules() {
        List<Finding> found = List.of(
                finding("A.java", 1, "SEC-04"),
                finding("A.java", 1, "QA-03"),
                finding("A.java", 2, "SEC-04"));
        Map<File, String> map = contents("A.java", "int x; // codeguard:ignore\nint y;\n");

        SuppressionFilter.Result r = SuppressionFilter.apply(found, map, Path.of("."));

        assertEquals(1, r.kept().size());
        assertEquals(2, r.suppressed().size());
    }

    @Test
    @DisplayName("HTML 注释写法（--> 结尾）同样生效")
    void htmlCommentTerminator() {
        List<Finding> found = List.of(finding("a.html", 1, "FE-01"));
        Map<File, String> map = contents("a.html", "<!-- codeguard:ignore FE-01 -->\n<div/>\n");

        SuppressionFilter.Result r = SuppressionFilter.apply(found, map, Path.of("."));

        assertTrue(r.kept().isEmpty());
        assertEquals(1, r.suppressed().size());
    }

    @Test
    @DisplayName("没有标记时不改动命中，也不产生豁免明细")
    void noMarkKeepsEverything() {
        List<Finding> found = List.of(finding("A.java", 1, "SEC-04"));
        SuppressionFilter.Result r = SuppressionFilter.apply(found, contents("A.java", "int x;\n"), Path.of("."));

        assertEquals(1, r.kept().size());
        assertTrue(r.suppressed().isEmpty());
    }

    @Test
    @DisplayName("空命中直接返回，不读内容也不抛异常")
    void emptyInputIsSafe() {
        SuppressionFilter.Result r = SuppressionFilter.apply(null, null, Path.of("."));
        assertTrue(r.kept().isEmpty());
        assertTrue(r.suppressed().isEmpty());
    }

    @Test
    @DisplayName("不同文件的同名规则互不影响")
    void suppressionIsPerFile() {
        List<Finding> found = List.of(finding("A.java", 1, "SEC-04"), finding("B.java", 1, "SEC-04"));
        Map<File, String> map = new HashMap<>();
        map.put(new File("A.java"), "x // codeguard:ignore SEC-04\n");
        map.put(new File("B.java"), "x\n");

        SuppressionFilter.Result r = SuppressionFilter.apply(found, map, Path.of("."));

        assertEquals(1, r.kept().size());
        assertEquals("B.java", r.kept().get(0).getFilePath());
    }

    @Test
    @DisplayName("行级标记写在证据行上同样生效（命中行不是首行）")
    void lineMarkOnEvidenceRowIsHonored() {
        // 正则技能的问题 lineNo 固定为证据首行（1），真正命中在第 4 行
        Finding f = findingWithEvidence("A.java", "SEC-01",
                "A.java:4 private static final String PASSWORD = \"p\"; // codeguard:ignore SEC-01");
        Map<File, String> map = contents("A.java",
                "package demo;\n\nclass A {\n"
                        + "    private static final String PASSWORD = \"p\"; // codeguard:ignore SEC-01\n}\n");

        SuppressionFilter.Result r = SuppressionFilter.apply(List.of(f), map, Path.of("."));

        assertTrue(r.kept().isEmpty(), "证据行上的标记必须能豁免该条命中");
        assertEquals(1, r.suppressed().size());
        assertEquals(4, r.suppressed().get(0).lineNo(), "豁免明细要记录真正被豁免的行号");
    }

    @Test
    @DisplayName("部分证据行被豁免时只剔除该行，其余命中继续上报")
    void partialEvidenceSuppressionKeepsOtherHits() {
        Finding f = findingWithEvidence("A.java", "SEC-01",
                "A.java:3 String a = \"secret-a\";\n"
                        + "A.java:7 String b = \"secret-b\"; // codeguard:ignore SEC-01");
        Map<File, String> map = contents("A.java",
                "l1\nl2\nString a = \"secret-a\";\nl4\nl5\nl6\n"
                        + "String b = \"secret-b\"; // codeguard:ignore SEC-01\n");

        SuppressionFilter.Result r = SuppressionFilter.apply(List.of(f), map, Path.of("."));

        assertEquals(1, r.kept().size(), "未被豁免的命中必须保留");
        Finding kept = r.kept().get(0);
        assertEquals("A.java:3 String a = \"secret-a\";", kept.getEvidence(), "证据里不应再出现被豁免的行");
        assertEquals(3, kept.getLineNo(), "行号跟随第一条剩余证据");
        assertEquals(1, r.suppressed().size());
        assertEquals(7, r.suppressed().get(0).lineNo());
    }

    @Test
    @DisplayName("证据解析不出行号时（missing_dir 类问题）退回按 lineNo 判定")
    void unparsableEvidenceFallsBackToLineNo() {
        Finding f = findingWithEvidence("（项目根目录）", "QA-01", "（项目根目录）:1 缺失测试目录");
        Map<File, String> map = new HashMap<>();
        map.put(new File("（项目根目录）"), "x // codeguard:ignore QA-01\n");

        SuppressionFilter.Result r = SuppressionFilter.apply(List.of(f), map, Path.of("."));

        assertTrue(r.kept().isEmpty(), "退回 lineNo 判定后应能豁免");
        assertEquals(1, r.suppressed().size());
        assertEquals(1, r.suppressed().get(0).lineNo());
    }

    @Test
    @DisplayName("证据行上的标记只豁免指定规则，其它规则不受影响")
    void evidenceMarkOnlyAppliesToItsRule() {
        Finding other = findingWithEvidence("A.java", "QA-03",
                "A.java:5 int x = 1; // codeguard:ignore SEC-01");
        Map<File, String> map = contents("A.java", "l1\nl2\nl3\nl4\nint x = 1; // codeguard:ignore SEC-01\n");

        SuppressionFilter.Result r = SuppressionFilter.apply(List.of(other), map, Path.of("."));

        assertEquals(1, r.kept().size());
        assertTrue(r.suppressed().isEmpty());
    }
}
