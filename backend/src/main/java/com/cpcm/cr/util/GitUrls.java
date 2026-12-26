package com.cpcm.cr.util;

import java.net.URI;
import java.util.Locale;
import java.util.Set;

/**
 * 源码仓库地址校验与脱敏（Git / SVN 共用）。
 *
 * <p>从 {@code ScanService} 抽出来，供「仓库接入」保存前校验与扫描时二次校验共用：
 * 只允许 http/https（SVN 额外允许 svn://）、禁止地址内嵌凭据、拒绝云元数据等敏感目标、支持主机白名单。
 *
 * <p>add by ydlixd 20261210：新增 SVN 支持。原实现把「Git 地址」与「http/https」写死，
 * 接入 SVN 仓库后需要允许 svn 协议的默认端口 3690；为避免两套实现漂移，
 * 这里把协议集合与提示文案参数化，Git/SVN 复用同一套主机、端口、内网地址校验。
 */
public final class GitUrls {

    /** 云主机元数据等敏感地址，即使配置了白名单也一律拒绝，降低 SSRF 影响面。 */
    private static final Set<String> ALWAYS_BLOCKED_HOSTS = Set.of(
            "169.254.169.254", "metadata.google.internal", "metadata", "100.100.100.200", "0.0.0.0");

    /** Git 允许的协议（不放开 ssh/ext，避免凭据以外的方式执行命令）。 */
    private static final Set<String> GIT_SCHEMES = Set.of("http", "https");

    /**
     * SVN 允许的协议：http/https（Apache mod_dav_svn 常见）与 svn://（svnserve）。
     * 不支持 svn+ssh —— 它依赖服务器端私钥，本系统只维护用户名/口令。
     */
    private static final Set<String> SVN_SCHEMES = Set.of("http", "https", "svn");

    private GitUrls() { }

    /** 校验 Git 地址；不合法抛 IllegalArgumentException（消息可直接展示给用户）。 */
    public static void validate(String url, String allowedHosts) {
        validate(url, allowedHosts, true, "");
    }

    /**
     * add by ydlixd 20261210 SEC-04：解析后的 IP 默认拒绝回环/私网/链路本地，避免 Git 地址 SSRF。
     * 内网 Git 场景显式配置 CPCM_GIT_ALLOW_PRIVATE=true；端口可按 CPCM_GIT_ALLOWED_PORTS 限制。
     */
    public static void validate(String url, String allowedHosts, boolean allowPrivate, String allowedPorts) {
        validate(url, allowedHosts, allowPrivate, allowedPorts, GIT_SCHEMES, "Git");
    }

    /**
     * add by ydlixd 20261210：SVN 地址校验，规则与 Git 完全一致（主机白名单 / 私网开关 / 端口限制），
     * 仅协议集合与提示文案不同。
     */
    public static void validateSvn(String url, String allowedHosts, boolean allowPrivate, String allowedPorts) {
        validate(url, allowedHosts, allowPrivate, allowedPorts, SVN_SCHEMES, "SVN");
    }

    private static void validate(String url, String allowedHosts, boolean allowPrivate, String allowedPorts,
                                 Set<String> schemes, String kind) {
        if (url == null || url.isBlank()) throw new IllegalArgumentException(kind + " 地址不能为空");
        URI u;
        try {
            u = new URI(url.trim());
        } catch (Exception e) {
            throw new IllegalArgumentException(kind + " 地址格式不正确");
        }
        String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
        if (!schemes.contains(scheme)) {
            throw new IllegalArgumentException(schemeText(kind, schemes));
        }
        if (u.getUserInfo() != null) {
            throw new IllegalArgumentException("请把用户名/密码填写在对应输入框，不要写在 " + kind + " 地址里");
        }
        String host = u.getHost();
        if (host == null || host.isBlank()) throw new IllegalArgumentException(kind + " 地址缺少主机名");
        String lower = host.toLowerCase(Locale.ROOT);
        if (ALWAYS_BLOCKED_HOSTS.contains(lower)) {
            throw new IllegalArgumentException("出于安全考虑，禁止访问该地址：" + host);
        }
        if (!hostAllowed(lower, allowedHosts)) {
            throw new IllegalArgumentException("该主机不在允许访问的名单内：" + host
                    + "（管理员可通过 " + allowedHostsKey(kind) + " 配置，多个用逗号分隔）");
        }
        int port = u.getPort() > 0 ? u.getPort() : defaultPort(scheme);
        if (allowedPorts != null && !allowedPorts.isBlank()) {
            boolean ok = false;
            for (String p : allowedPorts.split(",")) {
                if (p.trim().equals(String.valueOf(port))) { ok = true; break; }
            }
            if (!ok) throw new IllegalArgumentException("端口不在允许范围内：" + port
                    + "（管理员可通过 " + allowedPortsKey(kind) + " 配置）");
        }
        if (!allowPrivate && !isAllowedHostExplicit(lower, allowedHosts)) {
            try {
                for (java.net.InetAddress a : java.net.InetAddress.getAllByName(host)) {
                    if (blocked(a)) {
                        throw new IllegalArgumentException("出于安全考虑，禁止访问内网/回环地址：" + host
                                + (isAllowedHostExplicit(lower, allowedHosts)
                                ? "" : "（确需访问内网 " + kind + " 时设置 " + allowPrivateKey(kind)
                                + "=true 或配置主机白名单）"));
                    }
                }
            } catch (java.net.UnknownHostException e) {
                throw new IllegalArgumentException("无法解析 " + kind + " 主机名：" + host);
            }
        }
    }

    private static String schemeText(String kind, Set<String> schemes) {
        if ("SVN".equals(kind)) {
            return "SVN 地址仅支持 http/https/svn 协议（svn+ssh 依赖服务器私钥，本系统不支持）";
        }
        return "仅支持 http/https 类型的 Git 地址";
    }

    /** 未显式写端口时的默认端口：SVN 的 svn:// 默认 3690，其余按 80/443。 */
    private static int defaultPort(String scheme) {
        if ("https".equals(scheme)) return 443;
        if ("svn".equals(scheme)) return 3690;
        return 80;
    }

    private static String allowedHostsKey(String kind) {
        return "SVN".equals(kind) ? "CPCM_SVN_ALLOWED_HOSTS" : "CPCM_GIT_ALLOWED_HOSTS";
    }

    private static String allowedPortsKey(String kind) {
        return "SVN".equals(kind) ? "CPCM_SVN_ALLOWED_PORTS" : "CPCM_GIT_ALLOWED_PORTS";
    }

    private static String allowPrivateKey(String kind) {
        return "SVN".equals(kind) ? "CPCM_SVN_ALLOW_PRIVATE" : "CPCM_GIT_ALLOW_PRIVATE";
    }

    private static boolean isAllowedHostExplicit(String host, String allowedHosts) {
        return allowedHosts != null && !allowedHosts.isBlank() && hostAllowed(host, allowedHosts);
    }

    /** 回环 / 私网 / 链路本地 / 组播 / CGNAT 等一律视为内网目标。 */
    private static boolean blocked(java.net.InetAddress a) {
        if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress()
                || a.isSiteLocalAddress() || a.isMulticastAddress()) return true;
        byte[] b = a.getAddress();
        if (b.length == 4) {
            int b0 = b[0] & 0xff, b1 = b[1] & 0xff;
            if (b0 == 100 && b1 >= 64 && b1 <= 127) return true;          // 100.64.0.0/10 CGNAT
            if (b0 == 192 && b1 == 0) return true;                        // 192.0.0.0/24
            if (b0 == 198 && (b1 == 18 || b1 == 19)) return true;         // 198.18.0.0/15
            if (b0 == 169 && b1 == 254) return true;                      // 链路本地
        } else if (b.length == 16) {
            if ((b[0] & 0xfe) == 0xfc) return true;                       // fc00::/7
            if (b[0] == (byte) 0xfe && (b[1] & 0xc0) == 0x80) return true; // fe80::/10
        }
        return false;
    }

    public static boolean hostAllowed(String host, String allowedHosts) {
        if (allowedHosts == null || allowedHosts.isBlank()) return true;
        for (String raw : allowedHosts.split(",")) {
            String rule = raw.trim().toLowerCase(Locale.ROOT);
            if (rule.isEmpty()) continue;
            if (rule.startsWith(".")) {
                if (host.endsWith(rule) || host.equals(rule.substring(1))) return true;
            } else if (host.equals(rule)) return true;
        }
        return false;
    }

    /** 日志/界面展示用：去掉 URL 里可能内嵌的凭据。 */
    public static String mask(String url) {
        return url == null ? "" : url.replaceAll("://[^/@\\s]+:[^/@\\s]+@", "://***@");
    }
}
