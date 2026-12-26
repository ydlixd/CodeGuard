package com.cpcm.cr.service;

import com.cpcm.cr.config.AppPaths;
import com.cpcm.cr.entity.Skill;
import com.cpcm.cr.entity.SkillRule;
import com.cpcm.cr.mapper.SkillMapper;
import com.cpcm.cr.util.RegexSafety;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 技能管理：
 * - 首次启动加载内置 45 项技能；
 * - 默认加载部署包 skills/ 目录下的技能（含多个候选目录，兼容 jar 内启动/项目根启动）；
 * - 支持标准 Skill 包 ZIP：SKILL.md 元信息 + scripts/*.py 规则 + references/*.json 分类规则目录；
 * - 一级展示技能名，查看可展开明细规则；技能与明细分别启停，刷新保留启停状态。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SkillService {

    private final SkillMapper skillMapper;
    private final com.cpcm.cr.mapper.ScanMapper settingMapper;
    private final AppPaths paths;
    /** 规则正则安全判定（add by ydlixd 20261211）：入库时提示疑似灾难性回溯的规则。 */
    private final RegexSafety regexSafety;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /** 内置技能文件版本指纹的配置键：文件变化时自动重建内置技能与明细规则。 */
    // add by ydlixd 20261210 命名规范：原名 BUILTIN_HASH_KEY 改为 builtinHashKey（YY-NAME-02）
    private static final String builtinHashKey = "skills.builtin.hash";

    @PostConstruct
    public void init() {
        loadBuiltin();
        pruneBuiltinOrphans(builtinIds());
        pruneLegacyIndustries();
        loadSkillDirectory();
    }

    /**
     * 加载内置技能与每条明细规则。
     *
     * <p>升级修复：以前只要库里已有技能就直接返回，导致内置规则修正（例如把会造成
     * 灾难性回溯的正则换掉）无法在存量部署上生效。现在用内置 JSON 的 SHA-256 作为版本
     * 指纹，指纹变化时才重建内置技能——重建时保留用户对技能与明细规则的启停设置。
     */
    private void loadBuiltin() {
        String hash = builtinHash();
        String storedHash = settingMapper.getSetting(builtinHashKey);
        boolean seeded = skillMapper.skillCount() > 0;
        if (seeded && hash != null && hash.equals(storedHash)) return;
        try (InputStream in = new ClassPathResource("builtin-skills.json").getInputStream()) {
            JsonNode arr = objectMapper.readTree(in);
            Set<String> jsonIds = new HashSet<>();
            int order = 0;
            for (JsonNode node : arr) {
                String skillId = node.path("id").asText();
                if (!skillId.isBlank()) jsonIds.add(skillId);
                Skill existing = skillId.isBlank() ? null : skillMapper.getSkill(skillId);
                Skill s = new Skill();
                s.setId(skillId);
                s.setName(node.path("name").asText());
                s.setCategory(node.path("category").asText("代码质量"));
                s.setIndustry(node.path("industry").asText("通用"));
                s.setSeverity(node.path("severity").asText("中"));
                s.setSide(node.path("side").asText("后端"));
                s.setDescription(node.path("description").asText(""));
                s.setBasis(node.path("basis").asText(""));
                s.setRemediation(node.path("remediation").asText(""));
                s.setSkillPack(false);
                s.setPackDir("");
                s.setScript("");
                s.setSource("builtin");
                s.setSortOrder(order++);
                if (seeded && existing != null && existing.getEnabled() != null) {
                    s.setEnabled(existing.getEnabled());   // 保留用户启停设置
                } else if (node.path("enabled").isBoolean()) {
                    s.setEnabled(node.path("enabled").asBoolean());
                } else {
                    s.setEnabled(true);
                }
                List<String[]> rules = new ArrayList<>();
                // add by ydlixd 20261210 命名规范：原名 i 改为 ruleIndex（YY-NAME-02）
                int ruleIndex = 0;
                JsonNode rs = node.path("rules");
                if (rs.isArray()) for (JsonNode r : rs) {
                    rules.add(new String[]{"R" + ruleIndex, r.path("label").asText("规则" + ruleIndex), s.getCategory(),
                            s.getSeverity(), r.path("pattern").asText(""), s.getBasis(), s.getRemediation()});
                    ruleIndex++;
                }
                for (String key : new String[]{"all_of", "none_of"}) {
                    JsonNode cond = node.path(key);
                    if (cond.isArray()) for (JsonNode c : cond) {
                        // add by ydlixd 20261208：all_of/none_of 是「与规则同现」的附加条件，
                        // 若其正则已在 rules 里出现，就不再生成一条重复的明细规则（避免同一正则出两行）。
                        String cp = c.asText("").trim();
                        boolean dup = false;
                        for (String[] r0 : rules) {
                            if (r0.length > 4 && cp.equals(String.valueOf(r0[4]).trim())) { dup = true; break; }
                        }
                        if (dup) continue;
                        rules.add(new String[]{key.toUpperCase() + "-" + ruleIndex,
                                key.equals("all_of") ? "必须包含" : "不得包含", s.getCategory(),
                                s.getSeverity(), c.asText(""), s.getBasis(), s.getRemediation()});
                        ruleIndex++;
                    }
                }
                saveRules(s.getId(), rules, seeded);
                s.setRuleCount(rules.size());
                skillMapper.saveSkill(s);
            }
            pruneBuiltinOrphans(jsonIds);
            if (hash != null) settingMapper.saveSetting(builtinHashKey, hash);
            log.info("已加载内置技能 {}（{}）", order, seeded ? "规则已按内置定义更新" : "首次初始化");
        } catch (Exception e) {
            log.error("加载内置技能失败", e);
        }
    }



    /**
     * 删除已下线的行业分类及其数据。
     * add by ydlixd 20261208：需求要求移除「报表平台」分类，这里在启动时把该分类下的技能与明细规则一并清理，
     * 保证库里不留孤儿数据（当前无数据时为空操作）。
     */
    private void pruneLegacyIndustries() {
        java.util.Set<String> removed = java.util.Set.of("报表平台");
        for (Skill ex : skillMapper.listSkills()) {
            String ind = ex.getIndustry();
            if (ind == null || !removed.contains(ind)) continue;
            try {
                skillMapper.deleteRules(ex.getId());
                skillMapper.deleteSkill(ex.getId());
                log.info("已删除行业「{}」下的技能 {}（{}）", ind, ex.getId(), ex.getName());
            } catch (Exception e) {
                log.warn("删除行业技能 {} 失败：{}", ex.getId(), e.getMessage());
            }
        }
    }

    /** 读取内置定义中的技能 ID 集合（用于清理库中已下线的技能）。 */
    private Set<String> builtinIds() {
        Set<String> ids = new HashSet<>();
        try (InputStream in = new ClassPathResource("builtin-skills.json").getInputStream()) {
            for (JsonNode n : objectMapper.readTree(in)) {
                String id = n.path("id").asText("");
                if (!id.isBlank()) ids.add(id);
            }
        } catch (Exception e) {
            log.debug("读取内置技能定义失败：{}", e.getMessage());
        }
        return ids;
    }

    /**
     * 下线「内置定义中已不存在」的内置技能（技能包等其它来源不受影响）。
     * 用于按二次审计结论移除高误报规则时，保证库里不残留。
     */
    private void pruneBuiltinOrphans(Set<String> jsonIds) {
        if (jsonIds == null || jsonIds.isEmpty()) return;
        for (Skill ex : skillMapper.listSkills()) {
            if (!"builtin".equals(ex.getSource()) || jsonIds.contains(ex.getId())) continue;
            try {
                skillMapper.deleteRules(ex.getId());
                skillMapper.deleteSkill(ex.getId());
                log.info("已下线内置技能 {}（内置定义中已移除）", ex.getId());
            } catch (Exception e) {
                log.warn("下线内置技能 {} 失败：{}", ex.getId(), e.getMessage());
            }
        }
    }

    /** 内置技能定义文件的 SHA-256（文件缺失时返回 null，表示不做版本比对）。 */
    private String builtinHash() {
        try (InputStream in = new ClassPathResource("builtin-skills.json").getInputStream()) {
            byte[] b = in.readAllBytes();
            StringBuilder sb = new StringBuilder();
            for (byte x : java.security.MessageDigest.getInstance("SHA-256").digest(b)) {
                sb.append(String.format("%02x", x));
            }
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    /** 扫描所有候选 skills 目录，加载技能包（JSON 与 ZIP），同名文件只加载一次 */
    public void loadSkillDirectory() {
        Set<String> seen = new HashSet<>();
        int loaded = 0;
        for (File dir : paths.skillsDirs()) {
            if (!dir.isDirectory()) continue;
            File[] files = dir.listFiles();
            if (files == null) continue;
            Arrays.sort(files, Comparator.comparing(File::getName));
            for (File f : files) {
                // add by ydlixd 20261210 命名规范：原名 n 改为 fileName（YY-NAME-02）
                String fileName = f.getName();
                if (fileName.endsWith("-rules.json")) continue;   // 规则明细辅助文件
                String key = fileName.toLowerCase();
                if (seen.add(key)) {
                    try {
                        if (f.isDirectory()) loadSkillFolder(f);
                        else if (fileName.toLowerCase().endsWith(".json")) loadJsonSkill(f, fileName);
                        else if (fileName.toLowerCase().endsWith(".zip")) { loadZipSkill(f); loaded++; }
                    } catch (Exception e) {
                        log.warn("加载技能文件失败：{} - {}", f.getName(), e.getMessage());
                    }
                }
            }
        }
        log.info("技能目录扫描完成：{} 个候选目录，{} 个 ZIP 技能包", paths.skillsDirs().size(), loaded);
    }

    public List<String> skillsDirs() {
        List<String> out = new ArrayList<>();
        for (File d : paths.skillsDirs()) out.add(d.getAbsolutePath());
        return out;
    }

    private void loadSkillFolder(File folder) throws IOException {
        File skillMd = new File(folder, "SKILL.md");
        if (skillMd.isFile()) {
            Map<String, String> front = frontmatter(skillMd);
            String name = front.getOrDefault("name", folder.getName());
            registerPack(safeId(name, folder.getName()), front.getOrDefault("displayName", name),
                    folder.getName(), front, parseRulesFromFolder(folder), folder.getName());
        } else {
            File[] children = folder.listFiles();
            if (children == null) return;
            for (File c : children) {
                if (c.isFile() && c.getName().toLowerCase().endsWith(".json")) loadJsonSkill(c, folder.getName() + "/" + c.getName());
            }
        }
    }

    private void loadJsonSkill(File f, String sourceName) throws IOException {
        JsonNode node = objectMapper.readTree(f);
        if (node.isArray()) {
            // add by ydlixd 20261210 命名规范：原名 i 改为 ruleIndex（YY-NAME-02）
            int ruleIndex = 0;
            for (JsonNode n : node) registerJsonSkill(n, f.getName() + "#" + (ruleIndex++));
        } else {
            registerJsonSkill(node, f.getName());
        }
    }

    private void registerJsonSkill(JsonNode node, String sourceName) {
        String id = node.path("id").asText(sourceName.replaceAll("[^A-Za-z0-9_-]", "_"));
        Skill s = new Skill();
        s.setId(id);
        s.setName(node.path("name").asText(sourceName));
        s.setCategory(node.path("category").asText("代码质量"));
        s.setIndustry(node.path("industry").asText("通用"));
        s.setSeverity(node.path("severity").asText("中"));
        s.setSide(node.path("side").asText("后端"));
        s.setDescription(node.path("description").asText(""));
        s.setBasis(node.path("basis").asText(""));
        s.setRemediation(node.path("remediation").asText(""));
        s.setSkillPack(false);
        s.setSource("file");
        s.setSortOrder(1000);
        Skill ex = skillMapper.getSkill(id);
        s.setEnabled(ex == null || ex.getEnabled());
        skillMapper.saveSkill(s);
        List<String[]> rules = new ArrayList<>();
        // add by ydlixd 20261210 命名规范：原名 i 改为 ruleIndex（YY-NAME-02）
        int ruleIndex = 0;
        JsonNode rs = node.path("rules");
        if (rs.isArray()) for (JsonNode r : rs) {
            rules.add(new String[]{"R" + ruleIndex, r.path("label").asText("规则" + ruleIndex), s.getCategory(),
                    s.getSeverity(), r.path("pattern").asText(""), s.getBasis(), s.getRemediation()});
            ruleIndex++;
        }
        saveRules(id, rules, ex != null);
    }

    /**
     * 加载 ZIP 技能包：
     * 1) 优先读同名 <basename>-rules.json 辅助明细（若存在）；
     * 2) 解析 SKILL.md（含 YAML 折叠块）；
     * 3) 解析 references/*.json 分类目录（如第三方 FMS 的 194 个分类）；
     * 4) 回退解析 scripts/*.py 内的 Rule(...) 规则。
     */
    private void loadZipSkill(File f) throws IOException {
        String base = f.getName().replaceAll("\\.zip$", "");
        try (ZipFile zf = new ZipFile(f)) {
            ZipEntry entry = zf.getEntry("SKILL.md");
            if (entry == null) {
                Enumeration<? extends ZipEntry> en = zf.entries();
                while (en.hasMoreElements()) {
                    ZipEntry e = en.nextElement();
                    if (e.getName().endsWith("SKILL.md")) { entry = e; break; }
                }
            }
            String frontName = base;
            Map<String, String> front = new HashMap<>();
            if (entry != null) {
                String content = read(zf.getInputStream(entry));
                front = frontmatter(content);
                frontName = front.getOrDefault("name", base);
            }
            List<String[]> rules = new ArrayList<>();

            // 1) 同名辅助明细 JSON
            File sidecar = new File(f.getParentFile(), base + "-rules.json");
            if (sidecar.isFile()) {
                try {
                    JsonNode arr = objectMapper.readTree(sidecar);
                    for (JsonNode r : arr) {
                        rules.add(new String[]{r.path("ruleId").asText(), r.path("title").asText(),
                                r.path("category").asText("代码质量"), r.path("severity").asText("中"),
                                r.path("description").asText(""), r.path("basis").asText(""), r.path("remediation").asText("")});
                    }
                } catch (Exception e) { log.warn("解析辅助规则文件失败 {}", sidecar.getName()); }
            }

            // 2) references 下的 JSON 分类目录（第三方 FMS 等）
            if (rules.isEmpty()) {
                Enumeration<? extends ZipEntry> en = zf.entries();
                while (en.hasMoreElements()) {
                    ZipEntry e = en.nextElement();
                    if (e.isDirectory() || !e.getName().toLowerCase().endsWith(".json")) continue;
                    if (!e.getName().contains("references/") && !e.getName().contains("assets/")) continue;
                    try {
                        JsonNode root = objectMapper.readTree(read(zf.getInputStream(e)));
                        rules.addAll(parseCategoryCatalog(root));
                    // add by ydlixd 20261208 原问题：单个 references/assets JSON 解析失败被空 catch 吞掉，技能规则少了几条也无从发现；
                    // 现改为：记 DEBUG 带条目名与原因，其余条目继续解析（行为不变）。
                    } catch (Exception ex) {
                        log.debug("解析技能包 references/assets 下的 JSON 失败，跳过该条目：entry={}, 原因={}", e.getName(), ex.toString());
                    }
                }
            }

            // 3) scripts/*.py 的 Rule(...) 定义
            if (rules.isEmpty()) {
                Enumeration<? extends ZipEntry> en = zf.entries();
                while (en.hasMoreElements()) {
                    ZipEntry e = en.nextElement();
                    if (!e.getName().endsWith(".py") || e.isDirectory()) continue;
                    rules.addAll(parseRuleCatalog(read(zf.getInputStream(e))));
                }
            }

            // 4) 仍无规则时按 SKILL.md 章节生成明细，保证技能包可见
            if (rules.isEmpty() && entry != null) {
                String content = read(zf.getInputStream(entry));
                // add by ydlixd 20261210 命名规范：原名 i 改为 docRuleIndex（YY-NAME-02）
                int docRuleIndex = 0;
                for (String line : content.split("\\R")) {
                    if (line.startsWith("## ")) {
                        rules.add(new String[]{"DOC-" + (++docRuleIndex), line.substring(3).trim(), "审计要点", "中",
                                "按技能包文档逐条审计", "技能包 " + front.getOrDefault("version", ""), "按技能包建议整改"});
                    }
                }
            }
            registerPack(safeId(frontName, base), front.getOrDefault("displayName", frontName),
                    f.getName(), front, rules, base);
        }
    }

    /** 解析分类目录 JSON：支持 {"categories":[{l1,l2,severity,high,mid,low,risk,fix}]} */
    private List<String[]> parseCategoryCatalog(JsonNode root) {
        List<String[]> out = new ArrayList<>();
        JsonNode cats = root.path("categories");
        if (!cats.isArray()) return out;
        // add by ydlixd 20261210 命名规范：原名 i 改为 catIndex（YY-NAME-02）
        int catIndex = 0;
        Set<String> seen = new HashSet<>();
        for (JsonNode n : cats) {
            String l1 = n.path("l1").asText("代码质量");
            String l2 = n.path("l2").asText("");
            if (l2.isBlank()) continue;
            String key = l1 + "|" + l2;
            if (!seen.add(key)) continue;
            catIndex++;
            String sev = n.path("severity").asText("中");
            if (!Set.of("高", "中", "低", "提示").contains(sev)) sev = "中";
            String basis = String.format("%s / %s（高 %d、中 %d、低 %d）", l1, l2,
                    n.path("high").asInt(0), n.path("mid").asInt(0), n.path("low").asInt(0));
            String risk = n.path("risk").asText("");
            String fix = n.path("fix").asText("");
            if (risk.length() > 1800) risk = risk.substring(0, 1800);
            out.add(new String[]{String.format("FMS-%03d", catIndex), l2, l1, sev,
                    risk.isEmpty() ? basis : risk, basis, fix.isEmpty() ? "按分类修复手册整改" : cut(fix, 1800)});
        }
        return out;
    }

    private void registerPack(String id, String name, String sourceName, Map<String, String> front,
                               List<String[]> rules, String idHint) {
        if (id == null || id.isBlank()) id = safeId(idHint, sourceName);
        Skill s = new Skill();
        s.setId(id);
        s.setName(name);
        // add by ydlixd 20261208：技能包不再统一叫「技能包」，而是按其规则的主类别归类
        // （例如 报表类规则包全部规则属于「Java 开发规范」，就并入该分类）；
        // 规则类别不统一时才回落为「技能包」。
        String packCategory = dominantCategory(rules);
        s.setCategory(packCategory);
        // add by ydlixd 20261208：已按「Java 开发规范」归类的技能包（如 报表类规则包）
        // 统一放到「通用」行业，使同类规则集中在一张行业卡片下展示，不再分散。
        s.setIndustry("Java 开发规范".equals(packCategory) ? "通用" : industryOfPack(id, name));
        s.setSeverity("中");
        s.setSide("通用");
        s.setDescription(front.getOrDefault("description", "标准 Skill 包"));
        s.setBasis("技能包 " + front.getOrDefault("version", ""));
        s.setRemediation("按技能包逐条建议整改");
        s.setSkillPack(true);
        s.setPackDir(sourceName);
        s.setScript(front.getOrDefault("script", ""));
        s.setRuleCount(rules.size());
        s.setSource("skills-dir");
        s.setSortOrder(2000);
        Skill ex = skillMapper.getSkill(id);
        s.setEnabled(ex == null || ex.getEnabled());
        skillMapper.saveSkill(s);
        saveRules(id, rules, ex != null);
        log.info("技能包 {} 加载完成：{} 条明细规则（来源 {}）", id, rules.size(), sourceName);
    }


    /** 技能包所属行业：按包 ID/名称推断，未识别归入「通用」。 */
    private static String industryOfPack(String id, String name) {
        // add by ydlixd 20261210 命名规范：原名 k 改为 hintText（YY-NAME-02）
        String hintText = ((id == null ? "" : id) + " " + (name == null ? "" : name)).toUpperCase();
        if (hintText.contains("BANK") || hintText.contains("银行")) return "金融·银行";
        if (hintText.contains("PAY") || hintText.contains("支付")) return "金融·支付";
        // add by ydlixd 20261208：已删除「报表平台」分类，原报表类技能包（报表类规则包等）统一归入「通用」
        if (hintText.contains("报表") || hintText.contains("报表工具") || hintText.contains("报表")) return "通用";
        if (hintText.contains("VULN") || hintText.contains("第三方安全厂商")) return "安全扫描审查";
        return "通用";
    }

    /**
     * 取规则中出现最多的类别；若类别不统一（主类别占比 < 80%）则返回「技能包」。
     * add by ydlixd 20261208：让技能包能按业务归类（如 报表类规则包 → Java 开发规范），
     * 而不是所有包都堆在「技能包」这一类里。
     */
    private static String dominantCategory(List<String[]> rules) {
        if (rules == null || rules.isEmpty()) return "技能包";
        java.util.Map<String, Integer> cnt = new java.util.LinkedHashMap<>();
        for (String[] r : rules) {
            // add by ydlixd 20261210 命名规范：原名 c 改为 categoryText（YY-NAME-02）
            String categoryText = r.length > 2 && r[2] != null && !r[2].isBlank() ? r[2] : "代码质量";
            cnt.merge(categoryText, 1, Integer::sum);
        }
        if (cnt.size() == 1) return cnt.keySet().iterator().next();
        String best = "技能包";
        int max = 0;
        for (java.util.Map.Entry<String, Integer> e : cnt.entrySet()) {
            if (e.getValue() > max) { max = e.getValue(); best = e.getKey(); }
        }
        return max * 1.0 / rules.size() >= 0.8 ? best : "技能包";
    }

    /** 写入明细规则；secondLoad=true 时保留用户已设置的启停状态 */
    private void saveRules(String skillId, List<String[]> rules, boolean secondLoad) {
        Map<String, Boolean> old = new HashMap<>();
        if (secondLoad) {
            for (SkillRule r : skillMapper.listRules(skillId)) old.put(r.getRuleId(), r.getEnabled());
        }
        skillMapper.deleteRules(skillId);
        // add by ydlixd 20261211：入库前先整体预筛危险正则，一次性给出该技能的待改写清单。
        // 原问题：规则直接落库，外部技能包里的 (a+)+$ 这类规则要等到扫描时才由时间预算兜底。
        // 现改为：入库时 WARN 列出规则号（不阻断入库，避免一条规则让整个技能包不可用），
        // 运行时由 ScanService 的 compileSafe 实际拦截。
        warnCatastrophicRules(skillId, rules);
        // add by ydlixd 20261210 命名规范：原名 i 改为 ruleIndex（YY-NAME-02）
        int ruleIndex = 0;
        for (String[] r : rules) {
            SkillRule sr = new SkillRule();
            sr.setSkillId(skillId);
            sr.setRuleId(r[0]);
            sr.setTitle(r.length > 1 ? r[1] : r[0]);
            sr.setCategory(r.length > 2 ? r[2] : "代码质量");
            sr.setSeverity(r.length > 3 ? r[3] : "中");
            sr.setDescription(r.length > 4 ? cut(r[4], 1800) : "");
            sr.setBasis(r.length > 5 ? cut(r[5], 1800) : "技能包规则 " + r[0]);
            sr.setRemediation(r.length > 6 ? cut(r[6], 1800) : "按规则建议整改");
            sr.setEnabled(old.getOrDefault(r[0], true));
            sr.setSortOrder(ruleIndex++);
            skillMapper.insertRule(sr);
        }
    }

    /**
     * 规则入库前的 ReDoS 预筛（add by ydlixd 20261211）。
     *
     * <p>只记录 WARN，不阻断入库：技能包是整体加载的，如果因为一条规则就拒绝整包，
     * 会让存量客户现场的技能直接消失。真正生效的拦截在扫描期（RegexSafety.compileSafe）。
     */
    private void warnCatastrophicRules(String skillId, List<String[]> rules) {
        if (rules == null || rules.isEmpty()) return;
        List<String> riskyIds = new ArrayList<>();
        for (String[] r : rules) {
            if (r == null || r.length < 5 || r[4] == null || r[4].isBlank()) continue;
            String kind = regexSafety.riskyKind(r[4]);
            if (kind != null) riskyIds.add(r[0] + "（" + kind + "）");
        }
        if (riskyIds.isEmpty()) return;
        log.warn("[规则安全] 技能 {} 有 {} 条规则疑似灾难性回溯，扫描时将跳过这些规则，建议改写：{}",
                skillId, riskyIds.size(), String.join("、", riskyIds));
    }

    /** 从 Python 脚本中解析 Rule("ID","P0","类别",...,"标题","提示") */
    private List<String[]> parseRuleCatalog(String src) {
        List<String[]> out = new ArrayList<>();
        Pattern p = Pattern.compile("(?:Rule\\(|\\()\\s*\"([A-Z][A-Z0-9_-]*)\"\\s*,\\s*\"(P[0-3])\"\\s*,\\s*\"([^\"]+)\"([\\s\\S]{0,400}?)\\)", Pattern.MULTILINE);
        Matcher m = p.matcher(src);
        Set<String> seen = new HashSet<>();
        while (m.find()) {
            String id = m.group(1);
            if (!seen.add(id)) continue;
            String level = m.group(2), category = m.group(3), rest = m.group(4);
            String severity = "P0".equals(level) ? "高" : ("P2".equals(level) || "P3".equals(level)) ? "低" : "中";
            String title = "";
            Matcher tm = Pattern.compile("\"([^\"]{2,80})\"\\s*,\\s*\"[^\"]*\"\\s*\\)").matcher(rest);
            if (tm.find()) title = tm.group(1);
            out.add(new String[]{id, title.isEmpty() ? id : title, category, severity, rest, "", "按规则建议整改"});
        }
        return out;
    }

    private List<String[]> parseRulesFromFolder(File folder) {
        List<String[]> out = new ArrayList<>();
        for (File f : new File[]{new File(folder, "scripts"), new File(folder, "references")}) {
            File[] children = f.listFiles();
            if (children == null) continue;
            for (File c : children) {
                try {
                    if (c.getName().endsWith(".py")) out.addAll(parseRuleCatalog(new String(Files.readAllBytes(c.toPath()), StandardCharsets.UTF_8)));
                    else if (c.getName().endsWith(".json")) out.addAll(parseCategoryCatalog(objectMapper.readTree(c)));
                // add by ydlixd 20261208 原问题：目录型技能的脚本/JSON 解析失败被空 catch 吞掉，规则静默缺失；
                // 现改为：记 DEBUG 带文件名与原因，继续处理同目录其余文件（行为不变）。
                } catch (Exception ex) {
                    log.debug("解析目录型技能的规则文件失败，跳过该文件：file={}, 原因={}", c, ex.toString());
                }
            }
        }
        return out;
    }

    private Map<String, String> frontmatter(File f) {
        try { return frontmatter(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)); }
        catch (Exception e) { return new HashMap<>(); }
    }

    /** 解析 YAML frontmatter，支持 key: > / | 折叠块与列表项 */
    private Map<String, String> frontmatter(String content) {
        Map<String, String> map = new LinkedHashMap<>();
        if (!content.startsWith("---")) return map;
        String[] lines = content.split("\\R");
        String pending = null;
        StringBuilder buf = null;
        for (int i = 1; i < lines.length; i++) {
            String line = lines[i];
            if (line.trim().equals("---")) break;
            int idx = line.indexOf(':');
            boolean topLevel = !line.startsWith(" ") && !line.startsWith("\t") && idx > 0;
            if (topLevel) {
                if (pending != null) { map.put(pending, buf.toString().trim()); pending = null; }
                // add by ydlixd 20261210 命名规范：原名 k/v/t 改为 keyText/valueText/lineText（YY-NAME-02）
                String keyText = line.substring(0, idx).trim();
                String valueText = line.substring(idx + 1).trim();
                if (valueText.equals(">") || valueText.equals("|") || valueText.equals(">-") || valueText.equals("|-")) {
                    pending = keyText; buf = new StringBuilder();
                } else if (!valueText.isBlank()) {
                    map.put(keyText, valueText.replaceAll("^['\"]|['\"]$", ""));
                }
            } else if (pending != null) {
                String lineText = line.trim();
                if (!lineText.isEmpty() && !lineText.startsWith("-") && !lineText.startsWith("#")) {
                    if (buf.length() > 0) buf.append(' ');
                    buf.append(lineText);
                }
            }
        }
        if (pending != null) map.put(pending, buf.toString().trim());
        return map;
    }

    private String read(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
        }
        return sb.toString();
    }

    private String safeId(String name, String fallback) {
        String id = name.toUpperCase().replaceAll("[^A-Z0-9_-]", "-").replaceAll("-+", "-").replaceAll("^-|-$", "");
        if (id.isBlank()) id = fallback.toUpperCase().replaceAll("[^A-Z0-9_-]", "-").replaceAll("-+", "-").replaceAll("^-|-$", "");
        if (id.isBlank()) id = "SKILL-" + Integer.toHexString(name.hashCode());
        return id.length() > 60 ? id.substring(0, 60) : id;
    }

    private static String cut(String v, int n) {
        if (v == null) return "";
        return v.length() <= n ? v : v.substring(0, n) + "…";
    }

    public List<Skill> list() { return skillMapper.listSkills(); }
    public Skill get(String id) { return skillMapper.getSkill(id); }
    public List<SkillRule> rules(String id) { return skillMapper.listRules(id); }
    /**
     * 技能启停开关（add by ydlixd 20261210 乐观锁）。
     *
     * <p>开关是幂等写、且后台初始化也会调用：先读版本再更新，0 行重读版本重试一次，
     * 仍失败只记 WARN，不抛错打断初始化或页面操作。
     */
    public void toggleSkill(String id, boolean enabled) {
        Integer version = skillMapper.currentVersion(id);
        if (version == null) return;                          // 技能已不存在：幂等，直接返回
        // add by ydlixd 20261210 命名规范：原名 n 改为 updatedCount（YY-NAME-02）
        int updatedCount = skillMapper.toggleSkill(id, enabled, version);
        if (updatedCount == 0) {
            Integer retry = skillMapper.currentVersion(id);
            if (retry != null) updatedCount = skillMapper.toggleSkill(id, enabled, retry);
            if (updatedCount == 0) log.warn("技能启停并发冲突，已放弃本次写入 skillId={}", id);
        }
    }
    /**
     * 规则启停开关（add by ydlixd 20261210 乐观锁：read-check-update（BANK-007））。
     *
     * <p>与技能开关同样属幂等写：先读版本再更新，0 行重读版本重试一次，
     * 仍失败只记 WARN，不抛错打断批量启停/页面操作；正常路径一次成功，行为不变。
     */
    public void toggleRule(Long id, boolean enabled) {
        Integer version = skillMapper.currentRuleVersion(id);
        if (version == null) return;                          // 规则已不存在：幂等，直接返回
        int rows = skillMapper.toggleRule(id, enabled, version);
        if (rows == 0) {
            Integer retry = skillMapper.currentRuleVersion(id);
            if (retry != null) rows = skillMapper.toggleRule(id, enabled, retry);
            if (rows == 0) log.warn("规则启停并发冲突，已放弃本次写入 ruleId={}", id);
        }
    }
    public void refresh() { loadBuiltin(); loadSkillDirectory(); }
}
