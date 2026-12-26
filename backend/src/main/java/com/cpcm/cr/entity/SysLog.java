package com.cpcm.cr.entity;

import lombok.Data;

/** 系统日志：账号登录 / 退出 / 登录失败等访问行为（只追加，不修改）。 */
@Data
public class SysLog {
    private Long id;
    private String ts;
    private String username;
    /** LOGIN / LOGOUT / LOGIN_FAIL */
    private String action;
    private String ip;
    private String userAgent;
    private String detail;
}
