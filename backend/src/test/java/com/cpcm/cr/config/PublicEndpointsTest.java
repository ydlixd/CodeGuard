package com.cpcm.cr.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 免校验白名单测试（add by ydlixd 20261211）。
 *
 * <p>白名单是「未激活 / 未登录也能访问」的唯一入口，放宽一格就是越权风险。
 * 这里把三级的放行范围固化：授权级最窄、登录级与之一致、权限级额外放行个人会话接口。
 */
class PublicEndpointsTest {

    @Test
    @DisplayName("非 /api/ 请求（静态资源、前端路由）一律放行")
    void nonApiPathsPassAllLevels() {
        for (String p : new String[]{"/", "/index.html", "/assets/app.js", "/activate"}) {
            assertTrue(PublicEndpoints.isLicenseFree(p), p);
            assertTrue(PublicEndpoints.isLoginFree(p), p);
            assertTrue(PublicEndpoints.isPermissionFree(p), p);
        }
    }

    @Test
    @DisplayName("授权级只放行授权、登录、探活、元信息")
    void licenseFreeIsNarrow() {
        assertTrue(PublicEndpoints.isLicenseFree("/api/license/status"));
        assertTrue(PublicEndpoints.isLicenseFree("/api/license/activate"));
        assertTrue(PublicEndpoints.isLicenseFree("/api/auth/login"));
        assertTrue(PublicEndpoints.isLicenseFree("/api/auth/login/"), "兼容带尾斜杠的登录路径");
        assertTrue(PublicEndpoints.isLicenseFree("/api/health"));
        assertTrue(PublicEndpoints.isLicenseFree("/api/meta"));

        assertFalse(PublicEndpoints.isLicenseFree("/api/auth/me"), "个人会话接口必须登录");
        assertFalse(PublicEndpoints.isLicenseFree("/api/tasks"));
        assertFalse(PublicEndpoints.isLicenseFree("/api/scan/upload"));
    }

    @Test
    @DisplayName("登录级与授权级放行范围一致")
    void loginFreeEqualsLicenseFree() {
        for (String p : new String[]{"/api/license/status", "/api/auth/login", "/api/health",
                "/api/meta", "/api/tasks", "/api/auth/me", "/", "/index.html"}) {
            assertTrue(PublicEndpoints.isLoginFree(p) == PublicEndpoints.isLicenseFree(p), p);
        }
    }

    @Test
    @DisplayName("权限级额外放行个人会话接口，但不放行业务接口")
    void permissionFreeAddsPersonalApis() {
        assertTrue(PublicEndpoints.isPermissionFree("/api/auth/me"));
        assertTrue(PublicEndpoints.isPermissionFree("/api/auth/logout"));
        assertTrue(PublicEndpoints.isPermissionFree("/api/auth/password"));

        assertFalse(PublicEndpoints.isPermissionFree("/api/tasks"));
        assertFalse(PublicEndpoints.isPermissionFree("/api/skills"));
        assertFalse(PublicEndpoints.isPermissionFree("/api/users"));
    }

    @Test
    @DisplayName("null / 空路径不放行（避免异常调用被当成白名单）")
    void nullPathIsNotWhitelisted() {
        assertFalse(PublicEndpoints.isLicenseFree(null));
        assertFalse(PublicEndpoints.isPermissionFree(""));
    }

    @Test
    @DisplayName("SEC-21：前缀歧义不能放行（回归）")
    void noPrefixBypass() {
        assertFalse(PublicEndpoints.isPermissionFree("/api/auth/mexxx"),
                "startsWith 前缀匹配会误放行同前缀的业务接口");
        assertFalse(PublicEndpoints.isPermissionFree("/api/auth/logout-all"));
        assertFalse(PublicEndpoints.isLicenseFree("/api/auth/login-other"));
        assertFalse(PublicEndpoints.isLicenseFree("/api/healthz"));
        assertFalse(PublicEndpoints.isLicenseFree("/api/metadata"));
    }

    @Test
    @DisplayName("SEC-21：路径遍历经归一化后不能绕过（回归）")
    void noTraversalBypass() {
        // 归一化后落到受保护的业务接口，必须不放行
        assertFalse(PublicEndpoints.isPermissionFree("/api/auth/me/../../api/logs"));
        assertFalse(PublicEndpoints.isPermissionFree("/api/auth/logout/../../api/users"));
        assertFalse(PublicEndpoints.isLicenseFree("/api/auth/login/../../api/tasks"));
        // path 参数与重复斜杠同样先归一化
        assertFalse(PublicEndpoints.isPermissionFree("/api/auth/me;jsessionid=ABC/../../api/logs"));
        assertFalse(PublicEndpoints.isLicenseFree("//api//tasks"));
    }

    @Test
    @DisplayName("SEC-21：归一化后合法的白名单路径仍正常放行（不误杀）")
    void legitimatePathsStillPass() {
        assertTrue(PublicEndpoints.isLicenseFree("/api/auth/login/"), "兼容尾斜杠");
        assertTrue(PublicEndpoints.isLicenseFree("/api/health"));
        assertTrue(PublicEndpoints.isPermissionFree("/api/auth/me"));
        assertTrue(PublicEndpoints.isPermissionFree("/api/auth/password"));
    }
}
