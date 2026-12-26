package com.cpcm.cr.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;
import lombok.ToString;

@Data
@ToString
public class License {
    private Integer id;
    private String machineCode;

    /** 完整授权文件（含厂商签名）：不序列化给前端、不写入日志。 */
    @ToString.Exclude
    @JsonIgnore
    private String licenseKey;

    private String activatedAt;
    private String status;
    private String customer;

    /** 授权行完整性摘要，防止直接改数据库绕过授权。 */
    @ToString.Exclude
    @JsonIgnore
    private String licenseSeal;
}
