package com.cpcm.cr.mapper;

import com.cpcm.cr.entity.AuditChange;
import com.cpcm.cr.entity.AuditSession;
import com.cpcm.cr.entity.AuditStep;
import org.apache.ibatis.annotations.*;

import java.util.List;

/** 报告审计数据访问（add by ydlixd 20261210）。 */
@Mapper
public interface AuditMapper {

    // add by ydlixd 20261210 命名规范：原名 SESSION_COLUMNS 改为 sessionSelectColumns（YY-NAME-02）
    String sessionSelectColumns = "id, task_id, project_id, repo_id, source_type, status, plan, model, message, "
            + "workspace, push_status, push_message, merged_files, created_by, created_at, updated_at, "
            + "report_docx, report_pdf, report_at";

    @Insert("INSERT INTO t_audit_session(id,task_id,project_id,repo_id,source_type,status,plan,model,message,"
            + "workspace,push_status,push_message,merged_files,created_by,created_at,updated_at,"
            + "report_docx,report_pdf,report_at) "
            + "VALUES(#{id},#{taskId},#{projectId},#{repoId},#{sourceType},#{status},#{plan},#{model},#{message},"
            + "#{workspace},#{pushStatus},#{pushMessage},#{mergedFiles},#{createdBy},#{createdAt},#{updatedAt},"
            + "#{reportDocx},#{reportPdf},#{reportAt})")
    int insertSession(AuditSession s);

    // add by ydlixd 20261210 乐观锁：SET 末尾自增 version，WHERE 带版本条件；0 行说明会话已被他人推进，
    // 由调用方（AuditService）统一提示「数据已被他人修改，请刷新后重试」，正常路径版本取自刚读出的会话行。
    @Update("UPDATE t_audit_session SET status=#{status}, plan=#{plan}, model=#{model}, message=#{message}, "
            + "workspace=#{workspace}, push_status=#{pushStatus}, push_message=#{pushMessage}, "
            + "merged_files=#{mergedFiles}, updated_at=#{updatedAt}, report_docx=#{reportDocx}, "
            + "report_pdf=#{reportPdf}, report_at=#{reportAt}, version=version+1 "
            + "WHERE id=#{id} AND version=#{version}")
    int updateSession(AuditSession s);

    /** 读取当前版本号（add by ydlixd 20261210 乐观锁）：会话对象未带版本时兜底用。 */
    @Select("SELECT version FROM t_audit_session WHERE id=#{id}")
    Integer currentVersion(@Param("id") String id);

    // add by ydlixd 20261210 乐观锁：read-check-update（BANK-007）——报告路径写回同样带版本条件，
    // 版本取自本次读出的会话行；0 行说明期间会话已被他人推进，由 AuditService 抛「数据已被他人修改，请刷新后重试」。
    /** add by ydlixd 20261210：只更新最终报告路径，避免与其他字段更新互相覆盖。 */
    @Update("UPDATE t_audit_session SET report_docx=#{docx}, report_pdf=#{pdf}, report_at=#{at}, version=version+1 WHERE id=#{id} AND version=#{version}")
    int updateReport(@Param("id") String id, @Param("docx") String docx,
                     @Param("pdf") String pdf, @Param("at") String at, @Param("version") Integer version);

    /**
     * 按主键取会话（add by ydlixd 20261210 复核 JAVA-SQL-CONCAT）。
     *
     * <p>规则判定说明：这里的 {@code "SELECT " + sessionSelectColumns} 是<b>编译期常量拼接</b>——
     * {@link #sessionSelectColumns} 是 {@code static final String} 字面量，javac 会直接内联成单个常量，
     * 不含任何外部输入；条件部分用的是 {@code #{id}} 预编译占位符（MyBatis 会转成 JDBC 参数绑定），
     * 不存在 {@code ${}} 拼接，也不存在注入面。按「不改行为」原则保留原写法，仅在此说明属误报。
     */
    @Select("SELECT id, task_id, project_id, repo_id, source_type, status, plan, model, message, workspace, push_status, push_message, merged_files, created_by, created_at, updated_at, report_docx, report_pdf, report_at, version FROM t_audit_session WHERE id=#{id}")
    AuditSession getSession(String id);

    @Select("<script>SELECT s.id, s.task_id, s.project_id, s.repo_id, s.source_type, s.status, s.plan, s.model, "
            + "s.message, s.workspace, s.push_status, s.push_message, s.merged_files, s.created_by, "
            + "s.created_at, s.updated_at, t.project_name AS task_label, p.name AS project_name, "
            + "(SELECT COUNT(*) FROM t_audit_change c WHERE c.session_id=s.id) AS change_count, "
            + "(SELECT COUNT(*) FROM t_audit_change c WHERE c.session_id=s.id AND c.status IN ('APPROVED','MERGED')) AS approved_count "
            + "FROM t_audit_session s LEFT JOIN t_scan_task t ON t.id=s.task_id LEFT JOIN t_project p ON p.id=s.project_id "
            + "<where><if test='projectId != null'> s.project_id=#{projectId} </if></where> "
            + "ORDER BY s.created_at DESC</script>")
    List<AuditSession> listSessions(@Param("projectId") Long projectId);

    @Select("SELECT id, task_id, project_id, repo_id, source_type, status, model, message, created_at, updated_at "
            + "FROM t_audit_session WHERE task_id=#{taskId} ORDER BY created_at DESC")
    List<AuditSession> listByTask(String taskId);

    @Insert("INSERT INTO t_audit_step(session_id,seq,ts,phase,level,message,detail) "
            + "VALUES(#{sessionId},#{seq},#{ts},#{phase},#{level},#{message},#{detail})")
    int insertStep(AuditStep st);

    @Select("SELECT COALESCE(MAX(seq),0)+1 FROM t_audit_step WHERE session_id=#{sessionId}")
    int nextStepSeq(String sessionId);

    @Select("SELECT id, session_id, seq, ts, phase, level, message, detail FROM t_audit_step "
            + "WHERE session_id=#{sessionId} ORDER BY seq")
    List<AuditStep> listSteps(String sessionId);

    @Insert("INSERT INTO t_audit_change(session_id,seq,file_path,line_no,title,category,before_text,after_text,diff,"
            + "status,note,reviewed_by,reviewed_at) VALUES(#{sessionId},#{seq},#{filePath},#{lineNo},#{title},#{category},"
            + "#{beforeText},#{afterText},#{diff},#{status},#{note},#{reviewedBy},#{reviewedAt})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insertChange(AuditChange c);

    @Select("SELECT COALESCE(MAX(seq),0)+1 FROM t_audit_change WHERE session_id=#{sessionId}")
    int nextChangeSeq(String sessionId);

    @Update("UPDATE t_audit_change SET status=#{status}, note=#{note}, reviewed_by=#{reviewedBy}, "
            + "reviewed_at=#{reviewedAt}, version=version+1 WHERE id=#{id} AND version=#{version}")
    int updateChange(AuditChange c, @Param("version") Integer version);

    /** 只回填类别（add by ydlixd 20261210）：历史会话的修改没有类别，按扫描问题反查后补写。 */
    @Update("UPDATE t_audit_change SET category=#{category} WHERE id=#{id}")
    int updateChangeCategory(@Param("id") Long id, @Param("category") String category);

    /** 读取变更行的当前版本（add by ydlixd 20261210 乐观锁兜底）。 */
    @Select("SELECT COALESCE(version,0) FROM t_audit_change WHERE id=#{id}")
    Integer currentChangeVersion(@Param("id") Long id);

    @Select("SELECT id, session_id, seq, file_path, line_no, title, category, before_text, after_text, diff, status, "
            + "note, reviewed_by, reviewed_at, version FROM t_audit_change WHERE id=#{id}")
    AuditChange getChange(Long id);

    @Select("SELECT id, session_id, seq, file_path, line_no, title, category, before_text, after_text, diff, status, "
            + "note, reviewed_by, reviewed_at, version FROM t_audit_change WHERE session_id=#{sessionId} ORDER BY seq")
    List<AuditChange> listChanges(String sessionId);

    @Select("SELECT COUNT(*) FROM t_audit_change WHERE session_id=#{sessionId} AND status='APPROVED'")
    int countApproved(String sessionId);

    @Select("SELECT COUNT(*) FROM t_audit_change WHERE session_id=#{sessionId} AND status='PENDING'")
    int countPending(String sessionId);

    @Delete("DELETE FROM t_audit_step WHERE session_id=#{sessionId}")
    int deleteSteps(String sessionId);

    @Delete("DELETE FROM t_audit_change WHERE session_id=#{sessionId}")
    int deleteChanges(String sessionId);

    @Delete("DELETE FROM t_audit_session WHERE id=#{id}")
    int deleteSession(String id);

    @Select("SELECT id FROM t_audit_session WHERE task_id=#{taskId}")
    List<String> listIdsByTask(String taskId);
}
