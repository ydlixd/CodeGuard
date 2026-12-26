package com.cpcm.cr.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 规则正则安全测试（add by ydlixd 20261211）。
 *
 * <p>原问题：技能包规则来自外部 ZIP，旧实现只在「RE2 兼容性预筛」和「事后时间预算」上兜底，
 * 灾难性回溯一旦触发，扫描线程仍会被卡住直到预算耗尽。这里把静态判定的行为固化成断言：
 * 危险模式必须被识别、现有内置规则不得误报、安全编译不得把危险正则放行。
 */
class RegexSafetyTest {

    private final RegexSafety safety = new RegexSafety();

    // ------------------------------------------------------------------
    // 危险模式必须识别
    // ------------------------------------------------------------------

    @ParameterizedTest(name = "危险：{0}")
    @ValueSource(strings = {
            "(a+)+$",
            "(a*)*",
            "(a+)*",
            "(\\w+\\s?)*",
            "(?:x+)+",
            "^([a-z]+)*$",
            "(.*)*",
            "([0-9]+)*@",
            "(a+){2,}",
            "(\\d+)+"
    })
    @DisplayName("嵌套无界量词必须判定为灾难性回溯")
    void detectsNestedQuantifiers(String regex) {
        assertTrue(safety.isCatastrophic(regex), "应判定为危险：" + regex);
        assertNotNull(safety.riskyKind(regex));
    }

    @ParameterizedTest(name = "危险：{0}")
    @ValueSource(strings = {
            "(a|a)*",
            "(a|ab)*",
            "(ab|a)+",
            "(a|a|b)*"
    })
    @DisplayName("重复/重叠分支必须判定为灾难性回溯")
    void detectsOverlappingAlternation(String regex) {
        assertTrue(safety.isCatastrophic(regex), "应判定为危险：" + regex);
    }

    @Test
    @DisplayName("反向引用必须判定为危险")
    void detectsBackreference() {
        assertTrue(safety.isCatastrophic("(\\w+)\\s+\\1"));
        assertTrue(safety.isCatastrophic("(a)(b)\\2"));
        assertEquals("反向引用", safety.riskyKind("(a)\\1"));
    }

    @Test
    @DisplayName("双重转义的反斜杠不被误判为反向引用")
    void doesNotTreatEscapedBackslashAsBackreference() {
        // 正则字面量 \\1 表示「反斜杠 + 1」，不是反向引用
        assertFalse(safety.isCatastrophic("\\\\1"));
        assertFalse(safety.isCatastrophic("path\\\\1file"));
    }

    // ------------------------------------------------------------------
    // 安全模式不得误报
    // ------------------------------------------------------------------

    @ParameterizedTest(name = "安全：{0}")
    @ValueSource(strings = {
            "(<[^>]+>\\s*){0,4}?",
            "(?:0(?:\\.\\d+)?|[1-9]\\.\\d+)",
            "catch\\s*\\([^)]*\\)",
            "(?i)[A-Za-z0-9_]*(?:password|passwd|pwd|secret)",
            "(?!default\\s*:).{0,4000}",
            "\\b(TODO|FIXME|XXX)\\b",
            "(?:static\\s+)?(?:final\\s+)?SimpleDateFormat",
            "(?s)<artifactId>\\s*log4j-core\\s*</artifactId>\\s*(?:<[^>]+>\\s*){0,4}?<version>",
            "\\$\\{\\s*[a-zA-Z_][\\w.]*\\s*\\}",
            "(?i)@(get|post|request)mapping[^\\n]{0,120}(executeSql|execSql|sql)"
    })
    @DisplayName("有界重复与普通分组不得误报")
    void doesNotFlagSafePatterns(String regex) {
        assertFalse(safety.isCatastrophic(regex), "不应判定为危险：" + regex);
        assertNull(safety.riskyKind(regex));
    }

    @Test
    @DisplayName("空正则与 null 不判定为危险")
    void handlesBlankInput() {
        assertFalse(safety.isCatastrophic(null));
        assertFalse(safety.isCatastrophic(""));
        assertFalse(safety.isCatastrophic("   "));
        assertNull(safety.riskyKind(null));
    }

    @Test
    @DisplayName("字符类中的括号与竖线不参与分组判定")
    void ignoresCharClassContent() {
        assertFalse(safety.isCatastrophic("[(a|b)+]+"));
        assertFalse(safety.isCatastrophic("[\\(\\)\\|]*"));
    }

    // ------------------------------------------------------------------
    // 安全编译入口
    // ------------------------------------------------------------------

    @Test
    @DisplayName("compileSafe：危险正则返回 empty，不返回可执行 Pattern")
    void compileSafeRejectsCatastrophic() {
        Optional<Pattern> p = safety.compileSafe("(a+)+$", "test", "R1");
        assertTrue(p.isEmpty(), "危险正则不得被编译");
    }

    @Test
    @DisplayName("compileSafe：非法正则返回 empty")
    void compileSafeRejectsInvalid() {
        assertTrue(safety.compileSafe("(unclosed", "test", "R2").isEmpty());
        assertTrue(safety.compileSafe("[z-a]", "test", "R3").isEmpty());
    }

    @Test
    @DisplayName("compileSafe：安全正则正常编译")
    void compileSafeAcceptsSafe() {
        Optional<Pattern> p = safety.compileSafe("(?i)password\\s*=", "test", "R4");
        assertTrue(p.isPresent());
        assertTrue(p.get().matcher("PASSWORD =").find());
    }

    @Test
    @DisplayName("compileSafe：空输入返回 empty")
    void compileSafeHandlesBlank() {
        assertTrue(safety.compileSafe(null, "test", "R5").isEmpty());
        assertTrue(safety.compileSafe("  ", "test", "R6").isEmpty());
    }

    @Test
    @DisplayName("screenCatastrophic：批量筛出危险规则，保留顺序")
    void screensBatch() {
        List<String> bad = safety.screenCatastrophic(List.of(
                "safe\\s+pattern",
                "(a+)+$",
                "(b|b)*",
                "\\bTODO\\b"));
        assertEquals(2, bad.size());
        assertEquals("(a+)+$", bad.get(0));
        assertEquals("(b|b)*", bad.get(1));
    }

    @Test
    @DisplayName("screenCatastrophic：null 与空串被跳过")
    void screensBatchSkipsBlank() {
        assertTrue(safety.screenCatastrophic(null).isEmpty());
        assertTrue(safety.screenCatastrophic(List.of("", "  ")).isEmpty());
    }
}
