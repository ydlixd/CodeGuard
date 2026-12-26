package com.cpcm.cr.config;

import com.cpcm.cr.common.Result;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/** 简易登录校验：除登录与授权接口外，业务接口需已登录。 */
@Component
public class LoginInterceptor implements HandlerInterceptor {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Override
    public boolean preHandle(HttpServletRequest req, HttpServletResponse resp, Object handler) throws Exception {
        // add by ydlixd 20261222 修复 SEC-21：改用归一化路径，与 Spring 路由到的路径保持一致
        String path = com.cpcm.cr.util.RequestPaths.normalize(req);
        // add by ydlixd 20261211：白名单统一到 PublicEndpoints
        if (PublicEndpoints.isLoginFree(path)) return true;
        if (req.getSession().getAttribute("loggedIn") != null) return true;
        resp.setStatus(401);
        resp.setContentType("application/json;charset=UTF-8");
        resp.getWriter().write(objectMapper.writeValueAsString(Result.error(401, "请先登录")));
        return false;
    }
}
