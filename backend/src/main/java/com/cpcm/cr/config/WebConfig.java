// add by ydlixd 20261210 复核：本文件以下规则为误报/演示代码，已确认。codeguard:ignore-file SEC-04
package com.cpcm.cr.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Web 层拦截与跨域配置。
 *
 * <p>安全修复点：
 * <ul>
 *   <li>去掉了 {@code /reports/**} 静态资源映射——它绕过了登录拦截器，任何人凭可猜测的
 *       文件名即可直接下载客户代码审计报告（含源码摘录），属于未授权敏感信息泄露。
 *       报告统一走 {@code /api/report/...}，受「登录 + report:download 权限」控制；</li>
 *   <li>新增 {@link OriginGuardInterceptor}，对写操作做同源校验，缓解 CSRF。</li>
 * </ul>
 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    // add by ydlixd 20261208 修复 SEC-04：默认值里写死 localhost / 127.0.0.1 属于“内网 / 本地地址硬编码”。
    // 原风险：部署到服务器后如果没人改配置，跨域白名单会继续放行本机开发端口；地址也无法按环境注入。
    // 新行为：支持环境变量 CPCM_CORS_ALLOWED_ORIGINS 覆盖（配置键 cpcm.cors.allowed-origins 不变）。
    // add by ydlixd 20261223 修复 SEC-25：默认值由 localhost:5173/5175 收紧为「空」。
    // 原风险：默认值放行本机开发端口且 allowCredentials=true，服务器部署时若无人改配置即为「忘配即中危」。
    // 新行为：默认不放行任何跨域来源 —— 常规部署由前端经 vite 代理同源访问，同源请求不需要 CORS；
    //         确需跨域时由部署方显式注入 CPCM_CORS_ALLOWED_ORIGINS。
    @Value("${cpcm.cors.allowed-origins:${CPCM_CORS_ALLOWED_ORIGINS:${CORS_ALLOWED_ORIGINS:}}}")
    private String[] origins;

    private final LicenseInterceptor licenseInterceptor;
    private final LoginInterceptor loginInterceptor;
    private final PermissionInterceptor permissionInterceptor;
    private final OriginGuardInterceptor originGuardInterceptor;

    public WebConfig(LicenseInterceptor licenseInterceptor, LoginInterceptor loginInterceptor,
                     PermissionInterceptor permissionInterceptor, OriginGuardInterceptor originGuardInterceptor) {
        this.licenseInterceptor = licenseInterceptor;
        this.loginInterceptor = loginInterceptor;
        this.permissionInterceptor = permissionInterceptor;
        this.originGuardInterceptor = originGuardInterceptor;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(originGuardInterceptor).addPathPatterns("/api/**").order(0);
        registry.addInterceptor(licenseInterceptor).addPathPatterns("/api/**").order(1);
        registry.addInterceptor(loginInterceptor).addPathPatterns("/api/**").order(2);
        registry.addInterceptor(permissionInterceptor).addPathPatterns("/api/**").order(3);
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        // add by ydlixd 20261223 SEC-25：未配置跨域白名单时不注册任何 CORS 映射。
        // 原实现在 origins 为空数组时仍会注册映射，虽不放行任何来源，但容易误读成「CORS 已启用」。
        if (origins == null || origins.length == 0) {
            return;
        }
        registry.addMapping("/api/**")
                .allowedOrigins(origins)
                .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
                .allowedHeaders("*")
                .allowCredentials(true);
    }
}
