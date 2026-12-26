package com.cpcm.cr.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 同源校验 / CSRF 防护单测（add by ydlixd 20261223，补齐 SEC-11 / SEC-26 回归防线）。
 *
 * <p>本系统的会话凭据是 Cookie，写操作如果只依赖 Cookie，攻击者页面可以借用户已登录的浏览器
 * 发起写操作。这里固化「带了来源头必须同源」「不带来源头默认放行、严格模式下拒绝」两条口径。
 */
class OriginGuardInterceptorTest {

    private final OriginGuardInterceptor guard = new OriginGuardInterceptor();

    private MockHttpServletRequest req(String method, String origin, String referer) {
        MockHttpServletRequest r = new MockHttpServletRequest();
        r.setMethod(method);
        r.setServerName("cpcm.example.com");
        r.setServerPort(8887);
        if (origin != null) r.addHeader("Origin", origin);
        if (referer != null) r.addHeader("Referer", referer);
        return r;
    }

    private boolean pass(MockHttpServletRequest request) throws Exception {
        return guard.preHandle(request, new MockHttpServletResponse(), null);
    }

    @Test
    @DisplayName("安全方法（GET/HEAD/OPTIONS）一律放行，不做来源校验")
    void safeMethodsAlwaysPass() throws Exception {
        assertTrue(pass(req("GET", null, null)));
        assertTrue(pass(req("HEAD", null, null)));
        assertTrue(pass(req("OPTIONS", "http://evil.com", null)),
                "预检请求必须放行，否则跨域协商无法完成");
    }

    @Test
    @DisplayName("同源写请求放行")
    void sameOriginPasses() throws Exception {
        assertTrue(pass(req("POST", "http://cpcm.example.com:8887", null)));
        assertTrue(pass(req("DELETE", null, "http://cpcm.example.com:8887/index")));
    }

    @Test
    @DisplayName("跨站写请求被拦截")
    void crossOriginBlocked() throws Exception {
        assertFalse(pass(req("POST", "http://evil.com", null)));
        assertFalse(pass(req("PUT", "http://evil.com", null)));
        assertFalse(pass(req("PATCH", "http://evil.com", null)));
        assertFalse(pass(req("DELETE", "http://evil.com", null)));
        // 老浏览器不发 Origin 时退化为 Referer 校验
        assertFalse(pass(req("POST", null, "http://evil.com/payload")));
    }

    @Test
    @DisplayName("同时带 Origin 与 Referer 时以 Origin 为准")
    void originTakesPrecedenceOverReferer() throws Exception {
        // 浏览器不会发出这种矛盾组合；固化实现语义：有 Origin 就只信 Origin，
        // 避免「Origin 跨站 + Referer 同源」这类构造绕过。
        assertFalse(pass(req("POST", "http://evil.com", "http://cpcm.example.com:8887/index")));
        assertTrue(pass(req("POST", "http://cpcm.example.com:8887", "http://evil.com/payload")));
    }

    @Test
    @DisplayName("Origin 缺失时用 Referer 兜底校验")
    void refererUsedWhenOriginMissing() throws Exception {
        assertTrue(pass(req("POST", null, "http://cpcm.example.com:8887/index")));
        assertFalse(pass(req("POST", null, "http://evil.com/payload")));
    }

    @Test
    @DisplayName("默认模式下不带来源头的写请求放行（兼容命令行与 verify 脚本）")
    void missingOriginAllowedByDefault() throws Exception {
        assertTrue(pass(req("POST", null, null)));
    }

    @Test
    @DisplayName("严格模式下不带来源头的写请求被拒绝（SEC-26）")
    void missingOriginRejectedInStrictMode() throws Exception {
        ReflectionTestUtils.setField(guard, "requireOrigin", true);
        assertFalse(pass(req("POST", null, null)));
        // 带同源 Referer 时仍应放行：浏览器退化路径不该被误杀
        assertTrue(pass(req("POST", null, "http://cpcm.example.com:8887/index")));
    }

    @Test
    @DisplayName("无法解析的 Origin 按跨站处理（宁可误拦不可放过）")
    void malformedOriginIsDenied() throws Exception {
        assertFalse(pass(req("POST", "not-a-uri", null)));
        assertFalse(pass(req("POST", "http://", null)));
    }
}
