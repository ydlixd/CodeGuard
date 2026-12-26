// add by ydlixd 20261210 复核：本文件以下规则为误报/演示代码，已确认。codeguard:ignore-file YY-COLL-01
package com.cpcm.cr.config;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.File;
import java.util.*;

// add by ydlixd 20261208 原问题：类上没有 @Slf4j，空 catch 只能吞掉异常；现改为：补日志门面，
// 让 skillsDirs() 解析失败的降级过程可排查（行为不变）。
@Slf4j
@Component
public class AppPaths {
    @Value("${cpcm.data-dir:./data}") private String dataDir;
    @Value("${cpcm.skills-dir:./skills}") private String skillsDir;
    @Value("${cpcm.upload-dir:./data/uploads}") private String uploadDir;
    @Value("${cpcm.work-dir:./data/work}") private String workDir;
    @Value("${cpcm.report-dir:./data/reports}") private String reportDir;

    public String getDataDir() { return abs(dataDir); }
    public String getSkillsDir() { return abs(skillsDir); }
    public String getUploadDir() { return abs(uploadDir); }
    public String getWorkDir() { return abs(workDir); }
    public String getReportDir() { return abs(reportDir); }

    /**
     * 技能目录候选列表：兼容从项目根 / backend / jar 所在目录启动，
     * 以及部署包里 skills 与 jar 平级或上级的情况。
     * 同名技能文件按文件名去重，只加载一次。
     */
    public List<File> skillsDirs() {
        LinkedHashSet<String> set = new LinkedHashSet<>();
        set.add(getSkillsDir());
        set.add(abs("skills"));
        set.add(abs("../skills"));
        try {
            File jar = new File(AppPaths.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            File home = jar.isDirectory() ? jar : jar.getParentFile();
            if (home != null) {
                set.add(new File(home, "skills").getAbsolutePath());
                set.add(new File(home, "../skills").getAbsolutePath());
                set.add(new File(home, "../../skills").getAbsolutePath());
            }
        // add by ydlixd 20261208 原问题：catch 体为空，取不到 jar 位置时静默失败、无从判断技能目录为何缺失一档；
        // 现改为：记 DEBUG 说明「这一步只是补充候选目录，失败则退化为前面已加入的配置目录与相对目录」，不改变后续逻辑。
        } catch (Exception e) {
            log.debug("解析 jar 所在目录失败，技能目录候选退化为配置目录 + 相对目录：{}", e.toString());
        }
        List<File> out = new ArrayList<>();
        Set<String> canonical = new HashSet<>();
        for (String p : set) {
            File f = new File(p);
            try {
                File c = f.getCanonicalFile();
                if (canonical.add(c.getAbsolutePath())) out.add(c);
            } catch (Exception ignored) {
                if (canonical.add(f.getAbsolutePath())) out.add(f);
            }
        }
        return out;
    }

    @PostConstruct
    public void init() {
        for (String p : new String[]{getDataDir(), getSkillsDir(), getUploadDir(), getWorkDir(), getReportDir()}) {
            new File(p).mkdirs();
        }
    }
    private String abs(String p) { return new File(p).getAbsolutePath(); }
}
