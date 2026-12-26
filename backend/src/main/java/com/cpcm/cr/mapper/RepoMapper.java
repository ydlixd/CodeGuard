package com.cpcm.cr.mapper;

import com.cpcm.cr.entity.Repo;
import org.apache.ibatis.annotations.*;

import java.util.List;

    // add by ydlixd 20261208 修复 P2-4（二次审计终版）：原实现用 SELECT *（或 t.*）取列，
    // 会把大字段与敏感列（如 t_user.password、t_repo.credential）一并读入内存，
    // 依赖服务层“记得置空”才不泄露；此处改为显式列清单，既缩小结果集也让索引覆盖更可控。
    // add by ydlixd 20261210：新增 repo_type 列（GIT/SVN），历史数据该列为空时按 GIT 处理。
@Mapper
public interface RepoMapper {

    // add by ydlixd 20261210 命名规范：原名 LIST_SQL 改为 listSql（YY-NAME-02）
    String listSql = "SELECT r.id, r.project_id, r.name, r.repo_type, r.git_url, r.branch, r.username, r.credential, r.remark, r.enabled, r.created_at, r.updated_at, p.name AS project_name, " +
            "CASE WHEN r.credential IS NULL OR r.credential='' THEN FALSE ELSE TRUE END AS has_credential, " +
            "(SELECT MAX(t.created_at) FROM t_scan_task t WHERE t.repo_id=r.id) AS last_scan_at, " +
            "(SELECT MAX(t.run_no) FROM t_scan_task t WHERE t.repo_id=r.id) AS last_run_no " +
            "FROM t_repo r LEFT JOIN t_project p ON p.id=r.project_id ";

    @Select("<script>" + listSql +
            "<where><if test='projectId != null'> r.project_id=#{projectId} </if></where>" +
            " ORDER BY r.id</script>")
    List<Repo> listRepos(@Param("projectId") Long projectId);

    @Select("<script>" + listSql +
            " WHERE r.id IN <foreach collection='ids' item='i' open='(' separator=',' close=')'>#{i}</foreach>" +
            "</script>")
    List<Repo> listByIds(@Param("ids") List<Long> ids);

    @Select("SELECT id, project_id, name, repo_type, git_url, branch, username, credential, remark, enabled, created_at, updated_at, version FROM t_repo WHERE id=#{id}")
    Repo getRepo(Long id);

    @Select("SELECT id, project_id, name, repo_type, git_url, branch, username, credential, remark, enabled, created_at, updated_at FROM t_repo WHERE project_id=#{projectId} AND name=#{name}")
    Repo getByName(@Param("projectId") Long projectId, @Param("name") String name);

    @Insert("INSERT INTO t_repo(project_id,name,repo_type,git_url,branch,username,credential,remark,enabled,created_at,updated_at) " +
            "VALUES(#{projectId},#{name},#{repoType},#{gitUrl},#{branch},#{username},#{credential},#{remark},#{enabled},#{createdAt},#{updatedAt})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insertRepo(Repo r);

    // add by ydlixd 20261210 乐观锁：SET 末尾自增 version，WHERE 带版本条件；版本取自 getRepo 刚读出的值，
    // 0 行说明仓库已被他人修改，由 RepoService 抛「数据已被他人修改，请刷新后重试」。
    @Update("UPDATE t_repo SET project_id=#{projectId},name=#{name},repo_type=#{repoType},git_url=#{gitUrl},branch=#{branch}," +
            "username=#{username},credential=#{credential},remark=#{remark},enabled=#{enabled},updated_at=#{updatedAt}, " +
            "version=version+1 WHERE id=#{id} AND version=#{version}")
    int updateRepo(Repo r);

    @Delete("DELETE FROM t_repo WHERE id=#{id}")
    int deleteRepo(Long id);

    @Select("SELECT COUNT(*) FROM t_scan_task WHERE repo_id=#{id}")
    int countTasks(Long id);
}
