package com.cpcm.cr.service;

import com.cpcm.cr.common.BizException;
import com.cpcm.cr.entity.Project;
import com.cpcm.cr.entity.ScanTask;
import com.cpcm.cr.mapper.ProjectMapper;
import com.cpcm.cr.mapper.ScanMapper;
import com.cpcm.cr.util.TimeUtil;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.security.SecureRandom;
import java.util.*;

/**
 * 项目管理：维护被审计项目的基本信息，并作为扫描任务与仓库的归属。
 *
 * <p>升级迁移：老版本的任务只有 {@code project_name} 文本，启动时把这类任务按名称
 * 归并成项目并回填 {@code project_id / run_no}，使历史任务也能纳入项目视图与多次对比。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProjectService {

    private final ProjectMapper mapper;
    private final ScanMapper scanMapper;
    private static final SecureRandom RANDOM = new SecureRandom();

    @PostConstruct
    public void backfillLegacyTasks() {
        try {
            List<ScanTask> legacy = scanMapper.tasksWithoutProject();
            if (legacy.isEmpty()) return;
            Map<String, Long> byName = new HashMap<>();
            for (Project p : mapper.listProjects()) byName.put(p.getName(), p.getId());
            int attached = 0;
            for (ScanTask t : legacy) {
                String name = (t.getProjectName() == null || t.getProjectName().isBlank())
                        ? "未归类项目" : t.getProjectName().trim();
                Long pid = byName.get(name);
                if (pid == null) {
                    Project p = new Project();
                    p.setName(name);
                    p.setCode(uniqueCode());
                    p.setDescription("由历史扫描任务自动归集，可在项目管理中补充信息");
                    p.setOwner("");
                    p.setEnabled(true);
                    p.setCreatedAt(TimeUtil.now());
                    p.setUpdatedAt(TimeUtil.now());
                    mapper.insertProject(p);
                    pid = p.getId();
                    byName.put(name, pid);
                }
                scanMapper.attachProject(t.getId(), pid);
                attached++;
            }
            // 回填每个项目内的扫描序号
            for (Long pid : new LinkedHashSet<>(byName.values())) {
                int run = 0;
                for (Map<String, Object> row : scanMapper.projectRunInfo(pid)) {
                    Object id = row.get("id");
                    if (id != null) scanMapper.setRunNo(String.valueOf(id), ++run);
                }
            }
            log.info("历史扫描任务已归集到项目：{} 个任务", attached);
        } catch (Exception e) {
            log.warn("历史任务归集失败（不影响启动）：{}", e.getMessage());
        }
    }

    public List<Project> list() { return mapper.listProjects(); }

    public Project get(Long id) {
        return id == null ? null : mapper.getProject(id);
    }

    public Project create(Map<String, Object> body) {
        String name = str(body.get("name")).trim();
        if (name.isEmpty()) throw new BizException("项目名称不能为空");
        if (name.length() > 200) throw new BizException("项目名称过长（最多 200 字）");
        for (Project p : mapper.listProjects()) {
            if (p.getName().equalsIgnoreCase(name)) throw new BizException("项目名称已存在");
        }
        String code = str(body.get("code")).trim();
        if (!code.isEmpty() && mapper.getByCode(code) != null) throw new BizException("项目编号已存在");
        Project p = new Project();
        p.setName(name);
        p.setCode(code.isEmpty() ? uniqueCode() : code);
        p.setDescription(cut(str(body.get("description")), 1000));
        p.setOwner(cut(str(body.get("owner")), 100));
        p.setEnabled(!Boolean.FALSE.equals(body.get("enabled")));
        p.setCreatedAt(TimeUtil.now());
        p.setUpdatedAt(TimeUtil.now());
        mapper.insertProject(p);
        return mapper.getProject(p.getId());
    }

    public void update(Long id, Map<String, Object> body) {
        Project p = mapper.getProject(id);
        if (p == null) throw new BizException("项目不存在");
        if (body.containsKey("name")) {
            String name = str(body.get("name")).trim();
            if (name.isEmpty()) throw new BizException("项目名称不能为空");
            for (Project other : mapper.listProjects()) {
                if (!other.getId().equals(id) && other.getName().equalsIgnoreCase(name)) {
                    throw new BizException("项目名称已存在");
                }
            }
            p.setName(name);
        }
        if (body.containsKey("code")) {
            String code = str(body.get("code")).trim();
            if (code.isEmpty()) throw new BizException("项目编号不能为空");
            Project exist = mapper.getByCode(code);
            if (exist != null && !exist.getId().equals(id)) throw new BizException("项目编号已存在");
            p.setCode(code);
        }
        if (body.containsKey("description")) p.setDescription(cut(str(body.get("description")), 1000));
        if (body.containsKey("owner")) p.setOwner(cut(str(body.get("owner")), 100));
        if (body.get("enabled") != null) p.setEnabled(!Boolean.FALSE.equals(body.get("enabled")));
        p.setUpdatedAt(TimeUtil.now());
        // add by ydlixd 20261210 乐观锁：版本取自上面刚读出的项目行；0 行说明期间有其他人改过，
        // 直接提示刷新重试，避免后写覆盖先写（正常路径仍一次成功）。
        // add by ydlixd 20261210 乐观锁（BANK-007）修正：此前版本一律取库里刚读出的值，
        // 等于永远命中，客户端拿旧版本提交也不会被拒。改为「客户端携带的 version 优先」。
        if (body.get("version") != null) {
            try { p.setVersion(Integer.valueOf(String.valueOf(body.get("version")))); }
            catch (NumberFormatException ignore) { /* 非法版本号按库内版本处理 */ }
        }
        if (mapper.updateProject(p) == 0) {
            throw new BizException("数据已被他人修改，请刷新后重试");
        }
    }

    public void delete(Long id) {
        Project p = mapper.getProject(id);
        if (p == null) return;
        if (mapper.countRepos(id) > 0) throw new BizException("该项目下还有仓库，请先删除或停用仓库");
        if (mapper.countTasks(id) > 0) throw new BizException("该项目已有扫描记录，不能删除（可停用）");
        mapper.deleteProject(id);
    }

    /** 项目编号：PRJ + 4 位随机十六进制，冲突则重试。 */
    private String uniqueCode() {
        for (int i = 0; i < 20; i++) {
            String code = "PRJ" + String.format("%04X", RANDOM.nextInt(0x10000));
            if (mapper.getByCode(code) == null) return code;
        }
        return "PRJ" + System.currentTimeMillis() % 100000;
    }

    private static String str(Object o) { return o == null ? "" : String.valueOf(o); }

    private static String cut(String v, int n) { return v.length() <= n ? v : v.substring(0, n); }
}
