package com.cpcm.cr.service;

import com.cpcm.cr.entity.Finding;
import com.cpcm.cr.entity.ModelConfig;
import com.cpcm.cr.entity.ScanTask;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 联网模式下的大模型复核（add by ydlixd 20261209）。
 *
 * <p>扫描顺序：<b>先执行技能管理里的本地规则扫描</b>，再把命中结果中<b>中危及以上</b>的问题
 * 连同代码上下文交给大模型逐条复核，判断是否真实存在（确认 / 疑似误报），并把复核结论与
 * 修复建议写回原问题。这样既保证基础覆盖由本地规则决定，又用大模型降低误报、补充修复建议，
 * 且不会因为模型输出不稳定而改变问题总数。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiAuditService {

    private final ModelConfigService modelConfigService;
    private final ObjectMapper json = new ObjectMapper();

    /** 单次最多复核多少条中危及以上问题（默认不设上限，确保与首次扫描数量一致）。 */
    @Value("${cpcm.model.review-max:3000}")
    private int reviewMax;
    /** 每次请求模型复核的条数（分批，避免单次 prompt 过长导致漏审）。 */
    @Value("${cpcm.model.review-batch:25}")
    private int reviewBatch;
    @Value("${cpcm.model.max-chars:12000}")
    private int maxChars;
    @Value("${cpcm.model.max-tokens:8000}")
    private int maxTokens;

    public record Reviewed(Finding finding, String description, String remediation,
                           String verdict, String reason) { }

    public record Result(List<Reviewed> updates, int reviewed, int confirmed, int falsePositive, String model) { }

    /** 复核中危及以上问题，返回需要回写的问题文本。 */
    public Result review(ScanTask task, Path root, Map<File, String> contents, List<Finding> findings) throws Exception {
        return review(task, root, contents, findings, (done, total) -> { });
    }

    /** 带进度回调的复核：每批完成后回调 (已处理条数, 总条数)，供界面展示实时进度。 */
    public Result review(ScanTask task, Path root, Map<File, String> contents, List<Finding> findings,
                         java.util.function.BiConsumer<Integer, Integer> onProgress) throws Exception {
        ModelConfig c = modelConfigService.raw();
        if (!Boolean.TRUE.equals(c.getEnabled())) throw new IllegalStateException("模型配置未启用");

        List<Finding> candidates = new ArrayList<>();
        for (Finding f : findings) {
            if (f == null || "AI-AUDIT".equals(f.getSkillId())) continue;
            String sev = f.getSeverity() == null ? "" : f.getSeverity();
            if (!"高".equals(sev) && !"中".equals(sev)) continue;
            candidates.add(f);
            if (candidates.size() >= Math.max(1, reviewMax)) break;
        }
        if (candidates.isEmpty()) return new Result(List.of(), 0, 0, 0, c.getModel());

        Map<String, String> byRel = indexContents(root, contents);
        List<Reviewed> updates = new ArrayList<>();
        int confirmed = 0, falsePositive = 0;
        String system = "你是资深代码安全审计专家，负责复核静态扫描结果是否真实存在（排除误报）。"
                + "只输出 JSON 数组，不要输出解释文字或 Markdown 代码块。";
        int batch = Math.max(1, reviewBatch);
        for (int from = 0; from < candidates.size(); from += batch) {
            int to = Math.min(candidates.size(), from + batch);
            List<Finding> chunk = candidates.subList(from, to);
            String prompt = buildPrompt(task, chunk, byRel);
            String reply = modelConfigService.chatWithKey(c, modelConfigService.decryptKey(c), system, prompt,
                    maxTokens, task.getId(), ModelLogService.actReview);
            Map<Integer, JsonNode> verdicts = parseVerdicts(reply);
            // add by ydlixd 20261210：模型偶尔漏条会导致「复审数量与首次扫描对不上」，
            // 缺条时补一次明确要求逐条输出的重试，仍缺的才放弃，保证复核覆盖与中危及以上数量一致。
            if (verdicts.size() < chunk.size()) {
                String retryPrompt = prompt + "\n\n注意：上面共 " + chunk.size() + " 条问题，必须每条都输出一个对象，"
                        + "index 从 1 到 " + chunk.size() + "，不得遗漏。";
                try {
                    String reply2 = modelConfigService.chatWithKey(c, modelConfigService.decryptKey(c), system,
                            retryPrompt, maxTokens, task.getId(), ModelLogService.actReview);
                    Map<Integer, JsonNode> second = parseVerdicts(reply2);
                    for (int i = 1; i <= chunk.size(); i++) {
                        if (!verdicts.containsKey(i) && second.containsKey(i)) verdicts.put(i, second.get(i));
                    }
                } catch (Exception e) {
                    log.warn("复审补漏重试失败：{}", e.getMessage());
                }
            }
            for (int i = 0; i < chunk.size(); i++) {
                Finding f = chunk.get(i);
                JsonNode v = verdicts.get(i + 1);
                if (v == null) continue;
                boolean confirm = !"false_positive".equalsIgnoreCase(v.path("verdict").asText(""));
                String reason = cut(v.path("reason").asText(""), 600);
                String fix = cut(v.path("remediation").asText(""), 800);
                String sev = normalizeSeverity(v.path("severity").asText(""));
                if (confirm) confirmed++; else falsePositive++;

                StringBuilder note = new StringBuilder();
                note.append("\n\n【大模型复核】").append(confirm ? "确认存在" : "疑似误报");
                if (!reason.isBlank()) note.append("：").append(reason);
                if (confirm && !sev.isBlank() && !sev.equals(f.getSeverity())) {
                    note.append("（模型建议级别：").append(sev).append("）");
                }
                String desc = cut(nullToEmpty(f.getDescription()) + note, 3900);
                String remediation = fix.isBlank() ? f.getRemediation() : cut(fix, 3900);
                updates.add(new Reviewed(f, desc, remediation,
                        confirm ? "CONFIRMED" : "FALSE_POSITIVE", cut(reason, 1000)));
                log.debug("大模型复核 finding={} verdict={}", f.getId(), confirm ? "confirm" : "false_positive");
            }
            if (onProgress != null) onProgress.accept(to, candidates.size());
        }
        int reviewed = updates.size();
        log.info("大模型复核完成：送审 {} 条，确认 {} 条，疑似误报 {} 条", reviewed, confirmed, falsePositive);
        return new Result(updates, reviewed, confirmed, falsePositive, c.getModel());
    }

    private Map<String, String> indexContents(Path root, Map<File, String> contents) {
        Map<String, String> map = new LinkedHashMap<>();
        if (contents == null) return map;
        for (Map.Entry<File, String> e : contents.entrySet()) {
            try {
                map.put(normalize(root.relativize(e.getKey().toPath()).toString()), e.getValue());
            } catch (Exception ignore) {
                map.put(normalize(e.getKey().getName()), e.getValue());
            }
        }
        return map;
    }

    private String buildPrompt(ScanTask task, List<Finding> candidates, Map<String, String> byRel) {
        StringBuilder sb = new StringBuilder();
        sb.append("项目：").append(task.getProjectName() == null ? "代码审计" : task.getProjectName()).append("\n");
        sb.append("下面是用本地规则扫描出的「中危及以上」问题，请逐条复核，判断是否真实存在问题：\n");
        sb.append("1) verdict 取 \"confirm\"（确实存在）或 \"false_positive\"（疑似误报）；\n");
        sb.append("2) 给出简要判断理由与可执行修复建议；\n");
        sb.append("3) 如认为级别需要调整，在 severity 填 高/中/低，否则留空。\n\n");
        sb.append("严格按 JSON 数组输出，index 与输入编号对应：\n");
        sb.append("[{\"index\":1,\"verdict\":\"confirm\",\"severity\":\"\",\"reason\":\"...\",\"remediation\":\"...\"}]\n\n");
        int used = 0;
        for (int i = 0; i < candidates.size() && used < maxChars; i++) {
            Finding f = candidates.get(i);
            String rel = f.getFilePath() == null ? "" : f.getFilePath();
            sb.append("#").append(i + 1).append(" 规则：").append(f.getRuleId() == null ? "" : f.getRuleId())
                    .append("　级别：").append(f.getSeverity())
                    .append("　位置：").append(rel);
            if (f.getLineNo() != null && f.getLineNo() > 0) sb.append(":").append(f.getLineNo());
            sb.append("\n标题：").append(f.getTitle() == null ? "" : f.getTitle()).append("\n");
            if (f.getDescription() != null && !f.getDescription().isBlank()) {
                sb.append("说明：").append(cut(f.getDescription(), 300)).append("\n");
            }
            String ctx = context(byRel.get(normalize(rel)), f.getLineNo());
            if (!ctx.isBlank()) {
                sb.append("代码上下文：\n").append(ctx).append("\n");
            }
            sb.append("\n");
            used += 400 + Math.min(ctx.length(), 700);
        }
        return sb.toString();
    }

    /** 取问题行前后各 8 行做上下文，帮助模型判断是否误报。 */
    private String context(String content, Integer lineNo) {
        if (content == null || content.isBlank()) return "";
        String[] lines = content.split("\\R", -1);
        int line = lineNo == null ? 0 : lineNo;
        int from = Math.max(0, line - 9);
        int to = Math.min(lines.length, line + 8);
        if (line <= 0) { from = 0; to = Math.min(lines.length, 24); }
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < to; i++) {
            sb.append(i + 1).append(": ").append(lines[i]).append("\n");
            if (sb.length() > 900) break;
        }
        return sb.toString();
    }

    private Map<Integer, JsonNode> parseVerdicts(String reply) {
        Map<Integer, JsonNode> out = new LinkedHashMap<>();
        String text = reply == null ? "" : reply.trim();
        int start = text.indexOf('[');
        int end = text.lastIndexOf(']');
        if (start < 0 || end <= start) {
            log.warn("大模型复核返回内容不是 JSON 数组：{}", cut(text, 200));
            return out;
        }
        try {
            JsonNode arr = json.readTree(text.substring(start, end + 1));
            if (!arr.isArray()) return out;
            for (JsonNode n : arr) {
                int idx = n.path("index").asInt(0);
                if (idx > 0) out.put(idx, n);
            }
        } catch (Exception e) {
            log.warn("解析大模型复核 JSON 失败：{}", e.getMessage());
        }
        return out;
    }

    private static String normalizeSeverity(String s) {
        // add by ydlixd 20261210 命名规范：原名 v 改为 severityText（YY-NAME-02）
        String severityText = s == null ? "" : s.trim();
        if (severityText.contains("高")) return "高";
        if (severityText.contains("中")) return "中";
        if (severityText.contains("低")) return "低";
        return "";
    }

    private static String normalize(String path) {
        return path == null ? "" : path.replace('\\', '/').toLowerCase(Locale.ROOT);
    }

    private static String nullToEmpty(String s) { return s == null ? "" : s; }

    private static String cut(String v, int n) {
        if (v == null) return "";
        return v.length() <= n ? v : v.substring(0, n);
    }
}
