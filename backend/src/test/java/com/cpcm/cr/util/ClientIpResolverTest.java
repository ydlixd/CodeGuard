package com.cpcm.cr.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 客户端 IP 解析单测（add by ydlixd 20261223，补齐 SEC-02 回归防线）。
 *
 * <p>X-Forwarded-For 是客户端可任意伪造的请求头。解析错的后果是：
 * 攻击者伪造 XFF 即可绕过登录限速（每个伪造 IP 各算一份失败计数）、污染审计日志中的操作人来源。
 * 因此「默认不信任任何代理」「只信任受信代理、且从右往左取第一个非受信地址」必须被单测固化。
 */
class ClientIpResolverTest {

    private ClientIpResolver resolver(String trustedProxies) {
        ClientIpResolver r = new ClientIpResolver();
        ReflectionTestUtils.setField(r, "trustedProxies", trustedProxies);
        return r;
    }

    private MockHttpServletRequest req(String remoteAddr, String xff) {
        MockHttpServletRequest r = new MockHttpServletRequest();
        r.setRemoteAddr(remoteAddr);
        if (xff != null) r.addHeader("X-Forwarded-For", xff);
        return r;
    }

    @Test
    @DisplayName("未配置受信代理时完全忽略 XFF（默认直连部署最安全）")
    void ignoresXffWhenNoTrustedProxy() {
        assertEquals("1.2.3.4", resolver("").resolve(req("1.2.3.4", "9.9.9.9")));
        assertEquals("1.2.3.4", resolver(null).resolve(req("1.2.3.4", "9.9.9.9")));
    }

    @Test
    @DisplayName("直连地址不是受信代理时忽略 XFF")
    void ignoresXffFromUntrustedRemote() {
        assertEquals("1.2.3.4", resolver("10.0.0.1").resolve(req("1.2.3.4", "9.9.9.9")));
    }

    @Test
    @DisplayName("受信代理：从右往左取第一个非受信地址")
    void picksRightmostUntrusted() {
        // 两个代理 10.0.0.1 / 10.0.0.2 都在受信列表内，最右侧的 10.0.0.2 受信应被跳过，
        // 继续往左取到第一个非受信地址 8.8.8.8（再左边的 9.9.9.9 是客户端可伪造部分，不予采信）。
        assertEquals("8.8.8.8",
                resolver("10.0.0.1,10.0.0.2").resolve(req("10.0.0.1", "9.9.9.9, 8.8.8.8, 10.0.0.2")));
    }

    @Test
    @DisplayName("XFF 最右侧地址不受信时直接采信它，不再往左看")
    void rightmostUntrustedWinsOverForgedLeftEntries() {
        assertEquals("10.0.0.2",
                resolver("10.0.0.1").resolve(req("10.0.0.1", "9.9.9.9, 8.8.8.8, 10.0.0.2")));
    }

    @Test
    @DisplayName("受信代理支持 IPv4 CIDR 匹配")
    void supportsCidrTrustedProxy() {
        assertEquals("8.8.8.8", resolver("10.0.0.0/8").resolve(req("10.1.2.3", "8.8.8.8")));
    }

    @Test
    @DisplayName("XFF 中所有地址都受信时回落到直连地址")
    void fallsBackToRemoteWhenAllTrusted() {
        assertEquals("10.0.0.1", resolver("10.0.0.1,10.0.0.2").resolve(req("10.0.0.1", "10.0.0.2")));
    }

    @Test
    @DisplayName("IPv6 回环归一化为 127.0.0.1")
    void normalizesIpv6Loopback() {
        assertEquals("127.0.0.1", resolver("").resolve(req("0:0:0:0:0:0:0:1", null)));
        assertEquals("127.0.0.1", resolver("").resolve(req("::1", null)));
    }

    @Test
    @DisplayName("受信代理但没有 XFF 时返回直连地址")
    void returnsRemoteWhenXffMissing() {
        assertEquals("10.0.0.1", resolver("10.0.0.1").resolve(req("10.0.0.1", null)));
        assertEquals("10.0.0.1", resolver("10.0.0.1").resolve(req("10.0.0.1", "   ")));
    }

    @Test
    @DisplayName("请求为 null 时返回空串而不是抛异常")
    void nullRequestIsSafe() {
        assertEquals("", resolver("").resolve(null));
    }
}
