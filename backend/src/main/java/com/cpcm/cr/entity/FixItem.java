package com.cpcm.cr.entity;

import lombok.Data;

/** 修复明细：一条扫描问题对应的处理结果（自动修复 / 需人工）。 */
@Data
public class FixItem {
    private Long id;
    private String sessionId;
    private Integer seq;
    private String skillId;
    private String ruleId;
    private String severity;
    private String title;
    private String filePath;
    private Integer lineNo;
    /** AUTO_FIXED / MANUAL / SKIPPED */
    private String action;
    private String beforeText;
    private String afterText;
    private String note;

    /** 问题指纹（技能|规则|文件），复扫校验用 */
    private String fingerprint;
}
