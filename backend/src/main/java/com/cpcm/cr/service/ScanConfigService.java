package com.cpcm.cr.service;

import com.cpcm.cr.entity.ScanConfig;
import com.cpcm.cr.mapper.ScanConfigMapper;
import com.cpcm.cr.util.ScanFilter;
import com.cpcm.cr.util.TimeUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/** 扫描配置：按项目维护包含 / 排除规则，扫描时用于过滤文件。 */
@Service
@RequiredArgsConstructor
public class ScanConfigService {

    /** 全局配置的固定 project_id：对该项目之外的所有项目都生效 */
    // add by ydlixd 20261210 命名规范：原名 GLOBAL_ID 改为 globalProjectId（YY-NAME-02）
    public static final long globalProjectId = 0L;

    private final ScanConfigMapper mapper;

    public List<ScanConfig> list() { return mapper.listAll(); }

    public ScanConfig get(Long projectId) {
        ScanConfig c = mapper.get(projectId);
        if (c == null) {
            c = new ScanConfig();
            c.setProjectId(projectId);
            c.setIncludePatterns("");
            c.setExcludePatterns("");
            c.setExcludeExts("");
            c.setEnabled(true);
        }
        return c;
    }

    public ScanConfig save(Long projectId, Map<String, Object> body, String operator) {
        ScanConfig c = new ScanConfig();
        c.setProjectId(projectId);
        c.setIncludePatterns(cut(str(body.get("includePatterns")), 4000));
        c.setExcludePatterns(cut(str(body.get("excludePatterns")), 4000));
        c.setExcludeExts(cut(str(body.get("excludeExts")), 1000));
        c.setEnabled(!Boolean.FALSE.equals(body.get("enabled")));
        c.setUpdatedAt(TimeUtil.now());
        c.setUpdatedBy(operator);
        mapper.save(c);
        return get(projectId);
    }

    public void delete(Long projectId) { mapper.delete(projectId); }

    /**
     * 取某个项目生效的过滤器：全局配置（project_id=0）+ 项目自身配置合并生效。
     *
     * <p>合并规则：包含规则取并集（任一命中即扫描）、排除规则与排除扩展名取并集（命中即跳过），
     * 因此全局配置负责「公共排除」，项目配置可在此之上再收敛范围。
     */
    public ScanFilter filterFor(Long projectId) {
        ScanConfig global = active(globalProjectId);
        ScanConfig own = projectId == null || projectId == globalProjectId ? null : active(projectId);
        if (global == null && own == null) return ScanFilter.of(null, null, null);
        return ScanFilter.of(join(global == null ? null : global.getIncludePatterns(),
                                  own == null ? null : own.getIncludePatterns()),
                join(global == null ? null : global.getExcludePatterns(),
                        own == null ? null : own.getExcludePatterns()),
                extJoin(global == null ? null : global.getExcludeExts(),
                        own == null ? null : own.getExcludeExts()));
    }

    /** 读取并校验配置是否启用（停用视为未配置）。 */
    private ScanConfig active(Long projectId) {
        ScanConfig c = mapper.get(projectId);
        if (c == null || Boolean.FALSE.equals(c.getEnabled())) return null;
        return c;
    }

    private static String join(String a, String b) {
        // add by ydlixd 20261210 命名规范：原名 x 改为 leftText（YY-NAME-02）
        String leftText = a == null ? "" : a.trim();
        // add by ydlixd 20261210 命名规范：原名 y 改为 rightText（YY-NAME-02）
        String rightText = b == null ? "" : b.trim();
        if (leftText.isEmpty()) return rightText;
        if (rightText.isEmpty()) return leftText;
        return leftText + "\n" + rightText;
    }

    private static String extJoin(String a, String b) {
        // add by ydlixd 20261210 命名规范：原名 x 改为 leftText（YY-NAME-02）
        String leftText = a == null ? "" : a.trim();
        // add by ydlixd 20261210 命名规范：原名 y 改为 rightText（YY-NAME-02）
        String rightText = b == null ? "" : b.trim();
        if (leftText.isEmpty()) return rightText;
        if (rightText.isEmpty()) return leftText;
        return leftText + "," + rightText;
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }

    private static String cut(String v, int n) { return v == null ? "" : (v.length() <= n ? v : v.substring(0, n)); }
}
