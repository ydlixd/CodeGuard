// add by ydlixd 20261210 复核：switch 已含 default 分支，规则按语法形态命中（未改逻辑）
package com.cpcm.cr.util;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 扫描类型与技能分类的匹配规则（支持多选）。
 *
 * <p>一次扫描可勾选多个类型，只跑「与所选类型匹配」的技能：
 * <ul>
 *   <li><b>安全扫描（专项子集）</b>：分类含「安全」的技能；</li>
 *   <li><b>组件扫描（专项子集）</b>：分类含「依赖」或「组件」的技能；</li>
 *   <li><b>代码扫描（全量）</b>：全部启用技能，包含安全与组件类规则。</li>
 * </ul>
 *
 * <p>多选时按"并集"处理：勾了安全 + 组件，就只跑这两类；勾了代码扫描则等同于全量。
 * 按关键字归类而不是写死技能 ID，技能包（skills 目录 ZIP）新增的规则也能自动落到对应类型；
 * 无法归类的自定义分类默认归到「代码扫描」，不会被静默丢弃。
 */
public final class ScanTypes {

    // add by ydlixd 20261210 命名规范：原名 SECURITY 改为 typeSecurity（YY-NAME-02）
    public static final String typeSecurity = "security";
    // add by ydlixd 20261210 命名规范：原名 CODE 改为 typeCode（YY-NAME-02）
    public static final String typeCode = "code";
    // add by ydlixd 20261210 命名规范：原名 COMPONENT 改为 typeComponent（YY-NAME-02）
    public static final String typeComponent = "component";

    private ScanTypes() { }

    /** 把逗号/分号/空格分隔的入参拆成规范化类型集合（去重、保序）。 */
    public static Set<String> parse(String raw) {
        Set<String> out = new LinkedHashSet<>();
        if (raw == null || raw.isBlank()) {
            out.add(typeCode);
            return out;
        }
        for (String part : raw.split("[,;\\s]+")) {
            if (part.isBlank()) continue;
            out.add(single(part));
        }
        if (out.isEmpty()) out.add(typeCode);
        return out;
    }

    /** 规范化单个类型：空值默认「代码扫描」，未知值按「代码扫描」处理。 */
    public static String single(String type) {
        if (type == null || type.isBlank()) return typeCode;
        // add by ydlixd 20261210 命名规范：原名 t 改为 typeText（YY-NAME-02）
        String typeText = type.trim().toLowerCase(Locale.ROOT);
        return switch (typeText) {
            case typeSecurity, "sec", "安全", "安全扫描" -> typeSecurity;
            case typeComponent, "comp", "组件", "组件扫描" -> typeComponent;
            default -> typeCode;
        };
    }

    /** 兼容旧调用：等价于 single。 */
    public static String normalize(String type) { return single(type); }

    /** 规范化并重新拼接为逗号列表，用于入库。 */
    public static String normalizeCsv(String raw) {
        return String.join(",", parse(raw));
    }

    /** 单个类型的展示名。 */
    public static String label(String type) {
        return switch (single(type)) {
            case typeSecurity -> "安全扫描";
            case typeComponent -> "组件扫描";
            default -> "代码扫描";
        };
    }

    /** 多选的展示名，例如「安全扫描 + 组件扫描」。 */
    public static String labelOf(String raw) {
        List<String> names = new ArrayList<>();
        for (String t : parse(raw)) names.add(label(t));
        return String.join(" + ", names);
    }

    /** 是否包含「代码扫描（全量）」。 */
    public static boolean fullScan(String raw) { return parse(raw).contains(typeCode); }

    /** 某技能分类是否属于所选类型集合（任一命中即可）。 */
    public static boolean matches(String type, String category) {
        // add by ydlixd 20261210 命名规范：原名 c 改为 categoryText（YY-NAME-02）
        String categoryText = category == null ? "" : category.trim();
        boolean sec = categoryText.contains("安全");
        boolean comp = categoryText.contains("依赖") || categoryText.contains("组件");
        for (String t : parse(type)) {
            switch (t) {
                case typeSecurity -> { if (sec) return true; }
                case typeComponent -> { if (comp) return true; }
                default -> { return true; }          // 代码扫描：全量
            }
        }
        return false;
    }
}
