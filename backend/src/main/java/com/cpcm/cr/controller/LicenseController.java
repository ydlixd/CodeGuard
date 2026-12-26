package com.cpcm.cr.controller;

import com.cpcm.cr.common.Result;
import com.cpcm.cr.entity.License;
import com.cpcm.cr.service.LicenseService;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/license")
@RequiredArgsConstructor
public class LicenseController {

    private final LicenseService service;

    /**
     * 授权状态：未激活时只返回基础状态与机器码，不返回任何激活详情；
     * 激活后才附带客户、激活时间、签发日期、有效期等信息供「授权信息」卡片展示。
     *
     * <p>网卡 MAC 列表属于主机指纹信息，只对已登录会话返回（激活页在未登录时不再拉取 MAC）。
     */
    @GetMapping("/status")
    public Result<?> status(HttpSession session) {
        Map<String, Object> m = new LinkedHashMap<>();
        boolean active = service.isActivated();
        m.put("mode", service.isCommunityEdition() ? "community" : "commercial");
        m.put("status", active ? "ACTIVE" : "INACTIVE");
        m.put("machineCode", service.machineCode());
        m.put("activated", active);
        if (isLoggedIn(session)) m.put("macs", service.networkMacs());
        if (active) {
            License lic = service.status();
            m.put("customer", lic.getCustomer());
            m.put("activatedAt", lic.getActivatedAt());
            String key = lic.getLicenseKey();
            if (key != null && key.startsWith("CPCM-LIC-V3|")) {
                String[] p = key.split("\\|", -1);
                if (p.length >= 5) {
                    m.put("licenseCustomer", p[2]);
                    m.put("expire", p[3]);
                    m.put("issued", p[4]);
                }
            }
        }
        return Result.ok(m);
    }

    /** 客户把这里自动带出的本机机器码提供给厂商，厂商据此签发授权文件；MAC 仅作辅助核对。 */
    @GetMapping("/machine-code")
    public Result<?> machineCode(HttpSession session) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", service.machineCode());
        if (isLoggedIn(session)) m.put("macs", service.networkMacs());
        return Result.ok(m);
    }

    /** 首次登录激活：仅接受厂商私钥签发的 V3 机器码授权文件（全字段 RSA 验签）。 */
    @PostMapping("/activate")
    public Result<?> activate(@RequestBody Map<String, String> body, HttpSession session) {
        // 已激活后更换授权属于敏感操作：必须管理员在系统设置中操作，避免匿名请求覆盖现有授权
        if (service.isActivated() && !isAdmin(session)) {
            return Result.error(403, "系统已激活，如需更换授权请由管理员登录后在「系统设置 - 授权管理」中操作");
        }
        String key = body.get("licenseKey");
        if ((key == null || key.isBlank()) && body.get("license") != null) key = String.valueOf(body.get("license"));
        service.activate(key, body.get("customer"));
        return Result.ok(Map.of("activated", true, "status", "ACTIVE"));
    }

    /** 管理员在更换服务器 / 重新签发时使用，需已登录且为管理员。 */
    @PostMapping("/reset")
    public Result<?> reset(HttpSession session) {
        if (!isAdmin(session)) {
            return Result.error(403, "仅管理员可执行此操作");
        }
        service.reset();
        return Result.ok(Map.of("activated", false));
    }

    private boolean isLoggedIn(HttpSession session) {
        return session != null && session.getAttribute("loggedIn") != null;
    }

    private boolean isAdmin(HttpSession session) {
        return isLoggedIn(session) && "ADMIN".equals(session.getAttribute("role"));
    }
}
