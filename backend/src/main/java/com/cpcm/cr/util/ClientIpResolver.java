package com.cpcm.cr.util;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 客户端 IP 解析（add by ydlixd 20261210 SEC-02）。
 *
 * <p>只有直连地址命中「受信代理」时才信任 X-Forwarded-For，并从右往左取第一个非受信地址，
 * 防止伪造 XFF 绕过登录限速、污染审计日志。默认不信任任何代理（直连部署最安全）。
 */
@Component
public class ClientIpResolver {

    @Value("${cpcm.http.trusted-proxies:}")
    private String trustedProxies;

    public String resolve(HttpServletRequest req) {
        if (req == null) return "";
        String remote = safe(req.getRemoteAddr());
        if (!isTrusted(remote)) return remote;
        String xff = req.getHeader("X-Forwarded-For");
        if (xff == null || xff.isBlank()) return remote;
        String[] parts = xff.split(",");
        for (int i = parts.length - 1; i >= 0; i--) {
            String ip = safe(parts[i].trim());
            if (ip.isEmpty()) continue;
            if (!isTrusted(ip)) return ip;
        }
        return remote;
    }

    /** 是否受信代理：精确 IP，或 10.0.0.0/8 这样的 IPv4 CIDR。 */
    private boolean isTrusted(String ip) {
        if (ip == null || ip.isEmpty() || trustedProxies == null || trustedProxies.isBlank()) return false;
        for (String raw : trustedProxies.split(",")) {
            String rule = raw.trim();
            if (rule.isEmpty()) continue;
            if (rule.equals(ip)) return true;
            if (rule.contains("/") && ipv4InCidr(ip, rule)) return true;
        }
        return false;
    }

    private static boolean ipv4InCidr(String ip, String cidr) {
        try {
            String[] parts = cidr.split("/");
            if (parts.length != 2) return false;
            long base = ipv4ToLong(parts[0]);
            long addr = ipv4ToLong(ip);
            int bits = Integer.parseInt(parts[1]);
            if (base < 0 || addr < 0 || bits < 0 || bits > 32) return false;
            long mask = bits == 0 ? 0 : (0xFFFFFFFFL << (32 - bits)) & 0xFFFFFFFFL;
            return (base & mask) == (addr & mask);
        } catch (Exception e) {
            return false;
        }
    }

    private static long ipv4ToLong(String ip) {
        String[] p = ip.split("\\.");
        if (p.length != 4) return -1;
        long out = 0;
        for (String s : p) {
            // add by ydlixd 20261210 命名规范：原名 v 改为 octet（YY-NAME-02）
            int octet = Integer.parseInt(s);
            if (octet < 0 || octet > 255) return -1;
            out = (out << 8) | octet;
        }
        return out & 0xFFFFFFFFL;
    }

    private static String safe(String s) {
        if (s == null) return "";
        // add by ydlixd 20261210 命名规范：原名 v 改为 addrText（YY-NAME-02）
        String addrText = s.trim();
        if ("0:0:0:0:0:0:0:1".equals(addrText) || "::1".equals(addrText)) return "127.0.0.1";
        return addrText;
    }
}
