package com.cpcm.cr.util;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 授权安全常量。
 *
 * <p>厂商公钥直接编译进代码（而不是只放在 classpath 资源里），这样替换部署包中的
 * vendor-public.pem 无法让攻击者用自己的私钥签发授权；BootGuard 启动时还会比对
 * 资源文件与这里的值，不一致直接拒绝启动。
 *
 * <p>授权行完整性密钥不编译在源码中：首次使用时在数据目录生成 256 位随机密钥并保存，
 * 后续启动复用同一文件。
 *
 * <p><b>安全边界（add by ydlixd 20261210 SEC-08，务必与对外口径一致）</b>：
 * 该密钥编译在客户端二进制内、还原算法公开，只能用于「防止误改 / 发现意外损坏」，
 * <b>不能</b>对抗同时拥有本机权限的攻击者（其可重算 HMAC）。真正的授权防线是
 * 「厂商 RSA 私钥签名 + 应用内公钥验签 + 签名覆盖机器码与签发日期」，每次启动/请求都重验。
 */
public final class SecurityConstants {

    /** 厂商公钥 X.509 DER 的 Base64（与 backend/src/main/resources/vendor-public.pem 一致）。 */
    public static final String VENDOR_PUBLIC_KEY_DER_B64 =
            "MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEAhZEfaW8oM7YhIJGseGUVlLpR/99WqRsxmjTaA80Or1i3hgF096oh7/DmFgqDC68c35kS2uoPZgEuwAIxUlqaPx5mGYzRwfYeCr6HHCWUSPCl724ndgWzdZDsw1ZqGuedC3QXKUtQE2EarcJ3u9l5dSIU4cuHBkl1OWyt4JBHLbSElBOZJbSdqahn+ZD5iv87uy62TEQNH4tPxLQF+4kwEUX3mE3TliUiCyifkz7iDQiXG6P//oiALFOaOsG34zKsuf4rb+lTiBbAUq9ry2LC7STIkzVNxXlZmor1vQXJuMxf9Xd3zNvUlSSXxAnvqp+sARzM6lhF4MN2JmNx8zSnjwIDAQAB";

    /** 上述 DER 的 SHA-256，用于启动自检。 */
    public static final String VENDOR_PUBLIC_KEY_SHA256 =
            "859079929A924D18C5DE44F4039DA609306850FD1D5169F8CC1ED8C27F248143";

    private static final Object SEAL_LOCK = new Object();
    private static volatile String sealSecretCache;

    /**
     * 授权行 / 时间锚共用完整性密钥。
     *
     * <p>首次使用时在 CPCM_DATA_DIR（默认 ./data）生成 256 位随机密钥并保存到
     * .cpcm_seal_key，后续启动复用同一文件。备份或迁移数据目录时应保留该文件，
     * 否则已有的授权行和时间锚会被视为损坏。
     *
     * <p>该密钥只用于「防误改 / 防意外损坏」，不能对抗同时拥有本机权限的攻击者。
     */
    public static String sealSecret() {
        String cached = sealSecretCache;
        if (cached != null) return cached;
        synchronized (SEAL_LOCK) {
            if (sealSecretCache != null) return sealSecretCache;
            Path dir = resolveDataDir();
            Path keyFile = dir.resolve(".cpcm_seal_key");
            try {
                if (Files.isRegularFile(keyFile)) {
                    String existing = Files.readString(keyFile, StandardCharsets.UTF_8).trim();
                    byte[] decoded = Base64.getDecoder().decode(existing);
                    if (decoded.length < 32) {
                        throw new IllegalStateException("本机授权完整性密钥长度不足: " + keyFile);
                    }
                    sealSecretCache = existing;
                    return existing;
                }
                Files.createDirectories(dir);
                byte[] random = new byte[32];
                new SecureRandom().nextBytes(random);
                String encoded = Base64.getEncoder().encodeToString(random);
                try {
                    Files.writeString(keyFile, encoded + System.lineSeparator(), StandardCharsets.UTF_8,
                            StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                } catch (FileAlreadyExistsException race) {
                    return sealSecret();
                }
                try {
                    Files.setPosixFilePermissions(keyFile, PosixFilePermissions.fromString("rw-------"));
                } catch (UnsupportedOperationException | IOException ignored) {
                    // Windows 等文件系统不支持 POSIX 权限，继续使用系统默认 ACL。
                }
                sealSecretCache = encoded;
                return encoded;
            } catch (IOException | IllegalArgumentException e) {
                throw new IllegalStateException("无法初始化本机授权完整性密钥: " + keyFile, e);
            }
        }
    }

    private static Path resolveDataDir() {
        String configured = System.getProperty("cpcm.data.dir");
        if (configured == null || configured.isBlank()) configured = System.getenv("CPCM_DATA_DIR");
        if (configured == null || configured.isBlank()) configured = "./data";
        return Paths.get(configured).toAbsolutePath().normalize();
    }

    /** HMAC-SHA256，输出小写十六进制；用于时间锚防篡改。 */
    public static String hmacHex(String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(sealSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return hex(mac.doFinal(data.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("授权组件完整性算法不可用", e);
        }
    }

    public static String sha256Hex(byte[] data) {
        try { return hex(MessageDigest.getInstance("SHA-256").digest(data)).toUpperCase(); }
        catch (Exception e) { throw new IllegalStateException("SHA-256 不可用", e); }
    }

    /** 常量时间比较，避免按位比较泄露摘要信息。 */
    public static boolean constantEquals(String a, String b) {
        if (a == null || b == null || a.length() != b.length()) return false;
        // add by ydlixd 20261210 命名规范：原名 r 改为 diff（YY-NAME-02）
        int diff = 0;
        for (int i = 0; i < a.length(); i++) diff |= a.charAt(i) ^ b.charAt(i);
        return diff == 0;
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    private SecurityConstants() { }
}
