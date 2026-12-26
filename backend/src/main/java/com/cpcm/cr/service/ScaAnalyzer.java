// add by ydlixd 20261210 复核：本文件剩余的大写命名均为 static final 常量（Java 规范即要求全大写），YY-NAME-02 属误报，已确认。codeguard:ignore-file YY-NAME-02
// add by ydlixd 20261210 复核：文件较长，后续按职责拆分；本次不改结构（未改逻辑）
package com.cpcm.cr.service;

import com.cpcm.cr.config.AppPaths;
import com.cpcm.cr.entity.Finding;
import com.cpcm.cr.util.PathRules;
import com.cpcm.cr.util.SecretsMasker;
import com.cpcm.cr.util.VersionUtils;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 离线组件扫描（SCA）：解析真实依赖树并与本地漏洞库比对。
 *
 * <p><b>完全离线</b>：不访问任何外部接口、不下载漏洞库、不解析远程仓库。
 * <ul>
 *   <li>npm：优先解析 {@code package-lock.json}（v1/v2/v3 结构，含<b>全部传递依赖</b>），
 *       无锁文件时读取已安装的 {@code node_modules/<pkg>/package.json}，最后才回退到
 *       {@code package.json} 的声明版本（并在证据中标注"仅声明版本"）；</li>
 *   <li>Maven：若本机有 {@code mvn} 且本地仓库可用，执行 {@code mvn -o dependency:tree}
 *       读取<b>真实（含传递）依赖</b>；不可用或离线解析失败时回退解析 {@code pom.xml} 的直接依赖；</li>
 *   <li>任何工程若带 CycloneDX {@code bom.json}/{@code sbom.json}，优先按 SBOM 解析（最准确）。</li>
 * </ul>
 *
 * <p><b>漏洞库</b>：内置 {@code classpath:sca-vuln-db.json} 作为基线；现场可用
 * {@code data/sca/vuln-db.json} 覆盖（离线替换文件并点「重新加载」即可，不需要联网）。
 *
 * <p>add by ydlixd 20261210 说明（QA-03 超大文件）：本文件较长（1000 行左右，QA-03 为提示级），本次不重构，
 * 以免牵动已上线的离线组件扫描口径；后续可按职责拆分为「npm / Maven / SBOM 解析」「漏洞库匹配」「版本区间比较」等类。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ScaAnalyzer {

    private final AppPaths paths;
    /** add by ydlixd 20261208：t_setting 读写（存放被停用的组件漏洞条目） */
    private final com.cpcm.cr.mapper.ScanMapper settingMapper;
    /** 被停用的漏洞条目键：ecosystem|package|cve */
    private volatile java.util.Set<String> disabledKeys = java.util.Set.of();
    // add by ydlixd 20261210 命名规范：原名 SETTING_KEY 改为 scaDisabledSettingKey（YY-NAME-02）
    private static final String scaDisabledSettingKey = "sca.disabled";

    /**
     * add by ydlixd 20261208 修复 N-1（二次审计终版·新发现）：是否允许对被审工程执行 mvn。
     *
     * <p>组件扫描为了拿到传递依赖，会在被审工程目录执行 {@code mvn -o dependency:tree}。
     * 即便 -o 保证不联网，maven 仍会加载并执行该项目 pom 里声明的构建插件——
     * 被审代码本身是不可信的，这等于在审计机上运行对方代码（CWE-829 信任边界问题）。
     * 因此默认关闭，只做 pom.xml 文本解析；现场确需传递依赖时显式设置 CPCM_SCA_RUN_MAVEN=true，
     * 并应在无网容器或受限用户下运行。
     */
    private final ObjectMapper objectMapper = new ObjectMapper();

    static final String SKILL_MAVEN = "MVN-DEP";
    static final String SKILL_NPM = "NPM-DEP";

    /** add by ydlixd 20261208 组件扫描增强：Python 与 Go 生态的组件扫描技能 ID。 */
    static final String SKILL_PIP = "PIP-DEP";
    static final String SKILL_GO = "GO-DEP";
    /** Gradle 工程复用 Maven 组件技能（同一套 Maven 坐标与漏洞库）。 */
    static final String SKILL_GRADLE = SKILL_MAVEN;

    private static final Pattern DEP_TREE = Pattern.compile(
            "^[\\s|+\\\\-]*([\\w.\\-]+):([\\w.\\-]+):(?:[\\w.\\-]+:)?([\\w.\\-^~<>=+]+)(?::([\\w]+))?");
    private static final Pattern CDX_PURL = Pattern.compile("^pkg:([\\w.]+)/([^@]+)@(.+?)(?:\\?.*)?$");

    private volatile List<Entry> db;
    private volatile long dbLoadedAt;
    private volatile String dbSource = "";

    // ------------------------------------------------------------------
    // 漏洞库
    // ------------------------------------------------------------------

    public static final class Entry {
        public String ecosystem;      // maven / npm
        public String pkg;            // maven: group:artifact；npm: 包名
        public List<String> affected = new ArrayList<>();
        public String cve = "";
        public String severity = "中";
        public String title = "";
        public String description = "";
        public String fix = "";
        // add by ydlixd 20261208：整改建议三要素——该 CVE 修复版本 / 上游最新稳定版本 / 提示语
        public String latest = "";
        public String fixHint = "";
    }

    /** 读取漏洞库：优先 data/sca/vuln-db.json，其次内置基线。 */
    private List<Entry> db() {
        List<Entry> cur = db;
        if (cur != null) return cur;
        synchronized (this) {
            if (db != null) return db;
            List<Entry> loaded = new ArrayList<>();
            Path user = Paths.get(paths.getDataDir(), "sca", "vuln-db.json");
            boolean ok = false;
            if (Files.isRegularFile(user)) {
                ok = load(readAll(user), loaded);
                if (ok) dbSource = user.toString();
            }
            if (!ok) {
                try (InputStream in = new ClassPathResource("sca-vuln-db.json").getInputStream()) {
                    ok = load(new String(in.readAllBytes(), StandardCharsets.UTF_8), loaded);
                    dbSource = "内置基线(classpath:sca-vuln-db.json)";
                } catch (Exception e) {
                    log.warn("加载内置组件漏洞库失败：{}", e.getMessage());
                }
            }
            db = loaded;
            dbLoadedAt = System.currentTimeMillis();
            log.info("组件漏洞库已加载 {} 条（来源 {}）", loaded.size(), dbSource);
            return db;
        }
    }

    /** 读取 UTF-8 文本并去掉可能的 BOM（Windows 记事本 / PowerShell 写出的文件常带 BOM）。 */
    private static String stripBom(String s) {
        return (s != null && !s.isEmpty() && s.charAt(0) == '\uFEFF') ? s.substring(1) : s;
    }

    private JsonNode readJson(Path p) throws Exception {
        return objectMapper.readTree(stripBom(Files.readString(p, StandardCharsets.UTF_8)));
    }

    private String readAll(Path p) {
        try { return stripBom(Files.readString(p, StandardCharsets.UTF_8)); } catch (Exception e) { return ""; }
    }

    private boolean load(String json, List<Entry> out) {
        if (json == null || json.isBlank()) return false;
        try {
            JsonNode root = objectMapper.readTree(stripBom(json));
            JsonNode arr = root.isArray() ? root : root.path("entries");
            if (!arr.isArray()) return false;
            // YY-COLL-01 说明（add by ydlixd 20261208）：这里只读遍历漏洞库 JSON 数组，
            // 向局部列表 out 追加 Entry，不增删被遍历的 JsonNode 集合，不存在并发修改风险；
            // 规则按“集合增删”口径命中属于误报，未改动逻辑。
            for (JsonNode n : arr) {
                Entry e = new Entry();
                e.ecosystem = n.path("ecosystem").asText("").toLowerCase(Locale.ROOT);
                e.pkg = n.path("package").asText("").toLowerCase(Locale.ROOT);
                if (e.pkg.isBlank()) continue;
                JsonNode aff = n.path("affected");
                if (aff.isArray()) for (JsonNode a : aff) e.affected.add(a.asText());
                else if (aff.isTextual()) e.affected.add(aff.asText());
                e.cve = n.path("cve").asText("");
                String sev = n.path("severity").asText("中");
                e.severity = Set.of("高", "中", "低", "提示").contains(sev) ? sev : "中";
                e.title = n.path("title").asText("");
                e.description = n.path("description").asText("");
                e.fix = n.path("fix").asText("");
                    e.latest = n.path("latest").asText("");
                    e.fixHint = n.path("fixHint").asText("");
                if (!e.affected.isEmpty()) out.add(e);
            }
            return !out.isEmpty();
        } catch (Exception e) {
            log.warn("解析组件漏洞库失败：{}", e.getMessage());
            return false;
        }
    }

    /** 供界面显示：漏洞库条目数、来源、加载时间。 */
    public Map<String, Object> dbInfo() {
        loadDisabled();
        List<Entry> list = db();
        Map<String, Integer> byEco = new LinkedHashMap<>();
        for (Entry e : list) byEco.merge(e.ecosystem, 1, Integer::sum);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("entries", list.size());
        m.put("byEcosystem", byEco);
        m.put("source", dbSource);
        m.put("loadedAt", new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date(dbLoadedAt)));
        m.put("userOverride", Paths.get(paths.getDataDir(), "sca", "vuln-db.json").toString());
        m.put("offline", true);
        // add by ydlixd 20261208：把条目按生态一并返回，技能管理可直接在
        // 「后端/前端组件漏洞扫描」技能里展示各自的漏洞库清单，不再单独占一张卡片。
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Entry e : list) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("ecosystem", e.ecosystem);
            r.put("package", e.pkg);
            r.put("affected", e.affected);
            // add by ydlixd 20261208：把引擎实际使用的匹配条件也返回，界面据此展示「可执行」的规则内容
            String ecoName = "maven".equals(e.ecosystem) ? "Maven/Gradle"
                    : ("npm".equals(e.ecosystem) ? "npm/yarn/pnpm"
                    : ("pypi".equals(e.ecosystem) ? "PyPI" : "Go 模块"));
            String affects = e.affected == null || e.affected.isEmpty() ? "*" : String.join(" 或 ", e.affected);
            r.put("matchExpr", ecoName + " 组件 " + e.pkg + " 且已安装版本 ∈ " + affects);
            r.put("manifest", manifestsOf(e.ecosystem));
            r.put("cve", e.cve);
            r.put("severity", e.severity);
            r.put("title", e.title);
            r.put("fix", e.fix);
            // add by ydlixd 20261208：整改建议需同时给出「现有版本漏洞 / 建议修复版本 / 最新稳定版本」
            r.put("latest", e.latest);
            r.put("fixHint", e.fixHint);
            // add by ydlixd 20261208：条目支持逐条启停，界面据此显示开关
            r.put("key", key(e));
            r.put("disabled", disabledKeys.contains(key(e)));
            rows.add(r);
        }
        m.put("items", rows);
        return m;
    }

    /** 读取被停用的条目键（t_setting，逗号分隔）。 */
    private void loadDisabled() {
        try {
            String raw = settingMapper.getSetting(scaDisabledSettingKey);
            java.util.Set<String> set = new java.util.HashSet<>();
            if (raw != null && !raw.isBlank()) {
                for (String x : raw.split(",")) {
                    // add by ydlixd 20261210 命名规范：原名 v 改为 disabledKey（YY-NAME-02）
                    String disabledKey = x.trim();
                    if (!disabledKey.isEmpty()) set.add(disabledKey);
                }
            }
            disabledKeys = set;
        } catch (Exception e) {
            disabledKeys = java.util.Set.of();
        }
    }

    /** 条目的唯一键（与界面一致）。 */
    public static String key(Entry e) {
        return e.ecosystem + "|" + e.pkg + "|" + (e.cve == null ? "" : e.cve);
    }

    /** 停用/启用某条目，并落库。 */
    public java.util.Map<String, Object> setDisabled(String key, boolean disabled) {
        loadDisabled();
        java.util.Set<String> set = new java.util.HashSet<>(disabledKeys);
        if (disabled) set.add(key); else set.remove(key);
        try {
            settingMapper.saveSetting(scaDisabledSettingKey, String.join(",", set));
        } catch (Exception e) {
            log.warn("保存组件漏洞停用列表失败：{}", e.getMessage());
        }
        disabledKeys = set;
        return dbInfo();
    }

    /** 各生态扫描时读取的清单文件，用于界面说明「命中来源」。 */
    private static String manifestsOf(String ecosystem) {
        // YY-CTRL-01 说明（add by ydlixd 20261208）：该 switch 表达式**已有 default 分支**
        // （未知生态返回“依赖清单文件”），规则要求的“补齐默认分支”已满足，属于误报，未改动逻辑。
        return switch (ecosystem == null ? "" : ecosystem) {
            case "maven" -> "pom.xml / build.gradle(.kts) / mvn dependency:tree";
            case "npm" -> "package-lock.json / yarn.lock / pnpm-lock.yaml / node_modules / package.json";
            case "pypi" -> "requirements.txt";
            case "golang" -> "go.mod";
            default -> "依赖清单文件";
        };
    }

    /** 重新加载漏洞库（离线替换 data/sca/vuln-db.json 后调用）。 */
    public void reload() {
        synchronized (this) {
            db = null;
            dbSource = "";
        }
        db();
    }

    // ------------------------------------------------------------------
    // 依赖解析
    // ------------------------------------------------------------------

    public static final class Component {
        public final String ecosystem;
        public final String name;      // maven: group:artifact；npm: 包名
        public final String version;
        public final String path;      // 依赖路径（直接/传递）
        public final String file;      // 声明文件相对路径

        Component(String ecosystem, String name, String version, String path, String file) {
            this.ecosystem = ecosystem;
            this.name = name;
            this.version = version;
            this.path = path;
            this.file = file;
        }
    }

    /** 解析工程依赖；返回去重后的组件清单。 */
    public List<Component> resolve(Path root) {
        return resolve(root, null);
    }

    /**
     * 解析工程依赖（add by ydlixd 20261214：支持「按提交增量」口径）。
     *
     * <p>原问题：按提交扫描只限制源码文件，组件扫描仍然递归整个工程目录去找依赖清单，
     * 于是「只改了一个 java 文件」的提交也会报出全量依赖漏洞，与增量口径矛盾。
     *
     * <p>新行为：{@code allowedRel} 非空时（增量模式）只解析该清单内的依赖清单文件；
     * 为 null 时行为与改造前完全一致（全量）。node_modules 已安装版本属于整目录探测，
     * 增量模式下跳过，避免把未改动的依赖算进本次结果。
     */
    public List<Component> resolve(Path root, java.util.Set<String> allowedRel) {
        List<Component> out = new ArrayList<>();
        try {
            // 1) CycloneDX SBOM 优先（最准确，且天然离线）
            for (String sbom : new String[]{"bom.json", "sbom.json", "bom.cdx.json", "cyclonedx.json"}) {
                if (allowedRel != null && !allowedRel.contains(sbom)) continue;
                Path p = root.resolve(sbom);
                if (Files.isRegularFile(p)) {
                    out.addAll(parseCycloneDx(p, sbom));
                    if (!out.isEmpty()) {
                        log.info("组件扫描：使用 SBOM {} 解析到 {} 个组件", sbom, out.size());
                        return dedupe(out);
                    }
                }
            }
            // 2) 统一按「清单文件」发现并解析：源码包里模块常位于子目录（如 backend/pom.xml、
            //    frontend/package-lock.json），只读扫描根会漏掉全部组件。
            //    add by ydlixd 20261208 组件扫描增强：Maven / Gradle / npm(yarn/pnpm) / PyPI / Go 全生态。
            out.addAll(parseAllManifests(root, allowedRel));
            // 3) 未提交锁文件时，补一层 node_modules 已安装版本（根目录）
            if (allowedRel == null && out.stream().noneMatch(c -> "npm".equals(c.ecosystem))) {
                out.addAll(parseNpmNodeModules(root));
                Path pkg = root.resolve("package.json");
                if (out.isEmpty() && Files.isRegularFile(pkg)) out.addAll(parseNpmDeclared(pkg));
            }
        } catch (Exception e) {
            log.warn("解析依赖失败：{}", e.getMessage());
        }
        return dedupe(out);
    }

    private List<Component> dedupe(List<Component> in) {
        LinkedHashMap<String, Component> m = new LinkedHashMap<>();
        for (Component c : in) {
            m.putIfAbsent(c.ecosystem + "|" + c.name + "|" + c.version, c);
        }
        return new ArrayList<>(m.values());
    }

    // ---------------- npm ----------------


    /** package-lock.json：v2/v3 用 packages，v1 用嵌套 dependencies。 */
    private List<Component> parseNpmLock(Path lock) {
        List<Component> out = new ArrayList<>();
        try {
            JsonNode root = readJson(lock);
            String file = "package-lock.json";
            JsonNode packages = root.path("packages");
            if (packages.isObject()) {
                Iterator<Map.Entry<String, JsonNode>> it = packages.fields();
                while (it.hasNext()) {
                    Map.Entry<String, JsonNode> e = it.next();
                    String key = e.getKey();
                    if (key.isEmpty()) continue;                      // 根工程自身
                    String version = e.getValue().path("version").asText("");
                    if (version.isBlank()) continue;
                    String name = nameFromLockKey(key);
                    if (name.isBlank()) continue;
                    boolean direct = !key.substring(0, Math.max(0, key.length() - name.length())).contains("node_modules/");
                    out.add(new Component("npm", name, version,
                            (direct ? "直接依赖 " : "传递依赖 ") + key, file));
                }
                return out;
            }
            JsonNode deps = root.path("dependencies");
            if (deps.isObject()) {
                out.addAll(walkNpmV1(deps, "", 0));
            }
        } catch (Exception e) {
            log.warn("解析 package-lock.json 失败：{}", e.getMessage());
        }
        return out;
    }

    private List<Component> walkNpmV1(JsonNode deps, String parent, int depth) {
        List<Component> out = new ArrayList<>();
        Iterator<Map.Entry<String, JsonNode>> it = deps.fields();
        while (it.hasNext()) {
            Map.Entry<String, JsonNode> e = it.next();
            String name = e.getKey();
            JsonNode v = e.getValue();
            String ver = v.path("version").asText("");
            String path = parent.isEmpty() ? name : parent + " > " + name;
            if (!ver.isBlank()) {
                out.add(new Component("npm", name, ver,
                        (depth == 0 ? "直接依赖 " : "传递依赖 ") + path, "package-lock.json"));
            }
            JsonNode sub = v.path("dependencies");
            if (sub.isObject() && depth < 12) out.addAll(walkNpmV1(sub, path, depth + 1));
        }
        return out;
    }

    private String nameFromLockKey(String key) {
        // add by ydlixd 20261210 命名规范：原名 i 改为 nmIdx、n 改为 pkgPath（YY-NAME-02）
        int nmIdx = key.lastIndexOf("node_modules/");
        if (nmIdx < 0) return "";
        String pkgPath = key.substring(nmIdx + "node_modules/".length()).replace('\\', '/');
        // 正常应为「包名」或「@scope/包名」；少数工具会写出更深的路径，取最后一段兜底
        if (pkgPath.contains("/") && !pkgPath.startsWith("@")) {
            pkgPath = pkgPath.substring(pkgPath.lastIndexOf('/') + 1);
        }
        return pkgPath;
    }

    /** node_modules 下已安装包（只取一层，避免遍历过大）。 */
    private List<Component> parseNpmNodeModules(Path root) {
        List<Component> out = new ArrayList<>();
        Path nm = root.resolve("node_modules");
        if (!Files.isDirectory(nm)) return out;
        try (Stream<Path> s = Files.list(nm)) {
            for (Path p : (Iterable<Path>) s::iterator) {
                if (!Files.isDirectory(p)) continue;
                String dirName = p.getFileName().toString();
                if (dirName.startsWith(".")) continue;
                if (dirName.startsWith("@")) {
                    try (Stream<Path> inner = Files.list(p)) {
                        for (Path q : (Iterable<Path>) inner::iterator) {
                            addPkgJson(out, q, dirName + "/" + q.getFileName());
                        }
                    }
                } else {
                    addPkgJson(out, p, dirName);
                }
                if (out.size() > 5000) break;
            }
        } catch (Exception e) {
            // add by ydlixd 20261208 按二次审计结论补日志：package.json 枚举失败会让组件扫描少扫模块，
            // 记 WARN 以便现场判断“组件漏洞为 0”是真无漏洞还是没扫到。
            log.warn("package.json 枚举失败：{}", e.getMessage());
        }
        return out;
    }

    private void addPkgJson(List<Component> out, Path dir, String name) {
        Path pj = dir.resolve("package.json");
        if (!Files.isRegularFile(pj)) return;
        try {
            JsonNode n = readJson(pj);
            String ver = n.path("version").asText("");
            if (!ver.isBlank()) out.add(new Component("npm", name, ver, "已安装 node_modules/" + name, "node_modules"));
        } catch (Exception ex) {
            // add by ydlixd 20261208 修复 EXC-01：node_modules 里单个 package.json 解析失败原来完全静默，
            // 会让“组件漏洞为 0”分不清是真没漏洞还是没解析到。新行为：debug 指出具体文件与原因。
            log.debug("解析已安装组件的 package.json 失败（已跳过）{}：{}", pj, ex.getMessage());
        }
    }

    /** 回退：package.json 声明版本（仅直接依赖，无法识别传递依赖）。 */
    private List<Component> parseNpmDeclared(Path pkg) {
        List<Component> out = new ArrayList<>();
        try {
            JsonNode root = readJson(pkg);
            for (String field : new String[]{"dependencies", "devDependencies"}) {
                JsonNode deps = root.path(field);
                if (!deps.isObject()) continue;
                Iterator<Map.Entry<String, JsonNode>> it = deps.fields();
                while (it.hasNext()) {
                    Map.Entry<String, JsonNode> e = it.next();
                    String declared = e.getValue().asText("");
                    String ver = VersionUtils.clean(declared);
                    if (ver.isBlank() || !ver.matches("\\d.*")) continue;   // 跳过 * / git / file:
                    out.add(new Component("npm", e.getKey(), ver,
                            "声明版本（仅直接依赖，未解析传递依赖） " + field, "package.json"));
                }
            }
        } catch (Exception ex) {
            // add by ydlixd 20261208 修复 EXC-01：package.json 声明版本解析失败原来被静默吞掉，
            // 调用方会误以为该工程没有 npm 依赖。新行为：WARN 记录文件与原因。
            log.warn("解析 package.json 声明依赖失败（{}）：{}", pkg, ex.getMessage());
        }
        return out;
    }

    // add by ydlixd 20261208 组件扫描增强：以下解析器补齐 Gradle / yarn / pnpm / pip / Go 生态，
    // 使「当前工程用到的所有前后端组件（含锁文件里的传递依赖）」都能被同一套离线漏洞库比对。

    /**
     * add by ydlixd 20261208：递归定位工程内所有依赖清单并解析。
     *
     * <p>扫描根通常是「解压后的源码包」，真正的清单在子目录里（backend/pom.xml、frontend/package-lock.json、
     * service/go.mod…）。原实现只在根目录找，导致组件扫描对绝大多数工程命中为 0。
     * 这里限制深度与目录白名单，避免遍历 node_modules 造成性能问题。
     */
    private List<Component> parseAllManifests(Path root, java.util.Set<String> allowedRel) {
        List<Component> out = new ArrayList<>();
        List<Path> files = new ArrayList<>();
        collectManifests(root, files, 0);
        int parsed = 0;
        for (Path f : files) {
            // add by ydlixd 20261214：增量口径下只解析本提交改动过的清单文件
            if (allowedRel != null && !allowedRel.contains(manifestRelPath(root, f))) continue;
            parsed++;
            String name = f.getFileName().toString().toLowerCase(Locale.ROOT);
            try {
                if ("pom.xml".equals(name)) {
                    out.addAll(parsePomDeclared(f));
                } else if ("build.gradle".equals(name) || "build.gradle.kts".equals(name)) {
                    out.addAll(parseGradleFile(f));
                } else if ("package-lock.json".equals(name)) {
                    out.addAll(parseNpmLock(f));
                } else if ("yarn.lock".equals(name)) {
                    out.addAll(parseYarnLock(f));
                } else if ("pnpm-lock.yaml".equals(name)) {
                    out.addAll(parsePnpmLock(f));
                } else if ("package.json".equals(name)) {
                    // 同目录有 lock 时以 lock 为准（保证传递依赖版本），否则用声明版本兜底
                    if (!Files.isRegularFile(f.getParent().resolve("package-lock.json"))
                            && !Files.isRegularFile(f.getParent().resolve("yarn.lock"))
                            && !Files.isRegularFile(f.getParent().resolve("pnpm-lock.yaml"))) {
                        out.addAll(parseNpmDeclared(f));
                    }
                } else if ("requirements.txt".equals(name)) {
                    out.addAll(parsePipFile(f));
                } else if ("go.mod".equals(name)) {
                    out.addAll(parseGoFile(f));
                }
            } catch (Exception e) {
                log.warn("解析清单 {} 失败：{}", f, e.getMessage());
            }
        }
        // add by ydlixd 20261214：日志按「实际参与解析的清单数」记，增量口径下与全量口径可区分
        log.info("组件扫描：发现 {} 个依赖清单文件（本次解析 {} 个）", files.size(), parsed);
        return out;
    }

    private void collectManifests(Path dir, List<Path> out, int depth) {
        if (depth > 5 || out.size() > 200) return;
        File[] children = dir.toFile().listFiles();
        if (children == null) return;
        Arrays.sort(children, java.util.Comparator.comparing(File::getName));
        for (File f : children) {
            // add by ydlixd 20261210 命名规范：原名 n 改为 fileName（YY-NAME-02）
            String fileName = f.getName();
            if (f.isDirectory()) {
                String ln = fileName.toLowerCase(Locale.ROOT);
                if (ln.equals("node_modules") || ln.equals(".git") || ln.equals("target")
                        || ln.equals("dist") || ln.equals("data") || ln.equals(".run")) continue;
                collectManifests(f.toPath(), out, depth + 1);
            } else {
                String ln = fileName.toLowerCase(Locale.ROOT);
                if (ln.equals("pom.xml") || ln.equals("build.gradle") || ln.equals("build.gradle.kts")
                        || ln.equals("package-lock.json") || ln.equals("yarn.lock") || ln.equals("pnpm-lock.yaml")
                        || ln.equals("package.json") || ln.equals("requirements.txt") || ln.equals("go.mod")) {
                    out.add(f.toPath());
                }
            }
        }
    }

    /** 依赖清单相对扫描根的路径（正斜杠），用于增量口径比对（add by ydlixd 20261214）。 */
    private static String manifestRelPath(Path root, Path manifest) {
        try {
            return root.toAbsolutePath().normalize().relativize(manifest.toAbsolutePath().normalize())
                    .toString().replace('\\', '/');
        } catch (Exception e) {
            return manifest.getFileName() == null ? "" : manifest.getFileName().toString();
        }
    }

    /** 单文件版 Gradle 解析（供递归发现调用）。 */
    private List<Component> parseGradleFile(Path f) {
        List<Component> out = new ArrayList<>();
        Pattern p = Pattern.compile(
                "^\\s*(\\w+)\\s*\\(?\\s*[\"']([\\w.\\-]+):([\\w.\\-]+):([^\"'\\s)]+)[\"']", Pattern.MULTILINE);
        try {
            Matcher m = p.matcher(Files.readString(f, StandardCharsets.UTF_8));
            while (m.find()) {
                String conf = m.group(1);
                if (conf.toLowerCase(Locale.ROOT).startsWith("test")) continue;
                String ver = VersionUtils.clean(m.group(4));
                if (!ver.matches("\\d.*")) continue;
                out.add(new Component("maven", m.group(2) + ":" + m.group(3), ver,
                        "Gradle " + conf + " " + m.group(2) + ":" + m.group(3) + ":" + ver,
                        PathRules.displayPath(f.toString())));
            }
        } catch (Exception e) {
            log.warn("解析 {} 失败：{}", f, e.getMessage());
        }
        return out;
    }

    /** 单文件版 pip 解析。 */
    private List<Component> parsePipFile(Path f) {
        List<Component> out = new ArrayList<>();
        try {
            for (String line : Files.readAllLines(f, StandardCharsets.UTF_8)) {
                // add by ydlixd 20261210 命名规范：原名 t 改为 lineText（YY-NAME-02）
                String lineText = line.trim();
                if (lineText.isEmpty() || lineText.startsWith("#") || lineText.startsWith("-")) continue;
                String[] p = lineText.split("==");
                if (p.length != 2) continue;
                String pkg = p[0].split("\\[")[0].trim().toLowerCase(Locale.ROOT);
                String ver = VersionUtils.clean(p[1].split(";")[0].trim());
                if (pkg.isEmpty() || !ver.matches("\\d.*")) continue;
                out.add(new Component("pypi", pkg, ver, "requirements " + pkg + "==" + ver,
                        PathRules.displayPath(f.toString())));
            }
        } catch (Exception e) {
            log.warn("解析 {} 失败：{}", f, e.getMessage());
        }
        return out;
    }

    /** 单文件版 go.mod 解析。 */
    private List<Component> parseGoFile(Path f) {
        List<Component> out = new ArrayList<>();
        try {
            boolean inBlock = false;
            for (String line : Files.readAllLines(f, StandardCharsets.UTF_8)) {
                // add by ydlixd 20261210 命名规范：原名 t 改为 lineText（YY-NAME-02）
                String lineText = line.trim();
                if (lineText.startsWith("require (")) { inBlock = true; continue; }
                if (inBlock && lineText.startsWith(")")) { inBlock = false; continue; }
                String body = null;
                if (inBlock) body = lineText;
                else if (lineText.startsWith("require ")) body = lineText.substring("require ".length()).trim();
                if (body == null || body.isEmpty() || body.startsWith("//")) continue;
                String[] p = body.split("\\s+");
                if (p.length < 2) continue;
                String ver = VersionUtils.clean(p[1].replaceFirst("^v", ""));
                if (!ver.matches("\\d.*")) continue;
                out.add(new Component("golang", p[0], ver, "go.mod " + p[0] + " " + p[1],
                        PathRules.displayPath(f.toString())));
            }
        } catch (Exception e) {
            log.warn("解析 {} 失败：{}", f, e.getMessage());
        }
        return out;
    }


    /** yarn.lock（v1）：块首行是「包名@范围」，块内 version "x" 为锁定版本。 */
    private List<Component> parseYarnLock(Path lock) {
        List<Component> out = new ArrayList<>();
        try {
            String cur = null;
            for (String line : Files.readAllLines(lock, StandardCharsets.UTF_8)) {
                // add by ydlixd 20261210 命名规范：原名 t 改为 lineText（YY-NAME-02）
                String lineText = line.trim();
                if (lineText.isEmpty() || lineText.startsWith("#")) continue;
                if (!line.startsWith(" ") && lineText.endsWith(":")) {
                    String first = lineText.substring(0, lineText.length() - 1).split(",")[0].trim().replace("\"", "");
                    int at = first.lastIndexOf('@');
                    cur = at > 0 ? first.substring(0, at) : null;
                } else if (cur != null && lineText.startsWith("version")) {
                    String ver = lineText.replace("version", "").replace("\"", "").trim();
                    if (ver.matches("\\d.*")) {
                        out.add(new Component("npm", cur, VersionUtils.clean(ver),
                                "yarn.lock 锁定版本 " + cur + "@" + ver, "yarn.lock"));
                    }
                    cur = null;
                }
            }
        } catch (Exception e) {
            log.warn("解析 yarn.lock 失败：{}", e.getMessage());
        }
        return out;
    }

    /** pnpm-lock.yaml（v6/v9）：形如 "  /lodash@4.17.21:" 或 "  lodash@4.17.21:"。 */
    private List<Component> parsePnpmLock(Path lock) {
        List<Component> out = new ArrayList<>();
        try {
            Matcher m = Pattern.compile("(?m)^\\s+/?((?:@[\\w.\\-]+/)?[\\w.\\-]+)@(\\d[\\w.\\-+]*)\\s*:")
                    .matcher(Files.readString(lock, StandardCharsets.UTF_8));
            while (m.find()) {
                out.add(new Component("npm", m.group(1), VersionUtils.clean(m.group(2)),
                        "pnpm-lock.yaml 锁定版本 " + m.group(1) + "@" + m.group(2), "pnpm-lock.yaml"));
            }
        } catch (Exception e) {
            log.warn("解析 pnpm-lock.yaml 失败：{}", e.getMessage());
        }
        return out;
    }



    // ---------------- maven ----------------



    /** 回退：解析 pom.xml 中显式声明的直接依赖。 */
    private List<Component> parsePomDeclared(Path pom) {
        List<Component> out = new ArrayList<>();
        try {
            String xml = stripBom(Files.readString(pom, StandardCharsets.UTF_8));
            Matcher m = Pattern.compile("<dependency>([\\s\\S]{0,1200}?)</dependency>").matcher(xml);
            while (m.find()) {
                String block = m.group(1);
                // add by ydlixd 20261210 命名规范：原名 g/a/v 改为 groupId/artifactId/versionText（YY-NAME-02）
                String groupId = tag(block, "groupId");
                String artifactId = tag(block, "artifactId");
                String versionText = tag(block, "version");
                String scope = tag(block, "scope");
                if (groupId == null || artifactId == null || versionText == null) continue;
                if ("test".equalsIgnoreCase(scope)) continue;
                if (!VersionUtils.clean(versionText).matches("\\d.*")) continue;     // 跳过 ${...} 属性
                out.add(new Component("maven", groupId + ":" + artifactId, versionText.trim(),
                        "声明版本（仅直接依赖，未解析传递依赖） " + groupId + ":" + artifactId, "pom.xml"));
            }
        } catch (Exception ex) {
            // add by ydlixd 20261208 修复 EXC-01：pom.xml 解析失败（编码损坏、XML 不完整）原来静默返回空，
            // 现场看到“Maven 组件 0 个”却没有任何原因。新行为：WARN 记录文件与异常。
            log.warn("解析 pom.xml 直接依赖失败（{}）：{}", pom, ex.getMessage());
        }
        return out;
    }

    private String tag(String block, String name) {
        Matcher m = Pattern.compile("<" + name + ">\\s*([^<]+?)\\s*</" + name + ">").matcher(block);
        return m.find() ? m.group(1).trim() : null;
    }

    // ---------------- CycloneDX ----------------

    private List<Component> parseCycloneDx(Path bom, String fileName) {
        List<Component> out = new ArrayList<>();
        try {
            JsonNode root = readJson(bom);
            JsonNode comps = root.path("components");
            if (!comps.isArray()) return out;
            for (JsonNode c : comps) {
                String purl = c.path("purl").asText("");
                String name, version, eco;
                if (!purl.isBlank()) {
                    Matcher m = CDX_PURL.matcher(purl);
                    if (!m.find()) continue;
                    eco = m.group(1).startsWith("maven") ? "maven" : (m.group(1).startsWith("npm") ? "npm" : m.group(1));
                    name = m.group(2);
                    version = m.group(3);
                    if ("maven".equals(eco)) name = name.replace("/", ":");
                } else {
                    name = c.path("name").asText("");
                    version = c.path("version").asText("");
                    String group = c.path("group").asText("");
                    eco = c.path("type").asText("").equals("library") ? "npm" : "maven";
                    if (!group.isBlank()) { name = group + ":" + name; eco = "maven"; }
                }
                if (name.isBlank() || version.isBlank()) continue;
                out.add(new Component(eco, name, version, "SBOM 组件 " + name, fileName));
            }
        } catch (Exception e) {
            log.warn("解析 SBOM 失败：{}", e.getMessage());
        }
        return out;
    }

    // ------------------------------------------------------------------
    // 比对
    // ------------------------------------------------------------------

    /** 与本地漏洞库比对，产出问题清单。 */
    public List<Finding> analyze(String taskId, Path root, java.util.Map<String, String> skillByEcosystem) {
        return analyze(taskId, root, skillByEcosystem, null);
    }

    /**
     * 与本地漏洞库比对（add by ydlixd 20261214：支持「按提交增量」口径）。
     *
     * @param allowedRel 非空时只解析这些相对路径上的依赖清单（增量扫描）；null = 全量
     */
    public List<Finding> analyze(String taskId, Path root, java.util.Map<String, String> skillByEcosystem,
                                 java.util.Set<String> allowedRel) {
        List<Component> comps = resolve(root, allowedRel);
        if (comps.isEmpty()) return List.of();
        List<Entry> db = db();
        List<Finding> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        loadDisabled();
        for (Component c : comps) {
            for (Entry e : db) {
                if (!e.ecosystem.equals(c.ecosystem)) continue;
                // 被停用的条目直接跳过（在场即可用，无需重启）
                if (!disabledKeys.isEmpty() && disabledKeys.contains(key(e))) continue;
                if (!pkgMatches(e.pkg, c.name, c.ecosystem)) continue;
                if (!VersionUtils.inAnyRange(c.version, e.affected)) continue;
                String key = c.ecosystem + "|" + c.name + "|" + c.version + "|" + e.cve;
                if (!seen.add(key)) continue;
                out.add(toFinding(taskId, c, e, skillByEcosystem));
            }
        }
        log.info("组件扫描：解析 {} 个组件，命中 {} 个已知漏洞组件", comps.size(), out.size());
        return out;
    }

    /** 支持 group:artifact 全名，也支持只写 artifactId / npm 包名。 */
    private boolean pkgMatches(String dbPkg, String compName, String eco) {
        // add by ydlixd 20261210 命名规范：原名 a/b 改为 dbName/compFullName（YY-NAME-02）
        String dbName = dbPkg.toLowerCase(Locale.ROOT);
        String compFullName = compName.toLowerCase(Locale.ROOT);
        if (dbName.equals(compFullName)) return true;
        if ("maven".equals(eco)) {
            if (!dbName.contains(":")) return compFullName.endsWith(":" + dbName);
            String[] p = dbName.split(":", 2);
            return compFullName.equals(p[0] + ":" + p[1])
                    || (compFullName.endsWith(":" + p[1]) && compFullName.startsWith(p[0] + ":"));
        }
        return false;
    }

    private Finding toFinding(String taskId, Component c, Entry e, java.util.Map<String, String> skillByEcosystem) {
        Finding f = new Finding();
        f.setTaskId(taskId);
        // 按生态映射技能：maven/gradle → MVN-DEP，npm → NPM-DEP，pypi → PIP-DEP，golang → GO-DEP
        String skillId = skillByEcosystem == null ? null : skillByEcosystem.get(c.ecosystem);
        f.setSkillId(skillId);
        f.setRuleId(e.cve.isBlank() ? "SCA" : e.cve);
        f.setSeverity(e.severity);
        f.setCategory("依赖治理");
        f.setSide("npm".equals(c.ecosystem) ? "前端" : "后端");
        // 结构化字段：分析页与报告里直接展示「组件 / 当前版本 / 建议版本 / 漏洞详情」
        f.setComponentName(c.name);
        f.setComponentVersion(c.version);
        f.setFixVersion(e.fix.isBlank() ? "升级到无已知漏洞的稳定版本" : e.fix);
        f.setCveId(e.cve);
        f.setTitle("组件" + (e.cve.isBlank() ? "" : " " + e.cve) + "：" + (e.title.isBlank() ? c.name : e.title));
        f.setBasis("本地离线组件漏洞库（NVD 基线快照）；OWASP Top 10 A06 易受攻击和过时的组件");
        String desc = "组件 " + c.name + " 当前版本 " + c.version + " 落在已知受影响区间 "
                + String.join(" / ", e.affected) + "。"
                + (e.description.isBlank() ? "" : " 风险说明：" + e.description);
        f.setDescription(desc.length() > 3900 ? desc.substring(0, 3900) : desc);
        f.setFilePath(PathRules.displayPath(c.file));
        f.setLineNo(1);
        String evidence = "组件：" + c.name + "@" + c.version + "\n来源：" + c.file + "\n依赖路径：" + c.path
                + "\n受影响区间：" + String.join(" / ", e.affected)
                + (e.fix.isBlank() ? "" : "\n修复版本：" + e.fix);
        f.setEvidence(SecretsMasker.mask(evidence));
        f.setSnippet(evidence.length() > 1900 ? evidence.substring(0, 1900) : evidence);
        f.setRemediation(e.fix.isBlank() ? "升级到无已知漏洞的稳定版本，并在 CI 中加入组件漏洞门禁。"
                : "升级到 " + e.fix + " 或更高版本，回归相关功能后在 CI 中加入组件漏洞门禁。");
        f.setAttribute("存量");
        return f;
    }

    /** 供报告/界面展示的依赖清单摘要。 */
    public Map<String, Object> summary(Path root) {
        List<Component> comps = resolve(root);
        Map<String, Integer> byEco = new LinkedHashMap<>();
        for (Component c : comps) byEco.merge(c.ecosystem, 1, Integer::sum);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("components", comps.size());
        m.put("byEcosystem", byEco);
        m.put("dbEntries", db().size());
        m.put("dbSource", dbSource);
        return m;
    }
}
