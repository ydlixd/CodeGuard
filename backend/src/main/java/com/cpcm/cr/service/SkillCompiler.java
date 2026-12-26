package com.cpcm.cr.service;

import com.cpcm.cr.entity.SkillRule;
import com.cpcm.cr.util.RegexSafety;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 技能定义编译（add by ydlixd 20261211）。
 *
 * <p><b>原问题</b>：{@code ScanService} 里除了扫描编排，还塞着「技能 JSON → 编译产物」的
 * 解析逻辑（字段兜底、扩展名转义、正则安全编译、明细规则启停、RE2 兼容性告警），
 * 与分批扫描、问题落库、报告生成混在一个 2600 行的类里。改技能字段口径要通读整条扫描链路。
 *
 * <p><b>新行为</b>：编译逻辑独立成类，扫描主流程只拿编译产物做匹配。语义与原先完全一致：
 * <ul>
 *   <li>每个技能<b>只编译一次</b>（分批装载后同一技能会被调用多次，编译不应随批次重复）；</li>
 *   <li>所有正则（path_pattern / 规则 / all_of / none_of）统一走 {@link RegexSafety#compileSafe}，
 *       疑似灾难性回溯或非法正则一律不生效并记 WARN；</li>
 *   <li>扩展名按字面量转义（{@code Pattern.quote}），避免技能定义里的元字符被当正则执行。</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SkillCompiler {

    /** 技能包规则的默认作用范围：源码类扩展名（刻意不含 .json/.md，避免把规则库与文档当成代码扫）。 */
    static final Set<String> PACK_DEFAULT_EXT = Set.of(
            ".java", ".xml", ".properties", ".yml", ".yaml", ".sql", ".js", ".jsx", ".ts", ".tsx", ".vue",
            ".html", ".css", ".scss", ".less", ".py", ".go", ".php", ".cs", ".c", ".cpp", ".h", ".rb", ".sh");

    /** 结构性规则类型：不逐文件匹配，只跑一次。 */
    public static final Set<String> STRUCTURAL_KINDS = Set.of("missing_dir", "missing_file", "git_commit");

    private final SkillService skillService;
    private final RegexSafety regexSafety;

    /** 扫描日志回调（编译期的规则安全告警需要写进任务日志，便于界面排查）。 */
    @FunctionalInterface
    public interface LogSink {
        void log(String taskId, String level, String stage, String message);
    }

    /** 单个技能的编译产物（每个技能只编译一次，不随批次重复）。 */
    public static final class SkillCompiled {
        public String sid;
        public String title;
        public String severity;
        public String category;
        public String side;
        public String basis;
        public String remediation;
        public String description;
        public String kind;
        public String pathPattern;
        /** 结构性规则实际使用的正则原文（path_pattern 为空时回退到首条规则）。 */
        public String structuralSource;
        public int threshold;
        /**
         * 技能定义里的 {@code max_files}：本技能最多报告多少个「有命中的文件」。
         * 0 / 缺省表示不限制；扫描的文件范围不受影响（仍是全量），只约束问题清单的规模。
         */
        public int maxFiles;
        public List<Pattern> extensions = new ArrayList<>();
        public Pattern pathRe;
        public List<Pattern> fileRules = new ArrayList<>();
        public List<String> ruleIds = new ArrayList<>();
        public Set<String> disabledRules = new HashSet<>();
        public Pattern[] allOf = new Pattern[0];
        public Pattern[] noneOf = new Pattern[0];
    }

    /** 技能包的编译产物（规则正则、扩展名过滤只算一次）。 */
    public static final class PackCompiled {
        public String sid;
        public String sname;
        public Map<String, Pattern> patterns = new LinkedHashMap<>();
        public Map<String, JsonNode> meta = new LinkedHashMap<>();
        public Map<String, Set<String>> ruleExts = new LinkedHashMap<>();
    }

    /**
     * 编译单个技能。
     *
     * <p>分批装载后同一技能会被调用多次，编译、启停查询、正则安全告警都应只发生一次，
     * 否则日志会被重复刷屏、也白白浪费 CPU。
     */
    public SkillCompiled compile(String taskId, JsonNode skill, LogSink logSink) {
        SkillCompiled c = new SkillCompiled();
        c.sid = skill.path("id").asText();
        c.title = skill.path("name").asText();
        c.severity = skill.path("severity").asText("中");
        c.category = skill.path("category").asText("代码质量");
        c.side = skill.path("side").asText("后端");
        c.basis = skill.path("basis").asText("");
        c.remediation = skill.path("remediation").asText("");
        c.description = skill.path("description").asText("");
        c.kind = skill.path("kind").asText("regex");
        c.pathPattern = skill.path("path_pattern").asText("");
        c.threshold = skill.path("threshold").asInt(0);
        // max_files 之前完全没被读取，技能库里的配置是「死字段」。
        // 负数视为非法配置，按 0（不限制）处理，避免误配置把结果清空。
        c.maxFiles = Math.max(0, skill.path("max_files").asInt(0));
        // 结构性规则：path_pattern 为空时回退到首条规则的 pattern（"." 视为无模式）
        c.structuralSource = c.pathPattern;
        if (c.structuralSource.isBlank()) {
            JsonNode structuralRules = skill.path("rules");
            if (structuralRules.isArray() && !structuralRules.isEmpty()) {
                c.structuralSource = structuralRules.get(0).path("pattern").asText("");
            }
        }

        JsonNode extNode = skill.path("extensions");
        if (extNode.isArray()) {
            for (JsonNode e : extNode) {
                // 扩展名按「字面量」匹配，只做整体转义。
                // 原问题：只转义 "."，扩展名里的 * + ( ) 等元字符仍会被当正则执行，
                // 既可能让过滤失效，也可能放大回溯。Pattern.quote 语义等价于「以该后缀结尾」。
                String ext = e.asText("").trim();
                if (ext.isEmpty()) continue;
                c.extensions.add(Pattern.compile("(?i)" + java.util.regex.Pattern.quote(ext) + "$"));
            }
        }
        if (!c.pathPattern.isBlank()) {
            // path_pattern 同样来自技能定义（外部可投毒），走 RegexSafety.compileSafe；
            // 疑似灾难性回溯或非法正则一律不生效并记 WARN。
            c.pathRe = regexSafety.compileSafe(c.pathPattern, c.sid, "path_pattern").orElse(null);
        }

        List<String> rawRulePatterns = new ArrayList<>();
        JsonNode rules = skill.path("rules");
        if (rules.isArray()) {
            int ruleIndex = 0;
            for (JsonNode r : rules) {
                // 规则编译统一走 RegexSafety，疑似灾难性回溯直接跳过。
                String rulePattern = r.path("pattern").asText();
                Optional<Pattern> compiled = regexSafety.compileSafe(rulePattern, c.sid, "R" + ruleIndex);
                if (compiled.isPresent()) {
                    c.fileRules.add(compiled.get());
                    c.ruleIds.add("R" + ruleIndex);
                    rawRulePatterns.add(rulePattern);
                }
                ruleIndex++;
            }
        }
        // 明细规则启停
        for (SkillRule r : skillService.rules(c.sid)) {
            if (Boolean.FALSE.equals(r.getEnabled())) c.disabledRules.add(r.getRuleId());
        }
        c.allOf = compileArray(skill.path("all_of"));
        c.noneOf = compileArray(skill.path("none_of"));
        // SEC-09：启动扫描时对不兼容 RE2 的规则给出告警（每任务每条技能最多一次）
        if (!rawRulePatterns.isEmpty()) {
            List<String> badRules = regexSafety.screen(rawRulePatterns);
            if (!badRules.isEmpty() && logSink != null) {
                logSink.log(taskId, "WARN", "规则安全", "技能 " + c.sid + " 有 " + badRules.size()
                        + " 条规则含环视/反向引用（RE2 不支持，已加时间预算兜底，建议改写）");
            }
        }
        return c;
    }

    /**
     * 编译技能包：规则正则、扩展名过滤、启停状态只算一次。
     *
     * <p>技能包规则来自外部 ZIP，属于可被投毒的输入，编译前统一做 ReDoS 静态判定。
     */
    public PackCompiled compilePack(JsonNode skill) {
        PackCompiled c = new PackCompiled();
        c.sid = skill.path("id").asText();
        c.sname = skill.path("name").asText();
        Set<String> disabled = new HashSet<>();
        for (SkillRule r : skillService.rules(c.sid)) {
            if (Boolean.FALSE.equals(r.getEnabled())) disabled.add(r.getRuleId());
        }
        for (JsonNode r : skill.path("rules")) {
            String rid = r.path("label").asText("");
            String pattern = r.path("pattern").asText("");
            if (rid.isBlank() || pattern.isBlank() || disabled.contains(rid)) continue;
            Optional<Pattern> compiled = regexSafety.compileSafe(pattern, c.sid, rid);
            if (compiled.isEmpty()) continue;
            c.patterns.put(rid, compiled.get());
            c.meta.put(rid, r);
            Set<String> exts = new HashSet<>();
            JsonNode extNode = r.path("extensions");
            if (extNode.isArray()) {
                for (JsonNode x : extNode) {
                    String extText = x.asText("").trim().toLowerCase(Locale.ROOT);
                    if (extText.isEmpty()) continue;
                    exts.add(extText.startsWith(".") ? extText : "." + extText);
                }
            }
            c.ruleExts.put(rid, exts.isEmpty() ? PACK_DEFAULT_EXT : exts);
        }
        return c;
    }

    /** 组合条件（all_of / none_of）同样走安全编译，危险正则会被拒绝并记 WARN。 */
    private Pattern[] compileArray(JsonNode arr) {
        List<Pattern> out = new ArrayList<>();
        if (arr != null && arr.isArray()) {
            for (JsonNode a : arr) {
                regexSafety.compileSafe(a.asText(), "all_of/none_of", "-").ifPresent(out::add);
            }
        }
        return out.toArray(new Pattern[0]);
    }
}
