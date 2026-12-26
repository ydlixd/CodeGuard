package com.cpcm.cr.entity;

import lombok.Data;

@Data
public class SkillRule {
    private Long id;
    private String skillId;
    private String ruleId;
    private String title;
    private String category;
    private String severity;
    private String description;
    private String basis;
    private String remediation;
    private Boolean enabled;
    private Integer sortOrder;
    // add by ydlixd 20261210 乐观锁（BANK-007）：规则启停的并发控制在 version 上，历史行默认 0。
    private Integer version;
}
