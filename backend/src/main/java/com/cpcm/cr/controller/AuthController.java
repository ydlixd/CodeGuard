package com.cpcm.cr.controller;

import com.cpcm.cr.common.Result;
import com.cpcm.cr.entity.User;
import com.cpcm.cr.service.LicenseService;
import com.cpcm.cr.service.LogService;
import com.cpcm.cr.service.LoginThrottle;
import com.cpcm.cr.service.ModelConfigService;
import com.cpcm.cr.service.Permissions;
import com.cpcm.cr.service.UserService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
@Slf4j
public class AuthController {

    private final LicenseService licenseService;
    private final UserService userService;
    private final LoginThrottle loginThrottle;
    // add by ydlixd 20261209：日志管理——登录/退出/登录失败写入系统日志
    private final LogService logService;
    // add by ydlixd 20261209：登录时自动检测联网状态（联网走大模型审计，内网走本地规则）
    private final ModelConfigService modelConfigService;
    // add by ydlixd 20261210 SEC-02：只信任受信代理的 X-Forwarded-For
    private final com.cpcm.cr.util.ClientIpResolver clientIpResolver;

    @PostMapping("/login")
    public Result<?> login(@RequestBody Map<String, String> body, HttpServletRequest req) {
        // 未激活时禁止登录，避免任何人进入系统后再操作业务接口
        if (!licenseService.isActivated()) {
            HttpSession old = req.getSession(false);
            if (old != null) old.invalidate();
            return Result.error(450, "系统未激活，请先上传厂商签发的授权文件完成激活");
        }
        String username = body.get("username") == null ? "" : body.get("username").trim();
        String password = body.get("password") == null ? "" : body.get("password");
        String ip = clientIpResolver.resolve(req);

        long locked = loginThrottle.lockedSeconds(ip, username);
        if (locked > 0) {
            logService.system(req, username, LogService.actLoginFail, "登录失败次数过多，已临时锁定 " + locked + " 秒");
            return Result.error(429, "登录失败次数过多，请 " + locked + " 秒后再试");
        }

        User u = userService.authenticate(username, password);
        if (u == null) {
            loginThrottle.onFailure(ip, username);
            logService.system(req, username, LogService.actLoginFail, "用户名或密码错误，或账号已停用");
            return Result.error(401, "用户名或密码错误，或账号已停用");
        }
        loginThrottle.onSuccess(ip, username);
        logService.system(req, username, LogService.actLogin, "登录成功（" + u.getRole() + "）");

        // 会话固定攻击防护：登录成功后更换 SessionID，旧 ID 立即失效
        HttpSession session = req.getSession(true);
        try {
            req.changeSessionId();
            session = req.getSession(false);
        } catch (IllegalStateException | UnsupportedOperationException e) {
            // add by ydlixd 20261208 修复 P1-1（二次审计终版）：会话轮换失败不能静默放行。
            // 原实现把异常完全吞掉，随后仍在旧 SessionID 上写入登录态：
            // 攻击者预先植入的会话 ID 依旧有效，防会话固定这道控制在“失败”时形同不存在，且没有任何日志。
            // 现在的处理：记 WARN → 销毁旧会话并重建 → 重建失败则拒绝登录（宁可登录失败，也不留会话固定缺口）。
            log.warn("会话轮换失败（{}），改为重建会话以保证登录态落在新会话上", e.getMessage());
            try {
                HttpSession old = req.getSession(false);
                if (old != null) old.invalidate();
                session = req.getSession(true);
            } catch (Exception rebuild) {
                log.error("会话重建失败，拒绝本次登录以避免会话固定风险", rebuild);
                return Result.error(500, "登录失败：无法建立安全会话，请重试或联系管理员");
            }
        }

        Set<String> perms = "ADMIN".equals(u.getRole()) ? new HashSet<>(Permissions.ALL)
                : Permissions.parse(u.getPermissions());
        session.setAttribute("loggedIn", true);
        session.setAttribute("username", u.getUsername());
        session.setAttribute("role", u.getRole());
        session.setAttribute("permissions", perms);
        // add by ydlixd 20261210 SEC-07：会话纪元，改密/禁用后旧会话失效
        session.setAttribute("sessionEpoch", u.getSessionEpoch() == null ? 0L : u.getSessionEpoch());
        boolean activated = licenseService.isActivated();
        session.setAttribute("activated", activated);
        // add by ydlixd 20261209：登录即检测联网状态，写入会话并返回给前端（右上角模式标识 / 扫描默认模式）
        ModelConfigService.Detection net = modelConfigService.detect();
        session.setAttribute("netMode", net.online() ? "online" : "offline");
        session.setAttribute("netModeReason", net.reason());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("username", u.getUsername());
        data.put("realName", u.getRealName());
        data.put("role", u.getRole());
        data.put("permissions", perms);
        data.put("activated", activated);
        data.put("netMode", net.online() ? "online" : "offline");
        data.put("netModeReason", net.reason());
        data.put("modelName", net.model());
        return Result.ok(data);
    }

    @GetMapping("/me")
    public Result<?> me(HttpSession session) {
        if (session.getAttribute("loggedIn") == null) return Result.error(401, "未登录");
        // add by ydlixd 20261209：联网状态随 /me 返回（检测结果有缓存，不会每次外呼）
        ModelConfigService.Detection net = modelConfigService.detect();
        session.setAttribute("netMode", net.online() ? "online" : "offline");
        session.setAttribute("netModeReason", net.reason());
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("username", session.getAttribute("username"));
        data.put("role", session.getAttribute("role"));
        data.put("permissions", session.getAttribute("permissions"));
        data.put("activated", licenseService.isActivated());
        data.put("netMode", net.online() ? "online" : "offline");
        data.put("netModeReason", net.reason());
        data.put("modelName", net.model());
        return Result.ok(data);
    }

    @PostMapping("/logout")
    public Result<?> logout(HttpSession session, HttpServletRequest req) {
        // add by ydlixd 20261209：退出登录也写系统日志（先取账号，再销毁会话）
        Object username = session.getAttribute("username");
        logService.system(req, username == null ? "" : String.valueOf(username), LogService.actLogout, "退出登录");
        session.invalidate();
        return Result.ok();
    }

    @PostMapping("/password")
    public Result<?> changePassword(@RequestBody Map<String, String> body, HttpSession session) {
        String username = String.valueOf(session.getAttribute("username"));
        userService.changePassword(username, body.get("oldPassword"), body.get("newPassword"));
        return Result.ok();
    }

}
