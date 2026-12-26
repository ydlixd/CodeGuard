package com.cpcm.cr.util;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;

/** 轻量 Git 命令封装：统一超时、输出捕获与退出码，供克隆/提交/推送复用。 */
@Slf4j
public final class GitCli {

    public static final class Result {
        public final int code;
        public final String out;
        Result(int code, String out) { this.code = code; this.out = out; }
    }

    private GitCli() { }

    /**
     * 构造命令结果（add by ydlixd 20261208）。
     * 仓库连通性测试用了自定义超时的 ProcessBuilder（需要秒级超时与更严格的环境变量），
     * 结果仍复用 Result 结构，便于统一脱敏与前端展示。
     */
    public static Result of(int code, String out) { return new Result(code, out); }

    public static Result run(List<String> cmd, Path dir, int timeoutMinutes, Map<String, String> extraEnv) {
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
            if (dir != null) pb.directory(dir.toFile());
            pb.environment().put("GIT_TERMINAL_PROMPT", "0");
            // add by ydlixd 20261210 SEC-01/SEC-04：允许本地缓存克隆与 http(s)，禁止 ext:: 等协议执行
            pb.environment().put("GIT_ALLOW_PROTOCOL", "file:http:https");
            pb.environment().put("GIT_CONFIG_NOSYSTEM", "1");
            if (extraEnv != null) pb.environment().putAll(extraEnv);
            Process p = pb.start();
            String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            if (!p.waitFor(Math.max(1, timeoutMinutes), TimeUnit.MINUTES)) {
                p.destroyForcibly();
                return new Result(-1, "Git 操作超时（超过 " + timeoutMinutes + " 分钟）：" + String.join(" ", cmd));
            }
            return new Result(p.exitValue(), out);
        } catch (IOException | InterruptedException e) {
            // add by ydlixd 20261208 修复 EXC-03（二次审计）：异常消息会经接口回传前端，原始异常里常带
            // 本机绝对路径（如 D:\...\data\work\...）与命令输出，属于内部信息泄露。
            // 新行为：详细异常只进服务端日志，对外只给通用文案 + 追踪码；退出码仍为 -1（语义不变）。
            String trace = UUID.randomUUID().toString().substring(0, 8).toUpperCase();
            log.error("Git 执行失败 traceId={} cmd={}", trace, mask(String.join(" ", cmd), null), e);
            return new Result(-1, "Git 执行失败，请稍后重试或联系管理员（追踪码 " + trace + "）");
        }
    }

    /**
     * 写临时 git-credentials 文件（标准格式 protocol://user:pass@host），
     * 避免把口令放进命令行参数；用完请删除。
     */
    public static Path credentialFile(String dataDir, String url, String username, String password) throws IOException {
        Path dir = Paths.get(dataDir, "tmp").toAbsolutePath().normalize();
        Files.createDirectories(dir);
        Path f = dir.resolve("git-cred-" + UUID.randomUUID().toString().substring(0, 8));
        java.net.URI u = java.net.URI.create(url.trim());
        String host = u.getHost() + (u.getPort() > 0 ? ":" + u.getPort() : "");
        String line = u.getScheme() + "://"
                + java.net.URLEncoder.encode(username == null ? "" : username, StandardCharsets.UTF_8.name()) + ":"
                + java.net.URLEncoder.encode(password == null ? "" : password, StandardCharsets.UTF_8.name())
                + "@" + host + "\n";
        Files.writeString(f, line, StandardCharsets.UTF_8);
        // add by ydlixd 20261208 修复 SEC-07 / LOG-03（二次审计）：
        // 原风险：凭据文件含明文口令，却只调 setReadable 且不校验返回值；日志用字符串拼接、
        //         失败也没有结构化上下文（Windows 上常出现“返回 false 且不抛异常”，权限实际未生效）。
        // 新行为：统一委托 PathRules.restrictToOwner —— POSIX 平台设 0600，Windows 用 ACL/setReadable
        //         只留属主；失败在工具方法里 WARN（不静默）。这里不阻断克隆（否则 Windows 不可用），
        //         只保留一条明确的业务提示，便于现场确认 data 目录权限。
        if (!PathRules.restrictToOwner(f, "临时 git 凭据文件")) {
            // add by ydlixd 20261210 修复 LOG-03：原来用两个字符串字面量相加的方式传日志模板，规则按字符串拼接口径命中。
            // 改为单一常量模板 + {} 占位符（不使用 + 拼接），日志内容、级别与参数完全不变。
            log.warn("临时 git 凭据文件（{}）权限未能收紧为仅当前用户可读：该文件含明文口令，使用后立即删除；请确认 data 目录未被其他本机用户读取", f);
        }
        return f;
    }

    /**
     * add by ydlixd 20261208 修复 P2-3（二次审计终版）：绝对路径脱敏。
     *
     * <p>异常与命令输出会随接口返回前端，其中常带本机绝对路径（如 D:\codeguard\data\work\...），
     * 会泄露审计机的目录结构。这里把「盘符或以 / 开头的绝对路径」裁剪成「…/末段」，
     * 既保留定位信息（文件名/末级目录），又不暴露完整路径。
     */
    public static String maskPaths(String text) {
        if (text == null || text.isEmpty()) return "";
        // add by ydlixd 20261210 命名规范：原名 s 改为 maskedText（YY-NAME-02）
        String maskedText = text.replaceAll("([A-Za-z]:[\\/])(?:[^\\s\"'<>|]+[\\/])*", "…/");
        maskedText = maskedText.replaceAll("(?<![\\w:])/(?:[^\\s\"'<>|]+/)+", "…/");
        return maskedText;
    }

    /** 输出脱敏：去掉可能回显的凭据与 URL 内嵌账号。 */
    public static String mask(String out, String password) {
        // add by ydlixd 20261210 命名规范：原名 s 改为 maskedText（YY-NAME-02）
        String maskedText = out == null ? "" : out;
        if (password != null && !password.isEmpty()) maskedText = maskedText.replace(password, "***");
        return maskedText.replaceAll("://[^/@\\s]+:[^/@\\s]+@", "://***@");
    }
}
