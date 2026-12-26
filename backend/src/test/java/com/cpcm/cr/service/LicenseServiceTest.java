package com.cpcm.cr.service;

import com.cpcm.cr.common.BizException;
import com.cpcm.cr.entity.License;
import com.cpcm.cr.mapper.ScanMapper;
import com.cpcm.cr.util.SecurityConstants;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.StringJoiner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 授权校验测试（负向路径为主）。
 *
 * <p>add by ydlixd 20261211：原问题——授权是商业产品的收入边界，{@code LicenseService} 零测试。
 * 这里不改动任何生产逻辑，只把「必须拒绝」的分支固化成断言：非 V3 格式、字段缺失、机器码不匹配、
 * 摘要被篡改、状态非 ACTIVE、有效期非法、时间锚被篡改，任何一条漏判都等于可被绕过授权。
 *
 * <p>为了覆盖「摘要正确但后续环节失败」的分支，测试按 {@code LicenseService.seal} 的公开算法
 * （SHA-256(secret|status|machineCode|licenseKey|customer|activatedAt)）自行计算完整性摘要。
 *
 * <p>不做「正向激活成功」用例：那需要厂商私钥签发的真实授权文件，私钥不应进入测试资产。
 * 正向链路由 {@code SecurityConstantsTest} 校验公钥指纹完整性来兜底。
 */
class LicenseServiceTest {

    private static final String LOCAL_CODE = "A1B2C3D4E5F60718";
    private static final String LOCAL_CODE_GROUPED = "A1B2-C3D4-E5F6-0718";
    private static final String CUSTOMER = "演示客户";
    private static final String ACTIVATED_AT = "2026-01-01 00:00:00";

    private ScanMapper scanMapper;
    private LicenseClock clock;
    private LicenseService service;

    @BeforeEach
    void setUp() {
        scanMapper = mock(ScanMapper.class);
        clock = mock(LicenseClock.class);
        service = new LicenseService(scanMapper, clock);
        when(clock.effectiveDate()).thenReturn(LocalDate.now());
    }

    private License license(String status, String key, String machineCode, String seal) {
        License l = new License();
        l.setId(1);
        l.setStatus(status);
        l.setLicenseKey(key);
        l.setMachineCode(machineCode);
        l.setCustomer(CUSTOMER);
        l.setActivatedAt(ACTIVATED_AT);
        l.setLicenseSeal(seal);
        return l;
    }

    /** 与 LicenseService.seal 同口径计算完整性摘要，用于构造「摘要正确」的授权行。 */
    private static String seal(String status, String key, String machineCode) {
        StringJoiner j = new StringJoiner("|");
        j.add(SecurityConstants.sealSecret());
        j.add(nz(status));
        j.add(nz(machineCode));
        j.add(nz(key));
        j.add(CUSTOMER);
        j.add(ACTIVATED_AT);
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(j.toString().getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private License sealedLicense(String status, String key) {
        return license(status, key, LOCAL_CODE_GROUPED, seal(status, key, LOCAL_CODE_GROUPED));
    }

    // ------------------------------------------------------------------
    // 纯函数
    // ------------------------------------------------------------------

    @Test
    @DisplayName("机器码规范化：去横线/空格并转大写")
    void normalizesMachineCode() {
        assertEquals(LOCAL_CODE, LicenseService.normalizeMachineCode(LOCAL_CODE_GROUPED));
        assertEquals(LOCAL_CODE, LicenseService.normalizeMachineCode(" a1b2-c3d4 e5f6-0718 "));
        assertEquals("", LicenseService.normalizeMachineCode(null));
    }

    @Test
    @DisplayName("本机机器码：库内已有值时直接返回，不重复计算")
    void machineCodeUsesStoredValue() {
        when(scanMapper.getLicense()).thenReturn(license("INACTIVE", null, LOCAL_CODE_GROUPED, null));
        assertEquals(LOCAL_CODE_GROUPED, service.machineCode());
    }

    // ------------------------------------------------------------------
    // activate：格式与内容校验
    // ------------------------------------------------------------------

    @Test
    @DisplayName("激活：空授权文件直接拒绝")
    void activateRejectsBlank() {
        assertThrows(BizException.class, () -> service.activate("  ", null));
    }

    @Test
    @DisplayName("激活：非 V3 版本前缀拒绝")
    void activateRejectsWrongVersion() {
        assertThrows(BizException.class, () -> service.activate("CPCM-LIC-V2|a|b|c|d|e", null));
    }

    @Test
    @DisplayName("激活：字段数不是 6 段时拒绝")
    void activateRejectsWrongFieldCount() {
        assertThrows(BizException.class, () -> service.activate("CPCM-LIC-V3|a|b|c|d", null));
    }

    @Test
    @DisplayName("激活：机器码格式非 16 位十六进制时拒绝")
    void activateRejectsBadMachineCodeFormat() {
        when(scanMapper.getLicense()).thenReturn(license("INACTIVE", null, LOCAL_CODE_GROUPED, null));
        assertThrows(BizException.class,
                () -> service.activate("CPCM-LIC-V3|XYZ|" + CUSTOMER + "|NEVER|2026-01-01|sig", null));
    }

    @Test
    @DisplayName("激活：授权文件机器码与本机不一致时拒绝")
    void activateRejectsMachineCodeMismatch() {
        when(scanMapper.getLicense()).thenReturn(license("INACTIVE", null, LOCAL_CODE_GROUPED, null));
        assertThrows(BizException.class,
                () -> service.activate("CPCM-LIC-V3|0000000000000000|" + CUSTOMER + "|NEVER|2026-01-01|sig", null));
    }

    @Test
    @DisplayName("激活：客户名与授权文件不一致时拒绝")
    void activateRejectsCustomerMismatch() {
        when(scanMapper.getLicense()).thenReturn(license("INACTIVE", null, LOCAL_CODE_GROUPED, null));
        assertThrows(BizException.class,
                () -> service.activate("CPCM-LIC-V3|" + LOCAL_CODE + "|授权客户|NEVER|2026-01-01|sig", "另一个客户"));
    }

    @Test
    @DisplayName("激活：签名伪造时拒绝（字段齐全且机器码匹配也过不了验签）")
    void activateRejectsForgedSignature() {
        when(scanMapper.getLicense()).thenReturn(license("INACTIVE", null, LOCAL_CODE_GROUPED, null));
        BizException ex = assertThrows(BizException.class,
                () -> service.activate("CPCM-LIC-V3|" + LOCAL_CODE + "|" + CUSTOMER + "|NEVER|2026-01-01|Zm9yZ2Vk", null));
        assertTrue(ex.getMessage().contains("签名"), "应明确提示签名校验失败：" + ex.getMessage());
    }

    @Test
    @DisplayName("激活：有效期已过期时拒绝")
    void activateRejectsExpired() {
        when(scanMapper.getLicense()).thenReturn(license("INACTIVE", null, LOCAL_CODE_GROUPED, null));
        when(clock.effectiveDate()).thenReturn(LocalDate.of(2026, 12, 11));
        assertThrows(BizException.class,
                () -> service.activate("CPCM-LIC-V3|" + LOCAL_CODE + "|" + CUSTOMER + "|2020-01-01|2020-01-01|sig", null));
    }

    @Test
    @DisplayName("激活：有效期格式非法时拒绝")
    void activateRejectsBadExpireFormat() {
        when(scanMapper.getLicense()).thenReturn(license("INACTIVE", null, LOCAL_CODE_GROUPED, null));
        assertThrows(BizException.class,
                () -> service.activate("CPCM-LIC-V3|" + LOCAL_CODE + "|" + CUSTOMER + "|2026/12/31|2026-01-01|sig", null));
    }

    // ------------------------------------------------------------------
    // isActivated：fail-closed
    // ------------------------------------------------------------------

    @Test
    @DisplayName("未激活：库内无授权行")
    void notActivatedWhenNoRow() {
        when(scanMapper.getLicense()).thenReturn(null);
        assertFalse(service.isActivated());
    }

    @Test
    @DisplayName("未激活：状态不是 ACTIVE")
    void notActivatedWhenStatusNotActive() {
        when(scanMapper.getLicense()).thenReturn(sealedLicense("INACTIVE",
                "CPCM-LIC-V3|" + LOCAL_CODE + "|" + CUSTOMER + "|NEVER|2026-01-01|sig"));
        assertFalse(service.isActivated());
    }

    @Test
    @DisplayName("未激活：授权行完整性摘要缺失")
    void notActivatedWhenSealMissing() {
        when(scanMapper.getLicense()).thenReturn(license("ACTIVE",
                "CPCM-LIC-V3|" + LOCAL_CODE + "|" + CUSTOMER + "|NEVER|2026-01-01|sig", LOCAL_CODE_GROUPED, null));
        assertFalse(service.isActivated());
    }

    @Test
    @DisplayName("未激活：直接改库伪造的摘要与重新计算的摘要不一致")
    void notActivatedWhenSealTampered() {
        // 攻击者手工把 status 改成 ACTIVE，但算不出正确的 HMAC
        when(scanMapper.getLicense()).thenReturn(license("ACTIVE",
                "CPCM-LIC-V3|" + LOCAL_CODE + "|" + CUSTOMER + "|NEVER|2026-01-01|sig",
                LOCAL_CODE_GROUPED, "deadbeef"));
        assertFalse(service.isActivated());
    }

    @Test
    @DisplayName("未激活：摘要正确但授权文件不是 V3 格式（深入验签前即拒绝）")
    void notActivatedWhenKeyNotV3() {
        when(scanMapper.getLicense()).thenReturn(sealedLicense("ACTIVE", "CPCM-LIC-V2|a|b|c|d|e"));
        assertFalse(service.isActivated());
    }

    @Test
    @DisplayName("未激活：摘要正确但授权文件机器码与本机不符")
    void notActivatedWhenKeyMachineCodeMismatch() {
        when(scanMapper.getLicense()).thenReturn(sealedLicense("ACTIVE",
                "CPCM-LIC-V3|0000000000000000|" + CUSTOMER + "|NEVER|2026-01-01|sig"));
        assertFalse(service.isActivated());
    }

    @Test
    @DisplayName("未激活：摘要正确但授权文件已过期")
    void notActivatedWhenKeyExpired() {
        when(scanMapper.getLicense()).thenReturn(sealedLicense("ACTIVE",
                "CPCM-LIC-V3|" + LOCAL_CODE + "|" + CUSTOMER + "|2020-01-01|2020-01-01|sig"));
        assertFalse(service.isActivated());
    }

    @Test
    @DisplayName("未激活：摘要正确但授权文件签名伪造")
    void notActivatedWhenKeySignatureForged() {
        when(scanMapper.getLicense()).thenReturn(sealedLicense("ACTIVE",
                "CPCM-LIC-V3|" + LOCAL_CODE + "|" + CUSTOMER + "|NEVER|2026-01-01|Zm9yZ2Vk"));
        assertFalse(service.isActivated());
    }

    @Test
    @DisplayName("重置：清空激活状态后不再视为已激活")
    void resetClearsActivation() {
        License stored = sealedLicense("ACTIVE",
                "CPCM-LIC-V3|" + LOCAL_CODE + "|" + CUSTOMER + "|NEVER|2026-01-01|sig");
        when(scanMapper.getLicense()).thenReturn(stored);
        when(scanMapper.updateLicense(any(License.class))).thenReturn(1);

        service.reset();

        assertEquals("INACTIVE", stored.getStatus());
        assertFalse(service.isActivated());
    }

    @Test
    @DisplayName("时间锚被篡改：isActivated 返回 false 而不是抛异常")
    void notActivatedWhenClockTampered() {
        when(scanMapper.getLicense()).thenReturn(sealedLicense("ACTIVE",
                "CPCM-LIC-V3|" + LOCAL_CODE + "|" + CUSTOMER + "|NEVER|2026-01-01|sig"));
        when(clock.effectiveDate()).thenThrow(new BizException("授权时间锚被篡改"));

        assertFalse(service.isActivated(), "时间锚异常必须收敛为未激活，不能向业务层抛异常");
    }
}
