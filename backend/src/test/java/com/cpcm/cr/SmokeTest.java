package com.cpcm.cr;

import com.cpcm.cr.service.Permissions;
import com.cpcm.cr.util.ScanTypes;
import com.cpcm.cr.util.VersionUtils;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 冒烟测试：只覆盖纯函数（无 Spring 上下文、无数据库、无文件系统依赖），
 * 保证 `mvn test` 在任意机器上都能稳定跑通，作为质量门禁的最小基线。
 *
 * <p>add by ydlixd 20261208 原问题：QA-01 扫描报告“未发现 src/test 目录”，单元测试覆盖为零；
 * 现改为：补齐 src/test/java 与首个冒烟用例（pom 中已有 spring-boot-starter-test，未新增依赖、
 * 未改动构建配置）。仅断言既有公开纯函数的行为，不引入反射与外部资源。
 */
class SmokeTest {

    @Test
    @DisplayName("扫描类型：逗号列表规范化后保序去重")
    void normalizeCsvKeepsOrderAndDedupes() {
        assertEquals("security,code", ScanTypes.normalizeCsv("security,code"));
        // 重复项与首尾空白都要被吃掉
        assertEquals("security,code", ScanTypes.normalizeCsv(" security , code , security "));
        // 空入参按“代码扫描”处理
        assertEquals("code", ScanTypes.normalizeCsv(null));
        assertEquals("code", ScanTypes.normalizeCsv("  "));
    }

    @Test
    @DisplayName("扫描类型：别名与未知值都收敛到三类之一")
    void singleNormalizesAliases() {
        assertEquals(ScanTypes.typeSecurity, ScanTypes.normalize("sec"));
        assertEquals(ScanTypes.typeSecurity, ScanTypes.normalize("安全"));
        assertEquals(ScanTypes.typeComponent, ScanTypes.normalize("组件扫描"));
        // 未知值兜底为代码扫描，不抛异常
        assertEquals(ScanTypes.typeCode, ScanTypes.normalize("not-exist"));
        assertEquals(ScanTypes.typeCode, ScanTypes.normalize(null));
    }

    @Test
    @DisplayName("扫描类型：解析结果与展示名一致")
    void labelsMatchParsedTypes() {
        Set<String> parsed = ScanTypes.parse("security;component");
        assertEquals(2, parsed.size());
        assertEquals("安全扫描 + 组件扫描", ScanTypes.labelOf("security;component"));
        assertEquals("代码扫描", ScanTypes.label("unknown"));
        assertTrue(ScanTypes.fullScan("code"));
        assertFalse(ScanTypes.fullScan("security"));
    }

    @Test
    @DisplayName("扫描类型：分类归属判定（任一命中即算选中）")
    void matchesCategory() {
        assertTrue(ScanTypes.matches("security", "安全合规"));
        assertFalse(ScanTypes.matches("security", "代码质量"));
        assertTrue(ScanTypes.matches("component", "依赖组件"));
        // 代码扫描=全量，任何分类都命中
        assertTrue(ScanTypes.matches("code", "代码质量"));
    }

    @Test
    @DisplayName("版本比较：纯函数语义（不支持区间时返回不可比而不是抛异常）")
    void versionCompareIsSafe() {
        // 不假设具体返回值约定，只断言“不抛异常且结果自洽”
        int forward = VersionUtils.compare("1.2.3", "1.2.4");
        int backward = VersionUtils.compare("1.2.4", "1.2.3");
        assertTrue(forward < 0 || forward > 0, "两个不同版本必须能比较出大小");
        assertEquals(-Integer.signum(forward), Integer.signum(backward), "比较方向必须相反");
        assertEquals(0, VersionUtils.compare("1.2.0", "1.2"), "去掉尾部 0 后应视为相等");
    }

    @Test
    @DisplayName("权限常量：默认角色与权限集合非空")
    void permissionsAreDefined() {
        assertNotNull(Permissions.ALL, "权限全集不应为空");
        assertFalse(Permissions.ALL.isEmpty(), "权限全集应有至少一项");
        assertTrue(Permissions.ALL.contains(Permissions.SCAN_CREATE), "权限全集应包含 scan:create");
    }
}
