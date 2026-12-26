package com.cpcm.cr.config;

import com.cpcm.cr.mapper.UserMapper;
import com.cpcm.cr.service.Permissions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 权限拦截器路由矩阵测试。
 *
 * <p>add by ydlixd 20261211：原问题——权限拦截器是全系统唯一的访问控制收口，却没有任何测试，
 * 改动路由前缀、权限点映射或「默认拒绝」分支时全靠人工回归，一旦漏判就是越权。现改为：
 * 用参数化用例把「方法 + 路径 + 角色 + 权限点 → 放行/401/403」固化成可执行断言，
 * 覆盖白名单、默认拒绝、权限点分离、防跨站请求头与会话纪元五类关键分支。
 *
 * <p>只 mock 外部依赖 {@link UserMapper}（会话纪元来源），请求/响应/会话使用 Spring 的
 * Mock 实现，不启动 Spring 容器。
 */
class PermissionInterceptorTest {

    private static final long EPOCH = 7L;

    private UserMapper userMapper;
    private PermissionInterceptor interceptor;

    @BeforeEach
    void setUp() {
        userMapper = mock(UserMapper.class);
        interceptor = new PermissionInterceptor(userMapper);
        // 生产默认开启防跨站请求头校验，单测显式打开以覆盖真实口径
        ReflectionTestUtils.setField(interceptor, "requireCsrfHeader", true);
        when(userMapper.sessionEpoch(anyString())).thenReturn(EPOCH);
    }

    /** 一个访问控制用例：方法 + 路径 + 角色 + 权限点 + 是否带防跨站头 → 期望放行。 */
    record Case(String method, String path, String role, Set<String> perms,
                boolean withCsrfHeader, boolean expectAllow) {
        @Override
        public String toString() {
            return method + " " + path + " role=" + role + " perms=" + perms;
        }
    }

    // ------------------------------------------------------------------
    // 应当放行的路由
    // ------------------------------------------------------------------

    static Stream<Case> allowedCases() {
        return Stream.of(
                // 白名单：无需登录/权限
                new Case("GET", "/api/health", "OPERATOR", Set.of(), false, true),
                new Case("GET", "/api/meta", "OPERATOR", Set.of(), false, true),
                new Case("POST", "/api/auth/login", "OPERATOR", Set.of(), false, true),
                new Case("GET", "/api/auth/me", "OPERATOR", Set.of(), false, true),
                new Case("POST", "/api/auth/logout", "OPERATOR", Set.of(), false, true),
                new Case("POST", "/api/auth/password", "OPERATOR", Set.of(), false, true),
                new Case("GET", "/api/license/status", "OPERATOR", Set.of(), false, true),

                // 扫描与任务控制
                new Case("POST", "/api/scan", "OPERATOR", Set.of(Permissions.SCAN_CREATE), true, true),
                new Case("POST", "/api/scan/repo", "OPERATOR", Set.of(Permissions.SCAN_CREATE), true, true),
                new Case("POST", "/api/tasks/t1/pause", "OPERATOR", Set.of(Permissions.SCAN_CREATE), true, true),
                new Case("POST", "/api/tasks/t1/resume", "OPERATOR", Set.of(Permissions.SCAN_CREATE), true, true),
                new Case("POST", "/api/tasks/t1/cancel", "OPERATOR", Set.of(Permissions.SCAN_CREATE), true, true),
                new Case("POST", "/api/tasks/t1/ai-review", "OPERATOR", Set.of(Permissions.SCAN_CREATE), true, true),
                new Case("POST", "/api/tasks/t1/rescan", "OPERATOR", Set.of(Permissions.SCAN_CREATE), true, true),
                new Case("POST", "/api/tasks/t1/start", "OPERATOR", Set.of(Permissions.SCAN_CREATE), true, true),
                new Case("GET", "/api/tasks", "OPERATOR", Set.of(Permissions.TASK_VIEW), false, true),
                new Case("GET", "/api/tasks/t1/logs", "OPERATOR", Set.of(Permissions.TASK_VIEW), false, true),
                new Case("GET", "/api/findings/1", "OPERATOR", Set.of(Permissions.TASK_VIEW), false, true),
                new Case("GET", "/api/state", "OPERATOR", Set.of(Permissions.TASK_VIEW), false, true),
                new Case("POST", "/api/tasks/t1/report/rebuild", "OPERATOR",
                        Set.of(Permissions.REPORT_DOWNLOAD), true, true),

                // 报告与统计
                new Case("GET", "/api/report/1/docx", "OPERATOR", Set.of(Permissions.REPORT_DOWNLOAD), false, true),
                new Case("GET", "/api/dashboard", "OPERATOR", Set.of(Permissions.TASK_VIEW), false, true),
                new Case("GET", "/api/dashboard/pdf", "OPERATOR", Set.of(Permissions.REPORT_DOWNLOAD), false, true),
                new Case("GET", "/api/compare/latest", "OPERATOR", Set.of(Permissions.TASK_VIEW), false, true),
                new Case("GET", "/api/tasks/t1/analytics", "OPERATOR", Set.of(Permissions.TASK_VIEW), false, true),

                // 项目 / 仓库 / 扫描配置
                new Case("GET", "/api/projects", "OPERATOR", Set.of(Permissions.TASK_VIEW), false, true),
                new Case("POST", "/api/projects", "OPERATOR", Set.of(Permissions.PROJECT_MANAGE), true, true),
                new Case("GET", "/api/repos", "OPERATOR", Set.of(Permissions.TASK_VIEW), false, true),
                new Case("POST", "/api/repos", "OPERATOR", Set.of(Permissions.REPO_MANAGE), true, true),
                new Case("GET", "/api/scan-config", "OPERATOR", Set.of(Permissions.TASK_VIEW), false, true),
                new Case("PUT", "/api/scan-config/1", "OPERATOR", Set.of(Permissions.PROJECT_MANAGE), true, true),

                // 问题列表：读用 task:view，写用 issue:audit
                new Case("GET", "/api/issues", "OPERATOR", Set.of(Permissions.TASK_VIEW), false, true),
                new Case("POST", "/api/issues/audit", "OPERATOR", Set.of(Permissions.ISSUE_AUDIT), true, true),

                // 修复：发起用 fix:apply，复核/推送用 fix:review
                new Case("GET", "/api/fix", "OPERATOR", Set.of(Permissions.TASK_VIEW), false, true),
                new Case("POST", "/api/fix/tasks/t1", "OPERATOR", Set.of(Permissions.FIX_APPLY), true, true),
                new Case("POST", "/api/fix/1/review", "OPERATOR", Set.of(Permissions.FIX_REVIEW), true, true),
                new Case("POST", "/api/fix/1/push", "OPERATOR", Set.of(Permissions.FIX_REVIEW), true, true),

                // 报告审计：生成方案/合并用 fix:apply，人工审计/撤回/推送用 fix:review
                new Case("GET", "/api/audit/sessions", "OPERATOR", Set.of(Permissions.TASK_VIEW), false, true),
                new Case("POST", "/api/audit/start", "OPERATOR", Set.of(Permissions.FIX_APPLY), true, true),
                new Case("POST", "/api/audit/1/merge", "OPERATOR", Set.of(Permissions.FIX_APPLY), true, true),
                new Case("POST", "/api/audit/1/review", "OPERATOR", Set.of(Permissions.FIX_REVIEW), true, true),
                new Case("POST", "/api/audit/1/revert", "OPERATOR", Set.of(Permissions.FIX_REVIEW), true, true),

                // 站内消息：登录即可读
                new Case("GET", "/api/notices", "OPERATOR", Set.of(), false, true),

                // 管理员专属：技能 / 用户 / 日志 / 模型配置 / 删除任务
                new Case("GET", "/api/users", "ADMIN", Set.of(), false, true),
                new Case("GET", "/api/skills", "ADMIN", Set.of(), false, true),
                new Case("GET", "/api/logs/system", "ADMIN", Set.of(), false, true),
                new Case("POST", "/api/model/config", "ADMIN", Set.of(), true, true),
                new Case("GET", "/api/model/status", "OPERATOR", Set.of(), false, true),
                new Case("DELETE", "/api/tasks/t1", "ADMIN", Set.of(), true, true)
        );
    }

    @ParameterizedTest(name = "放行：{0}")
    @MethodSource("allowedCases")
    @DisplayName("有权限的路由必须放行")
    void allowsWhenAuthorized(Case c) throws Exception {
        MockHttpServletResponse resp = new MockHttpServletResponse();
        boolean allowed = interceptor.preHandle(request(c), resp, new Object());
        assertTrue(allowed, "应放行：" + c);
        assertEquals(200, resp.getStatus(), "放行时不应写错误状态：" + c);
    }

    // ------------------------------------------------------------------
    // 应当拒绝的路由
    // ------------------------------------------------------------------

    static Stream<Case> deniedCases() {
        return Stream.of(
                // 未登记路由：默认拒绝
                new Case("GET", "/api/unknown", "OPERATOR", Set.of(), false, false),
                new Case("POST", "/api/unknown", "OPERATOR", Set.of(Permissions.TASK_VIEW), true, false),

                // 缺少对应权限点
                new Case("POST", "/api/scan", "OPERATOR", Set.of(Permissions.TASK_VIEW), true, false),
                new Case("POST", "/api/tasks/t1/start", "OPERATOR", Set.of(Permissions.TASK_VIEW), true, false),
                new Case("POST", "/api/tasks/t1/report/rebuild", "OPERATOR",
                        Set.of(Permissions.TASK_VIEW), true, false),
                new Case("GET", "/api/report/1/docx", "OPERATOR", Set.of(Permissions.TASK_VIEW), false, false),
                new Case("GET", "/api/dashboard/pdf", "OPERATOR", Set.of(Permissions.TASK_VIEW), false, false),
                new Case("POST", "/api/issues/audit", "OPERATOR", Set.of(Permissions.TASK_VIEW), true, false),
                new Case("PUT", "/api/scan-config/1", "OPERATOR", Set.of(Permissions.TASK_VIEW), true, false),
                new Case("POST", "/api/fix/1/review", "OPERATOR", Set.of(Permissions.FIX_APPLY), true, false),
                new Case("POST", "/api/fix/1/push", "OPERATOR", Set.of(Permissions.FIX_APPLY), true, false),
                new Case("POST", "/api/audit/1/review", "OPERATOR", Set.of(Permissions.FIX_APPLY), true, false),
                new Case("POST", "/api/audit/1/revert", "OPERATOR", Set.of(Permissions.FIX_APPLY), true, false),

                // 管理员专属路由：普通账号一律拒绝
                new Case("GET", "/api/users", "OPERATOR", Set.of(Permissions.USER_MANAGE), false, false),
                new Case("GET", "/api/skills", "OPERATOR", Set.of(Permissions.SKILL_MANAGE), false, false),
                new Case("GET", "/api/logs/system", "OPERATOR", Set.of(Permissions.SYSTEM_MANAGE), false, false),
                new Case("POST", "/api/model/config", "OPERATOR", Set.of(Permissions.SYSTEM_MANAGE), true, false),
                new Case("DELETE", "/api/tasks/t1", "OPERATOR", Set.of(Permissions.SCAN_CREATE), true, false),

                // 写请求缺少防跨站请求头
                new Case("POST", "/api/scan", "OPERATOR", Set.of(Permissions.SCAN_CREATE), false, false),
                new Case("DELETE", "/api/tasks/t1", "ADMIN", Set.of(), false, false)
        );
    }

    @ParameterizedTest(name = "拒绝：{0}")
    @MethodSource("deniedCases")
    @DisplayName("无权限或未登记的路由必须返回 403")
    void deniesWhenNotAuthorized(Case c) throws Exception {
        MockHttpServletResponse resp = new MockHttpServletResponse();
        boolean allowed = interceptor.preHandle(request(c), resp, new Object());
        assertFalse(allowed, "应拒绝：" + c);
        assertEquals(403, resp.getStatus(), "应返回 403：" + c);
    }

    // ------------------------------------------------------------------
    // 单点分支
    // ------------------------------------------------------------------

    @Test
    @DisplayName("未登录访问业务接口返回 401（而非 403）")
    void returns401WhenNotLoggedIn() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/tasks");
        req.setSession(new MockHttpSession());
        MockHttpServletResponse resp = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(req, resp, new Object());

        assertFalse(allowed);
        assertEquals(401, resp.getStatus());
    }

    @Test
    @DisplayName("会话纪元不一致（改密/禁用后）旧会话立即失效返回 401")
    void returns401WhenSessionEpochChanged() throws Exception {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("loggedIn", "admin");
        session.setAttribute("username", "admin");
        session.setAttribute("role", "ADMIN");
        session.setAttribute("permissions", Permissions.ALL);
        session.setAttribute("sessionEpoch", EPOCH);

        when(userMapper.sessionEpoch("admin")).thenReturn(EPOCH + 1);

        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/tasks");
        req.setSession(session);
        MockHttpServletResponse resp = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(req, resp, new Object());

        assertFalse(allowed);
        assertEquals(401, resp.getStatus());
    }

    @Test
    @DisplayName("管理员绕过权限点校验")
    void adminBypassesPermissionChecks() throws Exception {
        MockHttpServletResponse resp = new MockHttpServletResponse();
        boolean allowed = interceptor.preHandle(
                request(new Case("GET", "/api/report/1/docx", "ADMIN", Set.of(), false, true)),
                resp, new Object());
        assertTrue(allowed);
    }

    @Test
    @DisplayName("GET 请求不要求防跨站请求头")
    void getDoesNotRequireCsrfHeader() throws Exception {
        MockHttpServletResponse resp = new MockHttpServletResponse();
        boolean allowed = interceptor.preHandle(
                request(new Case("GET", "/api/tasks", "OPERATOR", Set.of(Permissions.TASK_VIEW), false, true)),
                resp, new Object());
        assertTrue(allowed);
    }

    @Test
    @DisplayName("模型状态接口登录即可读，未登录返回 401")
    void modelStatusRequiresLoginOnly() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/model/status");
        req.setSession(new MockHttpSession());
        MockHttpServletResponse resp = new MockHttpServletResponse();

        boolean allowed = interceptor.preHandle(req, resp, new Object());

        assertFalse(allowed);
        assertEquals(401, resp.getStatus());
    }

    // ------------------------------------------------------------------

    private MockHttpServletRequest request(Case c) {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute("loggedIn", "admin");
        session.setAttribute("username", "admin");
        session.setAttribute("role", c.role());
        session.setAttribute("permissions", c.perms());
        session.setAttribute("sessionEpoch", EPOCH);

        MockHttpServletRequest req = new MockHttpServletRequest(c.method(), c.path());
        req.setSession(session);
        if (c.withCsrfHeader()) req.addHeader("X-Requested-With", "XMLHttpRequest");
        return req;
    }
}
