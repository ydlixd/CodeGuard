package com.cpcm.cr.entity;

import lombok.Data;

/** 项目：代码审计的归属单元，一个项目下可挂多个代码仓库、多次扫描任务。 */
@Data
public class Project {
    private Long id;
    /** 项目编号（唯一，界面上按编号检索） */
    private String code;
    private String name;
    private String description;
    /** 项目负责人 / 对接人 */
    private String owner;
    private Boolean enabled;
    private String createdAt;
    private String updatedAt;
    /** 乐观锁版本号（add by ydlixd 20261210）：UPDATE 带 version 条件，避免并发编辑互相覆盖。 */
    private Integer version;

    /** 统计字段（查询时联表计算，非表列） */
    private Integer repoCount;
    private Integer taskCount;
    private String lastScanAt;
}
