package com.cpcm.cr.service;

import com.cpcm.cr.entity.Finding;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 审计口径测试（add by ydlixd 20261211）。
 *
 * <p>从 {@code AuditService} 抽到 {@link AuditLabels} 后，这些口径直接决定
 * 「哪些文件优先修复」「推送按什么类别分组」「报告写什么来源」，必须逐条固化。
 */
class AuditLabelsTest {

    private static Finding finding(String category) {
        Finding f = new Finding();
        f.setCategory(category);
        return f;
    }

    @Test
    @DisplayName("类别：去重后按首次出现顺序以「、」连接")
    void categoriesAreDedupedInOrder() {
        assertEquals("安全合规、代码质量",
                AuditLabels.categoriesOf(List.of(finding("安全合规"), finding("代码质量"), finding("安全合规"))));
    }

    @Test
    @DisplayName("类别：全空或空列表回退为「其他」")
    void emptyCategoryFallsBack() {
        assertEquals("其他", AuditLabels.categoriesOf(List.of(finding(null), finding("  "))));
        assertEquals("其他", AuditLabels.categoriesOf(null));
        assertEquals("其他", AuditLabels.categoriesOf(List.of()));
    }

    @Test
    @DisplayName("类别：超长拼接按 300 字截断")
    void categoriesAreTruncated() {
        String longCategory = "类".repeat(200);
        String out = AuditLabels.categoriesOf(List.of(finding(longCategory), finding(longCategory + "别")));
        assertEquals(300, out.length());
    }

    @Test
    @DisplayName("主类别：取第一个分隔符之前的部分，兼容多种分隔写法")
    void primaryCategorySplitsOnAnySeparator() {
        assertEquals("安全合规", AuditLabels.primaryCategory("安全合规、代码质量"));
        assertEquals("安全合规", AuditLabels.primaryCategory("安全合规,代码质量"));
        assertEquals("安全合规", AuditLabels.primaryCategory("安全合规，代码质量"));
        assertEquals("安全合规", AuditLabels.primaryCategory("安全合规/代码质量"));
        assertEquals("安全合规", AuditLabels.primaryCategory("安全合规 代码质量"));
        assertEquals("安全合规", AuditLabels.primaryCategory("  安全合规  "));
        assertEquals("其他", AuditLabels.primaryCategory(null));
        assertEquals("其他", AuditLabels.primaryCategory("   "));
    }

    @Test
    @DisplayName("主类别：分隔符在开头时不切分（避免得到空类别）")
    void primaryCategoryIgnoresLeadingSeparator() {
        assertEquals("、代码质量", AuditLabels.primaryCategory("、代码质量"));
    }

    @Test
    @DisplayName("严重级别排序分：高 3 / 中 2 / 低 1 / 提示与未知 0")
    void severityScoreMatchesLevel() {
        assertEquals(3, AuditLabels.severityScore("高"));
        assertEquals(2, AuditLabels.severityScore("中"));
        assertEquals(1, AuditLabels.severityScore("低"));
        assertEquals(0, AuditLabels.severityScore("提示"));
        assertEquals(0, AuditLabels.severityScore(null));
    }

    @Test
    @DisplayName("来源展示名与仓库判定：git / svn / 压缩包")
    void sourceLabels() {
        assertEquals("SVN 仓库", AuditLabels.sourceLabel("svn"));
        assertEquals("Git 仓库", AuditLabels.sourceLabel("git"));
        assertEquals("压缩包", AuditLabels.sourceLabel("zip"));
        assertEquals("压缩包", AuditLabels.sourceLabel(null));

        org.junit.jupiter.api.Assertions.assertTrue(AuditLabels.isRepoSource("git"));
        org.junit.jupiter.api.Assertions.assertTrue(AuditLabels.isRepoSource("svn"));
        org.junit.jupiter.api.Assertions.assertFalse(AuditLabels.isRepoSource("zip"));
    }
}
