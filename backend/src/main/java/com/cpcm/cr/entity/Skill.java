package com.cpcm.cr.entity;

import lombok.Data;

@Data
public class Skill {
    private String id;
    private String name;
    private String category;
    /** 所属行业：通用 / 金融·银行 / 金融·支付 / 报表平台 / 安全扫描审查 */
    private String industry;
    private String severity;
    private String side;
    private String description;
    private String basis;
    private String remediation;
    private Boolean skillPack;
    private String packDir;
    private String script;
    private Integer ruleCount;
    private Boolean enabled;
    private Integer sortOrder;
    private String source;
    /** 乐观锁版本号（add by ydlixd 20261210）：启停开关 UPDATE 带 version 条件，避免并发覆盖。 */
    private Integer version;
}
