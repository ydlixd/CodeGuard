package com.cpcm.cr.config;

import com.cpcm.cr.util.RequestPaths;

/**
 * 免登录 / 免授权 / 免权限校验的接口白名单（add by ydlixd 20261211）。
 *
 * <p><b>原问题</b>：{@link LicenseInterceptor}、{@link LoginInterceptor}、{@link PermissionInterceptor}
 * 各写一份白名单，且权限拦截器的白名单更宽（额外放行 auth/me、logout、password）。
 * 新增接口时容易只改一处，造成「授权拦截器放行、登录拦截器却拦下」这类口径不一致。
 *
 * <p><b>新行为</b>：三处统一引用本类，按「授权 → 登录 → 权限」逐级放宽：
 * <ul>
 *   <li>{@link #isLicenseFree(String)}：未激活也放行（授权查询/激活、登录、健康检查、元信息）；</li>
 *   <li>{@link #isLoginFree(String)}：未登录也放行（与上一级相同，登录是否成功由 AuthController 判定）；</li>
 *   <li>{@link #isPermissionFree(String)}：登录后不再做权限点校验（个人会话接口）。</li>
 * </ul>
 * 非 {@code /api/} 前缀的请求（静态资源、前端路由）一律放行。
 *
 * <p>登录路径按<b>前缀</b>放行（与原登录拦截器一致），兼容客户端带尾斜杠的
 * {@code /api/auth/login/}；其余白名单接口按精确匹配，避免误放行同前缀的业务接口。
 */
public final class PublicEndpoints {

    private static final String API = "/api/";
    private static final String LICENSE = "/api/license/";
    private static final String LOGIN = "/api/auth/login";
    private static final String HEALTH = "/api/health";
    private static final String META = "/api/meta";

    private PublicEndpoints() { }

    /** 授权拦截器放行：未激活系统也要能查授权状态、激活、登录、探活。 */
    public static boolean isLicenseFree(String path) {
        // 路径为空说明请求异常（正常请求一定有 RequestURI）：按「不放行」处理，避免异常调用被当成白名单
        if (path == null || path.isEmpty()) return false;
        // add by ydlixd 20261222 修复 SEC-21：判定前先归一化（剥离 ;jsessionid=、折叠斜杠、解析 ..），
        // 保证白名单判定用的路径与 Spring 路由到的路径是同一个，避免 /api/auth/me/../../logs 这类绕过。
        String p = RequestPaths.normalize(path, null);
        if (!startsWithApi(p)) return true;
        // add by ydlixd 20261222 修复 SEC-21：登录接口改「等于或子路径」匹配，
        // 原 startsWith("/api/auth/login") 会被 /api/auth/login-xxx 这类同前缀接口误放行。
        return p.startsWith(LICENSE) || RequestPaths.isSelfOrChild(p, LOGIN)
                || p.equals(HEALTH) || p.equals(META);
    }

    /** 登录拦截器放行：与授权放行范围一致（登录是否成功由 AuthController 自己判定）。 */
    public static boolean isLoginFree(String path) {
        return isLicenseFree(path);
    }

    /** 权限拦截器放行：登录后只校验「本人会话」，不校验业务权限点。 */
    public static boolean isPermissionFree(String path) {
        if (isLoginFree(path)) return true;
        if (path == null || path.isEmpty()) return false;
        // add by ydlixd 20261222 修复 SEC-21：三处个人会话接口改「等于或子路径」匹配，
        // 避免 startsWith 前缀歧义（/api/auth/mexxx）与 .. 段归一化后绕过权限校验。
        String p = RequestPaths.normalize(path, null);
        return RequestPaths.isSelfOrChild(p, "/api/auth/me")
                || RequestPaths.isSelfOrChild(p, "/api/auth/logout")
                || RequestPaths.isSelfOrChild(p, "/api/auth/password");
    }

    private static boolean startsWithApi(String path) {
        return path != null && path.startsWith(API);
    }
}
