package com.cpcm.cr.config;

import com.cpcm.cr.common.Result;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.net.URI;
import java.util.Locale;
import java.util.Set;

/**
 * 跨站请求伪造（CSRF）防护：基于 Origin / Referer 的同源校验。
 *
 * <p>本系统的会话凭据是 Cookie，写操作接口（POST/PUT/DELETE/PATCH）如果只依赖 Cookie，
 * 攻击者页面可以用表单或 fetch 借用户已登录的浏览器发起写操作。浏览器的跨站请求必定
 * 携带 Origin（老浏览器退化为 Referer），因此这里对不安全的 HTTP 方法要求：
 * 只要请求带了 Origin/Referer，其主机就必须与当前站点一致，否则拒绝。
 *
 * <p>不带 Origin/Referer 的请求（命令行脚本、verify 校验脚本、服务端调用）照旧放行，
 * 避免破坏既有自动化流程；Cookie 同时设置为 SameSite=Strict 作为第二道防线。
 */
@Component
public class OriginGuardInterceptor implements HandlerInterceptor {

    private static final Set<String> UNSAFE_METHODS = Set.of("POST", "PUT", "DELETE", "PATCH");
    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 严格模式开关（add by ydlixd 20261223 修复 SEC-26）。
     *
     * <p>原实现：不带 Origin/Referer 的写请求一律放行（为兼容命令行脚本与 verify 脚本）。
     * 但浏览器在部分场景（如跨站表单、老版本浏览器）可能不带来源头，此时同源校验被静默跳过。
     *
     * <p>新行为：默认 false 保持与既有自动化脚本兼容；置 true 后，无来源头的写请求按拒绝处理。
     * 安全要求高的部署建议设为 true。
     */
    @Value("${cpcm.csrf.require-origin:false}")
    private boolean requireOrigin;

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse resp, Object handler) throws Exception {
        if (!UNSAFE_METHODS.contains(req.getMethod().toUpperCase(Locale.ROOT))) return true;
        String selfHost = req.getServerName();
        int selfPort = req.getServerPort();

        String origin = req.getHeader("Origin");
        boolean hasOrigin = origin != null && !origin.isBlank();
        if (hasOrigin && !sameSite(origin, selfHost, selfPort)) {
            return deny(resp, "请求来源校验失败（跨站请求已拦截）");
        }
        String referer = req.getHeader("Referer");
        boolean hasReferer = referer != null && !referer.isBlank();
        if (!hasOrigin) {
            if (hasReferer && !sameSite(referer, selfHost, selfPort)) {
                return deny(resp, "请求来源校验失败（跨站请求已拦截）");
            }
            // add by ydlixd 20261223 SEC-26：严格模式下不允许「不带来源头」的写请求
            if (requireOrigin && !hasReferer) {
                return deny(resp, "缺少请求来源（Origin/Referer），已按严格模式拒绝");
            }
        }
        return true;
    }

    /** 判断一个绝对地址是否指向本机同一站点（忽略端口差异：内网常用反向代理改端口）。 */
    private boolean sameSite(String url, String selfHost, int selfPort) {
        try {
            URI u = URI.create(url);
            String host = u.getHost();
            if (host == null) return false;
            if (host.equalsIgnoreCase(selfHost)) return true;
            // localhost 与 127.0.0.1 视为同站，避免本机不同访问方式互相拦截
            return isLoopback(host) && isLoopback(selfHost) && (u.getPort() <= 0 || u.getPort() == selfPort);
        } catch (Exception e) {
            return false;
        }
    }

    private boolean isLoopback(String host) {
        return "localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host) || "::1".equals(host);
    }

    private boolean deny(HttpServletResponse resp, String message) throws Exception {
        resp.setStatus(403);
        resp.setContentType("application/json;charset=UTF-8");
        resp.getWriter().write(objectMapper.writeValueAsString(Result.error(403, message)));
        return false;
    }
}
