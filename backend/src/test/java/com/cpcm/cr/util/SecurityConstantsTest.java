package com.cpcm.cr.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 授权安全常量测试。
 *
 * <p>add by ydlixd 20261211：原问题——{@code BootGuard} 启动自检依赖「代码内公钥 DER 的 SHA-256
 * 必须等于 {@code VENDOR_PUBLIC_KEY_SHA256}」，以及「classpath 里的 vendor-public.pem 必须与代码内
 * 公钥一致」。这两个不变量此前没有测试，一旦有人误改常量或资源文件，应用会拒绝启动（正确行为），
 * 但没有人能提前发现。这里把不变量固化到构建阶段。
 */
class SecurityConstantsTest {

    @Test
    @DisplayName("代码内公钥 DER 的 SHA-256 与登记指纹一致")
    void derFingerprintMatches() {
        byte[] der = Base64.getDecoder().decode(SecurityConstants.VENDOR_PUBLIC_KEY_DER_B64);
        assertEquals(SecurityConstants.VENDOR_PUBLIC_KEY_SHA256, SecurityConstants.sha256Hex(der));
    }

    @Test
    @DisplayName("classpath 里的 vendor-public.pem 与代码内公钥完全一致")
    void pemMatchesCompiledKey() throws Exception {
        String pem;
        try (InputStream in = new ClassPathResource("vendor-public.pem").getInputStream()) {
            pem = new String(in.readAllBytes(), StandardCharsets.UTF_8)
                    .replace("-----BEGIN PUBLIC KEY-----", "")
                    .replace("-----END PUBLIC KEY-----", "")
                    .replaceAll("\\s", "");
        }
        assertTrue(SecurityConstants.constantEquals(pem, SecurityConstants.VENDOR_PUBLIC_KEY_DER_B64),
                "vendor-public.pem 被替换会导致 BootGuard 拒绝启动");
    }

    @Test
    @DisplayName("常量时间比较：等值返回 true，长度或内容不同返回 false，null 安全")
    void constantEqualsSemantics() {
        assertTrue(SecurityConstants.constantEquals("abc", "abc"));
        assertFalse(SecurityConstants.constantEquals("abc", "abd"));
        assertFalse(SecurityConstants.constantEquals("abc", "abcd"));
        assertFalse(SecurityConstants.constantEquals(null, "abc"));
        assertFalse(SecurityConstants.constantEquals("abc", null));
        assertFalse(SecurityConstants.constantEquals(null, null));
    }

    @Test
    @DisplayName("HMAC-SHA256 确定且对输入敏感")
    void hmacIsDeterministicAndSensitive() {
        String a = SecurityConstants.hmacHex("2026-12-11");
        String b = SecurityConstants.hmacHex("2026-12-11");
        String c = SecurityConstants.hmacHex("2026-12-12");

        assertEquals(a, b, "同一输入必须得到同一摘要");
        assertFalse(a.equals(c), "不同输入必须得到不同摘要");
        assertEquals(64, a.length(), "SHA-256 十六进制摘要应为 64 位");
    }

    @Test
    @DisplayName("完整性密钥非空且长度稳定（异或还原没有退化）")
    void sealSecretIsUsable() {
        String secret = SecurityConstants.sealSecret();
        assertFalse(secret.isBlank(), "还原出的密钥不能为空");
        assertEquals(secret, SecurityConstants.sealSecret(), "重复调用结果必须一致");
    }
}
