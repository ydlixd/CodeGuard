package com.cpcm.cr.service;

import com.cpcm.cr.common.BizException;
import com.cpcm.cr.mapper.ScanMapper;
import com.cpcm.cr.util.SecurityConstants;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;

/**
 * 单调时间锚：防止把系统时间调回过去来延长授权。
 *
 * <p>锚点同时写在数据库 t_setting 与数据目录下的隐藏文件 .cpcm_clock，两处都带
 * HMAC-SHA256（密钥保存在本机数据目录），有效日期取「两处锚点 + 当前系统日期」的最大值。
 * 只要任意一处记录了更晚的日期，回拨系统时间就不再影响有效期判断；直接改锚点
 * 会因摘要不匹配被判定为未激活。
 *
 * <p>内存中缓存已加载的锚点，仅在跨天（真实时间前进）时才写盘，业务请求无额外 IO。
 */
@Component
@RequiredArgsConstructor
public class LicenseClock {

    private static final Logger log = LoggerFactory.getLogger(LicenseClock.class);
    // add by ydlixd 20261210 命名规范：原名 KEY 改为 clockAnchorKey（YY-NAME-02）
    private static final String clockAnchorKey = "license.clock.anchor";

    private final ScanMapper scanMapper;

    @Value("${cpcm.data-dir:./data}")
    private String dataDir;

    private volatile boolean loaded;
    private volatile LocalDate cachedAnchor;
    private final Object lock = new Object();

    /** 用于判断是否过期的「有效日期」，恒不早于历史记录过的最大日期。 */
    public LocalDate effectiveDate() {
        LocalDate now = LocalDate.now();
        LocalDate anchor = anchor();
        if (anchor == null || now.isAfter(anchor)) {
            persist(now);
            return now;
        }
        // 锚点明显超前本机日期（虚拟机快照回滚、BIOS/时区错误、人为调前）时给出明确告警，
        // 避免授权被静默锁定在过期状态而无人知晓。
        if (anchor.isAfter(now.plusDays(7))) {
            log.warn("授权时间锚（{}）明显晚于本机日期（{}），请检查系统时间；如为误操作请联系厂商处理", anchor, now);
        }
        return anchor.isAfter(now) ? anchor : now;
    }

    /** 激活成功后落盘锚点（含授权文件签发日期，防止激活前把时间调到很早）。 */
    public void anchorOnActivate(String issued) {
        LocalDate today = LocalDate.now();
        LocalDate base = today;
        try {
            LocalDate d = LocalDate.parse(issued);
            if (d.isAfter(base)) base = d;
            // add by ydlixd 20261208 原问题：签发日期解析失败被空 catch 吞掉，锚点只按本机日期落盘，事后无法解释“锚点为今天”；
            // 现改为：记 DEBUG 并保留原始入参，锚点取值逻辑不变（仍以本机日期为基准）。
        } catch (Exception e) {
            log.debug("授权签发日期无法解析，锚点改用本机日期：issued={}, 原因={}", issued, e.toString());
        }
        LocalDate anchor = anchor();
        if (anchor == null || base.isAfter(anchor)) persist(base);
    }

    /** 签发日期明显晚于本机日期，说明系统时间被调回过去，要求先校时。 */
    public void assertNotFutureIssued(String issued) {
        try {
            if (LocalDate.parse(issued).isAfter(LocalDate.now().plusDays(1))) {
                throw new BizException("授权文件签发日期晚于本机日期，请校准系统时间后重新激活");
            }
        } catch (BizException e) {
            throw e;
        } catch (DateTimeParseException e) {
            throw new BizException("授权文件签发日期格式不正确");
        }
    }

    // ------------------------------------------------------------------

    private LocalDate anchor() {
        if (loaded) return cachedAnchor;
        synchronized (lock) {
            if (loaded) return cachedAnchor;
            LocalDate db = parseVerified(readDb());
            LocalDate file = parseVerified(readFile());
            cachedAnchor = max(db, file);
            loaded = true;
            if (cachedAnchor != null) log.info("授权时间锚：{}", cachedAnchor);
            return cachedAnchor;
        }
    }

    private void persist(LocalDate date) {
        String value = date + "|" + SecurityConstants.hmacHex(date.toString());
        synchronized (lock) {
            try {
                scanMapper.saveSetting(clockAnchorKey, value);
            } catch (Exception e) {
                // 数据库写入失败时不能放行，否则时间锚会失效
                throw new BizException("授权时间锚写入失败，请检查数据目录权限");
            }
            writeFile(value);
            cachedAnchor = date;
            loaded = true;
        }
    }

    private String readDb() {
        try { return scanMapper.getSetting(clockAnchorKey); }
        catch (Exception e) { throw new BizException("授权时间锚读取失败，请检查数据库"); }
    }

    private String readFile() {
        try {
            Path p = clockFile();
            return Files.isRegularFile(p) ? Files.readString(p, StandardCharsets.UTF_8).trim() : null;
        } catch (Exception e) {
            throw new BizException("授权时间锚文件读取失败，请检查数据目录");
        }
    }

    private void writeFile(String value) {
        try {
            Path p = clockFile();
            Files.createDirectories(p.getParent());
            Files.writeString(p, value, StandardCharsets.UTF_8);
        } catch (Exception e) {
            log.warn("授权时间锚文件写入失败（数据库副本仍有效）：{}", e.getMessage());
        }
    }

    private Path clockFile() {
        return Paths.get(dataDir).resolve(".cpcm_clock");
    }

    /** 空记录返回 null；记录存在但摘要/格式不对视为被篡改，直接拒绝。 */
    private LocalDate parseVerified(String raw) {
        if (raw == null || raw.isBlank()) return null;
        // add by ydlixd 20261210 命名规范：原名 i 改为 sepIndex（YY-NAME-02）
        int sepIndex = raw.lastIndexOf('|');
        if (sepIndex <= 0) throw new BizException("授权时间锚被篡改，请联系厂商重新激活");
        String date = raw.substring(0, sepIndex);
        String mac = raw.substring(sepIndex + 1);
        if (!SecurityConstants.constantEquals(SecurityConstants.hmacHex(date), mac)) {
            throw new BizException("授权时间锚被篡改，请联系厂商重新激活");
        }
        try { return LocalDate.parse(date); }
        catch (DateTimeParseException e) { throw new BizException("授权时间锚被篡改，请联系厂商重新激活"); }
    }

    private static LocalDate max(LocalDate a, LocalDate b) {
        if (a == null) return b;
        if (b == null) return a;
        return a.isAfter(b) ? a : b;
    }
}
