package com.cpcm.cr.config;

import lombok.Getter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 系统身份信息：名称、版本、版权。
 *
 * <p>前端登录页/顶栏/关于处统一从 {@code GET /api/meta} 读取，避免名称与版本
 * 散落在多个文件中改漏。默认值即「码盾（CodeGuard）」V2.1.2。
 */
@Getter
@Component
public class AppMeta {

    @Value("${cpcm.app.name:码盾（CodeGuard）}")
    private String name;

    @Value("${cpcm.app.short-name:码盾}")
    private String shortName;

    @Value("${cpcm.app.name-en:CodeGuard}")
    private String nameEn;

    @Value("${cpcm.app.version:2.1.2}")
    private String version;

    @Value("${cpcm.app.copyright:© 2026 码盾（CodeGuard） 版权所有}")
    private String copyright;

    @Value("${cpcm.app.vendor:码盾产品组}")
    private String vendor;

    /** 展示用版本号，统一带 V 前缀。 */
    public String displayVersion() {
        // add by ydlixd 20261210 命名规范：原名 v 改为 versionText（YY-NAME-02）
        String versionText = version == null ? "" : version.trim();
        if (versionText.isEmpty()) return "V0.0.0";
        return versionText.startsWith("V") || versionText.startsWith("v") ? versionText : "V" + versionText;
    }
}
