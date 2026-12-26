package com.cpcm.cr.entity;

import lombok.Data;

/**
 * 报告审计的逐文件修改（add by ydlixd 20261210）。
 *
 * <p>「暂存态」：修改先落在会话工作区，不直接改动源码工程；人工审计通过后才合并/推送。
 * status：PENDING（待审计）/ APPROVED（通过）/ REJECTED（驳回）/ REVERTED（已撤回）/ MERGED（已合并）。
 */
@Data
public class AuditChange {
    private Long id;
    private String sessionId;
    private Integer seq;
    private String filePath;
    private Integer lineNo;
    private String title;
    /** 问题类别（安全合规 / 代码质量 / 未使用代码…，add by ydlixd 20261210：推送时按类别分别提交） */
    private String category;
    private String beforeText;
    private String afterText;
    private String diff;
    private String status;
    private String note;
    private String reviewedBy;
    private String reviewedAt;
    /** add by ydlixd 20261210 乐观锁（BANK-007） */
    private Integer version;
}
