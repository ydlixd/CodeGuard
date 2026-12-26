package com.cpcm.cr.service;

import com.cpcm.cr.common.BizException;
import com.cpcm.cr.util.GitCli;
import com.cpcm.cr.util.SvnCli;
import com.cpcm.cr.util.TimeUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * SVN 源码仓库接入与拉取（add by ydlixd 20261210）。
 *
 * <p>原系统「仓库接入」只支持 Git：地址校验、连通性测试、分支/提交枚举与扫描检出全部走
 * {@link GitCacheService}。客户现场大量存量工程仍在 SVN 上，无法接入也无法扫描。本类补齐 SVN 侧能力：
 * <ul>
 *   <li>连通性测试：{@code svn info}，返回版本号与可用路径（trunk / branches / tags / 子目录）；</li>
 *   <li>「分支」枚举：按标准布局（trunk、branches/*、tags/*）展开为可扫描路径，非标准布局则列出顶层目录；</li>
 *   <li>「提交」枚举：{@code svn log} 按版本号倒序列出，支持按提交人与起止时间过滤；</li>
 *   <li>扫描检出：{@code svn export} 到工作目录（不生成 .svn 元数据，避免把版本库文件带进扫描范围）；</li>
 *   <li>不做本地裸库缓存：SVN 没有等价的裸库模型，每次扫描直接导出，界面把缓存状态显示为「无需缓存」。</li>
 * </ul>
 *
 * <p>凭据只在本机内存与子进程参数中短暂使用：优先使用 {@code --password-from-stdin}（SVN 1.10+），
 * 老客户端回退到 {@code --password}；所有输出统一脱敏，不写日志。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SvnSourceService {

    /** svn 客户端路径：默认走 PATH 中的 svn，客户机可显式指定绝对路径。 */
    @Value("${cpcm.svn.client-path:svn}")
    private String clientPath;

    /** 导出/日志等操作的超时（分钟）。 */
    @Value("${cpcm.svn.timeout-minutes:15}")
    private int timeoutMinutes;

    /** 连通性测试超时（秒）：{@code svn info} 卡住时不能无限等。 */
    @Value("${cpcm.svn.probe-timeout-seconds:30}")
    private int probeTimeoutSeconds;

    /** 自签名/内网 CA 证书是否放行（默认否，与 Git 侧一致；企业内网自建 SVN 可按需开启）。 */
    @Value("${cpcm.svn.trust-server-cert:false}")
    private boolean trustServerCert;

    /**
     * 旧版 SVN（&lt;1.10，不支持 {@code --password-from-stdin}）是否允许用 {@code --password} 传口令。
     * add by ydlixd 20261223 修复 SEC-23：默认 true 保持兼容；安全要求高的部署设为 false，
     * 此时旧版 svn 客户端无法接入（会抛出明确提示，而不是静默把口令暴露到进程列表）。
     */
    @Value("${cpcm.svn.allow-cli-password:true}")
    private boolean allowCliPassword;

    /**
     * 单次版本查询最多取多少条（add by ydlixd 20261215）。
     *
     * <p>原问题：{@code svn log} 被写死 {@code -l 200}（接口另有 50 条上限），
     * 老工程几千个版本时更早的记录永远看不到，表现为「提交记录展示不全」。
     * 现在默认按 5000 条取全量，超过上限时在结果里明确告警，而不是静默截断。
     */
    @Value("${cpcm.svn.log-max-revisions:5000}")
    private int logMaxRevisions;

    /** 版本列表缓存时间（秒）：翻页时复用同一次 svn log 结果，避免每页都跑网络。 */
    @Value("${cpcm.svn.log-cache-seconds:60}")
    private int logCacheSeconds;

    /** 版本列表缓存：key = url|路径|账号|提交人|起止时间。 */
    private final Map<String, CachedLog> logCache = new java.util.concurrent.ConcurrentHashMap<>();

    /** 一次 svn log 的结果及「是否被条数上限截断」。 */
    private static final class LogFetch {
        final List<SourceCommit> list;
        final boolean capped;
        LogFetch(List<SourceCommit> list, boolean capped) { this.list = list; this.capped = capped; }
    }

    private static final class CachedLog {
        final List<SourceCommit> list;
        final boolean capped;
        final long at;
        CachedLog(List<SourceCommit> list, boolean capped, long at) {
            this.list = list; this.capped = capped; this.at = at;
        }
    }

    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Pattern REVISION = Pattern.compile("^\\d{1,12}$");

    private volatile Boolean available;
    private volatile String version;
    private volatile Boolean stdinPassword;

    // ------------------------------------------------------------------
    // 客户端探测
    // ------------------------------------------------------------------

    /** 本机是否可执行 svn 客户端（结果缓存；安装客户端后重启服务生效）。 */
    public boolean available() {
        Boolean a = available;
        if (a != null) return a;
        synchronized (this) {
            if (available == null) {
                // add by ydlixd 20261210 命名规范：原名 v 改为 detectedVersion（YY-NAME-02）
                String detectedVersion = detectVersion();
                available = detectedVersion != null;
            }
            return available;
        }
    }

    private String detectVersion() {
        if (version != null) return version;
        SvnCli.Result r = SvnCli.run(List.of(clientPath, "--version", "--quiet"), null, 20, null, null);
        if (r.code != 0) {
            log.warn("未检测到 SVN 客户端（{}）：{}", clientPath, GitCli.maskPaths(firstLine(r.out)));
            return null;
        }
        // add by ydlixd 20261210 命名规范：原名 v 改为 versionText（YY-NAME-02）
        String versionText = firstLine(r.out);
        version = versionText;
        return versionText;
    }

    /** SVN 1.10+ 支持 --password-from-stdin，避免口令出现在进程命令行里。 */
    private boolean useStdinPassword() {
        Boolean s = stdinPassword;
        if (s != null) return s;
        String detectedVersion = detectVersion();
        boolean ok = false;
        if (detectedVersion != null) {
            Matcher m = Pattern.compile("^(\\d+)\\.(\\d+)").matcher(detectedVersion);
            if (m.find()) {
                int major = Integer.parseInt(m.group(1));
                int minor = Integer.parseInt(m.group(2));
                ok = major > 1 || (major == 1 && minor >= 10);
            }
        }
        stdinPassword = ok;
        return ok;
    }

    private void requireClient() {
        if (!available()) {
            throw new BizException("未检测到 SVN 客户端：请在服务器安装 Subversion 命令行客户端（svn），"
                    + "或用 CPCM_SVN_CLIENT_PATH 指定 svn 可执行文件路径后重启服务");
        }
    }

    // ------------------------------------------------------------------
    // 连通性测试
    // ------------------------------------------------------------------

    /**
     * 测试 SVN 地址连通性（不落库）。
     *
     * @return { ok, message, elapsedMs, testedAt, revision, branchCount, branches, defaultBranch }
     */
    public Map<String, Object> probe(String url, String username, String password) {
        long t0 = System.currentTimeMillis();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("testedAt", TimeUtil.now());
        if (!available()) {
            out.put("ok", false);
            out.put("elapsedMs", (int) (System.currentTimeMillis() - t0));
            out.put("message", "未检测到 SVN 客户端：请在服务器安装 Subversion 命令行客户端（svn），"
                    + "或用 CPCM_SVN_CLIENT_PATH 指定 svn 可执行文件路径");
            return out;
        }
        SvnCli.Result info = info(url, username, password);
        int elapsed = (int) (System.currentTimeMillis() - t0);
        out.put("elapsedMs", elapsed);
        if (info.code != 0) {
            out.put("ok", false);
            out.put("message", explain(info.out));
            return out;
        }
        String rev = parseEntryRevision(info.out);
        List<String> paths;
        try {
            paths = listPaths(url, username, password);
        } catch (Exception e) {
            paths = List.of();
        }
        out.put("ok", true);
        out.put("revision", rev);
        out.put("branchCount", paths.size());
        out.put("branches", paths.size() > 30 ? new ArrayList<>(paths.subList(0, 30)) : paths);
        out.put("defaultBranch", defaultPath(paths));
        out.put("message", "连接成功：当前版本 r" + (rev == null || rev.isBlank() ? "?" : rev)
                + (paths.isEmpty() ? "（未发现可扫描目录，将按仓库根目录扫描）"
                : "，共 " + paths.size() + " 个可扫描路径"));
        return out;
    }

    /** svn info --xml（目录地址），返回原始输出供解析。 */
    private SvnCli.Result info(String url, String username, String password) {
        List<String> cmd = svn("info", username, password);
        cmd.add("--xml");
        cmd.add(url.trim());
        return exec(cmd, null, probeTimeoutSeconds, password);
    }

    // ------------------------------------------------------------------
    // 路径（SVN 的「分支」）
    // ------------------------------------------------------------------

    /**
     * 列出可扫描路径。
     *
     * <p>标准布局（根下有 trunk/branches/tags）展开为 trunk、branches/xxx、tags/xxx；
     * 非标准布局直接列出顶层目录。根目录下没有任何子目录时返回 {@code ["/"]}，表示扫描仓库根。
     */
    public List<String> listPaths(String url, String username, String password) {
        requireClient();
        LinkedHashSet<String> options = new LinkedHashSet<>();
        List<String> top = listDirs(url, username, password);
        if (top.contains("trunk")) {
            options.add("trunk");
            for (String b : listDirs(join(url, "branches"), username, password)) options.add("branches/" + b);
            for (String t : listDirs(join(url, "tags"), username, password)) options.add("tags/" + t);
            for (String d : top) {
                if (!"trunk".equals(d) && !"branches".equals(d) && !"tags".equals(d)) options.add(d);
            }
        } else {
            // 非标准布局：顶层目录作为可扫描路径，并额外提供仓库根（/），便于扫描整个工程
            options.addAll(top);
            if (!options.isEmpty()) options.add("/");
        }
        if (options.isEmpty()) options.add("/");
        return new ArrayList<>(options);
    }

    /** 默认路径：优先 trunk，其次第一个可扫描路径。 */
    public static String defaultPath(List<String> paths) {
        if (paths == null || paths.isEmpty()) return "/";
        if (paths.contains("trunk")) return "trunk";
        return paths.get(0);
    }

    /**
     * 校验并规范化扫描路径。空值按默认路径处理（trunk，或仓库根）。
     * 只接受 {@link #listPaths} 列出的路径，杜绝把任意相对路径拼进 URL。
     */
    public String requirePath(String url, String branch, String username, String password) {
        requireClient();
        String target = normalizePath(branch);
        List<String> options = listPaths(url, username, password);
        if (options.isEmpty()) options = List.of("/");
        if (target.isEmpty()) {
            String def = defaultPath(options);
            return def;
        }
        if (!options.contains(target)) {
            throw new BizException("SVN 仓库中不存在该路径：" + target
                    + "（可选路径：" + String.join("、", options) + "）");
        }
        return target;
    }

    /** 规范化路径写法：空 / "/" 表示仓库根，其余去掉首尾斜杠并拒绝 ..、以 - 开头与控制字符。 */
    private static String normalizePath(String branch) {
        // add by ydlixd 20261210 命名规范：原名 b 改为 pathText（YY-NAME-02）
        String pathText = branch == null ? "" : branch.trim().replace('\\', '/');
        while (pathText.startsWith("/")) pathText = pathText.substring(1);
        while (pathText.endsWith("/")) pathText = pathText.substring(0, pathText.length() - 1);
        if (pathText.isEmpty()) return "";
        if (pathText.contains("..") || pathText.startsWith("-") || pathText.matches(".*[\\r\\n\\t].*")) {
            throw new BizException("扫描路径不合法：" + branch);
        }
        return pathText;
    }

    /** 把仓库地址与路径拼成实际访问地址。 */
    private static String targetUrl(String url, String branch) {
        String base = url == null ? "" : url.trim();
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        // add by ydlixd 20261210 命名规范：原名 b 改为 pathText（YY-NAME-02）
        String pathText = normalizePath(branch);
        return pathText.isEmpty() || "/".equals(pathText) ? base : base + "/" + pathText;
    }

    private static String join(String url, String segment) {
        String base = url == null ? "" : url.trim();
        while (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        return base + "/" + segment;
    }

    /** 列出某地址下的第一层子目录（失败返回空列表，例如非标准布局没有 branches 目录）。 */
    private List<String> listDirs(String url, String username, String password) {
        List<String> cmd = svn("ls", username, password);
        cmd.add("--xml");
        cmd.add(url);
        SvnCli.Result r = exec(cmd, null, probeTimeoutSeconds, password);
        if (r.code != 0) return new ArrayList<>();
        List<String> out = new ArrayList<>();
        Document d = parseXml(r.out);
        if (d == null) return out;
        NodeList entries = d.getElementsByTagName("entry");
        for (int i = 0; i < entries.getLength(); i++) {
            Node n = entries.item(i);
            if (!(n instanceof Element e)) continue;
            if (!"dir".equalsIgnoreCase(e.getAttribute("kind"))) continue;
            String name = childText(e, "name");
            if (name != null && !name.isBlank()) out.add(name.trim());
        }
        return out;
    }

    // ------------------------------------------------------------------
    // 版本（SVN 的「提交」）
    // ------------------------------------------------------------------

    /**
     * 按路径 + 作者 / 起止日期列出版本（新→旧）。
     * author/from/to 为空时不过滤；limit 限制返回条数（1~200）。
     *
     * <p>add by ydlixd 20261215：提交人过滤时不再「先截断再过滤」——
     * 老客户端没有 {@code --search} 时，原实现只取最新 limit 条再做本地匹配，
     * 更早的匹配版本会被漏掉（表现为「筛选提交人后记录变少/不全」）。
     * 现在按 {@code logMaxRevisions} 取全量后过滤，最后再截取 limit 条。
     */
    public List<SourceCommit> listRevisions(String url, String branch, String username, String password,
                                            String author, String from, String to, int limit) {
        int safeLimit = Math.max(1, Math.min(limit, 200));
        int fetchLimit = (author != null && !author.isBlank()) ? 0 : safeLimit;
        List<SourceCommit> list = fetchLog(url, branch, username, password, author, from, to, fetchLimit).list;
        return list.size() > safeLimit ? new ArrayList<>(list.subList(0, safeLimit)) : new ArrayList<>(list);
    }

    /**
     * 版本分页查询（add by ydlixd 20261215，与 Git 提交分页同口径）。
     *
     * <p><b>原问题</b>：接口与页面按「取最新 N 条」截断（SVN 侧写死 {@code -l 200}），
     * 老工程几千个版本时更早的记录永远看不到，也不能翻页；按提交人筛选时还可能因先截断后过滤而漏记录。
     *
     * <p><b>新行为</b>：一次取全量版本（上限 {@code cpcm.svn.log-max-revisions}，默认 5000，超出时明确告警），
     * 按提交时间降序排序后按页返回，并给出精确总数；结果缓存 {@code cpcm.svn.log-cache-seconds} 秒，
     * 翻页不再反复跑 {@code svn log}。过滤口径与 Git 一致：传了提交人/起止时间就只返回符合的版本，
     * 不传就是该路径的全部版本。
     *
     * @param page    页码，从 1 开始
     * @param size    每页条数，1~100
     * @param refresh 是否跳过缓存重新查询（用户点「查询」时为 true，翻页为 false）
     */
    public RevisionPage searchRevisions(String url, String branch, String username, String password,
                                        String author, String from, String to,
                                        int page, int size, boolean refresh) {
        int safeSize = Math.max(1, Math.min(size, 100));
        int safePage = Math.max(1, page);
        String key = text(url) + "\u0001" + text(branch) + "\u0001" + text(username)
                + "\u0001" + text(author) + "\u0001" + text(from) + "\u0001" + text(to);
        long now = System.currentTimeMillis();
        LogFetch fetched = null;
        if (!refresh) {
            CachedLog cached = logCache.get(key);
            if (cached != null && now - cached.at <= Math.max(1, logCacheSeconds) * 1000L) {
                fetched = new LogFetch(cached.list, cached.capped);
            }
        }
        if (fetched == null) {
            fetched = fetchLog(url, branch, username, password, author, from, to, 0);
            logCache.put(key, new CachedLog(fetched.list, fetched.capped, now));
            evictLogCache(now);
        }
        String warning = fetched.capped
                ? "该路径历史超过 " + Math.max(1, logMaxRevisions) + " 条，仅统计最近 "
                  + Math.max(1, logMaxRevisions) + " 条（可调大 CPCM_SVN_LOG_MAX_REVISIONS）"
                : "";
        return RevisionPage.of(fetched.list, safePage, safeSize, warning);
    }

    /**
     * 版本分页结果（add by ydlixd 20261215）：字段与 Git 提交分页完全一致，
     * 前端复用同一套分页控件与跨页勾选逻辑。
     */
    public static final class RevisionPage {
        public final List<SourceCommit> commits;
        public final int total, page, size;
        public final String warning;

        private RevisionPage(List<SourceCommit> commits, int total, int page, int size, String warning) {
            this.commits = commits;
            this.total = total;
            this.page = page;
            this.size = size;
            this.warning = warning;
        }

        /** 从完整列表中切出指定页（total 为过滤后的精确总数）。 */
        public static RevisionPage of(List<SourceCommit> all, int page, int size, String warning) {
            int total = all == null ? 0 : all.size();
            int skip = (page - 1) * size;
            List<SourceCommit> rows;
            if (total == 0 || skip >= total) {
                rows = new ArrayList<>();
            } else {
                rows = new ArrayList<>(all.subList(skip, Math.min(total, skip + size)));
            }
            return new RevisionPage(rows, total, page, size, warning == null ? "" : warning);
        }

        public Map<String, Object> toMap() {
            List<Map<String, Object>> rows = new ArrayList<>(commits.size());
            for (SourceCommit c : commits) rows.add(c.toMap());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("commits", rows);
            m.put("total", total);
            m.put("page", page);
            m.put("size", size);
            m.put("pages", total == 0 ? 0 : (total + size - 1) / size);
            m.put("hasMore", (long) page * size < total);
            m.put("warning", warning);
            return m;
        }
    }

    /**
     * 执行一次 {@code svn log}，返回按提交时间降序排列的版本（limit<=0 表示不限，受 logMaxRevisions 保护）。
     *
     * <p>兼容老客户端：优先用 {@code --search} 服务端过滤提交人（1.8+）；不支持时取回后本地过滤，
     * 两种情况下都再做一次本地作者匹配，避免服务端把「说明文字里含该名字」的版本也算进来。
     */
    private LogFetch fetchLog(String url, String branch, String username, String password,
                              String author, String from, String to, int limit) {
        requireClient();
        int max = Math.max(1, Math.min(logMaxRevisions, 100_000));
        boolean unlimited = limit <= 0;
        // 全量查询时多取一条用于准确判断「是否被上限截断」，避免恰好等于上限时误报告警
        int safeLimit = unlimited ? max + 1 : Math.max(1, Math.min(limit, max));
        String range = range(from, to);
        String safeAuthor = safeText(author, 200);
        boolean search = !safeAuthor.isEmpty();
        List<String> cmd = svn("log", username, password);
        cmd.add("--xml");
        cmd.add("-l");
        cmd.add(String.valueOf(safeLimit));
        if (range != null) { cmd.add("-r"); cmd.add(range); }
        if (search) { cmd.add("--search"); cmd.add(safeAuthor); }
        cmd.add(targetUrl(url, branch));
        SvnCli.Result r = exec(cmd, null, timeoutMinutes * 60, password);
        if (r.code != 0 && search && isUnknownOption(r.out)) {
            // 老客户端没有 --search：去掉后按上限取回，再本地过滤作者（不能先按条数截断）
            cmd = svn("log", username, password);
            cmd.add("--xml");
            cmd.add("-l");
            cmd.add(String.valueOf(safeLimit));
            if (range != null) { cmd.add("-r"); cmd.add(range); }
            cmd.add(targetUrl(url, branch));
            r = exec(cmd, null, timeoutMinutes * 60, password);
        }
        if (r.code != 0) {
            throw new BizException("读取 SVN 版本记录失败：" + explain(r.out));
        }
        List<SourceCommit> list = parseLog(r.out);
        boolean capped = false;
        if (unlimited && list.size() > max) {
            list = new ArrayList<>(list.subList(0, max));
            capped = true;
        } else if (!unlimited) {
            capped = list.size() >= safeLimit;
        }
        if (search) list = filterAuthor(list, safeAuthor);
        return new LogFetch(sortNewestFirst(list), capped);
    }

    /** 按提交人本地过滤（大小写不敏感，匹配姓名或邮箱文本）。 */
    static List<SourceCommit> filterAuthor(List<SourceCommit> in, String author) {
        List<SourceCommit> out = new ArrayList<>();
        String needle = text(author).toLowerCase(Locale.ROOT);
        if (needle.isEmpty()) return in == null ? out : new ArrayList<>(in);
        if (in == null) return out;
        for (SourceCommit c : in) {
            if (c == null) continue;
            String authorText = text(c.author).toLowerCase(Locale.ROOT);
            String emailText = text(c.email).toLowerCase(Locale.ROOT);
            if (authorText.contains(needle) || emailText.contains(needle)) out.add(c);
        }
        return out;
    }

    /** 按提交时间降序（同一时间按版本号降序），保证「最新在前」且结果稳定可复现。 */
    static List<SourceCommit> sortNewestFirst(List<SourceCommit> in) {
        List<SourceCommit> out = in == null ? new ArrayList<>() : new ArrayList<>(in);
        out.sort((a, b) -> {
            int byDate = text(b.date).compareTo(text(a.date));
            if (byDate != 0) return byDate;
            return Long.compare(revisionNumber(b.sha), revisionNumber(a.sha));
        });
        return out;
    }

    private static long revisionNumber(String revision) {
        try {
            return Long.parseLong(text(revision));
        } catch (Exception e) {
            return 0L;
        }
    }

    /** 缓存最多保留的查询组合数；超出时清掉过期项，仍超出则丢弃最旧的。 */
    private void evictLogCache(long now) {
        if (logCache.size() <= 64) return;
        long ttl = Math.max(1, logCacheSeconds) * 1000L;
        logCache.entrySet().removeIf(e -> now - e.getValue().at > ttl);
        while (logCache.size() > 64) {
            String oldestKey = null;
            long oldest = Long.MAX_VALUE;
            for (Map.Entry<String, CachedLog> e : logCache.entrySet()) {
                if (e.getValue().at < oldest) { oldest = e.getValue().at; oldestKey = e.getKey(); }
            }
            if (oldestKey == null) break;
            logCache.remove(oldestKey);
        }
    }

    /** 校验版本号：只接受正整数。 */
    public static long parseRevision(String revision) {
        // add by ydlixd 20261210 命名规范：原名 v 改为 revisionText、r 改为 revisionNo（YY-NAME-02）
        String revisionText = revision == null ? "" : revision.trim();
        if (!REVISION.matcher(revisionText).matches()) {
            throw new BizException("SVN 版本号只能是正整数：" + revision);
        }
        long revisionNo = Long.parseLong(revisionText);
        if (revisionNo <= 0) throw new BizException("SVN 版本号必须大于 0：" + revision);
        return revisionNo;
    }

    /** 读取指定路径的最新版本号（该路径最后一次变更的版本，导出该版本即可固定内容）。 */
    public String headRevision(String url, String branch, String username, String password) {
        requireClient();
        List<String> cmd = svn("info", username, password);
        cmd.add("--xml");
        cmd.add(targetUrl(url, branch));
        SvnCli.Result r = exec(cmd, null, probeTimeoutSeconds, password);
        if (r.code != 0) throw new BizException("读取 SVN 版本号失败：" + explain(r.out));
        String rev = parseEntryRevision(r.out);
        if (rev == null || rev.isBlank()) throw new BizException("读取 SVN 版本号失败：返回内容中没有版本号");
        return rev;
    }

    /** 指定版本的详情（作者/时间/说明），用于报告与任务列表展示。 */
    public SourceCommit describe(String url, long revision, String username, String password) {
        List<String> cmd = svn("log", username, password);
        cmd.add("--xml");
        cmd.add("-r");
        cmd.add(String.valueOf(revision));
        cmd.add(url.trim());
        SvnCli.Result r = exec(cmd, null, probeTimeoutSeconds, password);
        if (r.code == 0) {
            List<SourceCommit> list = parseLog(r.out);
            for (SourceCommit c : list) {
                if (String.valueOf(revision).equals(c.sha)) return c;
            }
            if (!list.isEmpty()) return list.get(0);
        }
        return new SourceCommit(String.valueOf(revision), "r" + revision, "", "", "", "");
    }

    // ------------------------------------------------------------------
    // 检出
    // ------------------------------------------------------------------

    /**
     * 把指定版本导出到 target 目录（target 即扫描工作目录的 src，不存在时自动创建）。
     *
     * @param revision 版本号；为空表示取该路径当前最新版本
     * @return 实际导出的版本详情
     */
    public SourceCommit checkout(String url, String branch, String revision, String username, String password,
                                 Path target) {
        requireClient();
        long rev;
        if (revision != null && !revision.isBlank()) {
            rev = parseRevision(revision);
        } else {
            rev = Long.parseLong(headRevision(url, branch, username, password));
        }
        deleteTree(target);
        try {
            Files.createDirectories(target.getParent() == null ? target : target.getParent());
        } catch (Exception e) {
            // add by ydlixd 20261222 修复 SEC-19：异常详情仅落日志，对外只给固定文案 + 原因码。
            log.warn("创建 SVN 工作目录失败 target={}：{}", target, e.getMessage(), e);
            throw new BizException("创建 SVN 工作目录失败（原因码：" + e.getClass().getSimpleName()
                    + "），详情见服务日志");
        }
        List<String> cmd = svn("export", username, password);
        cmd.add("--force");
        cmd.add("-q");
        cmd.add("-r");
        cmd.add(String.valueOf(rev));
        cmd.add(targetUrl(url, branch));
        cmd.add(target.toAbsolutePath().toString());
        SvnCli.Result r = exec(cmd, null, timeoutMinutes * 60, password);
        if (r.code != 0) {
            throw new BizException("SVN 拉取失败：" + explain(r.out));
        }
        return describe(url, rev, username, password);
    }

    // ------------------------------------------------------------------
    // 命令构造与执行
    // ------------------------------------------------------------------

    /** 构造 svn 命令：全局参数（认证/非交互/证书策略）必须在子命令之前。 */
    private List<String> svn(String subCommand, String username, String password) {
        List<String> cmd = new ArrayList<>();
        cmd.add(clientPath);
        cmd.add("--non-interactive");
        cmd.add("--no-auth-cache");
        if (trustServerCert) {
            cmd.add("--trust-server-cert-failures=unknown-ca,cn-mismatch,expired");
        }
        if (username != null && !username.isBlank()) {
            cmd.add("--username");
            cmd.add(username.trim());
        }
        if (password != null && !password.isEmpty()) {
            if (useStdinPassword()) {
                cmd.add("--password-from-stdin");
            } else if (allowCliPassword) {
                // add by ydlixd 20261223 修复 SEC-23：svn 1.10 以下不支持 --password-from-stdin，
                // 只能以 --password 传参，口令会出现在进程命令行（本机其他用户经任务管理器/ps 可见）。
                // 新行为：默认仍允许（保持与旧版 svn 现场兼容），但打 WARN 留痕；
                // 可用 CPCM_SVN_ALLOW_CLI_PASSWORD=false 彻底禁止，此时旧版 svn 无法接入。
                log.warn("当前 SVN 客户端版本低于 1.10，不支持 --password-from-stdin；"
                        + "口令将以命令行参数传递，本机其他用户可经进程列表看到，建议升级 SVN 客户端");
                cmd.add("--password");
                cmd.add(password);
            } else {
                throw new BizException("当前 SVN 客户端不支持从标准输入读取口令（需 1.10+），"
                        + "为免口令泄露到进程列表已拒绝执行；请升级 SVN 客户端，"
                        + "或显式设置 CPCM_SVN_ALLOW_CLI_PASSWORD=true 放行");
            }
        }
        cmd.add(subCommand);
        return cmd;
    }

    private SvnCli.Result exec(List<String> cmd, Path dir, int timeoutSeconds, String password) {
        String stdin = null;
        if (password != null && !password.isEmpty() && cmd.contains("--password-from-stdin")) stdin = password;
        SvnCli.Result r = SvnCli.run(cmd, dir, timeoutSeconds, stdin, null);
        if (r.code != 0) {
            // 失败输出只写日志（已脱敏），不直接回传前端
            log.debug("svn 命令失败 code={}：{}", r.code,
                    GitCli.maskPaths(SvnCli.mask(tail(r.out, 500), password)));
        }
        return new SvnCli.Result(r.code, SvnCli.mask(r.out, password));
    }

    // ------------------------------------------------------------------
    // XML 解析
    // ------------------------------------------------------------------

    /**
     * 解析 svn --xml 输出（add by ydlixd 20261210 修复 XXE 缺陷）。
     *
     * <p>原风险：{@link DocumentBuilderFactory} 默认允许 DOCTYPE 与外部实体。svn 输出的 XML 虽然由
     * 客户端生成，但仓库地址、HTTP 代理、证书中间人都可能把内容换成恶意 XML；一旦解析器跟随
     * {@code <!DOCTYPE ... SYSTEM "file:///...">} 或外部参数实体，就能读取本机任意文件（XXE）或向
     * 内网地址发起请求（SSRF），并把结果经「提交人 / 提交说明」回显到界面。
     * <p>新行为：解析器逐项显式加固——<b>禁止 DOCTYPE</b>、<b>禁用外部普通实体</b>、<b>禁用外部参数实体</b>、
     * 关闭外部 DTD 加载、关闭 XInclude 与实体引用展开，只接受纯元素/属性的 svn XML。任何带 DOCTYPE 的
     * 输出直接解析失败，按「无结果」处理（与原先解析失败的降级路径一致，不影响正常仓库）。
     */
    private static Document parseXml(String xml) {
        if (xml == null || xml.isBlank()) return null;
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            // 新行为：基础安全处理 + 明确禁止 DTD/实体，缺一不可
            setFeatureQuietly(f, XMLConstants.FEATURE_SECURE_PROCESSING, true);
            setFeatureQuietly(f, "http://apache.org/xml/features/disallow-doctype-decl", true);
            // 原风险：外部实体可读本机文件/发内网请求；新行为：普通实体与参数实体一律不解析
            setFeatureQuietly(f, "http://xml.org/sax/features/external-general-entities", false);
            setFeatureQuietly(f, "http://xml.org/sax/features/external-parameter-entities", false);
            // 原风险：解析时按 DOCTYPE 拉取外部 DTD（等于一次外部请求）；新行为：不加载外部 DTD
            setFeatureQuietly(f, "http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            f.setXIncludeAware(false);
            f.setExpandEntityReferences(false);
            return f.newDocumentBuilder().parse(new org.xml.sax.InputSource(new StringReader(xml)));
        } catch (Exception e) {
            // 解析失败（含被上面的策略拒绝的带 DOCTYPE 内容）按「无解析结果」降级，详细原因只进日志
            log.debug("解析 svn XML 失败（已启用 XXE 防护，带 DOCTYPE 的输出会被拒绝）：{}", e.getMessage());
            return null;
        }
    }

    /**
     * 逐项打开解析器安全特性（add by ydlixd 20261210 修复 XXE 缺陷）。
     *
     * <p>某个特性在当前 JDK/XML 实现上不支持时，{@code setFeature} 会抛 {@code ParserConfigurationException}；
     * 若直接抛出，会让整个 svn XML 解析永久失败（提交列表空白）。这里逐项兜住并 WARN 输出特性名：
     * 支持的特性一定生效，不支持的也不会把可用性拖垮。
     */
    private static void setFeatureQuietly(DocumentBuilderFactory f, String feature, boolean value) {
        try {
            f.setFeature(feature, value);
        } catch (Exception e) {
            log.warn("XML 解析器不支持该安全特性，已跳过（feature={}）：{}", feature, e.toString());
        }
    }

    /** 目录地址的 version：svn info 输出的 entry 节点 revision 属性。 */
    static String parseEntryRevision(String xml) {
        Document d = parseXml(xml);
        if (d == null) return null;
        NodeList entries = d.getElementsByTagName("entry");
        for (int i = 0; i < entries.getLength(); i++) {
            if (entries.item(i) instanceof Element e) {
                String rev = e.getAttribute("revision");
                if (rev != null && !rev.isBlank()) return rev.trim();
            }
        }
        return null;
    }

    /** 解析 svn log --xml 输出。 */
    static List<SourceCommit> parseLog(String xml) {
        List<SourceCommit> out = new ArrayList<>();
        Document d = parseXml(xml);
        if (d == null) return out;
        NodeList entries = d.getElementsByTagName("logentry");
        for (int i = 0; i < entries.getLength(); i++) {
            if (!(entries.item(i) instanceof Element e)) continue;
            String rev = e.getAttribute("revision");
            if (rev == null || rev.isBlank()) continue;
            String author = childText(e, "author");
            String date = localDate(childText(e, "date"));
            String msg = childText(e, "msg");
            String subject = msg == null ? "" : msg.replaceAll("\\s+", " ").trim();
            out.add(new SourceCommit(rev.trim(), "r" + rev.trim(), author == null ? "" : author.trim(),
                    "", date, subject.length() > 200 ? subject.substring(0, 200) : subject));
        }
        return out;
    }

    private static String childText(Element parent, String tag) {
        NodeList nl = parent.getChildNodes();
        for (int i = 0; i < nl.getLength(); i++) {
            Node n = nl.item(i);
            if (n instanceof Element e && tag.equals(e.getTagName())) {
                return e.getTextContent() == null ? "" : e.getTextContent();
            }
        }
        return null;
    }

    /** svn XML 时间是 UTC（如 2026-12-10T01:23:45.000000Z），统一转成界面展示的北京时间。 */
    private static String localDate(String iso) {
        if (iso == null || iso.isBlank()) return "";
        try {
            return OffsetDateTime.parse(iso.trim()).atZoneSameInstant(ZONE).format(DATE_FMT);
        } catch (Exception e) {
            try {
                return Instant.parse(iso.trim()).atZone(ZONE).format(DATE_FMT);
            } catch (Exception ignored) {
                return iso.trim().replace('T', ' ').replaceAll("\\..*$", "");
            }
        }
    }

    /** 起止时间转 svn 的 -r {from}:{to} 版本区间（北京时间转 UTC）。 */
    private static String range(String from, String to) {
        // add by ydlixd 20261210 命名规范：原名 a/b 改为 fromDate/toDate（YY-NAME-02）
        String fromDate = svnDate(from);
        String toDate = svnDate(to);
        if (fromDate == null && toDate == null) return null;
        return (fromDate == null ? "HEAD" : "{" + fromDate + "}") + ":" + (toDate == null ? "HEAD" : "{" + toDate + "}");
    }

    private static String svnDate(String value) {
        if (value == null || value.isBlank()) return null;
        // add by ydlixd 20261210 命名规范：原名 s 改为 dateText（YY-NAME-02）
        String dateText = value.trim().replace('T', ' ');
        try {
            LocalDateTime dt;
            if (dateText.length() <= 10) dt = LocalDateTime.parse(dateText + " 00:00:00",
                    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
            else dt = LocalDateTime.parse(dateText, DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
            return dt.atZone(ZONE).toInstant().toString().replace(".000Z", "Z");
        } catch (Exception e) {
            // 已经是 svn 能识别的绝对时间写法时原样使用
            return dateText;
        }
    }

    // ------------------------------------------------------------------
    // 错误说明与工具
    // ------------------------------------------------------------------

    /** 把 svn 的英文/编码报错翻译成可操作的中文提示（输出已脱敏）。 */
    private static String explain(String output) {
        String out = output == null ? "" : output;
        String low = out.toLowerCase(Locale.ROOT);
        String detail = tail(GitCli.maskPaths(out), 300);
        if (low.contains("e170001") || low.contains("authorization failed") || low.contains("authentication")
                || low.contains("could not authenticate") || low.contains("401")) {
            return "认证失败：SVN 用户名或密码不正确，或该账号无此仓库权限。";
        }
        if (low.contains("e170013") || low.contains("unable to connect") || low.contains("connection refused")
                || low.contains("connection timed out") || low.contains("operation timed out")
                || low.contains("e730054") || low.contains("could not connect")) {
            return "无法连接到 SVN 服务器：请检查地址、端口（svn:// 默认 3690）、防火墙或代理设置。";
        }
        if (low.contains("could not resolve host") || low.contains("name or service not known")
                || low.contains("temporary failure in name resolution") || low.contains("e670002")) {
            return "域名解析失败：请检查 SVN 地址主机名与 DNS/网络连通性。";
        }
        if (low.contains("e160013") || low.contains("path not found") || low.contains("not found")
                || low.contains("e170000")) {
            return "仓库或路径不存在：请确认 SVN 地址与路径拼写（含 trunk/branches 目录）。";
        }
        if (low.contains("ssl") || low.contains("certificate") || low.contains("e230001")) {
            return "HTTPS 证书校验失败：请使用受信任证书；自建 CA/自签名证书可由管理员设置 "
                    + "CPCM_SVN_TRUST_SERVER_CERT=true 放行。";
        }
        // add by ydlixd 20261222 修复 SEC-19（R-01i）：兜底分支原先把 svn 原始输出（已 maskPaths）
        // 拼进异常文案回显前端，含 svn://host/... 与工作副本绝对路径。改为只落日志、对外给原因码。
        log.warn("svn 命令失败，原始输出（已脱敏）：{}", detail);
        return "SVN 操作失败（原因码：SVN_CMD_FAILED），详情见服务日志";
    }

    private static boolean isUnknownOption(String out) {
        String low = out == null ? "" : out.toLowerCase(Locale.ROOT);
        return low.contains("unknown option") || low.contains("invalid option") || low.contains("e205000");
    }

    private static String safeText(String v, int max) {
        if (v == null) return "";
        // add by ydlixd 20261210 命名规范：原名 s 改为 cleanedText（YY-NAME-02）
        String cleanedText = v.replaceAll("[\\r\\n\\t]", " ").trim();
        return cleanedText.length() > max ? cleanedText.substring(0, max) : cleanedText;
    }

    /** 空值安全的文本取值（null → ""，去掉首尾空白）。 */
    static String text(String v) {
        return v == null ? "" : v.trim();
    }

    private static String firstLine(String s) {
        if (s == null) return "";
        for (String line : s.split("\\R")) if (!line.isBlank()) return line.trim();
        return "";
    }

    private static String tail(String s, int max) {
        if (s == null) return "";
        // add by ydlixd 20261210 命名规范：原名 t 改为 tailText（YY-NAME-02）
        String tailText = s.trim();
        return tailText.length() <= max ? tailText : tailText.substring(tailText.length() - max);
    }

    private void deleteTree(Path dir) {
        if (dir == null || !Files.exists(dir)) return;
        try (var walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                // add by ydlixd 20261210 修复 EXC-01：原来静默吞掉删除失败，现场只看到「导出目录还在」却查不到原因。
                // 新行为：DEBUG 记录「哪个文件删不掉、为什么」，不阻断其余文件的删除（清理失败不影响扫描结果）。
                try {
                    Files.deleteIfExists(p);
                } catch (Exception e) {
                    log.debug("清理 SVN 导出目录时删除失败（已跳过，不影响扫描结果）：{}，原因：{}", p, e.toString());
                }
            });
        } catch (Exception e) {
            // add by ydlixd 20261210 修复 EXC-01：遍历目录失败（权限/句柄占用）原来完全无声，现在留 DEBUG 线索。
            log.debug("遍历 SVN 导出目录失败，跳过本次清理：{}，原因：{}", dir, e.toString());
        }
    }
}
