package com.cpcm.cr.service;

import com.cpcm.cr.common.BizException;
import com.cpcm.cr.entity.Project;
import com.cpcm.cr.entity.Repo;
import com.cpcm.cr.mapper.ProjectMapper;
import com.cpcm.cr.mapper.RepoMapper;
import com.cpcm.cr.util.GitCli;
import com.cpcm.cr.util.GitUrls;
import com.cpcm.cr.util.SecretBox;
import com.cpcm.cr.util.TimeUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 仓库接入：维护待扫描工程的 Git / SVN 地址、分支与访问凭据。
 *
 * <p>凭据以 AES-GCM 密文入库（{@link SecretBox}），接口永不回传明文，只回
 * {@code hasCredential} 标记；修改时口令留空表示"保持原值"。
 *
 * <p>add by ydlixd 20261210：新增 SVN 仓库类型。原实现把地址校验、连通性测试、分支枚举全部写死为 Git，
 * 客户存量 SVN 工程无法接入；现在按 {@code repoType} 分流——Git 走 {@code git ls-remote}，
 * SVN 走 {@link SvnSourceService}（{@code svn info} / {@code svn ls}）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RepoService {

    /** 仓库类型：Git。 */
    // add by ydlixd 20261210 命名规范：原名 TYPE_GIT 改为 typeGit（YY-NAME-02）
    public static final String typeGit = "GIT";
    /** 仓库类型：SVN。 */
    // add by ydlixd 20261210 命名规范：原名 TYPE_SVN 改为 typeSvn（YY-NAME-02）
    public static final String typeSvn = "SVN";

    private final RepoMapper mapper;
    private final ProjectMapper projectMapper;
    private final SecretBox secretBox;
    private final com.cpcm.cr.config.AppPaths paths;
    private final SvnSourceService svnSource;

    @Value("${cpcm.git.allowed-hosts:}")
    private String gitAllowedHosts;

    // add by ydlixd 20261210 SEC-04：内网 Git 默认允许（产品常见部署），可显式关闭并限制端口
    @Value("${cpcm.git.allow-private:true}")
    private boolean gitAllowPrivate;
    @Value("${cpcm.git.allowed-ports:}")
    private String gitAllowedPorts;

    // add by ydlixd 20261210：SVN 主机/端口策略独立配置，默认沿用 Git 的配置值（见 application.yml）
    @Value("${cpcm.svn.allowed-hosts:}")
    private String svnAllowedHosts;
    @Value("${cpcm.svn.allow-private:true}")
    private boolean svnAllowPrivate;
    @Value("${cpcm.svn.allowed-ports:}")
    private String svnAllowedPorts;

    /** 连通性测试超时（秒）：git ls-remote / svn info 卡住时不能无限等。 */
    @Value("${cpcm.repo.connectivity-timeout-seconds:30}")
    private int connectivityTimeoutSeconds;

    /** 是否强制「测通才能保存」（默认 true；离线演示环境可通过配置关闭）。 */
    @Value("${cpcm.repo.require-connectivity:true}")
    private boolean requireConnectivity;

    // ------------------------------------------------------------------
    // 仓库类型
    // ------------------------------------------------------------------

    /** 规范化仓库类型：只有 SVN 才是 SVN，其余（含历史数据的空值）按 Git 处理。 */
    public static String normalizeType(Object value) {
        // add by ydlixd 20261210 命名规范：原名 v 改为 typeText（YY-NAME-02）
        String typeText = value == null ? "" : String.valueOf(value).trim();
        return "SVN".equalsIgnoreCase(typeText) ? typeSvn : typeGit;
    }

    /** 该仓库是否为 SVN 仓库。 */
    public static boolean isSvn(Repo repo) {
        return repo != null && typeSvn.equals(normalizeType(repo.getRepoType()));
    }

    /** 类型展示名（用于提示文案）。 */
    public static String typeLabel(String repoType) {
        return typeSvn.equals(normalizeType(repoType)) ? "SVN" : "Git";
    }

    public List<Repo> list(Long projectId) {
        List<Repo> list = mapper.listRepos(projectId);
        for (Repo r : list) {
            r.setHasCredential(r.getCredential() != null && !r.getCredential().isEmpty());
            r.setCredential(null);
            r.setRepoType(normalizeType(r.getRepoType()));
        }
        return list;
    }

    /** 内部使用：取出仓库原始记录（含凭据密文，仅供缓存/扫描组件使用，禁止直接返回给前端）。 */
    public Repo getRaw(Long id) {
        Repo r = mapper.getRepo(id);
        if (r != null) r.setRepoType(normalizeType(r.getRepoType()));
        return r;
    }

    public Repo get(Long id) {
        Repo r = mapper.getRepo(id);
        if (r != null) {
            r.setHasCredential(r.getCredential() != null && !r.getCredential().isEmpty());
            r.setRepoType(normalizeType(r.getRepoType()));
            r.setCredential(null);
        }
        return r;
    }

    /** 地址校验失败时给出可直接展示的中文提示（而不是落到"系统异常"）。 */
    private void checkUrl(String repoType, String url) {
        try {
            if (typeSvn.equals(normalizeType(repoType))) {
                GitUrls.validateSvn(url, svnAllowedHosts, svnAllowPrivate, svnAllowedPorts);
            } else {
                GitUrls.validate(url, gitAllowedHosts, gitAllowPrivate, gitAllowedPorts);
            }
        } catch (IllegalArgumentException e) {
            throw new BizException(e.getMessage());
        }
    }

    /** 扫描用：取出仓库并解密凭据（仅在服务端内存中使用）。 */
    public Repo loadForScan(Long id) {
        Repo r = mapper.getRepo(id);
        if (r == null) throw new BizException("仓库不存在，请先在「仓库接入」中维护");
        if (!Boolean.TRUE.equals(r.getEnabled())) throw new BizException("仓库已停用，请先在「仓库接入」中启用");
        r.setRepoType(normalizeType(r.getRepoType()));
        r.setHasCredential(r.getCredential() != null && !r.getCredential().isEmpty());
        return r;
    }

    public String password(Repo repo) {
        return secretBox.decrypt(repo.getCredential());
    }

    // ------------------------------------------------------------------
    // 连通性测试（add by ydlixd 20261208，20261210 扩展 SVN）
    // 目的：新增/编辑仓库时先确认「地址可达 + 凭据有效」，测不通不允许保存，
    // 避免录入一条永远拉不下来的仓库，到扫描时才发现。
    // 实现：Git 用 git ls-remote --heads，SVN 用 svn info/svn ls；凭据用完即弃，输出统一脱敏。
    // ------------------------------------------------------------------

    /**
     * 用表单值测试连通性（不落库）。
     *
     * @param body repoType / gitUrl / username / password；编辑既有仓库且口令留空时传 id 以复用已存凭据
     */
    public Map<String, Object> testConnectivity(Map<String, Object> body) {
        String url = str(body.get("gitUrl")).trim();
        String username = str(body.get("username")).trim();
        String password = str(body.get("password"));
        Long id = asLong(body.get("id"));
        Repo old = id == null ? null : mapper.getRepo(id);
        String repoType = body.containsKey("repoType")
                ? normalizeType(body.get("repoType"))
                : normalizeType(old == null ? null : old.getRepoType());

        if (url.isEmpty()) throw new BizException("请先填写 " + typeLabel(repoType) + " 地址");
        checkUrl(repoType, url);

        // 编辑既有仓库、口令留空：复用库里已保存的凭据（密文解密只在内存中使用）
        if (password.isEmpty() && old != null) {
            if (username.isEmpty()) username = old.getUsername() == null ? "" : old.getUsername();
            // 仅当地址与原地址一致时才复用旧口令，否则旧凭据对新地址无意义
            if (old.getGitUrl() != null && old.getGitUrl().trim().equals(url)) {
                try {
                    password = secretBox.decrypt(old.getCredential());
                } catch (Exception e) {
                    log.warn("复用已存凭据失败（继续按匿名访问测试）：{}", e.getMessage());
                    password = "";
                }
            }
        }
        return probe(repoType, url, username, password);
    }

    /** 用已保存仓库的配置测试连通性。 */
    public Map<String, Object> testConnectivity(Long id) {
        Repo r = mapper.getRepo(id);
        if (r == null) throw new BizException("仓库不存在");
        String password = "";
        try {
            password = secretBox.decrypt(r.getCredential());
        } catch (Exception e) {
            log.warn("读取仓库凭据失败（继续按匿名访问测试）：{}", e.getMessage());
        }
        return probe(normalizeType(r.getRepoType()), r.getGitUrl(),
                r.getUsername() == null ? "" : r.getUsername(), password);
    }

    /** 按仓库类型分流探测。 */
    private Map<String, Object> probe(String repoType, String url, String username, String password) {
        if (typeSvn.equals(normalizeType(repoType))) {
            return probeSvn(url, username, password);
        }
        return probeGit(url, username, password);
    }

    // ------------------------------------------------------------------
    // Git 探测
    // ------------------------------------------------------------------

    /** 真正执行探测：git ls-remote --heads。 */
    private Map<String, Object> probeGit(String url, String username, String password) {
        long t0 = System.currentTimeMillis();
        Path cred = null;
        List<String> cmd = new ArrayList<>(List.of("git"));
        try {
            if (!username.isBlank()) {
                cred = GitCli.credentialFile(paths.getDataDir(), url, username, password);
                if (cred != null) {
                    cmd.add("-c");
                    cmd.add("credential.helper=store --file=" + cred.toAbsolutePath().toString().replace('\\', '/'));
                }
            }
            cmd.add("ls-remote");
            cmd.add("--heads");
            cmd.add(url);

            GitCli.Result r = runWithTimeout(cmd, connectivityTimeoutSeconds);
            int elapsed = (int) (System.currentTimeMillis() - t0);

            Map<String, Object> out = new LinkedHashMap<>();
            out.put("elapsedMs", elapsed);
            out.put("testedAt", TimeUtil.now());
            if (r.code == 0) {
                List<String> branches = new ArrayList<>();
                for (String line : r.out.split("\\R")) {
                    int idx = line.indexOf("refs/heads/");
                    if (idx >= 0) {
                        // add by ydlixd 20261210 命名规范：原名 b 改为 branchName（YY-NAME-02）
                        String branchName = line.substring(idx + "refs/heads/".length()).trim();
                        if (!branchName.isEmpty() && !branches.contains(branchName)) branches.add(branchName);
                    }
                }
                Collections.sort(branches);
                String def = branches.contains("main") ? "main"
                        : (branches.contains("master") ? "master" : (branches.isEmpty() ? "" : branches.get(0)));
                out.put("ok", true);
                out.put("branchCount", branches.size());
                out.put("branches", branches.size() > 30 ? branches.subList(0, 30) : branches);
                out.put("defaultBranch", def);
                out.put("message", branches.isEmpty()
                        ? "连接成功（仓库可访问，但未发现分支，请确认地址与权限）"
                        : "连接成功：共 " + branches.size() + " 个分支");
                return out;
            }
            String reason = explain(r);
            out.put("ok", false);
            out.put("message", reason);
            return out;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", false);
            out.put("elapsedMs", (int) (System.currentTimeMillis() - t0));
            // add by ydlixd 20261222 修复 SEC-19（R-01d）：原实现把 e.getMessage() 回显给前端
            // （即使经过 GitCli.maskPaths 掩码，仍可能带出内部类名 / 网关信息）。
            // 对外只给固定文案 + 异常类型码，详情仅落服务端日志。
            log.warn("仓库连通性测试异常 url={}：{}", url, e.getMessage(), e);
            out.put("message", "连通性测试失败（原因码：" + e.getClass().getSimpleName() + "），详情见服务日志");
            return out;
        } finally {
            if (cred != null) {
                try {
                    Files.deleteIfExists(cred);
                } catch (Exception e) {
                    log.warn("临时 git 凭据文件删除失败，请手工清理：{}（{}）", cred, e.getMessage());
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // SVN 探测
    // ------------------------------------------------------------------

    /**
     * SVN 探测（add by ydlixd 20261210）：svn info 判断地址与凭据，svn ls 列出可扫描路径。
     * 返回结构与 Git 保持一致（ok/message/elapsedMs/branchCount/branches/defaultBranch），
     * 前端连通性测试区无需为两种仓库写两套展示逻辑。
     */
    private Map<String, Object> probeSvn(String url, String username, String password) {
        try {
            // 返回结构与 Git 保持一致（ok/message/elapsedMs/branchCount/branches/defaultBranch），
            // 前端连通性测试区无需为两种仓库写两套展示逻辑
            return svnSource.probe(url, username, password);
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ok", false);
            // add by ydlixd 20261222 修复 SEC-19（R-01e）：与 Git 分支同口径，异常详情仅落日志，
            // 对外只给固定文案 + 异常类型码（maskPaths 只是兜底掩码，不能替代脱敏）。
            log.warn("SVN 连通性测试异常 url={}：{}", url, e.getMessage(), e);
            out.put("message", "连通性测试失败（原因码：" + e.getClass().getSimpleName() + "），详情见服务日志");
            out.put("testedAt", TimeUtil.now());
            return out;
        }
    }

    /** 带超时的 git 调用（避免 ls-remote 卡死拖住请求线程）。 */
    private GitCli.Result runWithTimeout(List<String> cmd, int timeoutSeconds) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(cmd).redirectErrorStream(true);
        pb.environment().put("GIT_TERMINAL_PROMPT", "0");      // 不弹交互式口令提示
        pb.environment().put("GIT_ASKPASS", "echo");
        pb.environment().put("SSH_ASKPASS", "echo");
        pb.environment().put("GIT_CONFIG_NOSYSTEM", "1");
        Process proc = pb.start();
        String out = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        boolean ok = proc.waitFor(Math.max(3, timeoutSeconds), java.util.concurrent.TimeUnit.SECONDS);
        if (!ok) {
            proc.destroyForcibly();
            return GitCli.of(-1, "连接超时（超过 " + timeoutSeconds + " 秒）：请检查地址、网络或代理设置");
        }
        return GitCli.of(proc.exitValue(), out);
    }

    /** 把 git 的英文报错翻译成可操作的中文提示。 */
    private String explain(GitCli.Result r) {
        String out = r.out == null ? "" : r.out;
        String low = out.toLowerCase(Locale.ROOT);
        String detail = GitCli.maskPaths(out.length() > 300 ? out.substring(0, 300) : out);
        if (low.contains("authentication failed") || low.contains("invalid credentials")
                || low.contains("could not read username") || low.contains("401")) {
            return "认证失败：用户名或密码/令牌不正确，或该账号无此仓库权限。";
        }
        if (low.contains("repository not found") || low.contains("not found") || low.contains("404")) {
            return "仓库不存在或无权限：请确认地址拼写与账号可见范围。";
        }
        if (low.contains("could not resolve host") || low.contains("name or service not known")
                || low.contains("temporary failure in name resolution")) {
            return "域名解析失败：请检查 Git 地址主机名与 DNS/网络连通性。";
        }
        if (low.contains("connection refused") || low.contains("failed to connect")
                || low.contains("connection timed out") || low.contains("operation timed out")) {
            return "无法连接到服务器：请检查端口、防火墙或代理设置。";
        }
        if (low.contains("ssl") || low.contains("certificate")) {
            return "HTTPS 证书校验失败：请确认使用受信任证书（自签名需由运维统一配置信任）。";
        }
        if (low.contains("permission denied (publickey)")) {
            return "SSH 公钥认证失败：本系统仅支持 http/https，请改用 http(s) 地址。";
        }
        // add by ydlixd 20261222 修复 SEC-19（R-01h）：原来是 "连接失败：" + detail，
        // detail 是 git 的原始 stderr（含 --git-dir / credential.helper 等命令行里的本机路径）。
        // 未命中已知特征时只给固定文案 + 原因码，原文仅落服务端日志。
        log.warn("仓库连接失败（未归类）：{}", detail);
        return "连接失败：请检查地址、网络与凭据（原因码：GIT_CONNECT_FAILED，详情见服务日志）";
    }

    // ------------------------------------------------------------------
    // 增删改
    // ------------------------------------------------------------------

    public Repo create(Map<String, Object> body) {
        Long projectId = asLong(body.get("projectId"));
        Project project = projectId == null ? null : projectMapper.getProject(projectId);
        if (project == null) throw new BizException("请选择所属项目");
        String name = str(body.get("name")).trim();
        String url = str(body.get("gitUrl")).trim();
        String repoType = normalizeType(body.get("repoType"));
        if (name.isEmpty()) throw new BizException("仓库名称不能为空");
        if (url.isEmpty()) throw new BizException(typeLabel(repoType) + " 地址不能为空");
        checkUrl(repoType, url);
        if (mapper.getByName(projectId, name) != null) throw new BizException("同一项目下已存在同名仓库");
        // 新增仓库必须连通性测试通过（add by ydlixd 20261208）
        ensureReachable(repoType, url, str(body.get("username")).trim(), str(body.get("password")), null);

        Repo r = new Repo();
        r.setProjectId(projectId);
        r.setName(cut(name, 200));
        r.setRepoType(repoType);
        r.setGitUrl(cut(url, 1000));
        // 分支/路径不再在仓库接入中维护：扫描时必选（见 GitCacheService.requireBranch / SvnSourceService.requirePath）
        r.setBranch(null);
        r.setUsername(cut(str(body.get("username")).trim(), 200));
        r.setCredential(secretBox.encrypt(str(body.get("password"))));
        r.setRemark(cut(str(body.get("remark")), 1000));
        r.setEnabled(!Boolean.FALSE.equals(body.get("enabled")));
        r.setCreatedAt(TimeUtil.now());
        r.setUpdatedAt(TimeUtil.now());
        mapper.insertRepo(r);
        return get(r.getId());
    }

    public void update(Long id, Map<String, Object> body) {
        Repo r = mapper.getRepo(id);
        if (r == null) throw new BizException("仓库不存在");
        r.setRepoType(normalizeType(r.getRepoType()));
        if (body.containsKey("projectId")) {
            Long projectId = asLong(body.get("projectId"));
            if (projectId == null || projectMapper.getProject(projectId) == null) throw new BizException("请选择所属项目");
            r.setProjectId(projectId);
        }
        if (body.containsKey("name")) {
            String name = str(body.get("name")).trim();
            if (name.isEmpty()) throw new BizException("仓库名称不能为空");
            Repo exist = mapper.getByName(r.getProjectId(), name);
            if (exist != null && !exist.getId().equals(id)) throw new BizException("同一项目下已存在同名仓库");
            r.setName(cut(name, 200));
        }
        boolean connectivityChanged = false;
        // 仓库类型变化（Git ↔ SVN）等价于地址语义变化，必须重新测连通性
        if (body.containsKey("repoType")) {
            String type = normalizeType(body.get("repoType"));
            if (!type.equals(r.getRepoType())) {
                r.setRepoType(type);
                connectivityChanged = true;
            }
        }
        String newUrl = r.getGitUrl();
        if (body.containsKey("gitUrl")) {
            String url = str(body.get("gitUrl")).trim();
            if (url.isEmpty()) throw new BizException(typeLabel(r.getRepoType()) + " 地址不能为空");
            connectivityChanged = connectivityChanged
                    || !url.equals(r.getGitUrl() == null ? "" : r.getGitUrl().trim());
            newUrl = url;
        }
        checkUrl(r.getRepoType(), newUrl);
        r.setGitUrl(cut(newUrl, 1000));
        r.setBranch(null);   // 分支改由扫描时选择，仓库接入不再保存
        if (body.containsKey("username")) {
            String un = cut(str(body.get("username")).trim(), 200);
            if (!un.equals(r.getUsername() == null ? "" : r.getUsername())) connectivityChanged = true;
            r.setUsername(un);
        }
        // 口令留空表示保持原值；填写则覆盖
        String password = str(body.get("password"));
        if (!password.isEmpty()) {
            connectivityChanged = true;
            r.setCredential(secretBox.encrypt(password));
        }
        if (Boolean.TRUE.equals(body.get("clearCredential"))) {
            connectivityChanged = true;
            r.setCredential(null);
        }
        if (body.containsKey("remark")) r.setRemark(cut(str(body.get("remark")), 1000));
        if (body.get("enabled") != null) r.setEnabled(!Boolean.FALSE.equals(body.get("enabled")));
        // 只有「类型 / 地址 / 用户名 / 口令」发生变化时才重新测连通性；
        // 仅改名称、备注、启用状态不触网，避免网络波动导致日常维护被卡住。
        if (connectivityChanged) {
            String pwd = password;
            if (pwd.isEmpty() && r.getCredential() != null && !r.getCredential().isEmpty()) {
                try {
                    pwd = secretBox.decrypt(r.getCredential());
                } catch (Exception ignored) {
                    pwd = "";
                }
            }
            ensureReachable(r.getRepoType(), newUrl, r.getUsername() == null ? "" : r.getUsername(), pwd, null);
        }
        r.setUpdatedAt(TimeUtil.now());
        // add by ydlixd 20261210 乐观锁：版本取自上面刚读出的仓库行；0 行说明期间有其他人改过，
        // 直接提示刷新重试，避免后写覆盖先写（正常路径仍一次成功）。
        // add by ydlixd 20261210 乐观锁（BANK-007）修正：此前版本一律取库里刚读出的值，
        // 等于永远命中，客户端拿旧版本提交也不会被拒。改为「客户端携带的 version 优先」。
        if (body.get("version") != null) {
            try { r.setVersion(Integer.valueOf(String.valueOf(body.get("version")))); }
            catch (NumberFormatException ignore) { /* 非法版本号按库内版本处理 */ }
        }
        if (mapper.updateRepo(r) == 0) {
            throw new BizException("数据已被他人修改，请刷新后重试");
        }
    }

    public void delete(Long id) {
        if (mapper.getRepo(id) == null) return;
        if (mapper.countTasks(id) > 0) throw new BizException("该仓库已有扫描记录，不能删除（可改为停用）");
        mapper.deleteRepo(id);
    }

    /** 保存前的连通性闸门：测不通就抛出业务异常，前端直接展示原因。 */
    private void ensureReachable(String repoType, String url, String username, String password, Long id) {
        if (!requireConnectivity) return;
        // 注意：不能用 Map.of(...) —— 它不接受 null 值，新增时 id 为 null 会直接 NPE。
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("repoType", normalizeType(repoType));
        req.put("gitUrl", url == null ? "" : url);
        req.put("username", username == null ? "" : username);
        req.put("password", password == null ? "" : password);
        if (id != null) req.put("id", id);
        Map<String, Object> r = testConnectivity(req);
        if (!Boolean.TRUE.equals(r.get("ok"))) {
            throw new BizException("连通性测试未通过，无法保存：" + r.get("message"));
        }
    }

    private static Long asLong(Object o) {
        if (o == null) return null;
        if (o instanceof Number n) return n.longValue();
        try { return Long.parseLong(String.valueOf(o).trim()); } catch (Exception e) { return null; }
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }

    private static String cut(String v, int n) { return v.length() <= n ? v : v.substring(0, n); }
}
