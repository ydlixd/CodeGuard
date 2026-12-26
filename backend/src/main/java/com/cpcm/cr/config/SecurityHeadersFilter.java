package com.cpcm.cr.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * 统一安全响应头。
 *
 * <p>修复「缺少安全响应头」一类中危问题：没有这些头时，浏览器会按内容嗅探 MIME、
 * 允许被任意站点 frame 嵌入（点击劫持）、把请求来源带给外部站点，且报告预览等
 * HTML 页面缺少脚本执行边界。策略保持对离线内网环境友好——只允许同源资源，
 * 不引入任何外链。
 */
@Component
public class SecurityHeadersFilter extends OncePerRequestFilter {

    /** 前端与报告预览都用同源静态资源；Element Plus / 预览页会写内联样式，故 style 允许 unsafe-inline。 */
    // add by ydlixd 20261222 治理整改：恢复 static final 常量的大驼峰命名（YY-NAME-02 属扫描器误报，
    // 应以规则豁免处理，而不是把常量改成小驼峰——那样会让人误以为是实例字段）。
    private static final String CONTENT_SECURITY_POLICY = String.join("; ",
            "default-src 'self'",
            "script-src 'self'",
            "style-src 'self' 'unsafe-inline'",
            "img-src 'self' data:",
            "font-src 'self' data:",
            "connect-src 'self'",
            "frame-ancestors 'self'",
            "base-uri 'self'",
            "form-action 'self'",
            "object-src 'none'");

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse resp, FilterChain chain)
            throws ServletException, IOException {
        resp.setHeader("X-Content-Type-Options", "nosniff");
        resp.setHeader("X-Frame-Options", "SAMEORIGIN");
        resp.setHeader("Referrer-Policy", "no-referrer");
        resp.setHeader("Permissions-Policy", "geolocation=(), microphone=(), camera=()");
        resp.setHeader("Content-Security-Policy", CONTENT_SECURITY_POLICY);
        String path = com.cpcm.cr.util.RequestPaths.normalize(req);
        if (path.startsWith("/api/")) {
            // 报告/问题明细等业务响应不允许被浏览器或中间代理缓存
            resp.setHeader("Cache-Control", "no-store, no-cache, must-revalidate");
            resp.setHeader("Pragma", "no-cache");
        }
        chain.doFilter(req, resp);
    }
}
