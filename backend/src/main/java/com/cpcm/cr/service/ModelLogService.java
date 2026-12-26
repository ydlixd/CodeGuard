package com.cpcm.cr.service;

import com.cpcm.cr.entity.ModelLog;
import com.cpcm.cr.mapper.ModelLogMapper;
import com.cpcm.cr.util.TimeUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 模型调用日志（add by ydlixd 20261209）：记录每次调用大模型的场景、耗时、请求/响应摘要与报错。
 * 写入失败只打 WARN，不影响扫描与测试连接；密钥永不写入日志。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ModelLogService {

    private final ModelLogMapper mapper;

    // add by ydlixd 20261210 SEC-13：默认只保存脱敏后的短摘要，避免源码片段随日志备份外流
    @org.springframework.beans.factory.annotation.Value("${cpcm.model.log-prompt-chars:200}")
    private int promptChars;
    @org.springframework.beans.factory.annotation.Value("${cpcm.model.log-response-chars:1000}")
    private int responseChars;

    // add by ydlixd 20261210 命名规范：原名 ACT_REVIEW 改为 actReview（YY-NAME-02）
    public static final String actReview = "REVIEW";
    // add by ydlixd 20261210 命名规范：原名 ACT_TEST 改为 actTest（YY-NAME-02）
    public static final String actTest = "TEST";
    /** add by ydlixd 20261210：报告审计（大模型出方案 / 生成暂存修复） */
    // add by ydlixd 20261210 命名规范：原名 ACT_AUDIT 改为 actAudit（YY-NAME-02）
    public static final String actAudit = "AUDIT";

    public void record(String taskId, String action, String model, long durationMs,
                       boolean success, String prompt, String response, String error) {
        try {
            ModelLog l = new ModelLog();
            l.setTs(TimeUtil.now());
            l.setTaskId(cut(taskId, 64));
            l.setAction(cut(action, 32));
            l.setModel(cut(model, 200));
            l.setStatus(success ? "SUCCESS" : "FAIL");
            l.setDurationMs((int) Math.min(Integer.MAX_VALUE, durationMs));
            l.setRequestChars(prompt == null ? 0 : prompt.length());
            l.setResponseChars(response == null ? 0 : response.length());
            // SEC-13：先脱敏再截断，完整 prompt 仅在调大 cpcm.model.log-prompt-chars 时保存
            l.setPrompt(cut(mask(prompt), Math.max(100, promptChars)));
            l.setResponse(cut(mask(response), Math.max(200, responseChars)));
            l.setError(cut(mask(error), 2000));
            mapper.insert(l);
        } catch (Exception e) {
            log.warn("写入模型日志失败（不影响业务）：{}", e.getMessage());
        }
    }

    public Map<String, Object> page(int page, int size, String action, String status, String keyword,
                                    String from, String to) {
        // add by ydlixd 20261210 命名规范：原名 s 改为 pageSize（YY-NAME-02）
        int pageSize = Math.min(Math.max(size, 1), 200);
        // add by ydlixd 20261210 命名规范：原名 p 改为 pageNo（YY-NAME-02）
        int pageNo = Math.max(page, 1);
        String kw = trim(keyword);
        String like = kw == null ? null : "%" + kw.toLowerCase(Locale.ROOT) + "%";
        long total = mapper.count(action, status, kw, like, startOf(from), endOf(to));
        List<ModelLog> rows = mapper.page(action, status, kw, like, startOf(from), endOf(to), (pageNo - 1) * pageSize, pageSize);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("list", rows);
        out.put("total", total);
        out.put("page", pageNo);
        out.put("size", pageSize);
        return out;
    }

    public ModelLog get(Long id) { return id == null ? null : mapper.get(id); }

    private static String trim(String s) {
        if (s == null) return null;
        // add by ydlixd 20261210 命名规范：原名 v 改为 trimmedText（YY-NAME-02）
        String trimmedText = s.trim();
        return trimmedText.isEmpty() ? null : trimmedText;
    }

    private static String startOf(String d) {
        // add by ydlixd 20261210 命名规范：原名 v 改为 timeText（YY-NAME-02）
        String timeText = trim(d);
        return timeText == null ? null : (timeText.length() <= 10 ? timeText + " 00:00:00" : timeText);
    }

    private static String endOf(String d) {
        // add by ydlixd 20261210 命名规范：原名 v 改为 timeText（YY-NAME-02）
        String timeText = trim(d);
        return timeText == null ? null : (timeText.length() <= 10 ? timeText + " 23:59:59" : timeText);
    }

    private static String cut(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(0, n);
    }

    /** SEC-13：日志里的源码/口令统一脱敏。 */
    private static String mask(String s) {
        return s == null ? "" : com.cpcm.cr.util.SecretsMasker.mask(s);
    }
}
