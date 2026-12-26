package com.cpcm.cr.entity;

import lombok.Data;

/** 模型调用日志：每次调用大模型的场景、耗时、请求/响应摘要与报错（add by ydlixd 20261209）。 */
@Data
public class ModelLog {
    private Long id;
    private String ts;
    /** 关联扫描任务号（测试连接为空） */
    private String taskId;
    /** REVIEW / TEST */
    private String action;
    private String model;
    /** SUCCESS / FAIL */
    private String status;
    private Integer durationMs;
    private Integer requestChars;
    private Integer responseChars;
    /** 请求摘要（截断） */
    private String prompt;
    /** 响应摘要（截断） */
    private String response;
    private String error;
}
