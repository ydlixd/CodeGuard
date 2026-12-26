package com.cpcm.cr.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 仓库地址校验单测（add by ydlixd 20261223，补齐 SEC-04 回归防线）。
 *
 * <p>本类是 SSRF 的第一道防线：协议白名单、禁止地址内嵌凭据、云元数据永久封禁、
 * 私网/回环地址默认拒绝、端口限制、主机白名单。此前只有实现没有单测，
 * 一旦有人「顺手」放宽某个判断，不会有任何信号。
 */
class GitUrlsTest {

    @Test
    @DisplayName("协议白名单：Git 仅允许 http/https")
    void gitRejectsNonHttpSchemes() {
        assertThrows(IllegalArgumentException.class,
                () -> GitUrls.validate("ftp://git.example.com/r.git", null, true, ""));
        assertThrows(IllegalArgumentException.class,
                () -> GitUrls.validate("file:///etc/passwd", null, true, ""));
        assertThrows(IllegalArgumentException.class,
                () -> GitUrls.validate("ssh://git.example.com/r.git", null, true, ""));
        assertThrows(IllegalArgumentException.class,
                () -> GitUrls.validate("ext::sh -c id", null, true, ""));
    }

    @Test
    @DisplayName("禁止地址内嵌凭据（凭据应填在输入框，不进 URL）")
    void rejectsUserInfo() {
        assertThrows(IllegalArgumentException.class,
                () -> GitUrls.validate("http://user:pass@git.example.com/r.git", null, true, ""));
        assertThrows(IllegalArgumentException.class,
                () -> GitUrls.validate("https://token@git.example.com/r.git", null, true, ""));
    }

    @Test
    @DisplayName("云元数据地址永久封禁：即使显式写进主机白名单也不放行")
    void alwaysBlocksMetadataHosts() {
        assertThrows(IllegalArgumentException.class,
                () -> GitUrls.validate("http://169.254.169.254/latest/meta-data/", "169.254.169.254", true, ""));
        assertThrows(IllegalArgumentException.class,
                () -> GitUrls.validate("http://metadata.google.internal/x", "metadata.google.internal", true, ""));
        assertThrows(IllegalArgumentException.class,
                () -> GitUrls.validate("http://100.100.100.200/latest/meta-data/", "100.100.100.200", true, ""));
    }

    @Test
    @DisplayName("allowPrivate=false 时拒绝回环与私网地址")
    void blocksPrivateByDefault() {
        assertThrows(IllegalArgumentException.class,
                () -> GitUrls.validate("http://127.0.0.1/r.git", null, false, ""));
        assertThrows(IllegalArgumentException.class,
                () -> GitUrls.validate("http://10.1.2.3/r.git", null, false, ""));
        assertThrows(IllegalArgumentException.class,
                () -> GitUrls.validate("http://192.168.1.10/r.git", null, false, ""));
        assertThrows(IllegalArgumentException.class,
                () -> GitUrls.validate("http://169.254.1.1/r.git", null, false, ""));
        assertThrows(IllegalArgumentException.class,
                () -> GitUrls.validate("http://100.64.0.1/r.git", null, false, ""));
    }

    @Test
    @DisplayName("allowPrivate=true 或主机白名单显式列出时放行内网地址")
    void allowsPrivateWhenExplicitlyEnabled() {
        assertDoesNotThrow(() -> GitUrls.validate("http://127.0.0.1/r.git", null, true, ""));
        assertDoesNotThrow(() -> GitUrls.validate("http://10.1.2.3/r.git", null, true, ""));
        // 主机白名单显式列出即视为授权该内网目标（isAllowedHostExplicit）
        assertDoesNotThrow(() -> GitUrls.validate("http://10.1.2.3/r.git", "10.1.2.3", false, ""));
    }

    @Test
    @DisplayName("端口限制：配置了 allowed-ports 后不在列表内的端口拒绝")
    void enforcesAllowedPorts() {
        assertThrows(IllegalArgumentException.class,
                () -> GitUrls.validate("http://git.example.com:8080/r.git", null, true, "80,443"));
        assertDoesNotThrow(
                () -> GitUrls.validate("http://git.example.com:8080/r.git", null, true, "8080"));
        // 未配置 allowed-ports（空）时不限制端口
        assertDoesNotThrow(
                () -> GitUrls.validate("http://git.example.com:9418/r.git", null, true, ""));
    }

    @Test
    @DisplayName("主机白名单：支持精确匹配与 .domain 通配")
    void hostAllowList() {
        assertTrue(GitUrls.hostAllowed("git.example.com", "git.example.com"));
        assertTrue(GitUrls.hostAllowed("a.example.com", ".example.com"));
        assertTrue(GitUrls.hostAllowed("example.com", ".example.com"));
        assertFalse(GitUrls.hostAllowed("evil.com", "git.example.com"));
        assertTrue(GitUrls.hostAllowed("any.host", ""), "白名单为空表示不限制主机");

        assertThrows(IllegalArgumentException.class,
                () -> GitUrls.validate("http://evil.com/r.git", "git.example.com", true, ""));
    }

    @Test
    @DisplayName("SVN：协议集合放行 svn://，默认端口 3690")
    void svnSchemes() {
        assertDoesNotThrow(() -> GitUrls.validateSvn("svn://svn.example.com/repo", null, true, "3690"));
        assertDoesNotThrow(() -> GitUrls.validateSvn("svn://svn.example.com/repo", null, true, ""));
        // svn:// 未显式写端口时按 3690 计入端口校验
        assertThrows(IllegalArgumentException.class,
                () -> GitUrls.validateSvn("svn://svn.example.com/repo", null, true, "80,443"));
        // svn+ssh 依赖服务器私钥，本系统不支持
        assertThrows(IllegalArgumentException.class,
                () -> GitUrls.validateSvn("svn+ssh://svn.example.com/repo", null, true, ""));
    }

    @Test
    @DisplayName("空地址与缺主机的地址拒绝")
    void rejectsEmptyOrHostless() {
        assertThrows(IllegalArgumentException.class, () -> GitUrls.validate(null, null, true, ""));
        assertThrows(IllegalArgumentException.class, () -> GitUrls.validate("   ", null, true, ""));
        assertThrows(IllegalArgumentException.class, () -> GitUrls.validate("http:///r.git", null, true, ""));
    }

    @Test
    @DisplayName("mask 脱敏 URL 中的内嵌凭据")
    void maskHidesCredentials() {
        assertTrue(GitUrls.mask("http://user:pass@git.example.com/r.git").contains("***@"));
        assertFalse(GitUrls.mask("http://user:pass@git.example.com/r.git").contains("pass"));
    }
}
