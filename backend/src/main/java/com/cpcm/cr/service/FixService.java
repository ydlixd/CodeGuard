package com.cpcm.cr.service;

import com.cpcm.cr.common.BizException;
import com.cpcm.cr.config.AppPaths;
import com.cpcm.cr.entity.*;
import com.cpcm.cr.mapper.FixMapper;
import com.cpcm.cr.mapper.RepoMapper;
import com.cpcm.cr.mapper.ScanMapper;
import com.cpcm.cr.util.PathRules;
import com.cpcm.cr.util.TimeUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 自动修复 / 复核 / 复扫 / 推送 全流程。
 *
 * <p>流程：
 * <ol>
 *   <li><b>修复</b>：把本次扫描的源码取到独立工作区（{@code data/fix/<会话号>/src}），
 *       按 {@link FixEngine} 的可自动修复规则直接改源码，并保留原始副本与 unified diff；</li>
 *   <li><b>复核</b>：页面上逐文件查看差异，人工确认通过（或不通过退回）；</li>
 *   <li><b>复扫</b>：把修复后的代码打包成新任务重新扫描，与原任务形成"第 N 次"对比；</li>
 *   <li><b>推送</b>：复扫通过（默认高危 = 0）后，Git 任务自动提交并推送回仓库；
 *       压缩包任务则可下载修复后的代码包。</li>
 * </ol>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FixService {

    private final FixMapper fixMapper;
    private final ScanMapper scanMapper;
    private final RepoMapper repoMapper;
    private final ScanService scanService;
    private final RepoService repoService;
    private final GitPublisher gitPublisher;
    private final AppPaths paths;

    /** 复扫"通过"的高危上限（仅用于结果说明，不再阻塞推送/复扫）。 */

    private static final Set<String> ACTIVE = Set.of("RUNNING", "READY", "REVIEWED", "RESCANNING", "RESCANNED");

    // ------------------------------------------------------------------
    // 1. 发起修复
    // ------------------------------------------------------------------

    /** 创建（或复用进行中的）修复会话，随后由控制器触发 {@link #run(String)} 异步执行。 */
    public FixSession start(String taskId, String operator) {
        ScanTask task = scanMapper.getTask(taskId);
        if (task == null) throw new BizException("扫描任务不存在");
        FixSession exist = fixMapper.latestByTask(taskId);
        if (exist != null && ACTIVE.contains(exist.getStatus())) return exist;

        FixSession s = new FixSession();
        s.setId("FIX" + new java.text.SimpleDateFormat("yyyyMMddHHmmss").format(new Date())
                + "-" + UUID.randomUUID().toString().substring(0, 4));
        s.setTaskId(taskId);
        s.setProjectId(task.getProjectId());
        s.setRepoId(task.getRepoId());
        s.setSourceType(task.getSourceType());
        s.setStatus("RUNNING");
        s.setWorkspace(Paths.get(paths.getDataDir(), "fix", s.getId(), "src").toAbsolutePath().toString());
        s.setAutoFixed(0);
        s.setManualCount(0);
        s.setFileCount(0);
        s.setStartedBy(operator);
        s.setPassRule("流程：复核通过 → 推送仓库 → 推送成功后复扫验证（从 Git 拉取最新代码）；"
                + "复扫只核对自动修复项：全部验证消失且未引入新问题即通过，需人工处理项不计入判定");
        s.setMessage("正在准备修复工作区");
        s.setCreatedAt(TimeUtil.now());
        fixMapper.insertSession(s);
        return s;
    }

    @Async
    public void run(String sessionId) {
        FixSession s = fixMapper.getSession(sessionId);
        ScanTask task = scanMapper.getTask(s.getTaskId());
        Path root = Paths.get(s.getWorkspace()).getParent();       // data/fix/<id>
        try {
            event(sessionId, 10, "准备源码", "正在准备修复工作区");
            deleteTree(root);
            Files.createDirectories(root.resolve("src"));
            Files.createDirectories(root.resolve("orig"));
            Files.createDirectories(root.resolve("diffs"));
            prepareSource(task, root);
            event(sessionId, 40, "应用修复", "开始按规则修复");
            log(sessionId, "INFO", "修复", "源码已就绪：" + root.resolve("src"));

            List<Finding> findings = scanMapper.listFindings(task.getId());
            if (findings.isEmpty()) {
                finish(s, "READY", "该任务没有问题记录，无需修复", 0, 0, 0);
                event(sessionId, 100, "完成", "无需修复");
                return;
            }
            // 按文件归组
            Map<String, List<Finding>> byFile = new LinkedHashMap<>();
            for (Finding f : findings) {
                String rel = safeRel(f.getFilePath());
                if (rel == null) { byFile.computeIfAbsent("", k -> new ArrayList<>()).add(f); continue; }
                byFile.computeIfAbsent(rel, k -> new ArrayList<>()).add(f);
            }

            int seq = 0, auto = 0, manual = 0, changedFiles = 0;
            Path srcRoot = root.resolve("src");
            for (Map.Entry<String, List<Finding>> e : byFile.entrySet()) {
                String rel = e.getKey();
                List<Finding> fs = e.getValue();
                if (rel.isEmpty() || rel.startsWith("（")) {              // 项目级问题（目录/配置缺失等）
                    for (Finding f : fs) {
                        saveItem(s, ++seq, f, "MANUAL", "", "",
                                "问题定位在项目级（如缺少测试目录、ESLint/质量门禁配置），请人工处理");
                        manual++;
                    }
                    continue;
                }
                Path file = srcRoot.resolve(rel).normalize();
                if (!file.startsWith(srcRoot) || !Files.isRegularFile(file)) {
                    for (Finding f : fs) {
                        saveItem(s, ++seq, f, "MANUAL", "", "", "修复工作区中未找到该文件，请人工确认");
                        manual++;
                    }
                    continue;
                }
                String before;
                try {
                    if (Files.size(file) > 4L * 1024 * 1024) throw new IOException("文件超过 4MB");
                    before = Files.readString(file, StandardCharsets.UTF_8);
                } catch (Exception ex) {
                    for (Finding f : fs) {
                        saveItem(s, ++seq, f, "MANUAL", "", "", "文件无法按文本读取（" + ex.getMessage() + "），请人工处理");
                        manual++;
                    }
                    continue;
                }
                FixEngine.Result r = FixEngine.fix(rel, before, fs, s.getStartedBy(), today());
                Set<String> fixedSkills = new HashSet<>();
                for (FixEngine.Applied a : r.applied) fixedSkills.add(a.skillId);
                boolean changed = r.changed() && !r.content.equals(before);
                if (changed) {
                    Path orig = root.resolve("orig").resolve(rel).normalize();
                    Files.createDirectories(orig.getParent());
                    Files.writeString(orig, before, StandardCharsets.UTF_8);
                    Files.writeString(file, r.content, StandardCharsets.UTF_8);
                    Path diff = root.resolve("diffs").resolve(rel + ".diff").normalize();
                    Files.createDirectories(diff.getParent());
                    Files.writeString(diff, FixEngine.unifiedDiff(rel, before, r.content), StandardCharsets.UTF_8);
                    changedFiles++;
                }
                for (FixEngine.Applied a : r.applied) {
                    if ("LOGGER".equals(a.skillId) || "FORMAT".equals(a.skillId)) {
                        saveSynthetic(s, ++seq, rel, a);
                        if (changed) auto++;
                        continue;
                    }
                    Finding any = fs.stream().filter(f -> a.skillId.equals(f.getSkillId())).findFirst().orElse(fs.get(0));
                    saveItem(s, ++seq, any, changed ? "AUTO_FIXED" : "MANUAL", a.beforeSample, a.afterSample,
                            a.title + "：" + a.note);
                    if (changed) auto++; else manual++;
                }
                String skipReason = r.skipped.isEmpty() ? null : r.skipped.get(0);
                for (Finding f : fs) {
                    if (!fixedSkills.contains(f.getSkillId())) {
                        saveItem(s, ++seq, f, "MANUAL", cut(f.getEvidence()), "",
                                skipReason != null ? "未自动修复：" + skipReason
                                        : "该规则暂不支持自动修复，请按整改建议人工处理");
                        manual++;
                    }
                }
            }
            String summary;
            if (auto == 0 && manual > 0) {
                summary = "本次没有可自动修复的问题：共 " + manual + " 条问题均需人工处理"
                        + "（自动修复仅覆盖 EXC-01/LOG-01/LOG-02/TX-01/SEC-03/QA-04/FE-QA-02；"
                        + "若这些规则已被前一轮修复，则本轮无可自动修改项），请按下方「需人工」清单逐条整改";
            } else if (auto == 0) {
                summary = "没有需要处理的问题";
            } else {
                summary = "自动修复 " + auto + " 处，需人工处理 " + manual + " 处，涉及 " + changedFiles + " 个文件";
            }
            finish(s, "READY", summary, auto, manual, changedFiles);
            log(sessionId, "INFO", "修复", "完成：自动 " + auto + " 处，人工 " + manual + " 处，变更文件 " + changedFiles);
            event(sessionId, 100, "完成", "修复完成，等待复核");
        } catch (Exception e) {
            // add by ydlixd 20261208 修复 P3-4（二次审计终版）：改为参数化日志，避免字符串拼接与
            // “日志级别关闭时仍拼接”的开销，同时异常对象仍作为最后一个参数打印堆栈。
            log.error("修复失败 sessionId={}", sessionId, e);
            s.setStatus("FAILED");
            s.setMessage("修复失败：" + e.getMessage());
            s.setFinishedAt(TimeUtil.now());
            saveSession(s);
            event(sessionId, 100, "失败", e.getMessage());
        }
    }

    // ------------------------------------------------------------------
    // 2. 复核
    // ------------------------------------------------------------------

    /**
     * 复核。默认要求「复核人 ≠ 发起人」（双人复核）；管理员在只有自己一个账号时，
     * 可带 {@code overrideSelfReview=true} 显式自审，避免流程卡死。
     */
    public void review(String sessionId, boolean approved, String comment, String operator, boolean overrideSelfReview) {
        FixSession s = must(sessionId);
        if (!overrideSelfReview && operator != null && s.getStartedBy() != null && operator.equals(s.getStartedBy())) {
            throw new BizException("复核人不能是本次修复的发起人（发起人：" + s.getStartedBy()
                    + "），请由其他人复核；如确需单人操作，可用管理员账号勾选「管理员自审」后提交");
        }
        if (!"READY".equals(s.getStatus()) && !"REVIEW_REJECTED".equals(s.getStatus())) {
            throw new BizException("当前状态（" + statusText(s.getStatus()) + "）不能复核");
        }
        s.setStatus(approved ? "REVIEWED" : "REVIEW_REJECTED");
        s.setReviewBy(operator == null ? "" : operator + (overrideSelfReview ? "（自审）" : ""));
        s.setReviewAt(TimeUtil.now());
        s.setMessage(approved ? "复核通过" + (comment == null || comment.isBlank() ? "" : "：" + cut(comment))
                : "复核驳回" + (comment == null || comment.isBlank() ? "" : "：" + cut(comment)));
        saveSession(s);
        event(sessionId, 100, approved ? "复核通过" : "复核驳回", s.getMessage());
    }

    /** 兼容旧调用：不允许自审。 */
    public void review(String sessionId, boolean approved, String comment, String operator) {
        review(sessionId, approved, comment, operator, false);
    }

    // ------------------------------------------------------------------
    // 3. 复扫
    // ------------------------------------------------------------------

    public FixSession rescan(String sessionId) {
        FixSession s = must(sessionId);
        // add by ydlixd 20261210：SVN 任务暂不支持自动推送，复扫流程（推送后验证）不适用
        if ("svn".equals(s.getSourceType())) {
            throw new BizException("SVN 任务暂不支持自动推送与推送后复扫，请在「扫描任务」中重新发起扫描验证");
        }
        if (!"git".equals(s.getSourceType()) || s.getRepoId() == null) {
            throw new BizException("压缩包任务没有可推送的仓库，不支持复扫；请直接下载修复后的代码");
        }
        if (!Set.of("PUSHED", "RESCAN_FAILED").contains(s.getStatus())) {
            throw new BizException("请先推送仓库，推送成功后再发起复扫验证");
        }
        try {
            // 复扫从 Git 重新拉取最新代码（即刚推送的修复结果），不再复用本地工作区
            ScanTask t = scanService.createRescanTask(s.getTaskId());
            s.setRescanTaskId(t.getId());
            s.setStatus("RESCANNING");
            s.setMessage("已发起复扫任务 " + t.getId() + "（从 Git 拉取最新代码）");
            saveSession(s);
            event(sessionId, 50, "复扫", "已创建复扫任务 " + t.getId() + "，将重新拉取仓库最新代码");
            scanService.run(t.getId(), null, null, null, null);
            return s;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException("复扫失败：" + e.getMessage());
        }
    }

    // ------------------------------------------------------------------
    // 4. 复扫结束：判定通过 / 自动推送
    // ------------------------------------------------------------------

    /**
     * 复扫结束判定。
     *
     * <p><b>只看自动修复项</b>：把本次会话中被自动修复的问题指纹，与复扫结果比对——
     * <ul>
     *   <li>已验证消失：自动修复项在复扫结果中不再出现；</li>
     *   <li>仍存在：自动修复项仍然命中（说明改动没生效或换了个位置）；</li>
     *   <li>新增：复扫出现原任务没有的问题（改动引入了新问题）；</li>
     *   <li>需人工：本次未自动修复的问题，<b>不计入通过判定</b>。</li>
     * </ul>
     * 通过 = 仍存在 0 且 新增 0。若本次没有任何自动修复项，则视为"无需判定"（不会自动推送）。
     */
    public void onScanFinished(String taskId) {
        FixSession s = fixMapper.byRescanTask(taskId);
        if (s == null) return;
        ScanTask t = scanMapper.getTask(taskId);
        if (t == null) return;
        if (!"DONE".equals(t.getStatus())) {
            s.setStatus("RESCAN_FAILED");
            s.setMessage("复扫任务失败：" + t.getMessage());
            saveSession(s);
            return;
        }
        Set<String> fixedSet = new LinkedHashSet<>();
        int manualIgnored = 0;
        for (FixItem i : fixMapper.listItems(s.getId())) {
            if ("AUTO_FIXED".equals(i.getAction()) && i.getFingerprint() != null && !i.getFingerprint().isBlank()) {
                fixedSet.add(i.getFingerprint());
            } else if (!"AUTO_FIXED".equals(i.getAction())) {
                manualIgnored++;
            }
        }
        Set<String> rescanSet = fingerprints(scanMapper.listFindings(taskId));
        Set<String> originalSet = fingerprints(scanMapper.listFindings(s.getTaskId()));

        int stillPresent = 0;
        for (String fp : fixedSet) if (rescanSet.contains(fp)) stillPresent++;
        int introduced = 0;
        for (String fp : rescanSet) if (!originalSet.contains(fp) && !fixedSet.contains(fp)) introduced++;
        int verified = fixedSet.size() - stillPresent;

        boolean nothingToVerify = fixedSet.isEmpty();
        // 通过口径：只核对「自动修复项」——全部消失且未引入新问题即通过；
        // 需人工整改的问题（含高/中危）不计入判定，复核人可在页面上自行决定是否继续整改。
        boolean pass = (introduced == 0) && (nothingToVerify || stillPresent == 0);

        s.setVerifiedFixed(verified);
        s.setStillPresent(stillPresent);
        s.setIntroduced(introduced);
        s.setManualIgnored(manualIgnored);
        s.setStatus(pass ? "RESCANNED" : "RESCAN_FAILED");
        if (pass) {
            s.setMessage(nothingToVerify
                    ? "复扫通过：本次没有自动修复项，复扫也未引入新问题；需人工整改的 " + manualIgnored
                      + " 项不参与判定，可继续按整改建议处理"
                    : "复扫通过：自动修复 " + fixedSet.size() + " 项已全部验证消失、未引入新问题"
                      + "（另有 " + manualIgnored + " 项需人工整改，不计入判定）");
        } else if (stillPresent > 0 && introduced == 0) {
            s.setMessage("复扫未通过：自动修复项仍有 " + stillPresent + " 项存在，请检查修复是否被覆盖或未生效");
        } else {
            s.setMessage("复扫未通过：本次引入了 " + introduced + " 项新问题，请确认修复方式后重新复核");
        }
        saveSession(s);
        event(s.getId(), 100, pass ? "复扫通过" : "复扫未通过", s.getMessage());
    }

    private static String fingerprintOf(String skillId, String ruleId, String relPath) {
        return s(skillId) + "|" + s(ruleId) + "|" + PathRules.displayPath(relPath);
    }

    /** 问题指纹：技能|规则|文件（行号会随修复漂移，故不纳入）。 */
    private Set<String> fingerprints(List<Finding> findings) {
        Set<String> out = new LinkedHashSet<>();
        for (Finding f : findings) {
            String rel = PathRules.displayPath(f.getFilePath());
            out.add(s(f.getSkillId()) + "|" + s(f.getRuleId()) + "|" + rel);
        }
        return out;
    }

    private static String s(String v) { return v == null ? "" : v; }

    // ------------------------------------------------------------------
    // 5. 推送
    // ------------------------------------------------------------------

    public FixSession push(String sessionId) {
        FixSession s = must(sessionId);
        // add by ydlixd 20261210：SVN 仓库不支持自动推送（本系统未实现 svn commit 凭据与冲突处理）
        if ("svn".equals(s.getSourceType())) {
            throw new BizException("SVN 任务暂不支持自动推送修复结果，请下载修复后的代码后手工提交到 SVN");
        }
        if (!"git".equals(s.getSourceType())) throw new BizException("压缩包扫描的任务没有可推送的仓库，请下载修复后的代码包");
        if (s.getRepoId() == null) throw new BizException("该任务未关联仓库，无法推送");
        // 复核通过即可推送；推送成功后状态置为 PUSHED，之后才能复扫
        if (!Set.of("REVIEWED", "PUSH_FAILED").contains(s.getStatus()) && !"SUCCESS".equals(s.getPushStatus())) {
            throw new BizException("请先完成复核通过，再推送仓库");
        }

        Repo repo = repoMapper.getRepo(s.getRepoId());
        if (repo == null) throw new BizException("关联仓库不存在");
        String password = repoService.password(repo);
        // 推送分支 = 本次扫描实际使用的分支（任务上的 git_branch），缺失时回退到仓库配置分支：
        // 扫哪个分支就推哪个分支，避免把修复误推到仓库默认分支。
        ScanTask original = scanMapper.getTask(s.getTaskId());
        String branch = original != null && original.getGitBranch() != null && !original.getGitBranch().isBlank()
                ? original.getGitBranch()
                : (repo.getBranch() == null ? "" : repo.getBranch());
        // add by ydlixd 20261210：按问题类别分别提交（同一类别一次 commit），全部提交后统一推送一次，
        // 便于在仓库历史里按类回看与回滚。类别取自该文件命中问题的分类。
        Map<String, String> categoryByFile = new LinkedHashMap<>();
        for (Finding f : scanMapper.listFindings(s.getTaskId())) {
            String rel = safeRel(f.getFilePath());
            String cat = f.getCategory() == null ? "" : f.getCategory().trim();
            if (rel == null || cat.isEmpty()) continue;
            categoryByFile.putIfAbsent(rel, cat);
        }
        Map<String, List<String>> byCategory = new LinkedHashMap<>();
        Map<String, List<String>> detail = new LinkedHashMap<>();
        for (FixItem item : fixMapper.listItems(s.getId())) {
            if (!"AUTO_FIXED".equals(item.getAction())) continue;
            String rel = safeRel(item.getFilePath());
            if (rel == null) continue;
            String cat = primaryCategory(categoryByFile.get(rel));
            byCategory.computeIfAbsent(cat, k -> new ArrayList<>()).add(rel);
            detail.computeIfAbsent(cat, k -> new ArrayList<>()).add(rel + "（" + s(item.getTitle()) + "）");
        }
        GitPublisher.PushResult r;
        if (byCategory.isEmpty()) {
            // 没有可识别类别的自动修复项时，退回整体提交，避免推送被卡住
            r = gitPublisher.commitAndPush(
                    Paths.get(s.getWorkspace()), branch, repo.getGitUrl(),
                    repo.getUsername(), password,
                    "fix: 修复代码审计问题（任务 " + s.getTaskId() + "，修复会话 " + s.getId()
                            + "，分支 " + (branch.isBlank() ? "默认" : branch) + "）");
        } else {
            List<GitPublisher.CommitGroup> groups = new ArrayList<>();
            for (Map.Entry<String, List<String>> e : byCategory.entrySet()) {
                StringBuilder msg = new StringBuilder();
                msg.append("fix(").append(e.getKey()).append("): 修复代码审计问题 - ").append(e.getKey()).append("\n\n");
                msg.append("任务：").append(s.getTaskId()).append("　修复会话：").append(s.getId())
                        .append("　分支：").append(branch.isBlank() ? "默认" : branch).append("\n\n");
                for (String line : detail.get(e.getKey())) msg.append("- ").append(line).append("\n");
                groups.add(new GitPublisher.CommitGroup(e.getKey(), e.getValue(), msg.toString()));
            }
            r = gitPublisher.commitAndPushGroups(Paths.get(s.getWorkspace()), branch, repo.getGitUrl(),
                    repo.getUsername(), password, groups);
        }
        s.setPushStatus(r.ok ? "SUCCESS" : "FAILED");
        s.setPushMessage(r.message);
        if (r.ok) {
            s.setStatus("PUSHED");
            s.setMessage("已推送：" + r.message);
        } else {
            s.setStatus("PUSH_FAILED");
            s.setMessage("推送失败：" + r.message);
        }
        s.setFinishedAt(TimeUtil.now());
        saveSession(s);
        event(sessionId, 100, r.ok ? "推送成功" : "推送失败", r.message);
        return s;
    }

    // ------------------------------------------------------------------
    // 6. 查询 / 下载
    // ------------------------------------------------------------------

    public List<FixSession> list(Long projectId) { return fixMapper.listSessions(projectId); }

    public FixSession get(String sessionId) { return fixMapper.getSession(sessionId); }

    public FixSession latestByTask(String taskId) { return fixMapper.latestByTask(taskId); }

    /** 修复过程事件（与扫描事件同表，按会话号关联）。 */
    public List<Map<String, Object>> events(String sessionId) {
        try { return scanMapper.listEvents(sessionId); }
        catch (Exception e) { return List.of(); }
    }

    /** 会话详情：会话 + 逐条修复记录 + 变更文件与差异。 */
    public Map<String, Object> detail(String sessionId) {
        FixSession s = must(sessionId);
        List<FixItem> items = fixMapper.listItems(sessionId);
        Path root = Paths.get(s.getWorkspace()).getParent();
        List<Map<String, Object>> files = new ArrayList<>();
        Path diffs = root.resolve("diffs");
        if (Files.isDirectory(diffs)) {
            try (Stream<Path> walk = Files.walk(diffs)) {
                walk.filter(Files::isRegularFile).sorted().forEach(p -> {
                    String rel = diffs.relativize(p).toString().replace('\\', '/');
                    if (rel.endsWith(".diff")) rel = rel.substring(0, rel.length() - 5);
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("path", rel);
                    try {
                        // add by ydlixd 20261210 命名规范：原名 d 改为 diffText（YY-NAME-02）
                        String diffText = Files.readString(p, StandardCharsets.UTF_8);
                        m.put("diff", diffText);
                        m.put("additions", diffText.lines().filter(l -> l.startsWith("+") && !l.startsWith("+++")).count());
                        m.put("deletions", diffText.lines().filter(l -> l.startsWith("-") && !l.startsWith("---")).count());
                    } catch (Exception ignored) {
                        m.put("diff", "");
                        m.put("additions", 0);
                        m.put("deletions", 0);
                    }
                    files.add(m);
                });
            } catch (IOException e) {
                // add by ydlixd 20261208 按二次审计结论补日志：diff 遍历失败会让前端看到空列表，
                // 记录 WARN 便于定位（不阻断详情接口）。
                log.warn("修复差异遍历失败，将返回空文件列表：{}", e.getMessage());
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("session", s);
        out.put("items", items);
        out.put("files", files);
        out.put("canReview", "READY".equals(s.getStatus()) || "REVIEW_REJECTED".equals(s.getStatus()));
        // 流程：复核通过 → 推送仓库（Git 任务）→ 推送成功后复扫验证（从 Git 拉取最新代码）
        out.put("canPush", "git".equals(s.getSourceType())
                && Set.of("REVIEWED", "PUSH_FAILED").contains(s.getStatus()));
        out.put("canRescan", "git".equals(s.getSourceType())
                && Set.of("PUSHED", "RESCAN_FAILED").contains(s.getStatus()));
        out.put("canDownload", Set.of("READY", "REVIEWED", "RESCANNED", "PUSHED", "PUSH_FAILED")
                .contains(s.getStatus()));
        // 推送目标分支：与本次扫描使用的分支一致（扫哪个分支推哪个分支）
        String pushBranch = "";
        try {
            ScanTask original = scanMapper.getTask(s.getTaskId());
            if (original != null && original.getGitBranch() != null && !original.getGitBranch().isBlank()) {
                pushBranch = original.getGitBranch();
            } else if (s.getRepoId() != null) {
                Repo repo = repoMapper.getRepo(s.getRepoId());
                if (repo != null && repo.getBranch() != null) pushBranch = repo.getBranch();
            }
        // add by ydlixd 20261208 原问题：解析推送分支的 catch 体为空，前端只能看到空分支，分不清“数据缺失”还是“查询异常”；
        // 现改为：记 DEBUG 保留 sessionId 与原因，失败时仍按默认空分支继续（不影响会话详情其余字段）。
        } catch (Exception e) {
            log.debug("解析修复会话的推送分支失败，按空分支返回 sessionId={}：{}", s.getId(), e.toString());
        }
        out.put("pushBranch", pushBranch);
        out.put("workspace", s.getWorkspace());
        return out;
    }

    public String diffOf(String sessionId, String relPath) {
        FixSession s = must(sessionId);
        Path diffs = Paths.get(s.getWorkspace()).getParent().resolve("diffs");
        Path f = diffs.resolve(safeRel(relPath) + ".diff").normalize();
        if (!f.startsWith(diffs) || !Files.isRegularFile(f)) throw new BizException("差异文件不存在");
        try {
            return Files.readString(f, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new BizException("读取差异失败：" + e.getMessage());
        }
    }

    /** 查看修复前/后的文件内容（复核时对照用）。 */
    public String fileContent(String sessionId, String relPath, String side) {
        FixSession s = must(sessionId);
        String rel = safeRel(relPath);
        if (rel == null) throw new BizException("非法文件路径");
        Path base = Paths.get(s.getWorkspace()).getParent();
        Path f = base.resolve("before".equals(side) ? "orig" : "src").resolve(rel).normalize();
        if (!f.startsWith(base) || !Files.isRegularFile(f)) throw new BizException("文件不存在");
        try {
            if (Files.size(f) > 4L * 1024 * 1024) throw new BizException("文件过大，请在差异中查看");
            return Files.readString(f, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new BizException("读取文件失败：" + e.getMessage());
        }
    }

    /** 打包修复后的源码（压缩包扫描可直接下载；Git 任务也可先看再决定）。 */
    public File download(String sessionId) {
        FixSession s = must(sessionId);
        if (!Set.of("READY", "REVIEWED", "RESCANNED", "PUSHED", "PUSH_FAILED").contains(s.getStatus())) {
            throw new BizException("当前状态不能下载修复后的代码包");
        }
        try {
            Path src = Paths.get(s.getWorkspace());
            if (!Files.isDirectory(src)) throw new BizException("修复工作区已丢失");
            Path out = Paths.get(s.getWorkspace()).getParent().resolve("codeguard-fixed-" + s.getId() + ".zip");
            zipDir(src, out);
            return out.toFile();
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            throw new BizException("打包失败：" + e.getMessage());
        }
    }

    // ------------------------------------------------------------------
    // 内部工具
    // ------------------------------------------------------------------

    /** 修复注释里的日期（业务时区）。 */
    private static String today() {
        return java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).toString();
    }

    private FixSession must(String sessionId) {
        FixSession s = fixMapper.getSession(sessionId);
        if (s == null) throw new BizException("修复会话不存在");
        return s;
    }

    /**
     * 带乐观锁保存修复会话（add by ydlixd 20261210）。
     *
     * <p>版本取自刚读出的会话行（must / getSession / byRescanTask）。UPDATE 影响 0 行说明期间
     * 会话已被其他人推进，抛 BizException（前端展示「数据已被他人修改，请刷新后重试」），
     * 避免后写覆盖先写；正常路径版本恰好匹配，仍一次成功。成功后同步内存版本号供后续保存。
     */
    private void saveSession(FixSession s) {
        if (s.getVersion() == null) s.setVersion(fixMapper.currentVersion(s.getId()));
        if (fixMapper.updateSession(s) == 0) {
            throw new BizException("数据已被他人修改，请刷新后重试");
        }
        s.setVersion((s.getVersion() == null ? 0 : s.getVersion()) + 1);
    }

    private void finish(FixSession s, String status, String message, int auto, int manual, int files) {
        s.setStatus(status);
        s.setMessage(message);
        s.setAutoFixed(auto);
        s.setManualCount(manual);
        s.setFileCount(files);
        s.setFinishedAt(TimeUtil.now());
        saveSession(s);
    }

    /** 记录不直接对应某条问题的辅助修复（日志框架注入、格式化）。 */
    private void saveSynthetic(FixSession s, int seq, String rel, FixEngine.Applied a) {
        FixItem i = new FixItem();
        i.setSessionId(s.getId());
        i.setSeq(seq);
        i.setSkillId(a.skillId);
        i.setRuleId(a.ruleId);
        i.setSeverity("提示");
        i.setTitle(a.title);
        i.setFilePath(rel);
        i.setLineNo(1);
        i.setAction("AUTO_FIXED");
        i.setBeforeText(cut(a.beforeSample));
        i.setAfterText(cut(a.afterSample));
        i.setNote(cut(a.note));
        i.setFingerprint(fingerprintOf(a.skillId, a.ruleId, rel));
        fixMapper.insertItem(i);
    }

    private void saveItem(FixSession s, int seq, Finding f, String action,
                          String before, String after, String note) {
        FixItem i = new FixItem();
        i.setSessionId(s.getId());
        i.setSeq(seq);
        i.setSkillId(f.getSkillId());
        i.setRuleId(f.getRuleId());
        i.setSeverity(f.getSeverity());
        i.setTitle(f.getTitle());
        i.setFilePath(PathRules.displayPath(f.getFilePath()));
        i.setLineNo(f.getLineNo());
        i.setAction(action);
        i.setBeforeText(cut(before));
        i.setAfterText(cut(after));
        i.setNote(cut(note));
        i.setFingerprint(fingerprintOf(f.getSkillId(), f.getRuleId(), i.getFilePath()));
        fixMapper.insertItem(i);
    }

    private void prepareSource(ScanTask task, Path fixRoot) throws Exception {
        Path work = Paths.get(paths.getWorkDir(), task.getId(), "src");
        if (Files.isDirectory(work)) {
            copyTree(work, fixRoot.resolve("src"));
            log(task.getId(), "INFO", "修复", "已复用扫描工作区源码");
            return;
        }
        scanService.prepareFixSource(task, fixRoot);
    }

    /** 主类别（add by ydlixd 20261210）：多类别取第一个，空值归入「其他」，用于推送时按类别分组。 */
    private static String primaryCategory(String category) {
        // add by ydlixd 20261210 命名规范：原名 c 改为 categoryText、i 改为 sepIndex（YY-NAME-02）
        String categoryText = category == null ? "" : category.trim();
        if (categoryText.isEmpty()) return "其他";
        for (String sep : new String[]{"、", ",", "，", "/", " "}) {
            int sepIndex = categoryText.indexOf(sep);
            if (sepIndex > 0) return categoryText.substring(0, sepIndex).trim();
        }
        return categoryText;
    }

    private static String safeRel(String relPath) {
        String rel = PathRules.displayPath(relPath);
        if (rel.isEmpty() || rel.startsWith("/") || rel.contains("..") || rel.contains(":")) return null;
        return rel;
    }

    private static String cut(String s) { return s == null ? "" : (s.length() > 1800 ? s.substring(0, 1800) + "…" : s); }

    private static String statusText(String st) {
        return Map.of("RUNNING", "修复中", "READY", "待复核", "REVIEWED", "复核通过",
                "REVIEW_REJECTED", "复核驳回", "RESCANNING", "复扫中", "RESCANNED", "复扫完成",
                "PUSHED", "已推送", "PUSH_FAILED", "推送失败", "FAILED", "失败",
                "RESCAN_FAILED", "复扫未通过").getOrDefault(st, st);
    }

    private void event(String sessionId, int progress, String stage, String message) {
        Map<String, Object> e = new HashMap<>();
        e.put("taskId", sessionId);
        e.put("ts", TimeUtil.now());
        e.put("progress", progress);
        e.put("stage", stage);
        e.put("message", message == null ? "" : message.replaceAll("[\\r\\n\\t]", " "));
        // add by ydlixd 20261208 原问题：进度事件写库失败被空 catch 吞掉，修复流程“卡在某一步”时前端无事件、日志无线索；
        // 现改为：记 DEBUG（不改 WARN，避免表异常时每个事件刷一行），主流程仍继续。
        try { scanMapper.insertEvent(e); } catch (Exception ex) {
            log.debug("写入修复会话进度事件失败 sessionId={}, stage={}：{}", sessionId, stage, ex.toString());
        }
    }

    private void log(String sessionId, String level, String stage, String message) {
        ScanLog l = new ScanLog();
        l.setTaskId(sessionId);
        l.setTs(TimeUtil.now());
        l.setLevel(level);
        l.setStage(stage);
        l.setMessage(message == null ? "" : message);
        // add by ydlixd 20261208 原问题：会话日志写库失败被空 catch 吞掉，修复失败时日志页会缺条目而无人知晓；
        // 现改为：记 DEBUG 带级别与阶段，主流程仍继续。
        try { scanMapper.insertLog(l); } catch (Exception ex) {
            log.debug("写入修复会话日志失败 sessionId={}, level={}, stage={}：{}", sessionId, level, stage, ex.toString());
        }
    }

    private void copyTree(Path from, Path to) throws IOException {
        try (Stream<Path> walk = Files.walk(from)) {
            for (Path p : (Iterable<Path>) walk::iterator) {
                Path target = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) Files.createDirectories(target);
                else {
                    Files.createDirectories(target.getParent());
                    Files.copy(p, target, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    private static void zipDir(Path srcDir, Path zipFile) throws IOException {
        Files.createDirectories(zipFile.getParent());
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(zipFile))) {
            try (Stream<Path> walk = Files.walk(srcDir)) {
                for (Path p : (Iterable<Path>) walk::iterator) {
                    if (Files.isDirectory(p)) continue;
                    String name = srcDir.relativize(p).toString().replace('\\', '/');
                    zos.putNextEntry(new ZipEntry(name));
                    Files.copy(p, zos);
                    zos.closeEntry();
                }
            }
        }
    }

    private void deleteTree(Path dir) {
        // add by ydlixd 20261211：与扫描 / 审计工作区清理统一到 WorkspaceCleaner
        com.cpcm.cr.util.WorkspaceCleaner.deleteTree(dir);
    }
}
