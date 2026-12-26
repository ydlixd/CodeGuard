package com.cpcm.cr.entity;

import lombok.Data;

/** 操作日志：业务操作（扫描任务创建/启动/重扫/删除、报告重建等）留痕。 */
@Data
public class OperationLog {
    private Long id;
    private String ts;
    private String username;
    /** 模块：扫描任务 / 报告等 */
    private String module;
    private String action;
    /** 操作对象：任务号、项目/仓库等可读标识 */
    private String target;
    /** SUCCESS / FAIL */
    private String result;
    private String detail;
    private String ip;
}
