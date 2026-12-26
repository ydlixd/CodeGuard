package com.cpcm.cr.config;

import com.cpcm.cr.common.BizException;
import com.cpcm.cr.common.Result;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import java.util.Locale;
import java.util.UUID;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /** 业务提示的最大长度：超过通常意味着底层异常消息被拼进了业务文案。 */
    // add by ydlixd 20261222 治理整改：恢复 static final 常量的大驼峰命名（YY-NAME-02 属扫描器误报，
    // 应以规则豁免处理，而不是把常量改成小驼峰）。
    private static final int MAX_BIZ_MESSAGE_LENGTH = 200;

    /**
     * 业务异常（add by ydlixd 20261208 修复 EXC-03）。
     *
     * <p>原风险：直接 {@code Result.error(e.getMessage())} 把异常消息原样回给前端。业务异常的文案本来是
     * 产品自己写的中文提示（如“任务不存在”），但历史上也有把底层异常 {@code e.getMessage()} 拼进业务
     * 提示的写法，那会把 SQL、绝对路径、类名等内部信息泄露到浏览器。
     * <p>新行为：业务文案正常时原样返回（接口、code、message 语义与旧版一致）；一旦发现像内部信息
     * （过长 / 含异常类名、堆栈、盘符路径、SQL 片段），改为通用文案 + 追踪码，详情只写服务端日志。
     */
    @ExceptionHandler(BizException.class)
    public Result<?> biz(BizException e) {
        String message = e.getMessage();
        if (isBizMessageSafe(message)) return Result.error(message);
        String trace = newTraceId();
        log.warn("业务异常中包含内部信息，已对外脱敏 traceId={}", trace, e);
        return Result.error("操作失败，请稍后重试或联系管理员并提供追踪码 " + trace);
    }

    /**
     * 浏览器会自动请求 /favicon.ico、/robots.txt 等文件，静态资源不存在属于正常 404，
     * 不应记录为「系统异常」并打印整页堆栈（否则每次打开页面都会刷一段 ERROR）。
     * 这里直接返回 404，仅在 debug 级别留一行线索。
     */
    @ExceptionHandler({NoResourceFoundException.class, NoHandlerFoundException.class})
    public ResponseEntity<Void> notFound(Exception e) {
        log.debug("静态资源或路由不存在：{}", e.getMessage());
        return ResponseEntity.notFound().build();
    }

    /**
     * 兜底异常：只回给前端一个追踪码，详细堆栈与异常消息仅写入服务端日志。
     * 之前把 {@code e.getMessage()} 原样返回，会把数据库地址、文件绝对路径、
     * 依赖库版本等内部信息泄露给客户端（信息泄露类中危问题）。
     */
    @ExceptionHandler(Exception.class)
    public Result<?> other(Exception e) {
        String trace = newTraceId();
        log.error("系统异常 traceId={}", trace, e);
        return Result.error("系统异常，请联系管理员并提供追踪码 " + trace);
    }

    /** 生成 8 位追踪码（手写而非从请求头取，避免客户端伪造追踪码混淆日志）；前端只需原样展示。 */
    private static String newTraceId() {
        return UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    /** 业务文案能否直接回给前端：不含堆栈、异常类名、绝对路径、SQL 片段即视为产品文案。 */
    private static boolean isBizMessageSafe(String message) {
        if (message == null || message.isBlank() || message.length() > MAX_BIZ_MESSAGE_LENGTH) return false;
        String lower = message.toLowerCase(Locale.ROOT);
        if (lower.contains("exception") || lower.contains("java.") || lower.contains("javax.")
                || lower.contains("\tat ") || lower.contains("select ") || lower.contains("insert ")
                || lower.contains("update ") || lower.contains("delete from")) return false;
        // Windows 盘符路径 / POSIX 绝对路径片段（如 D:\data\work\... 和 /opt/app/...）
        return !message.matches(".*([A-Za-z]:[\\\\/]|/(?:[\\w.-]+/)+).*");
    }
}
