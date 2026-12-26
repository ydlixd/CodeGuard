package com.cpcm.cr.service;

import com.cpcm.cr.common.BizException;
import com.cpcm.cr.entity.License;
import com.cpcm.cr.mapper.ScanMapper;
import com.cpcm.cr.util.SecurityConstants;
import com.cpcm.cr.util.TimeUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.X509EncodedKeySpec;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;

/**
 * 授权激活服务（V3 机器码授权版 + 运行时复核 + 防篡改）。
 *
 * <p>授权唯一依据：客户系统自动生成的「本机机器码」（MAC + 主机名的 SHA-256 摘要，
 * 16 位十六进制，界面按 4 位分组展示）。厂商用 RSA 私钥按机器码签发，客户系统只验签。
 *
 * <p>防篡改要点：
 * <ul>
 *   <li>授权文件是明文，但 RSA-2048 / SHA256withRSA 签名覆盖前 5 段全部字段，改任意一字节即失效；</li>
 *   <li>厂商公钥 DER 硬编码在 {@link SecurityConstants}，并在启动时与资源文件比对指纹，
 *       单换 vendor-public.pem 会被拒绝启动；</li>
 *   <li>每次业务请求重新复核库内授权文件的签名 / 机器码 / 有效期，并核对授权行完整性摘要，
 *       直接改 H2 数据库状态无效；</li>
 *   <li>有效期判断使用 {@link LicenseClock} 的单调时间锚，系统时间回拨不影响到期。</li>
 * </ul>
 *
 * <p>网卡 MAC 列表仅用于界面辅助核对，不参与签名与激活校验。
 */
// add by ydlixd 20261208 原问题：类上无日志门面，网卡枚举等空 catch 只能静默；现改为：补 @Slf4j 让兜底路径可排查（行为不变）。
@Slf4j
@Service
@RequiredArgsConstructor
public class LicenseService {

    private final ScanMapper scanMapper;
    private final LicenseClock clock;

    /**
     * 授权模式：community 为公开源码的学习/评估模式，不要求机器码授权；
     * commercial 保持原有的厂商授权校验。默认 commercial，公开仓库的 application.yml
     * 将其设为 community，生产部署可显式设置 CPCM_LICENSE_MODE=commercial。
     */
    @Value("${cpcm.license.mode:commercial}")
    private String licenseMode;

    private volatile PublicKey vendorPublicKey;

    /** 授权行完整性因子（首次使用时在本机数据目录随机生成，不编译在源码中）。 */
    // add by ydlixd 20261210 命名规范：原名 SEAL_SECRET_VALUE 改为 sealSecretValue（YY-NAME-02）
    private static final String sealSecretValue = SecurityConstants.sealSecret();

    // ------------------------------------------------------------------
    // 机器信息
    // ------------------------------------------------------------------

    /** 本机所有非回环网卡 MAC，规范化为 12 位大写十六进制（仅用于界面辅助核对）。 */
    public List<String> networkMacs() {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        try {
            for (Enumeration<NetworkInterface> en = NetworkInterface.getNetworkInterfaces(); en.hasMoreElements();) {
                NetworkInterface ni = en.nextElement();
                if (ni.isLoopback() || ni.isVirtual() || !ni.isUp()) continue;
                byte[] mac = ni.getHardwareAddress();
                if (mac == null || mac.length < 6) continue;
                StringBuilder sb = new StringBuilder();
                for (byte b : mac) sb.append(String.format("%02X", b));
                out.add(sb.toString());
            }
            // add by ydlixd 20261208 原问题：枚举网卡失败被空 catch 吞掉，界面只能看到“没有网卡 MAC”，无法区分未插网卡还是枚举受限；
            // 现改为：记 DEBUG 并保留原因，下面的兜底（为空时取 firstMac）逻辑不变。
        } catch (Exception e) {
            log.debug("枚举本机网卡失败，MAC 列表改由兜底逻辑取首块网卡：{}", e.toString());
        }
        if (out.isEmpty()) out.add(firstMac());
        return new ArrayList<>(out);
    }

    /** 本机机器码：MAC + 主机名摘要，16 位十六进制按 4 位分组展示。授权唯一依据。 */
    public String machineCode() {
        License lic = scanMapper.getLicense();
        if (lic != null && lic.getMachineCode() != null && !lic.getMachineCode().isBlank()) {
            return lic.getMachineCode();
        }
        String mac = firstMac();
        String host = System.getenv("COMPUTERNAME");
        if (host == null || host.isBlank()) host = System.getenv("HOSTNAME");
        if (host == null || host.isBlank()) host = "localhost";
        String code = sha256hex(mac + "|" + host).substring(0, 16).toUpperCase();
        String grouped = code.replaceAll("(.{4})", "$1-").replaceAll("-$", "");
        License update = lic == null ? new License() : lic;
        update.setId(1);
        update.setMachineCode(grouped);
        if (update.getStatus() == null) update.setStatus("INACTIVE");
        scanMapper.updateLicense(update);
        return grouped;
    }

    /** 机器码规范化：去掉横线/空格并转大写，签发与校验统一使用该形式。 */
    public static String normalizeMachineCode(String s) {
        return s == null ? "" : s.trim().toUpperCase().replaceAll("[-\\s]", "");
    }

    // ------------------------------------------------------------------
    // 启动自检
    // ------------------------------------------------------------------

    /** 启动时由 BootGuard 调用：资源文件里的公钥必须与编译进代码的公钥完全一致。 */
    public void selfCheck() {
        String pem;
        try (InputStream in = new ClassPathResource("vendor-public.pem").getInputStream()) {
            pem = new String(in.readAllBytes(), StandardCharsets.UTF_8)
                    .replace("-----BEGIN PUBLIC KEY-----", "")
                    .replace("-----END PUBLIC KEY-----", "")
                    .replaceAll("\\s", "");
        } catch (Exception e) {
            throw new IllegalStateException("系统缺少厂商公钥文件，拒绝启动");
        }
        if (!SecurityConstants.constantEquals(pem, SecurityConstants.VENDOR_PUBLIC_KEY_DER_B64)) {
            throw new IllegalStateException("厂商公钥文件与内置指纹不一致，拒绝启动（公钥疑似被替换）");
        }
        byte[] der = Base64.getDecoder().decode(pem);
        if (!SecurityConstants.VENDOR_PUBLIC_KEY_SHA256.equals(SecurityConstants.sha256Hex(der))) {
            throw new IllegalStateException("厂商公钥指纹校验失败，拒绝启动");
        }
        publicKey();
    }

    // ------------------------------------------------------------------
    // 激活校验
    // ------------------------------------------------------------------

    /** 系统激活：仅接受厂商按本机机器码签发的 V3 授权文件。 */
    public void activate(String licenseKey, String customer) {
        if (licenseKey == null || licenseKey.isBlank()) throw new BizException("授权文件不能为空");
        clock.effectiveDate();   // 先校验时间锚，被篡改时不允许继续激活
        String key = licenseKey.trim().replace("\r", "").replace("\n", "");
        if (!key.startsWith("CPCM-LIC-V3|")) {
            throw new BizException("授权文件版本不正确，请联系厂商按本机机器码签发 V3 授权文件");
        }
        activateV3(key, customer);

        // 界面未填写客户名时，以授权文件内的客户名为准，避免已激活后显示空值
        String[] parts = key.split("\\|", -1);
        String fileCustomer = parts.length > 2 ? parts[2] : "";
        String effectiveCustomer = (customer == null || customer.isBlank()) ? fileCustomer : customer.trim();

        License lic = scanMapper.getLicense();
        if (lic == null) { lic = new License(); lic.setId(1); }
        lic.setLicenseKey(key);
        lic.setCustomer(effectiveCustomer);
        lic.setStatus("ACTIVE");
        lic.setActivatedAt(TimeUtil.now());
        if (lic.getMachineCode() == null) lic.setMachineCode(machineCode());
        lic.setLicenseSeal(seal(lic));
        scanMapper.updateLicense(lic);
        clock.anchorOnActivate(parts.length > 4 ? parts[4] : "");
    }

    private void activateV3(String key, String customer) {
        String[] p = key.split("\\|", -1);
        if (p.length != 6) throw new BizException("V3 授权文件字段不完整");
        String code = normalizeMachineCode(p[1]);
        String fileCustomer = p[2];
        String expire = p[3];

        if (!code.matches("[0-9A-F]{16}")) throw new BizException("授权文件中的机器码格式不正确");
        if (customer != null && !customer.isBlank() && !fileCustomer.isBlank()
                && !customer.trim().equalsIgnoreCase(fileCustomer.trim())) {
            throw new BizException("客户名称与授权文件不一致");
        }
        String local = normalizeMachineCode(machineCode());
        if (!local.equals(code)) {
            throw new BizException("授权文件与本机机器码不匹配（本机：" + machineCode() + "）");
        }
        clock.assertNotFutureIssued(p[4]);   // 系统时间被调回过去时要求先校时
        if (!"NEVER".equalsIgnoreCase(expire)) {
            try {
                if (LocalDate.parse(expire).isBefore(clock.effectiveDate())) {
                    throw new BizException("授权文件已过期（" + expire + "），请联系厂商续期");
                }
            } catch (BizException e) { throw e; }
            catch (DateTimeParseException e) { throw new BizException("授权文件有效期格式不正确"); }
        }
        if (!signatureValid(payload(p), p[5])) {
            throw new BizException("授权文件签名校验失败，请联系厂商重新签发");
        }
    }

    /**
     * 是否已激活：数据库状态 + 授权行完整性 + 授权文件本身的签名/机器码/有效期，三者全部通过。
     * 每次业务请求都会被拦截器调用，库内授权被篡改、时间锚被改动或授权到期会立即失效。
     */
    public boolean isActivated() {
        if (isCommunityEdition()) return true;
        License lic = scanMapper.getLicense();
        if (lic == null || !"ACTIVE".equals(lic.getStatus())) return false;
        if (lic.getLicenseSeal() == null || !seal(lic).equals(lic.getLicenseSeal())) return false;
        try { return verifyStoredLicense(lic); }
        catch (BizException e) { return false; }   // 时间锚被篡改 / 写入失败 → 视为未激活
    }

    /** 是否为不要求机器码授权的社区源码模式。 */
    public boolean isCommunityEdition() {
        return "community".equalsIgnoreCase(licenseMode == null ? "" : licenseMode.trim());
    }

    /** 复核库内授权文件：不依赖任何页面传参，全部按文件内容重新验签。 */
    private boolean verifyStoredLicense(License lic) {
        String key = lic.getLicenseKey();
        if (key == null || !key.startsWith("CPCM-LIC-V3|")) return false;
        String[] p = key.split("\\|", -1);
        if (p.length != 6) return false;
        String code = normalizeMachineCode(p[1]);
        if (!code.matches("[0-9A-F]{16}")) return false;
        if (!code.equals(normalizeMachineCode(lic.getMachineCode()))) return false;
        // 签发日期由厂商私钥签名保护：本机日期若被回拨到签发日之前，授权直接失效。
        // 这样即使把本机时间锚（数据库 + 隐藏文件）删掉再回拨系统时间，也无法延长授权。
        try {
            if (LocalDate.parse(p[4]).isAfter(clock.effectiveDate())) return false;
        } catch (java.time.format.DateTimeParseException e) {
            return false;
        }
        if (expired(p[3])) return false;
        return signatureValid(payload(p), p[5]);
    }

    public License status() {
        License lic = scanMapper.getLicense();
        if (lic == null) { lic = new License(); lic.setId(1); lic.setStatus("INACTIVE"); }
        if (lic.getMachineCode() == null) lic.setMachineCode(machineCode());
        return lic;
    }

    /** 仅供系统维护使用：清除激活状态与授权行完整性摘要（时间锚保留，防止重置后回拨时间）。 */
    public void reset() {
        License lic = scanMapper.getLicense();
        if (lic == null) return;
        lic.setStatus("INACTIVE");
        lic.setLicenseKey(null);
        lic.setActivatedAt(null);
        lic.setLicenseSeal(null);
        scanMapper.updateLicense(lic);
    }

    // ------------------------------------------------------------------
    // 内部工具
    // ------------------------------------------------------------------

    /** 与厂商端签名数据严格一致：版本|规范化机器码|客户名|有效期|签发日期。 */
    private static String payload(String[] p) {
        return "CPCM-LIC-V3|" + normalizeMachineCode(p[1]) + "|" + p[2] + "|" + p[3] + "|" + p[4];
    }

    private boolean signatureValid(String payload, String sign) {
        try {
            Signature sig = Signature.getInstance("SHA256withRSA");
            sig.initVerify(publicKey());
            sig.update(payload.getBytes(StandardCharsets.UTF_8));
            return sig.verify(Base64.getDecoder().decode(sign));
        } catch (Exception e) {
            return false;
        }
    }

    /** 用单调时间锚判断过期，系统时间回拨不改变结论。 */
    private boolean expired(String expire) {
        if ("NEVER".equalsIgnoreCase(expire)) return false;
        try { return LocalDate.parse(expire).isBefore(clock.effectiveDate()); }
        catch (DateTimeParseException e) { return true; }
    }

    /** 授权行完整性摘要：防止直接改 H2 库（status / license_key / machine_code / customer）。 */
    private static String seal(License l) {
        return sha256hex(String.join("|", sealSecretValue,
                nz(l.getStatus()), nz(l.getMachineCode()), nz(l.getLicenseKey()),
                nz(l.getCustomer()), nz(l.getActivatedAt())));
    }

    private static String nz(String s) { return s == null ? "" : s; }

    private PublicKey publicKey() {
        if (vendorPublicKey == null) {
            synchronized (this) {
                if (vendorPublicKey == null) {
                    try {
                        // 公钥来自编译进代码的常量：替换 classpath 里的 pem 文件不会影响验签
                        byte[] der = Base64.getDecoder().decode(SecurityConstants.VENDOR_PUBLIC_KEY_DER_B64);
                        vendorPublicKey = KeyFactory.getInstance("RSA")
                                .generatePublic(new X509EncodedKeySpec(der));
                    } catch (Exception e) {
                        throw new BizException("系统内置厂商公钥不可用，授权校验不可用");
                    }
                }
            }
        }
        return vendorPublicKey;
    }

    private String firstMac() {
        try {
            for (Enumeration<NetworkInterface> en = NetworkInterface.getNetworkInterfaces(); en.hasMoreElements();) {
                NetworkInterface ni = en.nextElement();
                if (ni.isLoopback() || !ni.isUp()) continue;
                byte[] mac = ni.getHardwareAddress();
                if (mac == null || mac.length == 0) continue;
                StringBuilder sb = new StringBuilder();
                for (byte b : mac) sb.append(String.format("%02X", b));
                return sb.toString();
            }
            // add by ydlixd 20261208 原问题：取首块网卡 MAC 失败被空 catch 吞掉，机器码退化为 NOMACADDRESS 时无任何线索；
            // 现改为：记 DEBUG 说明该兜底来源，返回值仍为 NOMACADDRESS（不改变机器码算法）。
        } catch (Exception e) {
            log.debug("读取首块网卡 MAC 失败，机器码将退化为 NOMACADDRESS：{}", e.toString());
        }
        return "NOMACADDRESS";
    }

    private static String sha256hex(String s) {
        try {
            byte[] b = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte x : b) sb.append(String.format("%02x", x));
            return sb.toString();
        } catch (Exception e) {
            // add by ydlixd 20261208 修复 P3-3（二次审计终版）：SHA-256 是 JRE 必备算法，
            // 走到这里说明运行环境异常；裸抛 RuntimeException 缺少语义，改为 IllegalStateException 并保留 cause。
            throw new IllegalStateException("计算机器码摘要失败：SHA-256 不可用", e);
        }
    }

}
