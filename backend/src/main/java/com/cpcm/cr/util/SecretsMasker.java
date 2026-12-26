package com.cpcm.cr.util;

import java.util.regex.Pattern;

/**
 * 证据脱敏。
 *
 * <p>报告附录明确写了「涉及凭据的内容已截断或脱敏」，但此前只做了截断：安全规则
 * （SEC-01 明文凭据）命中的原文——明文口令、数据库连接串、内网地址——会原样进入
 * 问题清单、Word/Excel 报告与在线预览，属于中危的敏感信息二次泄露。
 *
 * <p>这里在「问题入库前」统一脱敏，确保数据库、报告、预览、图表统计中的证据都已是
 * 掩码后的内容；同时不影响命中判定（判定用的是原始内容）。
 */
public final class SecretsMasker {

    /**
     * 键值形式的凭据：password=xxx / "token": "xxx" / dbPassword = "xxx"。
     * 键名允许标识符前缀（dbPassword、apiToken、accessKey 等），否则会漏掉最常见的写法。
     */
    private static final Pattern KV = Pattern.compile(
            "(?i)([A-Za-z0-9_]*(?:password|passwd|pwd|secret|token|access[_-]?key|private[_-]?key|client[_-]?secret))"
                    + "(\\s*[:=]\\s*)([\"']?)([^\"'\\s,;)]{2,})(\\3)");

    /** JDBC 连接串里的 password 参数 */
    private static final Pattern JDBC = Pattern.compile(
            "(?i)(jdbc:[a-z0-9]+://[^\"'\\s]*?[?&;]\\s*password\\s*=)([^&;\"'\\s]+)");

    /** URL 内嵌凭据 scheme://user:pass@host */
    private static final Pattern URL_CRED = Pattern.compile("(://[^/@\\s:]+):([^/@\\s]+)@");

    /** 私钥块内容 */
    private static final Pattern PEM = Pattern.compile(
            "-----BEGIN [A-Z ]*PRIVATE KEY-----[\\s\\S]*?-----END [A-Z ]*PRIVATE KEY-----");

    private SecretsMasker() { }

    public static String mask(String text) {
        if (text == null || text.isEmpty()) return text;
        String out = text;
        out = PEM.matcher(out).replaceAll("-----BEGIN PRIVATE KEY-----******-----END PRIVATE KEY-----");
        out = JDBC.matcher(out).replaceAll("$1******");
        out = URL_CRED.matcher(out).replaceAll("$1:******@");
        out = KV.matcher(out).replaceAll("$1$2$3******$5");
        return out;
    }
}
