package com.cpcm.cr.service;

import com.cpcm.cr.entity.Finding;
import com.cpcm.cr.util.CommentFilter;
import com.cpcm.cr.util.SecretsMasker;

import java.io.File;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;

/**
 * 问题明细的构造与定位（add by ydlixd 20261211）。
 *
 * <p><b>原问题</b>：{@code ScanService} 已膨胀到 2700 余行，问题构造、行号定位、证据截取、
 * 注释区间判断这些「与扫描流程无关」的细节混在主流程里，既难单测也难复用。
 *
 * <p><b>新行为</b>：把这几件事抽成无状态的工具类。行为完全不变：
 * 证据统一脱敏后截断（4000 字）、片段截断（2000 字）、行号按 {@code \n} 计数、
 * 片段取命中所在行并截断 200 字。抽出来之后可以独立测试，主流程只负责调用。
 */
public final class FindingFactory {

    /** 证据入库前的最大长度（脱敏后截断）。 */
    static final int MAX_EVIDENCE = 4000;
    /** 片段入库前的最大长度。 */
    static final int MAX_SNIPPET = 2000;
    /** 单行片段的最大长度。 */
    static final int MAX_LINE_SNIPPET = 200;

    private FindingFactory() { }

    /**
     * 构造一条问题明细。
     *
     * <p>证据在入库前统一脱敏：报告、预览、导出都直接引用这里的文本，
     * 避免明文口令与连接串二次外泄。
     */
    public static Finding of(String taskId, String skillId, String ruleId, String severity, String category,
                             String side, String title, String basis, String description,
                             String filePath, int lineNo, String evidence, String remediation) {
        Finding f = new Finding();
        f.setTaskId(taskId);
        f.setSkillId(skillId);
        f.setRuleId(ruleId);
        f.setSeverity(severity);
        f.setCategory(category);
        f.setSide(side);
        f.setTitle(title);
        f.setBasis(basis);
        f.setDescription(description);
        f.setFilePath(filePath);
        f.setLineNo(lineNo);
        String masked = SecretsMasker.mask(evidence == null ? "" : evidence);
        f.setEvidence(truncate(masked, MAX_EVIDENCE));
        f.setRemediation(remediation);
        f.setAttribute("存量");
        f.setSnippet(truncate(masked, MAX_SNIPPET));
        return f;
    }

    /**
     * 命中位置对应的行号（从 1 开始）。
     *
     * <p>口径与原先一致：只按 {@code \n} 计数，{@code \r\n} 不额外加行。
     */
    public static int lineOf(String content, int pos) {
        if (content == null || content.isEmpty()) return 1;
        int line = 1;
        int limit = Math.min(pos, content.length());
        for (int i = 0; i < limit; i++) {
            if (content.charAt(i) == '\n') line++;
        }
        return line;
    }

    /**
     * 命中位置所在的整行片段（去掉首尾空白，最多 {@value #MAX_LINE_SNIPPET} 字）。
     */
    public static String snippet(String content, int pos) {
        if (content == null || content.isEmpty()) return "";
        int safePos = Math.max(0, Math.min(pos, content.length() - 1));
        int start = content.lastIndexOf('\n', Math.max(0, safePos - 1)) + 1;
        int end = content.indexOf('\n', safePos);
        if (end < 0) end = content.length();
        return content.substring(start, Math.min(end, start + MAX_LINE_SNIPPET)).trim();
    }

    /**
     * 单文件注释区间，按文件缓存。
     *
     * <p>一轮扫描里多个技能、多条规则都会匹配同一份内容，注释区间只需算一次。
     * 关闭「忽略注释」或文件类型没有可识别的注释语法时返回 null，命中判定与升级前一致。
     */
    public static CommentFilter.CommentMap commentMap(Map<File, CommentFilter.CommentMap> cache,
                                                     File file, String rel, String content,
                                                     boolean ignoreComments) {
        if (!ignoreComments) return null;
        if (cache == null) return CommentFilter.of(rel, content);
        return cache.computeIfAbsent(file, k -> CommentFilter.of(rel, content));
    }

    /**
     * 第一个「不在注释里」的命中位置。
     *
     * <p>全部命中都落在注释里时返回 -1，并把被忽略的次数累计到 {@code skipped}（可为 null），
     * 扫描日志据此给出合计，便于核对「注释不检测」的口径。
     */
    public static int firstCodeMatch(Matcher m, CommentFilter.CommentMap comments, AtomicInteger skipped) {
        while (m.find()) {
            if (comments == null || !comments.isCommented(m.start())) return m.start();
            if (skipped != null) skipped.incrementAndGet();
        }
        return -1;
    }

    private static String truncate(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
