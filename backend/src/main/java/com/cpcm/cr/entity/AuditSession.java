package com.cpcm.cr.entity;

import lombok.Data;

/**
 * 报告审计会话（add by ydlixd 20261210）。
 *
 * <p>一次「报告审计」= 大模型解析扫描结果并出具修复方案 → 按方案生成暂存态源码修复
 * → 人工逐项/批量审计 → 合并到源码工程 / 推送仓库。会话记录整体状态与工作区。
 */
@Data
public class AuditSession {
    private String id;
    private String taskId;
    private Long projectId;
    private Long repoId;
    private String sourceType;
    /** PLANNING / PLAN_READY / FIXING / STAGED / REVIEWED / MERGED / PUSHED / PUSH_FAILED / FAILED */
    private String status;
    /** 大模型出具的修复方案（Markdown） */
    private String plan;
    private String model;
    private String message;
    /** 源码工作区（.../audit/&lt;id&gt;/src） */
    private String workspace;
    private String pushStatus;
    private String pushMessage;
    private Integer mergedFiles;
    private String createdBy;
    private String createdAt;
    private String updatedAt;

    /** 最终修复报告（add by ydlixd 20261210）：Word / PDF 路径与生成时间 */
    private String reportDocx;
    private String reportPdf;
    private String reportAt;

    /** 乐观锁版本号（add by ydlixd 20261210）：状态推进时带 version 条件，避免并发覆盖。 */
    private Integer version;

    /** 列表展示用派生字段（非表列） */
    private String taskLabel;
    private String projectName;
    private Integer changeCount;
    private Integer approvedCount;
}
