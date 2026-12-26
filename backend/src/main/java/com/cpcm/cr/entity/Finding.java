package com.cpcm.cr.entity;

import lombok.Data;

@Data
public class Finding {
    private Long id;
    private String taskId;
    private Integer seq;
    private String skillId;
    private String ruleId;
    private String severity;
    private String category;
    private String side;
    private String title;
    private String basis;
    private String description;
    private String filePath;
    private Integer lineNo;
    private String evidence;
    private String remediation;
    private String attribute;
    private String snippet;

    /** 组件扫描结构化字段：组件名 / 当前版本 / 建议升级版本 / CVE 编号 */
    private String componentName;
    private String componentVersion;
    private String fixVersion;
    private String cveId;

    /** 问题审计：PENDING 待审计 / CONFIRMED 已确认 / IGNORED 已忽略 */
    private String auditStatus;
    private String auditBy;
    private String auditAt;
    private String auditNote;

    /** AI 复审结论（add by ydlixd 20261209）：CONFIRMED 确认存在 / FALSE_POSITIVE 疑似误报 / 空为未复审 */
    private String aiVerdict;
    private String aiReason;
    private String aiReviewedAt;

    /** 乐观锁版本号（add by ydlixd 20261210）：审计状态回写带 version 条件，避免并发覆盖。 */
    private Integer version;

    /** 联表展示用（问题列表按项目汇总） */
    private Long projectId;
    private String projectName;

    /**
     * 组件类问题的依赖路径（由 evidence 解析出来）。
     * add by ydlixd 20261208：分析页组件清单只需要这一行路径，不必把整段 evidence 传给前端，
     * 因此服务端预先裁剪成短字符串，减少响应体积。
     */
    private String depPath;
}
