package com.cpcm.cr.controller;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

    /** SPA 前端路由：非 API 路径统一转发到 index.html */
    @Controller
    public class FrontController {
        // add by ydlixd 20261209：新增「日志管理」前端路由，未登记时直接访问 /logs 会 404
        // add by ydlixd 20261210：新增「报告审计」前端路由 /audit
        @GetMapping({"/", "/login", "/activate", "/scan", "/tasks", "/skills", "/system", "/usage", "/users",
                "/analysis", "/preview", "/projects", "/repos", "/compare", "/fix", "/dashboard",
                "/issues", "/scan-config", "/logs", "/model-config", "/notices", "/audit"})
        public String index() {
            return "forward:/index.html";
        }
    }
