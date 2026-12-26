package com.cpcm.cr.entity;

import lombok.Data;

@Data
public class ScanTask {
    private String id;
    private String projectName;
    private String sourceType;
    private String packageName;
    private String gitUrl;
    private String scanMode;
    /** 扫描类型：security 安全扫描 / code 代码扫描 / component 组件扫描（决定匹配哪些技能） */
    private String scanType;
    private String status;
    private Integer progress;
    private String message;
    private String skillIds;
    private Integer totalFiles;
    private Integer totalLines;
    private Integer findingCount;
    private Integer highCount;
    private Integer midCount;
    private Integer lowCount;
    private String reportDocx;
    private String reportXlsx;
    private String createdAt;
    /** 本次扫描实际开始时间（add by ydlixd 20261210）：草稿启动、排队后真正开跑时写入，用于列表的「开始时间」与耗时 */
    private String startedAt;
    private String finishedAt;

    /** v2.1：项目 / 仓库 / 第几次扫描 / 重扫来源，用于多次扫描结果对比 */
    private Long projectId;
    private Long repoId;
    private Integer runNo;
    private String parentTaskId;

    /** 实际扫描的提交信息（Git 任务） */
    private String gitSha;
    private String gitShortSha;
    private String gitCommitAuthor;
    private String gitCommitDate;
    private String gitCommitSubject;
    /** 本次扫描选择的分支（Git 任务必填） */
    private String gitBranch;

    /** 发起时的筛选条件：提交人 / 起止日期 / SHA */
    /** 多提交扫描：逗号分隔的 SHA 列表 */
    private String gitShas;
    /**
     * 扫描口径（add by ydlixd 20261214）：commit = 按提交增量（只扫所选提交改动的文件）；
     * full 或空 = 全量扫描（压缩包、分支最新、或显式设置 CPCM_SCAN_COMMIT_SCOPE=snapshot）。
     * 仅用于列表/详情/报告展示与排查，不参与任何统计判定。
     */
    private String scanScope;
    private String gitShaFilter;
    private String gitAuthorFilter;
    private String gitSince;
    private String gitUntil;
    /** 展示用联表字段（非表列） */
    private String projectLabel;
    private String repoName;
    /** 最近一次修复会话（列表页显示"复核"按钮状态） */
    private String fixSessionId;
    private String fixStatus;

    /** AI 复审统计（add by ydlixd 20261209）：复核条数 / 确认 / 疑似误报 */
    private Integer aiReviewed;
    private Integer aiConfirmed;
    private Integer aiFalsePositive;

    /** 乐观锁版本号（add by ydlixd 20261210）：状态/进度回写带 version 条件，避免并发覆盖。 */
    private Integer version;
}
