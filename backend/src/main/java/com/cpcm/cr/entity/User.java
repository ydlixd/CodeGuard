package com.cpcm.cr.entity;

import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;
import lombok.ToString;

@Data
@ToString
public class User {
    private Long id;
    private String username;
    /** 口令散列：禁止写入日志（toString）与序列化给前端。 */
    @ToString.Exclude
    @JsonIgnore
    private String password;

    private String realName;
    private String role;
    private String permissions;
    private Boolean enabled;
    private String createdAt;
    private String lastLogin;
    /** 会话纪元：改密/禁用/改权限后 +1，旧会话失效（SEC-07）。 */
    private Long sessionEpoch;
    /** 乐观锁版本号（add by ydlixd 20261210）：编辑用户时带 version 条件，避免并发编辑互相覆盖。 */
    private Integer version;
}
