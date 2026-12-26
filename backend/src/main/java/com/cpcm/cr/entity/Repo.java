package com.cpcm.cr.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;
import lombok.ToString;

/** 仓库接入：待扫描源码工程的 Git / SVN 地址与访问凭据。 */
@Data
@ToString
public class Repo {
    private Long id;
    private Long projectId;
    private String name;
    /** 仓库类型：GIT / SVN（add by ydlixd 20261210；历史数据为空按 GIT 处理）。 */
    private String repoType;
    private String gitUrl;
    /** 已废弃：分支改由扫描时选择，此字段仅兼容历史数据（保留以便编译与老数据读取） */
    @Deprecated
    private String branch;
    private String username;

    /** 凭据密文（AES-GCM）：不序列化给前端、不写入日志。 */
    @ToString.Exclude
    @JsonIgnore
    private String credential;

    private String remark;
    private Boolean enabled;
    private String createdAt;
    private String updatedAt;
    /** 乐观锁版本号（add by ydlixd 20261210）：UPDATE 带 version 条件，避免并发编辑互相覆盖。 */
    private Integer version;

    /** 展示用派生字段（查询时联表计算，非表列） */
    private String projectName;
    private Boolean hasCredential;
    private String lastScanAt;
    /** 缓存状态：READY / RUNNING / FAILED / COLD（非表列） */
    private String cacheState;
    private Integer lastRunNo;
}
