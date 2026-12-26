package com.cpcm.cr.entity;

import lombok.Data;

/**
 * 修复会话：对某个扫描任务执行一轮"自动修复 → 复核 → 复扫 → 推送"。
 *
 * <p>状态机：RUNNING（修复中）→ READY（待复核）→ REVIEWED（复核通过）/ REVIEW_REJECTED（复核驳回）
 * → RESCANNING（复扫中）→ RESCANNED（复扫完成，可推送/下载）→ PUSHED（已推送）；
 * 任何阶段异常置 FAILED。
 */
@Data
public class FixSession {
    private String id;
    private String taskId;
    private Long projectId;
    private Long repoId;
    private String sourceType;
    private String status;
    /** 修复工作区（data/fix/<会话号>/src） */
    private String workspace;
    private Integer autoFixed;
    private Integer manualCount;
    private Integer fileCount;
    private String rescanTaskId;
    private String pushStatus;
    private String pushMessage;
    /** 复扫通过判定口径，例如"高危=0" */
    private String passRule;
    /** 修复发起人（复核人不能与发起人相同） */
    private String startedBy;
    private String reviewBy;
    private String reviewAt;
    private String message;
    private String createdAt;
    private String finishedAt;

    /** 复扫校验结果：自动修复已验证消失项 / 仍存在项 / 新增项 / 人工项（不计入判定） */
    private Integer verifiedFixed;
    private Integer stillPresent;
    private Integer introduced;
    private Integer manualIgnored;

    /** 乐观锁版本号（add by ydlixd 20261210）：状态推进时带 version 条件，避免并发覆盖。 */
    private Integer version;

    /** 展示用联表字段 */
    private String projectLabel;
    private String taskMessage;
    private Integer rescanHigh;
    private Integer rescanMid;
    private Integer rescanLow;
    private Integer rescanTotal;
}
