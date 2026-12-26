package com.cpcm.cr.entity;

import lombok.Data;

/** 扫描配置：按项目维护文件包含 / 排除规则，在扫描文件枚举阶段生效。 */
@Data
public class ScanConfig {
    private Long projectId;
    /** 包含规则（每行一个 glob），为空表示不限制 */
    private String includePatterns;
    /** 排除规则（每行一个 glob） */
    private String excludePatterns;
    /** 排除的扩展名（逗号分隔，如 .min.js,.map） */
    private String excludeExts;
    private Boolean enabled;
    private String updatedAt;
    private String updatedBy;

    /** 联表展示用 */
    private String projectName;
}
