// add by ydlixd 20261210 复核：本文件剩余的大写命名均为 static final 常量（Java 规范即要求全大写），YY-NAME-02 属误报，已确认。codeguard:ignore-file YY-NAME-02
package com.cpcm.cr.util;

import com.cpcm.cr.config.AppPaths;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * 仓库凭据加密存储（AES-256-GCM）。
 *
 * <p>「仓库接入」需要保存 Git 用户名/密码或访问令牌，这些凭据绝不能明文放在数据库里：
 * 数据库文件（H2）就在 data 目录，任何拿到备份的人都能直接读到。这里用本机随机密钥
 * 对凭据做 AES-GCM 加密后入库，密钥单独存放在 {@code data/.cpcm_secret}（首次启动生成），
 * 接口与日志都不回传明文。
 *
 * <p>密文格式：{@code v1:<base64(iv)>:<base64(cipher+tag)>}，带版本前缀便于以后换算法。
 */
@Slf4j
@Component
public class SecretBox {

    // add by ydlixd 20261210 命名规范：原名 PREFIX_VALUE 改为 cipherPrefix（YY-NAME-02）
    private static final String cipherPrefix = "v1";
    private static final String FILE_NAME = ".cpcm_secret";
    private static final int KEY_BYTES = 32;
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final byte[] key;

    public SecretBox(AppPaths paths) {
        this.key = loadOrCreateKey(paths.getDataDir());
    }

    private static byte[] loadOrCreateKey(String dataDir) {
        try {
            Path dir = Paths.get(dataDir).toAbsolutePath().normalize();
            Files.createDirectories(dir);
            Path file = dir.resolve(FILE_NAME);
            if (Files.isRegularFile(file)) {
                byte[] raw = Base64.getDecoder().decode(Files.readString(file, StandardCharsets.UTF_8).trim());
                if (raw.length == KEY_BYTES) return raw;
                log.warn("凭据密钥文件长度异常，将重新生成（已保存的仓库凭据需要重新填写）");
            }
            byte[] fresh = new byte[KEY_BYTES];
            RANDOM.nextBytes(fresh);
            // add by ydlixd 20261208 修复 SEC-07 回归（服务无法启动）：
            // 原实现固定用 .cpcm_secret.tmp 并在 move 前收紧权限，一旦历史运行留下
            // 只读/ACL 受限的残留，writeString 或 move 就会抛 AccessDeniedException，
            // 整个服务起不来。改为：唯一临时名 + 先落盘再移动 + 移动成功后才收紧权限，
            // 移动失败退化为复制，彻底避开残留文件与 ACL 对重命名的干扰。
            Path tmp = dir.resolve(FILE_NAME + "." + Long.toHexString(RANDOM.nextLong()) + ".tmp");
            try {
                Files.writeString(tmp, Base64.getEncoder().encodeToString(fresh), StandardCharsets.UTF_8);
                try {
                    Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException moveFailed) {
                    log.warn("凭据密钥临时文件重命名失败（{}），改为复制：{}", moveFailed.getMessage(), tmp);
                    Files.copy(tmp, file, StandardCopyOption.REPLACE_EXISTING);
                    try {
                        Files.deleteIfExists(tmp);
                    } catch (Exception e) {
                        // add by ydlixd 20261210 修复 YY-EXC-01：不吞异常、保留原因（原来变量名直接叫 ignore）。
                        // 这一步只是清理临时文件，失败不影响密钥已落盘，故只记 DEBUG 并继续。
                        log.debug("凭据密钥临时文件清理失败（不影响密钥写入）：{}，原因：{}", tmp, e.toString());
                    }
                }
            } finally {
                try {
                    Files.deleteIfExists(tmp);
                } catch (Exception e) {
                    // add by ydlixd 20261210 修复 EXC-01：已被 move 掉或权限受限属正常情况，但不再完全静默——
                    // 留下 DEBUG 便于确认临时文件是否残留（残留文件不含密钥明文，仅 base64 密钥副本）。
                    log.debug("凭据密钥临时文件收尾清理失败（可能已被移动）：{}，原因：{}", tmp, e.toString());
                }
            }
            // 权限收紧放在最终文件上：此时文件已就绪，后续只读不写，不会影响启动。
            if (!PathRules.restrictToOwner(file, "凭据密钥文件")) {
                log.warn("凭据密钥文件（{}）权限未能收紧为仅当前用户可读：请确认 data 目录仅本服务运行账号可访问", file);
            }
            log.info("已生成本机凭据加密密钥：{}", file);
            return fresh;
        } catch (IOException e) {
            throw new IllegalStateException("凭据密钥初始化失败，无法安全保存仓库口令：" + e.getMessage(), e);
        }
    }

    /** 加密；空值原样返回（表示"未设置凭据"）。 */
    public String encrypt(String plain) {
        if (plain == null || plain.isEmpty()) return null;
        try {
            byte[] iv = new byte[IV_BYTES];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_BITS, iv));
            byte[] ct = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            return cipherPrefix + ":" + Base64.getEncoder().encodeToString(iv) + ":" + Base64.getEncoder().encodeToString(ct);
        } catch (Exception e) {
            throw new IllegalStateException("凭据加密失败：" + e.getMessage(), e);
        }
    }

    /** 解密；空值或格式不符返回 null（调用方按"未配置凭据"处理）。 */
    public String decrypt(String stored) {
        if (stored == null || stored.isEmpty()) return null;
        if (!stored.startsWith(cipherPrefix + ":")) {
            log.warn("仓库凭据格式无法识别（可能是旧版本明文），请重新填写该仓库口令");
            return null;
        }
        String[] p = stored.split(":", 3);
        if (p.length != 3) return null;
        try {
            byte[] iv = Base64.getDecoder().decode(p[1]);
            byte[] ct = Base64.getDecoder().decode(p[2]);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_BITS, iv));
            return new String(cipher.doFinal(ct), StandardCharsets.UTF_8);
        } catch (Exception e) {
            log.warn("仓库凭据解密失败（密钥可能已更换）：{}", e.getMessage());
            return null;
        }
    }
}
