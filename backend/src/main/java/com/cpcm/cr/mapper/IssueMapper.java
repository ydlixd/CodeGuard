package com.cpcm.cr.mapper;

import com.cpcm.cr.entity.Finding;
import org.apache.ibatis.annotations.*;

import java.util.List;
import java.util.Map;

/** 问题列表（跨项目/任务）查询、详情与批量审计。 */
    // add by ydlixd 20261208 修复 P2-4（二次审计终版）：原实现用 SELECT *（或 t.*）取列，
    // 会把大字段与敏感列（如 t_user.password、t_repo.credential）一并读入内存，
    // 依赖服务层“记得置空”才不泄露；此处改为显式列清单，既缩小结果集也让索引覆盖更可控。
@Mapper
public interface IssueMapper {

    // add by ydlixd 20261210 命名规范：原名 WHERE 改为 findingWhereClause（YY-NAME-02）
    String findingWhereClause = """
            <where>
              <if test="projectId != null"> AND t.project_id = #{projectId} </if>
              <if test="taskId != null and taskId != ''"> AND f.task_id = #{taskId} </if>
              <if test="severity != null and severity != ''"> AND f.severity = #{severity} </if>
              <!-- add by ydlixd 20261208：问题列表新增「类别」筛选 -->
              <if test="category != null and category != ''"> AND f.category = #{category} </if>
              <!-- add by ydlixd 20261209：audited = 非待审计（已确认+已忽略），pending = 待审计，其余按状态精确匹配 -->
              <if test="auditStatus != null and auditStatus == 'audited'">
                AND COALESCE(f.audit_status,'PENDING') &lt;&gt; 'PENDING'
              </if>
              <if test="auditStatus != null and auditStatus == 'pending'">
                AND COALESCE(f.audit_status,'PENDING') = 'PENDING'
              </if>
              <if test="auditStatus != null and auditStatus != '' and auditStatus != 'audited' and auditStatus != 'pending'">
                AND COALESCE(f.audit_status,'PENDING') = #{auditStatus}
              </if>
              <if test="keyword != null and keyword != ''">
                AND (LOWER(f.title) LIKE #{kw} OR LOWER(f.file_path) LIKE #{kw} OR LOWER(f.rule_id) LIKE #{kw})
              </if>
            </where>
            """;

    // 列表只取展示列：evidence / description / basis / remediation / snippet 等大字段一律不查，
    // 由 /api/issues/{id} 详情接口单独返回，避免列表页把整表大字段读进内存与网络传输
    @Select("<script>SELECT f.id,f.task_id,f.seq,f.skill_id,f.rule_id,f.severity,f.category,f.side,f.title," +
            "f.file_path,f.line_no,f.audit_status,f.audit_by,f.audit_at,f.audit_note,f.ai_verdict,f.ai_reason,f.ai_reviewed_at," +
            // add by ydlixd 20261208：列表补充组件字段（短字符串），组件类问题在列表里可直接展示
            "f.component_name,f.component_version,f.fix_version,f.cve_id," +
            "t.project_id AS project_id, t.project_name AS project_name " +
            "FROM t_finding f LEFT JOIN t_scan_task t ON t.id = f.task_id " + findingWhereClause +
            " ORDER BY f.id DESC LIMIT #{size} OFFSET #{offset}</script>")
    List<Finding> page(@Param("projectId") Long projectId, @Param("taskId") String taskId,
                       @Param("severity") String severity, @Param("auditStatus") String auditStatus,
                       @Param("category") String category,
                       @Param("keyword") String keyword, @Param("kw") String kw,
                       @Param("size") int size, @Param("offset") int offset);

    @Select("<script>SELECT COUNT(*) FROM t_finding f LEFT JOIN t_scan_task t ON t.id = f.task_id " + findingWhereClause + "</script>")
    int count(@Param("projectId") Long projectId, @Param("taskId") String taskId,
              @Param("severity") String severity, @Param("auditStatus") String auditStatus,
              @Param("category") String category,
              @Param("keyword") String keyword, @Param("kw") String kw);

    @Select("SELECT f.id, f.task_id, f.seq, f.skill_id, f.rule_id, f.severity, f.category, f.side, f.title, f.basis, f.description, f.file_path, f.line_no, f.evidence, f.remediation, f.attribute, f.snippet, f.component_name, f.component_version, f.fix_version, f.cve_id, f.audit_status, f.audit_by, f.audit_at, f.audit_note, f.ai_verdict, f.ai_reason, f.ai_reviewed_at, t.project_id AS project_id, t.project_name AS project_name " +
            "FROM t_finding f LEFT JOIN t_scan_task t ON t.id = f.task_id WHERE f.id = #{id}")
    Finding get(Long id);

    // add by ydlixd 20261210 乐观锁：审计状态回写带版本条件，避免两次审计互相覆盖；
    // 0 行由 IssueService 按后台路径策略处理（重读版本重试 1 次，仍失败只 WARN，不中断批量审计）。
    @Update("UPDATE t_finding SET audit_status=#{status}, audit_by=#{by}, audit_at=#{at}, audit_note=#{note}, version=version+1 WHERE id=#{id} AND version=#{version}")
    int audit(@Param("id") Long id, @Param("status") String status, @Param("by") String by,
              @Param("at") String at, @Param("note") String note, @Param("version") Integer version);

    /** 读取当前版本号（add by ydlixd 20261210 乐观锁）。 */
    @Select("SELECT version FROM t_finding WHERE id=#{id}")
    Integer currentVersion(@Param("id") Long id);

    @Select("<script>SELECT f.severity AS sev, COALESCE(f.audit_status,'PENDING') AS st, COUNT(*) AS cnt " +
            "FROM t_finding f LEFT JOIN t_scan_task t ON t.id = f.task_id " +
            "<where><if test=\"projectId != null\"> AND t.project_id = #{projectId} </if>" +
            "<if test=\"taskId != null and taskId != ''\"> AND f.task_id = #{taskId} </if></where>" +
            " GROUP BY f.severity, COALESCE(f.audit_status,'PENDING')</script>")
    List<Map<String, Object>> stats(@Param("projectId") Long projectId, @Param("taskId") String taskId);

    /** 类别清单 + 数量，用于问题列表的类别下拉（随当前项目/任务范围）。 */
    @Select("<script>SELECT f.category AS category, COUNT(*) AS cnt " +
            "FROM t_finding f LEFT JOIN t_scan_task t ON t.id = f.task_id " +
            "<where><if test=\"projectId != null\"> AND t.project_id = #{projectId} </if>" +
            "<if test=\"taskId != null and taskId != ''\"> AND f.task_id = #{taskId} </if></where>" +
            " AND f.category IS NOT NULL GROUP BY f.category ORDER BY COUNT(*) DESC</script>")
    List<Map<String, Object>> listCategories(@Param("projectId") Long projectId, @Param("taskId") String taskId);

    @Select("<script>SELECT f.task_id AS taskId, t.project_name AS projectName, COUNT(*) AS cnt " +
            "FROM t_finding f LEFT JOIN t_scan_task t ON t.id = f.task_id " +
            "<where><if test=\"projectId != null\"> AND t.project_id = #{projectId} </if></where>" +
            " GROUP BY f.task_id, t.project_name ORDER BY COUNT(*) DESC LIMIT 200</script>")
    List<Map<String, Object>> byTask(@Param("projectId") Long projectId);
}
