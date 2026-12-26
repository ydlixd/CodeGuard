package com.cpcm.cr.mapper;

import com.cpcm.cr.entity.FixItem;
import com.cpcm.cr.entity.FixSession;
import org.apache.ibatis.annotations.*;

import java.util.List;

    // add by ydlixd 20261208 修复 P2-4（二次审计终版）：原实现用 SELECT *（或 t.*）取列，
    // 会把大字段与敏感列（如 t_user.password、t_repo.credential）一并读入内存，
    // 依赖服务层“记得置空”才不泄露；此处改为显式列清单，既缩小结果集也让索引覆盖更可控。
@Mapper
public interface FixMapper {

    // add by ydlixd 20261208 原问题：此处仍用 SELECT s.*（同文件 getSession / listSessions），
    // 与上面 P2-4 的结论不一致，新增列会连带读回大字段；现改为：按 t_fix_session 实际列（含 v2.4/v2.5 的
    // ALTER 新增列）显式列出，列名与 FixSession 字段一一对应，结果映射与 SQL 语义不变。
    @Select("SELECT s.id, s.task_id, s.project_id, s.repo_id, s.source_type, s.status, s.workspace, " +
            "s.auto_fixed, s.manual_count, s.file_count, s.rescan_task_id, s.push_status, s.push_message, " +
            "s.pass_rule, s.started_by, s.review_by, s.review_at, s.message, s.created_at, s.finished_at, " +
            "s.verified_fixed, s.still_present, s.introduced, s.manual_ignored, s.version, " +
            "p.name AS project_label, t.message AS task_message, " +
            "r.high_count AS rescan_high, r.mid_count AS rescan_mid, r.low_count AS rescan_low, " +
            "r.finding_count AS rescan_total " +
            "FROM t_fix_session s " +
            "LEFT JOIN t_project p ON p.id=s.project_id " +
            "LEFT JOIN t_scan_task t ON t.id=s.task_id " +
            "LEFT JOIN t_scan_task r ON r.id=s.rescan_task_id " +
            "WHERE s.id=#{id}")
    FixSession getSession(String id);

    @Select("SELECT id, task_id, project_id, repo_id, source_type, status, workspace, auto_fixed, manual_count, file_count, rescan_task_id, push_status, push_message, pass_rule, review_by, review_at, message, created_at, finished_at, started_by, verified_fixed, still_present, introduced, manual_ignored, version FROM t_fix_session WHERE task_id=#{taskId} ORDER BY created_at DESC LIMIT 1")
    FixSession latestByTask(String taskId);

    @Select("SELECT id, task_id, project_id, repo_id, source_type, status, workspace, auto_fixed, manual_count, file_count, rescan_task_id, push_status, push_message, pass_rule, review_by, review_at, message, created_at, finished_at, started_by, verified_fixed, still_present, introduced, manual_ignored, version FROM t_fix_session WHERE rescan_task_id=#{taskId} ORDER BY created_at DESC LIMIT 1")
    FixSession byRescanTask(String taskId);

    // add by ydlixd 20261208 原问题：列表查询同样用 SELECT s.*，与 getSession 的显式列清单不一致；
    // 现改为：显式列清单（列同 getSession，dialog 只需要项目名 project_label），结果映射不变。
    @Select("<script>SELECT s.id, s.task_id, s.project_id, s.repo_id, s.source_type, s.status, s.workspace, " +
            "s.auto_fixed, s.manual_count, s.file_count, s.rescan_task_id, s.push_status, s.push_message, " +
            "s.pass_rule, s.started_by, s.review_by, s.review_at, s.message, s.created_at, s.finished_at, " +
            "s.verified_fixed, s.still_present, s.introduced, s.manual_ignored, p.name AS project_label " +
            "FROM t_fix_session s " +
            "LEFT JOIN t_project p ON p.id=s.project_id " +
            "<where><if test='projectId != null'> s.project_id=#{projectId} </if></where>" +
            " ORDER BY s.created_at DESC LIMIT 200</script>")
    List<FixSession> listSessions(@Param("projectId") Long projectId);

    @Insert("INSERT INTO t_fix_session(id,task_id,project_id,repo_id,source_type,status,workspace,auto_fixed," +
            "manual_count,file_count,rescan_task_id,push_status,push_message,pass_rule,started_by,review_by,review_at," +
            "message,created_at,finished_at,verified_fixed,still_present,introduced,manual_ignored) " +
            "VALUES(#{id},#{taskId},#{projectId},#{repoId},#{sourceType},#{status}," +
            "#{workspace},#{autoFixed},#{manualCount},#{fileCount},#{rescanTaskId},#{pushStatus},#{pushMessage}," +
            "#{passRule},#{startedBy},#{reviewBy},#{reviewAt},#{message},#{createdAt},#{finishedAt}," +
            "#{verifiedFixed},#{stillPresent},#{introduced},#{manualIgnored})")
    int insertSession(FixSession s);

    // add by ydlixd 20261210 乐观锁：SET 末尾自增 version，WHERE 带版本条件；0 行说明会话已被他人推进，
    // 由调用方（FixService）统一提示「数据已被他人修改，请刷新后重试」，正常路径版本取自刚读出的会话行。
    @Update("UPDATE t_fix_session SET status=#{status},workspace=COALESCE(#{workspace},workspace)," +
            "auto_fixed=#{autoFixed},manual_count=#{manualCount},file_count=#{fileCount}," +
            "rescan_task_id=COALESCE(#{rescanTaskId},rescan_task_id)," +
            "push_status=COALESCE(#{pushStatus},push_status),push_message=COALESCE(#{pushMessage},push_message)," +
            "pass_rule=COALESCE(#{passRule},pass_rule),started_by=COALESCE(#{startedBy},started_by)," +
            "review_by=COALESCE(#{reviewBy},review_by)," +
            "verified_fixed=COALESCE(#{verifiedFixed},verified_fixed)," +
            "still_present=COALESCE(#{stillPresent},still_present)," +
            "introduced=COALESCE(#{introduced},introduced)," +
            "manual_ignored=COALESCE(#{manualIgnored},manual_ignored)," +
            "review_at=COALESCE(#{reviewAt},review_at),message=#{message}," +
            "finished_at=COALESCE(#{finishedAt},finished_at),version=version+1 " +
            "WHERE id=#{id} AND version=#{version}")
    int updateSession(FixSession s);

    /** 读取当前版本号（add by ydlixd 20261210 乐观锁）：会话对象未带版本时兜底用。 */
    @Select("SELECT version FROM t_fix_session WHERE id=#{id}")
    Integer currentVersion(@Param("id") String id);

    @Insert("INSERT INTO t_fix_item(session_id,seq,skill_id,rule_id,severity,title,file_path,line_no,action," +
            "before_text,after_text,note,fingerprint) VALUES(#{sessionId},#{seq},#{skillId},#{ruleId},#{severity},#{title}," +
            "#{filePath},#{lineNo},#{action},#{beforeText},#{afterText},#{note},#{fingerprint})")
    int insertItem(FixItem i);

    @Select("SELECT id, session_id, seq, skill_id, rule_id, severity, title, file_path, line_no, action, before_text, after_text, note, fingerprint, deferred FROM t_fix_item WHERE session_id=#{sessionId} ORDER BY seq,id")
    List<FixItem> listItems(String sessionId);

    @Select("SELECT action, COUNT(*) AS cnt FROM t_fix_item WHERE session_id=#{sessionId} GROUP BY action")
    List<java.util.Map<String, Object>> countByAction(String sessionId);
}
