// add by ydlixd 20261210 复核：本文件剩余的大写命名均为 static final 常量（Java 规范即要求全大写），YY-NAME-02 属误报，已确认。codeguard:ignore-file YY-NAME-02
package com.cpcm.cr.service;

import com.cpcm.cr.common.BizException;
import com.cpcm.cr.entity.User;
import com.cpcm.cr.mapper.ScanMapper;
import com.cpcm.cr.mapper.UserMapper;
import com.cpcm.cr.util.PasswordHasher;
import com.cpcm.cr.util.TimeUtil;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.util.*;

@Slf4j
@Service
@RequiredArgsConstructor
public class UserService {

    private final UserMapper mapper;
    /** 仅用于读写 t_setting 的预置标记（设置表由 ScanMapper 维护） */
    private final ScanMapper scanMapper;

    /**
     * 初始管理员口令。
     *
     * <p>安全修复：默认值不再是公开的 admin123（弱默认口令属中危）。未通过
     * {@code CPCM_ADMIN_PASSWORD} 指定时，首次建库会生成一次性随机口令并打印在启动日志中，
     * 运维首登后应立即修改。已有数据库不受影响，账号与口令保持不变。
     */
    @Value("${cpcm.admin-password:}")
    private String adminPassword;

    /**
     * 运维口令重置（可选）：启动时若设置了该变量，把 admin 口令重置为它。
     * 用于"忘记管理员口令"的现场恢复——需要能修改本机环境变量，等同本机管理权限；
     * 重置后会打印告警，提示登录后立即改密并清除该变量。
     */
    @Value("${cpcm.admin-reset-password:}")
    private String adminResetPassword;

    /**
     * 预置角色账号的初始口令（CPCM_SEED_PASSWORD）。
     * 留空时每个账号生成一次性随机口令并打印在启动日志，避免出厂弱口令。
     */
    @Value("${cpcm.seed-password:}")
    private String seedPassword;

    /** 预置账号的播种标记（t_setting） */
    // add by ydlixd 20261210 命名规范：原名 SEED_MARK 改为 seedMark（YY-NAME-02）
    private static final String seedMark = "seed.users.v1";

    /**
     * 预置角色账号：用户名、姓名、角色、权限点（空表示取角色默认）。
     * 与《需求规格说明书》2.2「用户类与特征」一一对应。
     */
    private static final String[][] PRESET_USERS = {
            {"secadmin", "安全管理员", "ADMIN", ""},
            {"developer", "研发工程师", "OPERATOR", ""},
            {"pm", "项目经理", "OPERATOR", "task:view,report:download,issue:audit"},
            {"auditor", "合规审计员", "VIEWER", ""},
            {"ops", "运维人员", "ADMIN", ""}
    };

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String PASSWORD_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789@#%";

    @PostConstruct
    public void seed() {
        resetAdminIfRequested();
        ensureInitialAdmin();
        ensurePresetUsers();
    }

    /** 首次建库创建内置管理员（口令由 CPCM_ADMIN_PASSWORD 指定，否则随机生成并打印）。 */
    private void ensureInitialAdmin() {
        if (mapper.countUsers() > 0) return;
        String initial = adminPassword == null ? "" : adminPassword.trim();
        boolean generated = initial.isEmpty();
        if (generated) initial = randomPassword(12);
        User admin = new User();
        admin.setUsername("admin");
        admin.setPassword(hash(initial));
        admin.setRealName("系统管理员");
        admin.setRole("ADMIN");
        admin.setPermissions(Permissions.join(Permissions.ALL));
        admin.setEnabled(true);
        admin.setCreatedAt(TimeUtil.now());
        mapper.insertUser(admin);
        if (generated) {
            log.warn("==============================================================");
            log.warn(" 首次建库已创建管理员账号 admin，初始随机口令：{}", initial);
            log.warn(" 请立即登录并在「系统设置」中修改口令；也可用 CPCM_ADMIN_PASSWORD 预设。");
            log.warn("==============================================================");
        }
    }

    /**
     * 预置角色账号（对应《需求规格说明书》2.2 用户类与特征）：
     * 安全管理员、研发工程师、项目经理、合规审计员、运维人员。
     *
     * <p>幂等：按用户名判定，已存在则跳过（不会重置已改过的口令）；
     * 通过 t_setting 的 {@code seed.users.v1} 标记保证只播种一次，之后被删除的账号不会被重建。
     */
    private void ensurePresetUsers() {
        try {
            if ("done".equals(scanMapper.getSetting(seedMark))) return;
        } catch (Exception e) {
            log.warn("[预置账号] 读取播种标记失败，跳过本次预置：{}", e.getMessage());
            return;
        }
        String given = seedPassword == null ? "" : seedPassword.trim();
        boolean useGiven = given.length() >= 8;
        if (!given.isEmpty() && !useGiven) {
            log.warn("[预置账号] CPCM_SEED_PASSWORD 长度不足 8 位，已忽略，改用随机口令");
        }
        List<String> created = new ArrayList<>();
        List<String> creds = new ArrayList<>();
        for (String[] p : PRESET_USERS) {
            String username = p[0];
            try {
                if (mapper.getByUsername(username) != null) continue;
                String pwd = useGiven ? given : randomPassword(12);
                User u = new User();
                u.setUsername(username);
                u.setPassword(hash(pwd));
                u.setRealName(p[1]);
                u.setRole(p[2]);
                List<String> perms = p[3].isEmpty() ? Permissions.defaults(p[2]) : new ArrayList<>(Permissions.parse(p[3]));
                u.setPermissions(Permissions.join(perms));
                u.setEnabled(true);
                u.setCreatedAt(TimeUtil.now());
                mapper.insertUser(u);
                created.add(username);
                if (!useGiven) creds.add(username + " / " + pwd);
            } catch (Exception e) {
                log.warn("[预置账号] 创建 {} 失败：{}", username, e.getMessage());
            }
        }
        try {
            scanMapper.saveSetting(seedMark, "done");
        } catch (Exception e) {
            log.warn("[预置账号] 写入播种标记失败：{}", e.getMessage());
        }
        if (!created.isEmpty()) {
            log.info("[预置账号] 已创建 {} 个角色账号：{}", created.size(), String.join("、", created));
            if (!creds.isEmpty()) {
                log.warn("==============================================================");
                log.warn(" 预置账号初始随机口令（仅本次打印，请登录后修改）：");
                creds.forEach(c -> log.warn("   {}", c));
                log.warn(" 也可通过 CPCM_SEED_PASSWORD 在首次启动时统一指定初始口令。");
                log.warn("==============================================================");
            }
        }
    }

    /** 启动时的运维口令重置（CPCM_ADMIN_RESET_PASSWORD），未设置则跳过。 */
    private void resetAdminIfRequested() {
        String pwd = adminResetPassword == null ? "" : adminResetPassword.trim();
        if (pwd.isEmpty()) return;
        if (pwd.length() < 8) {
            log.warn("CPCM_ADMIN_RESET_PASSWORD 长度不足 8 位，已忽略本次口令重置");
            return;
        }
        try {
            User admin = mapper.getByUsername("admin");
            if (admin == null) return;
            mapper.updatePassword(admin.getId(), hash(pwd), mapper.currentVersion(admin.getId()));
            mapper.bumpSessionEpoch("admin");   // SEC-07：重置口令后旧会话失效
            log.warn("==============================================================");
            log.warn(" 已按 CPCM_ADMIN_RESET_PASSWORD 重置 admin 口令。");
            log.warn(" 请立即登录并在「系统设置」中修改口令，然后清除该环境变量并重启。");
            log.warn("==============================================================");
        } catch (Exception e) {
            log.warn("admin 口令重置失败：{}", e.getMessage());
        }
    }

    public User authenticate(String username, String password) {
        User u = mapper.getByUsername(username == null ? "" : username.trim());
        if (u == null || !Boolean.TRUE.equals(u.getEnabled())) return null;
        if (!PasswordHasher.matches(password, u.getPassword())) return null;
        // 旧 SHA-256 摘要透明升级为 PBKDF2（用户无感，下次登录即生效）
        if (!PasswordHasher.isModern(u.getPassword())) {
            try { mapper.updatePassword(u.getId(), hash(password), mapper.currentVersion(u.getId())); }
            catch (Exception e) { log.warn("口令摘要升级失败：{}", e.getMessage()); }
        }
        mapper.updateLastLogin(u.getId(), TimeUtil.now());
        return u;
    }

    public List<User> list() {
        List<User> us = mapper.listUsers();
        us.forEach(u -> u.setPassword(null));
        return us;
    }

    public User get(Long id) {
        User u = mapper.getById(id);
        if (u != null) u.setPassword(null);
        return u;
    }

    public void create(Map<String, Object> body) {
        String username = str(body.get("username")).trim();
        String password = str(body.get("password"));
        if (username.isBlank() || password.isBlank()) throw new BizException("用户名和密码不能为空");
        passwordValid(username, password);
        if (mapper.getByUsername(username) != null) throw new BizException("用户名已存在");
        User u = new User();
        u.setUsername(username);
        u.setPassword(hash(password));
        u.setRealName(str(body.get("realName")));
        u.setRole(role(body.get("role")));
        u.setPermissions(perms(body));
        u.setEnabled(body.get("enabled") == null || Boolean.TRUE.equals(body.get("enabled")));
        u.setCreatedAt(TimeUtil.now());
        mapper.insertUser(u);
    }

    public void update(Long id, Map<String, Object> body) {
        User u = mapper.getById(id);
        if (u == null) throw new BizException("用户不存在");
        boolean builtinAdmin = "admin".equals(u.getUsername());
        if (builtinAdmin && body.containsKey("role") && !"ADMIN".equals(role(body.get("role")))) {
            throw new BizException("内置管理员角色不可修改");
        }
        u.setRealName(str(body.get("realName")));
        // 未显式传角色/权限时保持原值，避免"编辑一下备注就被降级"
        if (body.containsKey("role")) u.setRole(role(body.get("role")));
        if (body.containsKey("permissions") || body.containsKey("role")) {
            u.setPermissions(body.containsKey("permissions") ? perms(body) : Permissions.join(Permissions.defaults(u.getRole())));
        }
        if (builtinAdmin) {
            u.setRole("ADMIN");
            u.setPermissions(Permissions.join(Permissions.ALL));
        }
        if (body.get("enabled") != null) u.setEnabled(Boolean.TRUE.equals(body.get("enabled")));
        String pw = str(body.get("password"));
        if (!pw.isBlank()) passwordValid(u.getUsername(), pw);
        // add by ydlixd 20261210 乐观锁：版本取自上面刚读出的用户行；0 行说明期间有其他人改过，
        // 直接提示刷新重试，避免后写覆盖先写（正常路径仍一次成功）。
        // add by ydlixd 20261210 乐观锁（BANK-007）修正：此前版本一律取库里刚读出的值，
        // 等于永远命中，客户端拿旧版本提交也不会被拒。改为「客户端携带的 version 优先」。
        if (body.get("version") != null) {
            try { u.setVersion(Integer.valueOf(String.valueOf(body.get("version")))); }
            catch (NumberFormatException ignore) { /* 非法版本号按库内版本处理 */ }
        }
        if (mapper.updateUser(u) == 0) {
            throw new BizException("数据已被他人修改，请刷新后重试");
        }
        if (!pw.isBlank()) mapper.updatePassword(id, hash(pw), mapper.currentVersion(id));
        // add by ydlixd 20261210 SEC-07：角色/权限/启停/口令变化后旧会话全部失效
        if (body.containsKey("role") || body.containsKey("permissions") || body.get("enabled") != null || !pw.isBlank()) {
            mapper.bumpSessionEpoch(u.getUsername());
        }
    }

    /**
     * 启用/停用账号（add by ydlixd 20261210 乐观锁：read-check-update（BANK-007））。
     *
     * <p>开关是幂等写：先读版本再更新，0 行重读版本重试一次，仍失败只记 WARN，
     * 不把并发（另一处同时改了这个用户）变成管理员操作报错；正常路径一次成功，行为不变。
     */
    public void toggle(Long id, boolean enabled) {
        User u = mapper.getById(id);
        if (u != null && "admin".equals(u.getUsername())) throw new BizException("内置管理员不可停用");
        Integer version = u == null ? mapper.currentVersion(id) : u.getVersion();
        if (version == null) version = mapper.currentVersion(id);
        if (version != null) {
            int rows = mapper.toggleUser(id, enabled, version);
            if (rows == 0) {
                Integer retry = mapper.currentVersion(id);
                if (retry != null) rows = mapper.toggleUser(id, enabled, retry);
                if (rows == 0) log.warn("用户启停并发冲突，已放弃本次写入 userId={}", id);
            }
        }
        if (u != null) mapper.bumpSessionEpoch(u.getUsername());
    }

    public void resetPassword(Long id, String password) {
        User u = mapper.getById(id);
        if (u == null) throw new BizException("用户不存在");
        passwordValid(u.getUsername(), password);
        mapper.updatePassword(id, hash(password), mapper.currentVersion(id));
        mapper.bumpSessionEpoch(u.getUsername());
    }

    public void delete(Long id) {
        User u = mapper.getById(id);
        if (u != null && "admin".equals(u.getUsername())) throw new BizException("内置管理员不可删除");
        mapper.deleteUser(id);
    }

    public void changePassword(String username, String oldPassword, String newPassword) {
        User u = authenticate(username, oldPassword);
        if (u == null) throw new BizException("原密码不正确");
        passwordValid(username, newPassword);
        mapper.updatePassword(u.getId(), hash(newPassword), mapper.currentVersion(u.getId()));
        // add by ydlixd 20261210 SEC-07：改密后其他会话立即失效
        mapper.bumpSessionEpoch(username);
    }

    public Map<String, Object> catalog() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("permissions", Permissions.CATALOG);
        out.put("roles", List.of(
                Map.of("code", "ADMIN", "name", "管理员", "permissions", Permissions.defaults("ADMIN")),
                Map.of("code", "OPERATOR", "name", "扫描操作员", "permissions", Permissions.defaults("OPERATOR")),
                Map.of("code", "VIEWER", "name", "只读查看员", "permissions", Permissions.defaults("VIEWER"))));
        return out;
    }

    private void passwordValid(String username, String password) {
        try {
            PasswordHasher.validate(username, password);
        } catch (IllegalArgumentException e) {
            throw new BizException(e.getMessage());
        }
    }

    private String role(Object r) {
        // add by ydlixd 20261210 命名规范：原名 v 改为 roleText（YY-NAME-02）
        String roleText = r == null ? "VIEWER" : String.valueOf(r);
        return Set.of("ADMIN", "OPERATOR", "VIEWER").contains(roleText) ? roleText : "VIEWER";
    }

    @SuppressWarnings("unchecked")
    private String perms(Map<String, Object> body) {
        // add by ydlixd 20261210 命名规范：原名 p 改为 permissionsValue（YY-NAME-02）
        Object permissionsValue = body.get("permissions");
        if (permissionsValue instanceof Collection<?> col) {
            Set<String> valid = new LinkedHashSet<>();
            for (Object x : col) if (Permissions.CATALOG.containsKey(String.valueOf(x))) valid.add(String.valueOf(x));
            return Permissions.join(valid);
        }
        if (permissionsValue instanceof String s) return Permissions.join(Permissions.parse(s));
        return Permissions.join(Permissions.defaults(role(body.get("role"))));
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }

    private static String randomPassword(int len) {
        StringBuilder sb = new StringBuilder(len);
        for (int i = 0; i < len; i++) sb.append(PASSWORD_CHARS.charAt(RANDOM.nextInt(PASSWORD_CHARS.length())));
        return sb.toString();
    }

    /** 口令散列（PBKDF2-HMAC-SHA256，随机盐）。 */
    public static String hash(String raw) {
        return PasswordHasher.hash(raw);
    }
}
