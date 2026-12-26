package com.cpcm.cr.util;

import jakarta.servlet.http.HttpServletRequest;

import java.util.ArrayDeque;

/**
 * 请求路径归一化（add by ydlixd 20261222 修复 SEC-21）。
 *
 * <p><b>原风险</b>：{@code LicenseInterceptor} / {@code LoginInterceptor} / {@code PermissionInterceptor} /
 * {@code SecurityHeadersFilter} 四处都用 {@code req.getRequestURI()} 做白名单判断。该方法返回
 * <b>未解码、未归一化</b>的原始串（可能含 {@code ;jsessionid=}、重复斜杠、{@code ..} 段），
 * 而 Spring 的 HandlerMapping 用的是清理后的 lookup path。两者不一致是经典的权限绕过形态：
 * {@code /api/auth/me/../../logs} 会命中 {@code startsWith("/api/auth/me")} 而放行，
 * 归一化后却路由到受保护的 {@code /api/logs}。
 *
 * <p><b>新行为</b>：先剥离 path 参数与 contextPath，再折叠重复斜杠、解析 {@code .} / {@code ..}、
 * 去掉尾斜杠，得到与路由一致的规范路径。
 */
public final class RequestPaths {

    private RequestPaths() { }

    /** 取规范化的请求路径（始终以 / 开头；根路径返回 "/"）。 */
    public static String normalize(HttpServletRequest req) {
        if (req == null) return "/";
        return normalize(req.getRequestURI(), req.getContextPath());
    }

    /**
     * 可单测的纯函数入口：归一化任意原始 URI。
     *
     * @param uri         原始请求 URI（可为 null）
     * @param contextPath 应用上下文路径（可为 null/空）
     * @return 规范路径，始终以 / 开头且不含尾斜杠（根路径返回 "/"）
     */
    public static String normalize(String uri, String contextPath) {
        if (uri == null || uri.isEmpty()) return "/";
        String p = uri;
        // add by ydlixd 20261223 修复 SEC-21 残留：原实现按「第一个 ; 截断整串」剥离 ;jsessionid=，
        // 导致 /api/auth/me;jsessionid=ABC/../../api/logs 被截成 /api/auth/me 而命中白名单放行。
        // 改为在下面按「段」剥离路径参数，只去掉每段 ; 之后的内容，不影响后续段与 .. 解析。
        if (contextPath != null && !contextPath.isEmpty() && p.startsWith(contextPath)) {
            p = p.substring(contextPath.length());
        }
        p = p.replace('\\', '/');
        ArrayDeque<String> stack = new ArrayDeque<>();
        for (String seg : p.split("/")) {
            // add by ydlixd 20261223 修复 SEC-21 残留：按段剥离 ;jsessionid= 等路径参数，
            // 只截断当前段，保留其后段的 .. 解析（原实现整串截断会被利用绕过白名单）。
            int semi = seg.indexOf(';');
            if (semi >= 0) seg = seg.substring(0, semi);
            if (seg.isEmpty() || ".".equals(seg)) continue;
            if ("..".equals(seg)) {
                if (!stack.isEmpty()) stack.removeLast();
                continue;
            }
            stack.addLast(seg);
        }
        StringBuilder sb = new StringBuilder();
        for (String seg : stack) sb.append('/').append(seg);
        return sb.length() == 0 ? "/" : sb.toString();
    }

    /**
     * path 是否等于 base 或在 base 之下。
     *
     * <p>避免 {@code startsWith} 前缀歧义：{@code /api/auth/me} 不应放行 {@code /api/auth/mexxx}。
     */
    public static boolean isSelfOrChild(String path, String base) {
        if (path == null || base == null || path.isEmpty() || base.isEmpty()) return false;
        if (path.equals(base)) return true;
        return path.startsWith(base + "/");
    }
}
