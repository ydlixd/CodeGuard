package com.cpcm.cr.entity;

import lombok.Data;

/** 报告审计执行步骤（add by ydlixd 20261210）：界面按时间线展示大模型的详细执行过程。 */
@Data
public class AuditStep {
    private Long id;
    private String sessionId;
    private Integer seq;
    private String ts;
    /** 分析报告 / 出具方案 / 准备源码 / 生成修复 / 人工审计 / 合并 / 推送 */
    private String phase;
    private String level;
    private String message;
    /** 提示词摘要、模型返回摘要等可展开细节 */
    private String detail;
}
