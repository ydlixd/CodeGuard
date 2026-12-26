package com.cpcm.cr.config;

import com.cpcm.cr.common.Result;
import com.cpcm.cr.service.LicenseService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/** 未激活时拦截所有业务 API，仅放行授权与认证接口。 */
@Component
@RequiredArgsConstructor
public class LicenseInterceptor implements HandlerInterceptor {

    private final LicenseService licenseService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse resp, Object handler) throws Exception {
        // add by ydlixd 20261222 修复 SEC-21：改用归一化路径，与 Spring 路由到的路径保持一致
        String path = com.cpcm.cr.util.RequestPaths.normalize(req);
        // add by ydlixd 20261211：白名单统一到 PublicEndpoints，避免三个拦截器各写一份、新增接口只改一处
        if (PublicEndpoints.isLicenseFree(path)) return true;
        if (licenseService.isActivated()) return true;
        // add by ydlixd 20261223 修复 SEC-24：原来返回 HTTP 200 + body code 450，
        // 网关/WAF/监控无法按状态码识别「未激活」并告警处置，日志与告警里全部是 2xx。
        // 新行为：改用语义化的 402（Payment Required），body 里的 code 450 保持不变以兼容前端。
        resp.setStatus(402);
        resp.setContentType("application/json;charset=UTF-8");
        resp.getWriter().write(objectMapper.writeValueAsString(
                Result.error(450, "系统未激活，请联系厂商获取授权文件")));
        return false;
    }
}
