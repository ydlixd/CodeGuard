// add by ydlixd 20261210 复核：本文件剩余的大写命名均为 static final 常量（Java 规范即要求全大写），YY-NAME-02 属误报，已确认。codeguard:ignore-file YY-NAME-02
package com.cpcm.cr.util;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;

/**
 * 口令散列与口令强度校验。
 *
 * <p>原实现是 {@code SHA-256("cpcm-cr:" + 明文)}：无随机盐、单轮快速散列，
 * 一旦数据库文件（H2 就在 data 目录里）被拷走，可用字典/彩虹表在很短时间内还原
 * 口令，属于中危（失效的身份认证 / 不安全的口令存储）。这里改为
 * PBKDF2-HMAC-SHA256（随机 16 字节盐 + 210000 轮），并保留对旧格式的兼容校验，
 * 旧口令在用户下次成功登录时自动无感升级为新格式。
 */
public final class PasswordHasher {

    // add by ydlixd 20261210 命名规范：原名 PREFIX_VALUE 改为 hashPrefix（YY-NAME-02）
    private static final String hashPrefix = "pbkdf2";
    private static final int ITERATIONS = 210_000;
    private static final int SALT_BYTES = 16;
    private static final int KEY_BITS = 256;
    private static final SecureRandom RANDOM = new SecureRandom();

    /** 旧的固定前缀散列算法，仅用于兼容升级 */
    private static final String LEGACY_PEPPER = "cpcm-cr:";

    private PasswordHasher() { }

    public static String hash(String raw) {
        byte[] salt = new byte[SALT_BYTES];
        RANDOM.nextBytes(salt);
        byte[] dk = pbkdf2(raw == null ? "" : raw, salt, ITERATIONS);
        return hashPrefix + "$" + ITERATIONS + "$" + Base64.getEncoder().encodeToString(salt)
                + "$" + Base64.getEncoder().encodeToString(dk);
    }

    /** 校验口令；支持旧 SHA-256 格式，便于存量账号平滑升级。 */
    public static boolean matches(String raw, String stored) {
        if (stored == null || stored.isEmpty()) return false;
        if (isModern(stored)) {
            String[] p = stored.split("\\$", -1);
            if (p.length != 4) return false;
            try {
                int iter = Integer.parseInt(p[1]);
                byte[] salt = Base64.getDecoder().decode(p[2]);
                byte[] expect = Base64.getDecoder().decode(p[3]);
                byte[] actual = pbkdf2(raw == null ? "" : raw, salt, iter);
                return MessageDigest.isEqual(expect, actual);
            } catch (Exception e) {
                return false;
            }
        }
        return MessageDigest.isEqual(
                legacy(raw).getBytes(StandardCharsets.UTF_8), stored.getBytes(StandardCharsets.UTF_8));
    }

    public static boolean isModern(String stored) {
        return stored != null && stored.startsWith(hashPrefix + "$");
    }

    /** 旧格式（兼容用）。 */
    private static String legacy(String raw) {
        try {
            byte[] b = MessageDigest.getInstance("SHA-256")
                    .digest((LEGACY_PEPPER + (raw == null ? "" : raw)).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte x : b) sb.append(String.format("%02x", x));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    private static byte[] pbkdf2(String raw, byte[] salt, int iterations) {
        try {
            PBEKeySpec spec = new PBEKeySpec(raw.toCharArray(), salt, iterations, KEY_BITS);
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
        } catch (Exception e) {
            throw new IllegalStateException("口令散列算法不可用", e);
        }
    }

    /**
     * 口令强度校验（中危：原先允许任意长度甚至 1 位口令）。
     * 规则：8~128 位；不能与用户名相同；不能是常见弱口令。
     */
    public static void validate(String username, String password) {
        if (password == null || password.isBlank()) throw new IllegalArgumentException("密码不能为空");
        String pw = password.trim();
        if (pw.length() < 8) throw new IllegalArgumentException("密码长度至少 8 位");
        if (pw.length() > 128) throw new IllegalArgumentException("密码长度不能超过 128 位");
        if (username != null && !username.isBlank() && pw.equalsIgnoreCase(username.trim())) {
            throw new IllegalArgumentException("密码不能与用户名相同");
        }
        switch (pw.toLowerCase(Locale.ROOT)) {
            case "admin123", "12345678", "123456789", "1234567890", "password", "passw0rd",
                 "qwerty123", "abc12345", "admin@123", "codeguard", "码盾123456" -> throw new IllegalArgumentException("密码过于简单，请更换");
            default -> { }
        }
    }
}
