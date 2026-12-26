package com.cpcm.cr.service;

import com.cpcm.cr.entity.OperationLog;
import com.cpcm.cr.entity.SysLog;
import com.cpcm.cr.mapper.LogMapper;
import com.cpcm.cr.util.TimeUtil;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 日志管理（add by ydlixd 20261209）。
 *
 * <p>系统日志记录账号登录 / 退出 / 登录失败；操作日志记录扫描任务等业务操作。
 * 写入失败只打 WARN，绝不影响主业务（登录、扫描等不能被日志拖垮）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LogService {

    private final LogMapper mapper;
    // add by ydlixd 20261210 SEC-02：只信任受信代理的 X-Forwarded-For
    private final com.cpcm.cr.util.ClientIpResolver clientIpResolver;

    /** 系统日志动作。 */
    // add by ydlixd 20261210 命名规范：原名 ACT_LOGIN 改为 actLogin（YY-NAME-02）
    public static final String actLogin = "LOGIN";
    // add by ydlixd 20261210 命名规范：原名 ACT_LOGOUT 改为 actLogout（YY-NAME-02）
    public static final String actLogout = "LOGOUT";
    // add by ydlixd 20261210 命名规范：原名 ACT_LOGIN_FAIL 改为 actLoginFail（YY-NAME-02）
    public static final String actLoginFail = "LOGIN_FAIL";

    // ------------------------------------------------------------------
    // 写入
    // ------------------------------------------------------------------

    /** 记录系统日志（登录 / 退出 / 登录失败）。 */
    public void system(HttpServletRequest req, String username, String action, String detail) {
        try {
            SysLog l = new SysLog();
            l.setTs(TimeUtil.now());
            l.setUsername(cut(username, 64));
            l.setAction(cut(action, 32));
            l.setIp(cut(clientIpResolver.resolve(req), 64));
            l.setUserAgent(cut(req == null ? "" : req.getHeader("User-Agent"), 500));
            l.setDetail(cut(detail, 1000));
            mapper.insertSystem(l);
        } catch (Exception e) {
            log.warn("写入系统日志失败（不影响业务）：{}", e.getMessage());
        }
    }

    /** 记录操作日志（业务操作留痕）。 */
    public void operation(HttpServletRequest req, String module, String action, String target,
                          boolean success, String detail) {
        try {
            OperationLog l = new OperationLog();
            l.setTs(TimeUtil.now());
            l.setUsername(cut(currentUser(req), 64));
            l.setModule(cut(module, 64));
            l.setAction(cut(action, 64));
            l.setTarget(cut(target, 300));
            l.setResult(success ? "SUCCESS" : "FAIL");
            l.setDetail(cut(detail, 2000));
            l.setIp(cut(clientIpResolver.resolve(req), 64));
            mapper.insertOperation(l);
        } catch (Exception e) {
            log.warn("写入操作日志失败（不影响业务）：{}", e.getMessage());
        }
    }

    // ------------------------------------------------------------------
    // 查询
    // ------------------------------------------------------------------

    public Map<String, Object> pageSystem(int page, int size, String action, String keyword,
                                          String from, String to) {
        // add by ydlixd 20261210 命名规范：原名 s 改为 pageSize（YY-NAME-02）
        int pageSize = clampSize(size);
        // add by ydlixd 20261210 命名规范：原名 p 改为 pageNo（YY-NAME-02）
        int pageNo = Math.max(page, 1);
        String kw = trim(keyword);
        String like = kw == null ? null : "%" + kw.toLowerCase(Locale.ROOT) + "%";
        long total = mapper.countSystem(action, kw, like, startOf(from), endOf(to));
        List<SysLog> rows = mapper.pageSystem(action, kw, like, startOf(from), endOf(to), (pageNo - 1) * pageSize, pageSize);
        return result(rows, total, pageNo, pageSize);
    }

    public Map<String, Object> pageOperation(int page, int size, String module, String keyword,
                                             String from, String to) {
        // add by ydlixd 20261210 命名规范：原名 s 改为 pageSize、p 改为 pageNo（YY-NAME-02）
        int pageSize = clampSize(size);
        int pageNo = Math.max(page, 1);
        String kw = trim(keyword);
        String like = kw == null ? null : "%" + kw.toLowerCase(Locale.ROOT) + "%";
        long total = mapper.countOperation(module, kw, like, startOf(from), endOf(to));
        List<OperationLog> rows = mapper.pageOperation(module, kw, like, startOf(from), endOf(to), (pageNo - 1) * pageSize, pageSize);
        return result(rows, total, pageNo, pageSize);
    }

    /** 操作日志里出现过的模块（供界面下拉，避免前端写死）。 */
    public List<String> modules() {
        return List.of("扫描任务", "报告", "项目管理", "仓库接入");
    }

    // ------------------------------------------------------------------
    // 工具
    // ------------------------------------------------------------------

    private Map<String, Object> result(List<?> rows, long total, int page, int size) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", rows);
        out.put("total", total);
        out.put("page", page);
        out.put("size", size);
        return out;
    }

    private static int clampSize(int size) {
        return Math.min(Math.max(size, 1), 200);
    }

    private static String currentUser(HttpServletRequest req) {
        if (req == null) return "system";
        HttpSession session = req.getSession(false);
        // add by ydlixd 20261210 命名规范：原名 u 改为 usernameAttr（YY-NAME-02）
        Object usernameAttr = session == null ? null : session.getAttribute("username");
        return usernameAttr == null ? "system" : String.valueOf(usernameAttr);
    }

    /** 起始时间：日期补 00:00:00，已带时间则原样。 */
    private static String startOf(String d) {
        // add by ydlixd 20261210 命名规范：原名 v 改为 timeText（YY-NAME-02）
        String timeText = trim(d);
        if (timeText == null) return null;
        return timeText.length() <= 10 ? timeText + " 00:00:00" : timeText;
    }

    /** 结束时间：日期补 23:59:59，避免当天记录被排除。 */
    private static String endOf(String d) {
        // add by ydlixd 20261210 命名规范：原名 v 改为 timeText（YY-NAME-02）
        String timeText = trim(d);
        if (timeText == null) return null;
        return timeText.length() <= 10 ? timeText + " 23:59:59" : timeText;
    }

    private static String trim(String s) {
        if (s == null) return null;
        // add by ydlixd 20261210 命名规范：原名 v 改为 trimmedText（YY-NAME-02）
        String trimmedText = s.trim();
        return trimmedText.isEmpty() ? null : trimmedText;
    }

    private static String cut(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(0, n);
    }
}
