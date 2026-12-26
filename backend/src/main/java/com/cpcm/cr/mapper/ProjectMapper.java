package com.cpcm.cr.mapper;

import com.cpcm.cr.entity.Project;
import org.apache.ibatis.annotations.*;

import java.util.List;

    // add by ydlixd 20261208 修复 P2-4（二次审计终版）：原实现用 SELECT *（或 t.*）取列，
    // 会把大字段与敏感列（如 t_user.password、t_repo.credential）一并读入内存，
    // 依赖服务层“记得置空”才不泄露；此处改为显式列清单，既缩小结果集也让索引覆盖更可控。
@Mapper
public interface ProjectMapper {

    @Select("SELECT p.id, p.code, p.name, p.description, p.owner, p.enabled, p.created_at, p.updated_at, p.version, " +
            "(SELECT COUNT(*) FROM t_repo r WHERE r.project_id=p.id) AS repo_count, " +
            "(SELECT COUNT(*) FROM t_scan_task t WHERE t.project_id=p.id) AS task_count, " +
            "(SELECT MAX(t.created_at) FROM t_scan_task t WHERE t.project_id=p.id) AS last_scan_at " +
            "FROM t_project p ORDER BY p.id")
    List<Project> listProjects();

    @Select("SELECT id, code, name, description, owner, enabled, created_at, updated_at, version FROM t_project WHERE id=#{id}")
    Project getProject(Long id);

    @Select("SELECT id, code, name, description, owner, enabled, created_at, updated_at FROM t_project WHERE code=#{code}")
    Project getByCode(String code);

    @Select("SELECT COUNT(*) FROM t_project")
    int countProjects();

    @Insert("INSERT INTO t_project(code,name,description,owner,enabled,created_at,updated_at) " +
            "VALUES(#{code},#{name},#{description},#{owner},#{enabled},#{createdAt},#{updatedAt})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insertProject(Project p);

    // add by ydlixd 20261210 乐观锁：SET 末尾自增 version，WHERE 带版本条件；版本取自 getProject 刚读出的值，
    // 0 行说明项目已被他人修改，由 ProjectService 抛「数据已被他人修改，请刷新后重试」。
    @Update("UPDATE t_project SET code=#{code},name=#{name},description=#{description},owner=#{owner}," +
            "enabled=#{enabled},updated_at=#{updatedAt},version=version+1 WHERE id=#{id} AND version=#{version}")
    int updateProject(Project p);

    @Delete("DELETE FROM t_project WHERE id=#{id}")
    int deleteProject(Long id);

    @Select("SELECT COUNT(*) FROM t_repo WHERE project_id=#{id}")
    int countRepos(Long id);

    @Select("SELECT COUNT(*) FROM t_scan_task WHERE project_id=#{id}")
    int countTasks(Long id);
}
