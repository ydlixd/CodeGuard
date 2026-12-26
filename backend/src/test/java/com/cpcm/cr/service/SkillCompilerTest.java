package com.cpcm.cr.service;

import com.cpcm.cr.entity.SkillRule;
import com.cpcm.cr.util.RegexSafety;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 技能编译测试（add by ydlixd 20261211）。
 *
 * <p>编译逻辑从 {@code ScanService} 拆到 {@link SkillCompiler} 后，扫描主流程只消费编译产物，
 * 因此这里必须把「字段兜底、max_files 落地、扩展名字面量转义、危险正则拒绝、明细规则启停」
 * 逐条固化——任何一条行为漂移都会直接改变扫描结果。
 */
class SkillCompilerTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final SkillService skillService = mock(SkillService.class);
    private final SkillCompiler compiler = new SkillCompiler(skillService, new RegexSafety());

    private static JsonNode skill(String json) {
        try {
            return JSON.readTree(json);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    @DisplayName("缺省字段有兜底：级别「中」、类别「代码质量」、后端、kind=regex")
    void defaultsAreFilled() {
        SkillCompiler.SkillCompiled c = compiler.compile("T1", skill("{\"id\":\"S1\",\"name\":\"规则一\"}"), null);

        assertEquals("S1", c.sid);
        assertEquals("规则一", c.title);
        assertEquals("中", c.severity);
        assertEquals("代码质量", c.category);
        assertEquals("后端", c.side);
        assertEquals("regex", c.kind);
        assertEquals(0, c.maxFiles, "未配置 max_files 时表示不限制");
    }

    @Test
    @DisplayName("max_files 生效；负数按 0（不限制）处理")
    void maxFilesIsRead() {
        assertEquals(30, compiler.compile("T1", skill("{\"id\":\"S1\",\"max_files\":30}"), null).maxFiles);
        assertEquals(0, compiler.compile("T1", skill("{\"id\":\"S1\",\"max_files\":-5}"), null).maxFiles);
    }

    @Test
    @DisplayName("扩展名按字面量转义：元字符不会当正则执行")
    void extensionsAreQuoted() {
        SkillCompiler.SkillCompiled c =
                compiler.compile("T1", skill("{\"id\":\"S1\",\"extensions\":[\".java\",\"a+b\"]}"), null);

        assertEquals(2, c.extensions.size());
        assertTrue(c.extensions.get(0).matcher("src/A.java").find());
        assertFalse(c.extensions.get(0).matcher("src/A.java.bak").find());
        // "a+b" 若未转义会匹配 "aab"；转义后只匹配字面量 "a+b"
        assertTrue(c.extensions.get(1).matcher("x a+b").find());
        assertFalse(c.extensions.get(1).matcher("x aab").find());
    }

    @Test
    @DisplayName("规则按出现顺序编号 R0/R1，危险正则被拒绝且不占编号")
    void rulesAreCompiledSafely() {
        SkillCompiler.SkillCompiled c = compiler.compile("T1", skill("{\"id\":\"S1\",\"rules\":["
                + "{\"pattern\":\"safe1\"},{\"pattern\":\"(a+)+$\"},{\"pattern\":\"safe3\"}]}"), null);

        assertEquals(2, c.fileRules.size(), "危险正则必须被丢弃");
        assertEquals(List.of("R0", "R2"), c.ruleIds, "编号仍按原始下标，便于定位到技能定义里的第几条");
        assertTrue(c.fileRules.get(1).matcher("safe3").find());
    }

    @Test
    @DisplayName("明细规则启停：停用的规则号进入 disabledRules")
    void disabledRulesAreCollected() {
        SkillRule off = new SkillRule();
        off.setRuleId("R0");
        off.setEnabled(false);
        SkillRule on = new SkillRule();
        on.setRuleId("R1");
        on.setEnabled(true);
        when(skillService.rules("S1")).thenReturn(List.of(off, on));

        SkillCompiler.SkillCompiled c = compiler.compile("T1", skill("{\"id\":\"S1\"}"), null);

        assertEquals(Set.of("R0"), c.disabledRules);
    }

    @Test
    @DisplayName("结构性规则：path_pattern 为空时回退到首条规则的 pattern")
    void structuralSourceFallsBackToFirstRule() {
        SkillCompiler.SkillCompiled c = compiler.compile("T1", skill(
                "{\"id\":\"S1\",\"kind\":\"missing_dir\",\"rules\":[{\"pattern\":\"^src/main/webapp$\"}]}"), null);

        assertEquals("^src/main/webapp$", c.structuralSource);
    }

    @Test
    @DisplayName("path_pattern 生效；危险路径正则不生效")
    void pathPatternIsCompiledSafely() {
        assertNotNull(compiler.compile("T1", skill("{\"id\":\"S1\",\"path_pattern\":\"\\\\.java$\"}"), null).pathRe);
        assertNull(compiler.compile("T1", skill("{\"id\":\"S1\",\"path_pattern\":\"(a+)+$\"}"), null).pathRe);
    }

    @Test
    @DisplayName("all_of / none_of 组合条件同样走安全编译")
    void combinationPatternsAreCompiledSafely() {
        SkillCompiler.SkillCompiled c = compiler.compile("T1", skill("{\"id\":\"S1\","
                + "\"all_of\":[\"class\\\\s+\\\\w+\",\"(x+)+$\"],\"none_of\":[\"interface\"]}"), null);

        assertEquals(1, c.allOf.length, "危险组合条件必须被丢弃");
        assertEquals(1, c.noneOf.length);
    }

    @Test
    @DisplayName("规则安全告警通过日志回调上报（只上报一次）")
    void incompatibleRulesAreReportedOnce() {
        StringBuilder logs = new StringBuilder();
        SkillCompiler.LogSink sink = (taskId, level, stage, message) ->
                logs.append(taskId).append('|').append(level).append('|').append(stage).append('|')
                        .append(message).append('\n');

        // 环视 RE2 不支持：compileSafe 会编译成功（java.util.regex 支持），但 screen 会命中告警
        compiler.compile("T1", skill("{\"id\":\"S1\",\"rules\":[{\"pattern\":\"(?<=a)b\"}]}"), sink);

        assertTrue(logs.toString().contains("规则安全"), logs.toString());
        assertEquals(1, logs.toString().lines().count());
    }

    @Test
    @DisplayName("技能包编译：停用的明细规则被跳过，未声明扩展名时回落到源码扩展名集合")
    void packCompilationHonorsTogglesAndDefaults() {
        SkillRule off = new SkillRule();
        off.setRuleId("停用规则");
        off.setEnabled(false);
        when(skillService.rules("P1")).thenReturn(List.of(off));

        SkillCompiler.PackCompiled c = compiler.compilePack(skill("{\"id\":\"P1\",\"name\":\"技能包\","
                + "\"rules\":["
                + "{\"label\":\"停用规则\",\"pattern\":\"a\"},"
                + "{\"label\":\"启用规则\",\"pattern\":\"b\"},"
                + "{\"label\":\"带扩展名\",\"pattern\":\"c\",\"extensions\":[\"java\",\".xml\"]}]}"));

        assertEquals(Set.of("启用规则", "带扩展名"), c.patterns.keySet());
        assertEquals(Set.of(".java", ".xml"), c.ruleExts.get("带扩展名"), "扩展名统一补前导点");
        assertEquals(SkillCompiler.PACK_DEFAULT_EXT, c.ruleExts.get("启用规则"));
    }

    @Test
    @DisplayName("技能包编译：危险正则整条规则被跳过")
    void packDropsCatastrophicRule() {
        SkillCompiler.PackCompiled c = compiler.compilePack(skill("{\"id\":\"P1\",\"rules\":["
                + "{\"label\":\"危险\",\"pattern\":\"(a+)+$\"},{\"label\":\"安全\",\"pattern\":\"a\"}]}"));

        assertEquals(Set.of("安全"), c.patterns.keySet());
        assertNull(c.meta.get("危险"));
    }
}
