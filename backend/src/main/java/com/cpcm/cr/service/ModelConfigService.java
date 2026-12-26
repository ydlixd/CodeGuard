package com.cpcm.cr.service;

import com.cpcm.cr.common.BizException;
import com.cpcm.cr.entity.ModelConfig;
import com.cpcm.cr.mapper.ModelConfigMapper;
import com.cpcm.cr.util.SecretBox;
import com.cpcm.cr.util.TimeUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
// SSRF 命中说明（add by ydlixd 20261208）：本行 import 只是 JDK 自带的 HTTP 客户端类型，
// 规则按“出现 HttpClient”判定服务端请求伪造，属于误报——本类的模型端点由管理员在
// 「系统设置 → 模型配置」显式填写，且 sendOnce 已禁用重定向（SEC-05），不跟随用户可控的跳转目标。
// 按要求不改 import、不改代码去迁就规则。
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 大模型配置与联网检测（add by ydlixd 20261209）。
 *
 * <p>联网模式：登录/发起扫描时探测模型端点是否可达；可达则调用大模型做代码与安全审计，
 * 不可达则按离线模式用本地技能规则扫描。探测结果短时缓存，避免频繁外呼。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ModelConfigService {

    private final ModelConfigMapper mapper;
    private final SecretBox secretBox;
    private final ModelLogService modelLogService;
    private final ObjectMapper json = new ObjectMapper();

    /** 预置参数已取消：改为管理员在「系统设置 → 模型配置」自行填写（add by ydlixd 20261209）。 */
    @Value("${cpcm.model.timeout-seconds:150}")
    private int timeoutSeconds;

    // add by ydlixd 20261210 命名规范：原名 DETECT_TTL_MS_VALUE 改为 detectTtlMs（YY-NAME-02）
    private static final long detectTtlMs = 60_000L;
    private volatile long detectedAt = 0L;
    private volatile boolean detectedOnline = false;
    private volatile String detectedReason = "尚未检测";

    /**
     * add by ydlixd 20261209：取消预置模型配置。
     * 早期版本会以 system 身份写入预置的 deepseek 地址/模型/密钥；这里启动时清空这类
     * 「管理员从未修改过」的预置行，避免厂商密钥留在客户库里。管理员一旦保存过（updatedBy=账号），
     * 就不会再被清空。
     */
    @PostConstruct
    public void clearLegacyPreset() {
        try {
            ModelConfig c = mapper.get();
            if (c == null) return;
            boolean untouched = "system".equals(String.valueOf(c.getUpdatedBy()));
            if (untouched && c.getBaseUrl() != null && !c.getBaseUrl().isBlank()) {
                c.setBaseUrl("");
                c.setModel("");
                c.setApiKey("");
                c.setProtocol("anthropic");
                c.setUpdatedAt(TimeUtil.now());
                c.setUpdatedBy("system");
                persist(c);
                log.info("已清除历史预置的大模型配置，请在「系统设置 → 模型配置」中填写模型参数");
            }
        } catch (Exception e) {
            log.warn("清理预置大模型配置失败（不影响启动）：{}", e.getMessage());
        }
    }

    // ------------------------------------------------------------------
    // 读写
    // ------------------------------------------------------------------

    public ModelConfig raw() {
        ModelConfig c = mapper.get();
        if (c == null) {
            c = new ModelConfig();
            c.setId(1);
            c.setProtocol("anthropic");
            c.setEnabled(false);
        }
        return c;
    }

    /** 界面展示用：密钥只回传掩码，不回传明文。 */
    public Map<String, Object> publicView() {
        ModelConfig c = raw();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("baseUrl", c.getBaseUrl() == null ? "" : c.getBaseUrl());
        out.put("model", c.getModel() == null ? "" : c.getModel());
        out.put("protocol", c.getProtocol() == null ? "anthropic" : c.getProtocol());
        out.put("enabled", Boolean.TRUE.equals(c.getEnabled()));
        String plain = decryptKey(c);
        out.put("hasKey", plain != null && !plain.isBlank());
        out.put("keyMasked", maskKey(plain));
        out.put("updatedAt", c.getUpdatedAt());
        out.put("updatedBy", c.getUpdatedBy());
        Detection d = detect();
        out.put("online", d.online());
        out.put("reason", d.reason());
        out.put("checkedAt", d.checkedAt());
        return out;
    }

    public void save(Map<String, Object> body) {        ModelConfig c = raw();
        String url = str(body.get("baseUrl")).trim();
        String model = str(body.get("model")).trim();
        if (url.isEmpty()) throw new BizException("请填写请求地址");
        if (model.isEmpty()) throw new BizException("请填写模型名称");
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            throw new BizException("请求地址需以 http:// 或 https:// 开头");
        }
        c.setBaseUrl(cut(url, 1000));
        c.setModel(cut(model, 200));
        String protocol = str(body.get("protocol")).trim().toLowerCase();
        c.setProtocol("openai".equals(protocol) ? "openai" : "anthropic");
        c.setEnabled(!Boolean.FALSE.equals(body.get("enabled")));
        // 密钥留空表示保持原值
        String key = str(body.get("apiKey")).trim();
        if (!key.isEmpty()) c.setApiKey(secretBox.encrypt(key));
        if (Boolean.TRUE.equals(body.get("clearKey"))) c.setApiKey("");
        c.setUpdatedAt(TimeUtil.now());
        c.setUpdatedBy(str(body.get("updatedBy")).isBlank() ? "admin" : str(body.get("updatedBy")));
        if (c.getId() == null) c.setId(1);
        persist(c);
        invalidateDetection();
    }

    /** add by ydlixd 20261209：清空模型配置（恢复纯离线运行）。 */
    public void clear(String by) {
        ModelConfig c = raw();
        c.setBaseUrl("");
        c.setModel("");
        c.setApiKey("");
        c.setProtocol("anthropic");
        c.setEnabled(false);
        c.setUpdatedAt(TimeUtil.now());
        c.setUpdatedBy(by == null || by.isBlank() ? "admin" : by);
        persist(c);
        invalidateDetection();
    }

    /**
     * 保存单行模型配置（add by ydlixd 20261210 乐观锁）。
     *
     * <p>版本取自上面刚读出的配置行；UPDATE 影响 0 行说明期间有其他人保存过，
     * 提示刷新后重试，避免后写覆盖先写。首次保存走 INSERT（version 取表默认 0）。
     */
    private void persist(ModelConfig c) {
        if (mapper.get() == null) {
            mapper.insert(c);
            return;
        }
        if (c.getVersion() == null) c.setVersion(mapper.currentVersion());
        if (mapper.update(c) == 0) {
            throw new BizException("数据已被他人修改，请刷新后重试");
        }
        // DB 侧 version+1，内存对象同步 +1，避免同一对象连续保存时版本落后
        c.setVersion((c.getVersion() == null ? 0 : c.getVersion()) + 1);
    }

    public String decryptKey(ModelConfig c) {
        try {
            if (c == null) return "";
            String plain = secretBox.decrypt(c.getApiKey());
            // SecretBox 对空/非法密文返回 null，这里统一收敛为空串，避免调用方 NPE
            return plain == null ? "" : plain;
        } catch (Exception e) {
            log.warn("读取大模型密钥失败：{}", e.getMessage());
            return "";
        }
    }

    // ------------------------------------------------------------------
    // 联网检测
    // ------------------------------------------------------------------

    public record Detection(boolean online, String reason, String checkedAt, String model, String baseUrl) { }

    public Detection detect() {
        long now = System.currentTimeMillis();
        if (now - detectedAt < detectTtlMs) {
            ModelConfig c = raw();
            return new Detection(detectedOnline, detectedReason, TimeUtil.now(),
                    c.getModel() == null ? "" : c.getModel(), c.getBaseUrl() == null ? "" : c.getBaseUrl());
        }
        return detect(true);
    }

    public synchronized Detection detect(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - detectedAt < detectTtlMs) return detect();

        ModelConfig c = raw();
        boolean online;
        String reason;
        if (!Boolean.TRUE.equals(c.getEnabled())) {
            online = false;
            reason = "模型配置未启用";
        } else if (c.getBaseUrl() == null || c.getBaseUrl().isBlank() || c.getModel() == null || c.getModel().isBlank()) {
            online = false;
            reason = "模型配置不完整（缺少请求地址或模型名称）";
        } else if (decryptKey(c).isBlank()) {
            online = false;
            reason = "未配置模型密钥";
        } else {
            String probe = probeEndpoint(c.getBaseUrl());
            online = probe == null;
            reason = online ? "模型端点可达" : probe;
        }
        detectedAt = now;
        detectedOnline = online;
        detectedReason = reason;
        return new Detection(online, reason, TimeUtil.now(),
                c.getModel() == null ? "" : c.getModel(), c.getBaseUrl() == null ? "" : c.getBaseUrl());
    }

    /** 端点连通性探测：能建立连接即视为联网（任何 HTTP 状态都算可达）。返回 null 表示可达，否则返回原因。 */
    private String probeEndpoint(String baseUrl) {
        try {
            HttpClient http = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(5))
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .build();
            HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl))
                    .timeout(Duration.ofSeconds(6))
                    .GET()
                    .build();
            http.send(req, HttpResponse.BodyHandlers.discarding());
            return null;
        } catch (Exception e) {
            // add by ydlixd 20261222 修复 SEC-19（R-01a）：底层异常消息仅落日志，
            // 对外只回分类原因码，避免把本地路径 / 内部类名 / 网关地址回显到前端。
            log.warn("模型端点连通性探测失败 url={}：{}", baseUrl, e.getMessage(), e);
            return "无法连接模型端点：" + probeReasonCode(e);
        }
    }

    /**
     * 把底层网络异常归类为对外安全的短文案（add by ydlixd 20261222 修复 SEC-19）。
     *
     * <p>不返回 {@code e.getMessage()}：JDK 的异常文案可能带出本机绝对路径、内部类名、
     * 上游网关地址等实现细节。这里的分类码足够管理员定位问题类型，精确原因查服务日志。
     */
    private static String probeReasonCode(Exception e) {
        if (e instanceof java.net.UnknownHostException
                || e instanceof java.nio.channels.UnresolvedAddressException) {
            return "无法解析主机名（请检查请求地址）";
        }
        if (e instanceof java.net.SocketTimeoutException
                || e instanceof java.net.http.HttpTimeoutException) {
            return "请求超时（请检查网络与网关响应时间）";
        }
        if (e instanceof java.net.ConnectException) {
            return "连接被拒绝（请检查地址与端口）";
        }
        if (e instanceof javax.net.ssl.SSLException) {
            return "TLS 握手失败（请检查证书与协议）";
        }
        if (e instanceof IllegalArgumentException) {
            return "请求地址格式不合法";
        }
        return "网络或服务端异常（原因码：" + e.getClass().getSimpleName() + "）";
    }

    /** 对接端点路径：基地址 + 协议默认路径，也允许直接填写完整路径。 */
    public String endpoint(ModelConfig c) {
        String base = c.getBaseUrl() == null ? "" : c.getBaseUrl().trim();
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        if (base.endsWith("/v1/messages") || base.endsWith("/v1/chat/completions")) return base;
        return base + ("openai".equals(c.getProtocol()) ? "/v1/chat/completions" : "/v1/messages");
    }

    /**
     * 测试连接：直接使用表单当前值（含尚未保存的地址/模型/密钥），不修改已保存配置。
     * 表单里没填密钥时，复用已保存的密钥（仅本次调用，不落库）。
     */
    public Map<String, Object> test(Map<String, Object> body) {
        ModelConfig saved = raw();
        ModelConfig c = new ModelConfig();
        String url = str(body == null ? null : body.get("baseUrl")).trim();
        String model = str(body == null ? null : body.get("model")).trim();
        String protocol = str(body == null ? null : body.get("protocol")).trim().toLowerCase();
        String key = str(body == null ? null : body.get("apiKey")).trim();

        c.setBaseUrl(url.isEmpty() ? saved.getBaseUrl() : url);
        c.setModel(model.isEmpty() ? saved.getModel() : model);
        c.setProtocol("openai".equals(protocol) ? "openai"
                : (protocol.isEmpty() ? (saved.getProtocol() == null ? "anthropic" : saved.getProtocol()) : "anthropic"));
        if (key.isEmpty()) key = decryptKey(saved);

        Map<String, Object> out = new LinkedHashMap<>();
        long t0 = System.currentTimeMillis();
        if (c.getBaseUrl() == null || c.getBaseUrl().isBlank()) {
            out.put("ok", false);
            out.put("elapsedMs", 0);
            out.put("message", "连接失败：请先填写请求地址");
            return out;
        }
        if (c.getModel() == null || c.getModel().isBlank()) {
            out.put("ok", false);
            out.put("elapsedMs", 0);
            out.put("message", "连接失败：请先填写模型名称");
            return out;
        }
        if (key == null || key.isBlank()) {
            out.put("ok", false);
            out.put("elapsedMs", 0);
            out.put("message", "连接失败：请先填写密钥");
            return out;
        }
        try {
            String reply = chatWithKey(c, key, "你是连通性测试助手。", "只回复两个字：可用", 32,
                    null, ModelLogService.actTest);
            out.put("ok", true);
            out.put("elapsedMs", System.currentTimeMillis() - t0);
            out.put("message", "连接成功，模型已返回：" + (reply.length() > 60 ? reply.substring(0, 60) : reply));
            out.put("model", c.getModel());
        } catch (Exception e) {
            out.put("ok", false);
            out.put("elapsedMs", System.currentTimeMillis() - t0);
            // add by ydlixd 20261222 修复 SEC-19（R-01b）：连接失败原因只回分类码，
            // 底层异常（含路径 / 内部类名）仅落服务端日志。
            log.warn("模型连接测试失败 model={}：{}", c.getModel(), e.getMessage(), e);
            out.put("message", "连接失败：" + probeReasonCode(e));
        }
        return out;
    }

    // ------------------------------------------------------------------
    // 模型调用
    // ------------------------------------------------------------------

    /** 调用大模型（anthropic / openai 两种协议），返回纯文本内容。 */
    public String chat(ModelConfig c, String system, String user, int maxTokens) {
        return chatWithKey(c, decryptKey(c), system, user, maxTokens, null, ModelLogService.actTest);
    }

    /**
     * 指定密钥调用：供「测试连接」或扫描复核使用。
     *
     * @param taskId 关联任务号（测试连接为 null），用于模型日志追溯
     * @param action 场景（REVIEW / TEST）
     */
    // add by ydlixd 20261210 SEC-16：限制大模型并发调用数，避免把客户网关打满或触发限流
    @Value("${cpcm.model.max-concurrent:2}")
    private int maxConcurrentCalls;
    private volatile java.util.concurrent.Semaphore modelPermits;

    private java.util.concurrent.Semaphore modelPermits() {
        java.util.concurrent.Semaphore s = modelPermits;
        if (s == null) {
            synchronized (this) {
                if (modelPermits == null) {
                    modelPermits = new java.util.concurrent.Semaphore(Math.max(1, maxConcurrentCalls));
                }
                s = modelPermits;
            }
        }
        return s;
    }

    public String chatWithKey(ModelConfig c, String key, String system, String user, int maxTokens,
                              String taskId, String action) {
        if (key == null || key.isBlank()) throw new IllegalStateException("未配置模型密钥，请先在「模型配置」中填写并保存");
        // SEC-16：限制并发模型调用；等待超过 2 分钟直接失败，避免任务无限挂起
        java.util.concurrent.Semaphore sem = modelPermits();
        boolean acquired;
        try {
            acquired = sem.tryAcquire(120, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("等待模型调用配额被中断");
        }
        if (!acquired) throw new IllegalStateException("模型调用排队超时（并发上限 " + Math.max(1, maxConcurrentCalls) + "）");
        long t0 = System.currentTimeMillis();
        String reply = null;
        String err = null;
        boolean ok = false;
        try {
            boolean openai = "openai".equals(c.getProtocol());
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", c.getModel());
            body.put("max_tokens", maxTokens);
            if (openai) {
                body.put("messages", java.util.List.of(
                        Map.of("role", "system", "content", system),
                        Map.of("role", "user", "content", user)));
            } else {
                body.put("system", system);
                body.put("messages", java.util.List.of(Map.of("role", "user", "content", user)));
                // add by ydlixd 20261209：推理型模型默认会把 token 全花在 thinking 上导致没有正文输出，
                // 审计场景不需要展示思考过程，这里请求关闭（端点不支持时下面会去掉该参数重试）。
                body.put("thinking", Map.of("type", "disabled"));
            }
            String respBody;
            try {
                respBody = sendOnce(c, key, openai, body);
            } catch (IllegalStateException e) {
                String msg = String.valueOf(e.getMessage());
                if (!openai && msg.contains("thinking")) {
                    body.remove("thinking");
                    respBody = sendOnce(c, key, openai, body);
                } else {
                    throw e;
                }
            }
            reply = extractText(respBody, openai);
            ok = true;
            return reply;
        } catch (BizException e) {
            err = e.getMessage();
            throw e;
        } catch (Exception e) {
            err = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            throw new IllegalStateException(err);
        } finally {
            // add by ydlixd 20261209：每次调用都写一条模型日志（请求/响应仅保留截断摘要，密钥不落库）
            String promptForLog = "【System】" + system + "\n【User】" + user;
            modelLogService.record(taskId, action, c.getModel(),
                    System.currentTimeMillis() - t0, ok, promptForLog, reply, err);
            try {
                sem.release();
            } catch (Exception ex) {
                // add by ydlixd 20261208 修复 EXC-01：信号量释放失败曾被静默吞掉。
                // 注意：这里必须 catch 所有异常——finally 里再抛异常会覆盖模型调用的真实结果；
                // 失败只可能让并发配额少还一个，因此记录 WARN 后继续（不改变调用方拿到的返回值）。
                log.warn("模型调用并发信号量释放失败（可能少还一个并发配额）：{}", ex.getMessage());
            }
        }
    }

    /** 单次 HTTP 调用；非 2xx 抛出带响应片段的异常。 */
    private String sendOnce(ModelConfig c, String key, boolean openai, Map<String, Object> body) throws Exception {
        String payload = json.writeValueAsString(body);
        HttpClient http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        HttpRequest.Builder rb = HttpRequest.newBuilder(URI.create(endpoint(c)))
                .timeout(Duration.ofSeconds(Math.max(10, timeoutSeconds)))
                .header("content-type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8));
        if (openai) rb.header("Authorization", "Bearer " + key);
        else {
            rb.header("x-api-key", key);
            rb.header("anthropic-version", "2023-06-01");
        }
        HttpResponse<String> resp = http.send(rb.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        // add by ydlixd 20261210 SEC-05：禁止跟随重定向，防止 API Key 被转发到攻击者地址
        if (resp.statusCode() >= 300 && resp.statusCode() < 400) {
            throw new IllegalStateException("模型端点返回重定向（" + resp.statusCode()
                    + "），为防止密钥被转发已阻止，请填写最终地址");
        }
        if (resp.statusCode() < 200 || resp.statusCode() >= 300) {
            String bodyText = resp.body() == null ? "" : resp.body();
            throw new IllegalStateException("HTTP " + resp.statusCode() + "："
                    + (bodyText.length() > 240 ? bodyText.substring(0, 240) : bodyText));
        }
        return resp.body();
    }

    /** 从两种协议的响应里取文本内容。 */
    public String extractText(String respBody, boolean openai) throws Exception {
        JsonNode root = json.readTree(respBody == null ? "{}" : respBody);
        StringBuilder sb = new StringBuilder();
        if (openai) {
            JsonNode choices = root.path("choices");
            if (choices.isArray()) {
                for (JsonNode ch : choices) {
                    String text = ch.path("message").path("content").asText("");
                    if (!text.isBlank()) sb.append(text);
                }
            }
        } else {
            JsonNode content = root.path("content");
            if (content.isArray()) {
                for (JsonNode part : content) {
                    if ("text".equals(part.path("type").asText())) {
                        String text = part.path("text").asText("");
                        if (!text.isBlank()) sb.append(text);
                    }
                }
            }
        }
        if (sb.length() == 0) {
            String stop = root.path("stop_reason").asText("");
            String hint = "max_tokens".equals(stop) ? "（输出被 max_tokens 截断，可调大 CPCM_MODEL_MAX_TOKENS）" : "";
            throw new IllegalStateException("模型未返回文本内容" + hint);
        }
        return sb.toString();
    }

    private void invalidateDetection() {
        detectedAt = 0L;
    }

    private static String maskKey(String key) {
        if (key == null || key.isBlank()) return "";
        if (key.length() <= 8) return "****";
        return key.substring(0, 4) + "****" + key.substring(key.length() - 4);
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }
    private static String cut(String v, int n) { return v.length() <= n ? v : v.substring(0, n); }
}
