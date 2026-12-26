package com.cpcm.cr.entity;

import lombok.Data;

/** 站内消息（add by ydlixd 20261210）：AI 复审等后台任务完成后通知发起人。 */
@Data
public class Notice {
    private Long id;
    private String ts;
    private String username;
    /** AI_REVIEW / REPORT / SYSTEM */
    private String type;
    private String title;
    private String content;
    /** 关联任务号（可点击跳转） */
    private String taskId;
    private Boolean readFlag;
    /** 乐观锁版本号（add by ydlixd 20261210）：标记已读时带 version 条件，避免并发覆盖。 */
    private Integer version;
}
