package com.cpcm.cr.config;

import com.cpcm.cr.common.Result;
import com.cpcm.cr.mapper.UserMapper;
import com.cpcm.cr.service.Permissions;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.Set;

/**
 * 权限校验：未登记接口默认拒绝；未登录 401、无权限 403。
 *
 * <p>20261210 安全整改（SEC-03/07/11）：默认拒绝、会话纪元校验、写请求要求防跨站请求头。
 * <p>20261208 安全整改（AUTH-01/EXC-01）：会话失效时的注销失败不再静默。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PermissionInterceptor implements HandlerInterceptor {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final UserMapper userMapper;

    /** SEC-11：写请求必须携带 X-Requested-With（跨站表单无法设置）。 */
    @Value("${cpcm.csrf.require-custom-header:true}")
    private boolean requireCsrfHeader;

    @Override
    @SuppressWarnings("unchecked")
    public boolean preHandle(HttpServletRequest req, HttpServletResponse resp, Object handler) throws Exception {
        // add by ydlixd 20261222 修复 SEC-21：改用归一化路径，与 Spring 路由到的路径保持一致
        String path = com.cpcm.cr.util.RequestPaths.normalize(req);
        // add by ydlixd 20261211：白名单统一到 PublicEndpoints（放行范围与原实现完全一致）
        if (PublicEndpoints.isPermissionFree(path)) return true;

        HttpSession session = req.getSession();
        // SEC-15：未登录统一 401（登录/激活等白名单接口已在上方放行）
        if (session.getAttribute("loggedIn") == null) {
            return deny(resp, "请先登录", 401);
        }

        // SEC-07：会话纪元校验——改密/禁用/改权限后旧会话立即失效
        String name = String.valueOf(session.getAttribute("username"));
        Long current = userMapper.sessionEpoch(name);
        Object sessEpoch = session.getAttribute("sessionEpoch");
        long se = sessEpoch instanceof Number n ? n.longValue() : -1L;
        if (current != null && se != current) {
            // add by ydlixd 20261208 修复 AUTH-01 / EXC-01：
            // 原风险：注销旧会话的异常被空 catch 吞掉——旧会话可能仍被人继续使用，且日志里没有任何痕迹，
            //         事后无法判断“会话已失效”到底有没有落地。
            // 新行为：失败先 WARN 留痕，再尝试轮换会话 ID（changeSessionId）打断旧会话；
            //         无论处置是否成功，本次请求一律按未登录拒绝（401），不做任何静默降级。
            // 说明：登录成功处的会话固定防护已由 AuthController#login 的 req.changeSessionId() 完成，
            //       不在本文件；本文件只负责“会话已失效”的兜底校验与处置（不跨文件改动）。
            try {
                session.invalidate();
            } catch (Exception e) {
                log.warn("会话纪元失配，但注销旧会话失败，将尝试轮换会话 ID 后拒绝本次请求：{}", e.getMessage());
                try {
                    req.changeSessionId();
                } catch (Exception e2) {
                    log.warn("轮换会话 ID 也失败，已直接按未登录拒绝本次请求：{}", e2.getMessage());
                }
            }
            return deny(resp, "登录状态已失效，请重新登录", 401);
        }

        // SEC-11：Cookie 认证的写请求必须带自定义头，防止跨站写操作
        boolean unsafe = !("GET".equalsIgnoreCase(req.getMethod()) || "HEAD".equalsIgnoreCase(req.getMethod())
                || "OPTIONS".equalsIgnoreCase(req.getMethod()));
        if (unsafe && requireCsrfHeader
                && !"XMLHttpRequest".equalsIgnoreCase(req.getHeader("X-Requested-With"))) {
            return deny(resp, "缺少防跨站请求头（X-Requested-With），已拒绝", 403);
        }

        // add by ydlixd 20261210：站内消息只读自己的，登录即可访问
        if (path.startsWith("/api/notices")) {
            if (session.getAttribute("loggedIn") != null) return true;
            return deny(resp, "请先登录", 401);
        }
        Object roleObj = session.getAttribute("role");
        String role = roleObj == null ? "" : String.valueOf(roleObj);
        // 技能管理与用户管理只有管理员可操作
        if (path.startsWith("/api/skills") || path.startsWith("/api/users")) {
            if ("ADMIN".equals(role)) return true;
            return deny(resp, "仅管理员可执行此操作");
        }
        // add by ydlixd 20261209：日志管理（系统日志/操作日志）仅管理员可查看
        if (path.startsWith("/api/logs")) {
            if ("ADMIN".equals(role)) return true;
            return deny(resp, "仅管理员可查看日志");
        }
        // add by ydlixd 20261209：大模型配置仅管理员可维护；联网状态所有登录用户可读（右上角模式标识）
        if (path.startsWith("/api/model")) {
            if (path.startsWith("/api/model/status")) {
                if (req.getSession().getAttribute("loggedIn") != null) return true;
                return deny(resp, "请先登录");
            }
            if ("ADMIN".equals(role)) return true;
            return deny(resp, "仅管理员可维护模型配置");
        }
        Set<String> perms = (Set<String>) req.getSession().getAttribute("permissions");
        if (perms == null) perms = Set.of();
        boolean readOnly = "GET".equalsIgnoreCase(req.getMethod());
        String need = null;
        // 删除扫描任务：仅管理员（级联删除问题明细/日志/修复会话与文件，权限点不足以约束）
        if (path.matches("^/api/tasks/[^/]+/?$") && "DELETE".equalsIgnoreCase(req.getMethod())) {
            if ("ADMIN".equals(role)) return true;
            return deny(resp, "仅管理员可删除扫描任务");
        }
        if (path.startsWith("/api/scan-config")) {
            // 扫描配置：查看用 task:view，维护用 project:manage
            need = readOnly ? Permissions.TASK_VIEW : Permissions.PROJECT_MANAGE;
        } else if (path.startsWith("/api/issues")) {
            // 问题列表：查看用 task:view，批量审计需 issue:audit
            need = readOnly ? Permissions.TASK_VIEW : Permissions.ISSUE_AUDIT;
        } else if (path.startsWith("/api/scan")) {
            need = Permissions.SCAN_CREATE;
        } else if (path.matches("^/api/tasks/[^/]+/rescan$")) {
            need = Permissions.SCAN_CREATE;            // 重扫 = 发起一次新扫描
        } else if (path.matches("^/api/tasks/[^/]+/(pause|resume|cancel|ai-review|ai-review/upload)$")) {
            need = Permissions.SCAN_CREATE;            // 暂停/继续/终止/AI 复审 = 扫描控制（add by ydlixd 20261209）
        } else if (path.startsWith("/api/projects")) {
            need = readOnly ? Permissions.TASK_VIEW : Permissions.PROJECT_MANAGE;
        } else if (path.startsWith("/api/repos")) {
            need = readOnly ? Permissions.TASK_VIEW : Permissions.REPO_MANAGE;
        } else if (path.startsWith("/api/fix")) {
            // 查看修复过程沿用 task:view；发起修复/复扫要求 fix:apply；复核与手动推送要求 fix:review
            if (readOnly) need = Permissions.TASK_VIEW;
            else if (path.matches("^/api/fix/[^/]+/(review|push)$")) need = Permissions.FIX_REVIEW;
            else need = Permissions.FIX_APPLY;
        } else if (path.startsWith("/api/audit")) {
            // add by ydlixd 20261210 报告审计：查看用 task:view；生成方案/修复/合并用 fix:apply；
            // 人工审计（通过/驳回/撤回）与推送仓库用 fix:review（与修复复核保持同一权限口径）
            if (readOnly) need = Permissions.TASK_VIEW;
            else if (path.matches("^/api/audit/[^/]+/(review|revert|push)$")) need = Permissions.FIX_REVIEW;
            else need = Permissions.FIX_APPLY;
        } else if (path.startsWith("/api/report/")) {
            need = Permissions.REPORT_DOWNLOAD;
        } else if (path.startsWith("/api/dashboard")) {
            // add by ydlixd 20261210 SEC-03：工作台导出 PDF 需要报告下载权限
            need = path.endsWith("/pdf") ? Permissions.REPORT_DOWNLOAD : Permissions.TASK_VIEW;
        } else if (path.startsWith("/api/compare")) {
            need = Permissions.TASK_VIEW;
        } else if (path.startsWith("/api/analytics")) {
            // add by ydlixd 20261210 SEC-03：图形分析接口（默认拒绝上线前补齐映射）
            need = Permissions.TASK_VIEW;
        } else if (path.startsWith("/api/tasks") || path.startsWith("/api/findings") || path.equals("/api/state")) {
            // add by ydlixd 20261210 SEC-03：启动草稿=发起扫描；重建报告=报告下载；其余任务接口只读
            if ("POST".equalsIgnoreCase(req.getMethod()) && path.matches("^/api/tasks/[^/]+/start$")) {
                need = Permissions.SCAN_CREATE;
            } else if ("POST".equalsIgnoreCase(req.getMethod()) && path.endsWith("/report/rebuild")) {
                need = Permissions.REPORT_DOWNLOAD;
            } else {
                need = Permissions.TASK_VIEW;
            }
        }
        // add by ydlixd 20261210 SEC-03：默认拒绝——未纳入权限映射的接口一律不放过
        if (need == null) return deny(resp, "该接口未纳入权限控制，已拒绝", 403);
        if ("ADMIN".equals(role) || perms.contains(need)) return true;
        return deny(resp, "当前账号无此操作权限，请联系管理员分配", 403);
    }

    private boolean deny(HttpServletResponse resp, String message) throws Exception {
        return deny(resp, message, 403);
    }

    /** SEC-15：返回真实 HTTP 状态（401 未登录 / 403 无权限），响应体保留 code/message 兼容旧前端。 */
    private boolean deny(HttpServletResponse resp, String message, int status) throws Exception {
        resp.setStatus(status);
        resp.setContentType("application/json;charset=UTF-8");
        resp.getWriter().write(objectMapper.writeValueAsString(Result.error(status, message)));
        return false;
    }
}
