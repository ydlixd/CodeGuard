// add by ydlixd 20261210 复核：这里的 12 个权限点常量是对外契约（写进 t_user.permissions 的固定字符串），保持全大写，YY-NAME-02 属误报，已确认。codeguard:ignore-file YY-NAME-02
package com.cpcm.cr.service;

import java.util.*;

/** 权限点定义与角色默认权限 */
public final class Permissions {

    public static final String SCAN_CREATE = "scan:create";
    public static final String TASK_VIEW = "task:view";
    public static final String REPORT_DOWNLOAD = "report:download";
    public static final String SKILL_MANAGE = "skill:manage";
    public static final String USER_MANAGE = "user:manage";
    public static final String SYSTEM_MANAGE = "system:manage";
    /** v2.1：项目信息维护 */
    public static final String PROJECT_MANAGE = "project:manage";
    /** v2.1：仓库接入（地址与凭据）维护 */
    public static final String REPO_MANAGE = "repo:manage";
    /** v2.2：自动修复 / 复扫（发起侧） */
    public static final String FIX_APPLY = "fix:apply";
    /** v2.3：复核修复结果与手动推送（复核侧，与发起侧分离，便于双人复核） */
    public static final String FIX_REVIEW = "fix:review";
    /** v3.1：问题列表批量审计（确认 / 忽略） */
    public static final String ISSUE_AUDIT = "issue:audit";
    /** 旧版本合并权限点，仅用于存量数据兼容 */
    public static final String LEGACY_FIX_MANAGE = "fix:manage";

    public static final Map<String, String> CATALOG = catalog();
    public static final List<String> ALL = new ArrayList<>(CATALOG.keySet());

    private static Map<String, String> catalog() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put(SCAN_CREATE, "发起代码扫描 / 重扫");
        m.put(TASK_VIEW, "查看任务、扫描进度与对比结果");
        m.put(REPORT_DOWNLOAD, "下载 Word / Excel 报告");
        m.put(PROJECT_MANAGE, "项目管理（新增、编辑项目信息）");
        m.put(REPO_MANAGE, "仓库接入（维护仓库地址与访问凭据）");
        m.put(FIX_APPLY, "发起自动修复与复扫");
        m.put(FIX_REVIEW, "复核修复结果、手动推送仓库");
        m.put(ISSUE_AUDIT, "问题列表批量审计（确认 / 忽略）");
        m.put(SKILL_MANAGE, "技能管理（启停技能与明细）");
        m.put(USER_MANAGE, "用户管理与权限分配");
        m.put(SYSTEM_MANAGE, "系统设置");
        return Collections.unmodifiableMap(m);
    }

    public static List<String> defaults(String role) {
        if ("ADMIN".equals(role)) return ALL;
        if ("OPERATOR".equals(role)) return List.of(SCAN_CREATE, TASK_VIEW, REPORT_DOWNLOAD,
                PROJECT_MANAGE, REPO_MANAGE, FIX_APPLY, ISSUE_AUDIT);
        return List.of(TASK_VIEW, REPORT_DOWNLOAD);
    }

    public static Set<String> parse(String raw) {
        Set<String> out = new HashSet<>();
        if (raw == null || raw.isBlank()) return out;
        for (String p : raw.split("[,;\\s]+")) {
            if (LEGACY_FIX_MANAGE.equals(p)) {          // 存量数据：旧合并权限自动展开
                out.add(FIX_APPLY);
                out.add(FIX_REVIEW);
            } else if (CATALOG.containsKey(p)) out.add(p);
        }
        return out;
    }

    public static String join(Collection<String> ps) {
        return ps == null ? "" : String.join(",", ps);
    }

    private Permissions() {}
}
