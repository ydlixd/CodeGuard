package com.cpcm.cr.service;

import com.cpcm.cr.entity.Finding;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 审计结果的分级、类别与来源展示口径（add by ydlixd 20261211）。
 *
 * <p><b>原问题</b>：{@code AuditService} 把「类别去重拼接」「主类别截取」「严重级别排序分」
 * 「来源展示名」这些纯口径逻辑与模型调用、暂存落库混在一个 1300 余行的类里，
 * 改口径必须读整条编排链路，也无法单测。
 *
 * <p><b>新行为</b>：收敛为无状态工具类，行为与原实现逐字一致。多处口径（报告、推送提交说明、
 * 文件挑选排序）共用同一份实现，避免「同一字段两套解释」。
 */
public final class AuditLabels {

    /** 类别之间的分隔符（多类别以「、」连接，兼容历史数据里的其它写法）。 */
    private static final String[] CATEGORY_SEPARATORS = {"、", ",", "，", "/", " "};

    /** 类别列的长度上限（与 change.category 列宽一致）。 */
    private static final int CATEGORY_MAX = 300;

    private AuditLabels() { }

    /** 文件命中问题的类别（去重后以「、」连接），用于推送时按类别分组提交。 */
    public static String categoriesOf(List<Finding> findings) {
        Set<String> set = new LinkedHashSet<>();
        if (findings != null) {
            for (Finding f : findings) {
                String c = f == null ? "" : s(f.getCategory()).trim();
                if (!c.isEmpty()) set.add(c);
            }
        }
        String joined = String.join("、", set);
        return cut(joined.isEmpty() ? "其他" : joined, CATEGORY_MAX);
    }

    /** 主类别：多类别时取第一个，保证分组数量可控（完整类别写进提交说明）。 */
    public static String primaryCategory(String category) {
        String c = s(category).trim();
        if (c.isEmpty()) return "其他";
        for (String sep : CATEGORY_SEPARATORS) {
            int i = c.indexOf(sep);
            if (i > 0) return c.substring(0, i).trim();
        }
        return c;
    }

    /** 严重级别的排序分（高 3 / 中 2 / 低 1 / 其它 0），用于挑选优先修复的文件。 */
    public static int severityScore(String severity) {
        if (severity == null) return 0;
        return switch (severity) {
            case "高" -> 3;
            case "中" -> 2;
            case "低" -> 1;
            default -> 0;
        };
    }

    /** 来源展示名（与扫描任务列表、报告口径一致）。 */
    public static String sourceLabel(String sourceType) {
        if ("svn".equals(sourceType)) return "SVN 仓库";
        if ("git".equals(sourceType)) return "Git 仓库";
        return "压缩包";
    }

    /** 是否仓库类来源（Git / SVN）；压缩包为 {@code zip}。 */
    public static boolean isRepoSource(String sourceType) {
        return "git".equals(sourceType) || "svn".equals(sourceType);
    }

    private static String s(String v) {
        return v == null ? "" : v;
    }

    private static String cut(String v, int n) {
        if (v == null) return "";
        return v.length() <= n ? v : v.substring(0, n);
    }
}
