package com.cpcm.cr.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

/**
 * 工作台统计查询。
 *
 * <p>统一按筛选条件（项目 / 状态 / 来源 / 起止日期）聚合，供大屏 JSON 与 PDF 导出共用，
 * 避免前端各画各的口径。
 */
@Mapper
public interface DashboardMapper {

    // add by ydlixd 20261210 命名规范：原名 TASK_FILTER 改为 taskFilter（YY-NAME-02）
    String taskFilter =
            "<where>" +
            "<if test='projectId != null'> AND t.project_id=#{projectId} </if>" +
            "<if test='status != null and status != \"\"'> AND t.status=#{status} </if>" +
            "<if test='sourceType != null and sourceType != \"\"'> AND t.source_type=#{sourceType} </if>" +
            "<if test='from != null and from != \"\"'> AND t.created_at &gt;= #{from} </if>" +
            "<if test='to != null and to != \"\"'> AND t.created_at &lt;= CONCAT(#{to},' 23:59:59') </if>" +
            // add by ydlixd 20261208 原问题：集合判空写成 scanTypes.size() > 0（YY-COLL-01）；
            // 现改为：OGNL 的 !scanTypes.isEmpty()，与 size()>0 完全等价，且不会因集合实现差异走 size() 全量计数。
            "<if test='scanTypes != null and !scanTypes.isEmpty()'>" +
            " AND ( " +
            "<foreach collection='scanTypes' item='st' separator=' OR '>" +
            "CONCAT(',', COALESCE(NULLIF(t.scan_type,''),'code'), ',') LIKE CONCAT('%,', #{st}, ',%')" +
            "</foreach>" +
            " ) </if>" +
            "</where>";

    @Select("<script>SELECT f.severity AS sev, COUNT(*) AS cnt FROM t_finding f " +
            "JOIN t_scan_task t ON t.id=f.task_id " + taskFilter +
            " GROUP BY f.severity</script>")
    List<Map<String, Object>> severityCounts(@Param("projectId") Long projectId, @Param("status") String status,
                                             @Param("sourceType") String sourceType,
                                             @Param("from") String from, @Param("to") String to,
                                             @Param("scanTypes") List<String> scanTypes);

    @Select("<script>SELECT f.rule_id AS ruleId, f.title AS title, f.severity AS sev, COUNT(*) AS cnt " +
            "FROM t_finding f JOIN t_scan_task t ON t.id=f.task_id " + taskFilter +
            " GROUP BY f.rule_id, f.title, f.severity ORDER BY cnt DESC LIMIT 10</script>")
    List<Map<String, Object>> topRules(@Param("projectId") Long projectId, @Param("status") String status,
                                       @Param("sourceType") String sourceType,
                                       @Param("from") String from, @Param("to") String to,
                                       @Param("scanTypes") List<String> scanTypes);

    @Select("<script>SELECT f.category AS category, COUNT(*) AS cnt FROM t_finding f " +
            "JOIN t_scan_task t ON t.id=f.task_id " + taskFilter +
            " GROUP BY f.category ORDER BY cnt DESC LIMIT 8</script>")
    List<Map<String, Object>> topCategories(@Param("projectId") Long projectId, @Param("status") String status,
                                            @Param("sourceType") String sourceType,
                                            @Param("from") String from, @Param("to") String to,
                                       @Param("scanTypes") List<String> scanTypes);

    @Select("<script>SELECT COUNT(*) FROM t_finding f JOIN t_scan_task t ON t.id=f.task_id " + taskFilter + "</script>")
    int findingCount(@Param("projectId") Long projectId, @Param("status") String status,
                     @Param("sourceType") String sourceType,
                     @Param("from") String from, @Param("to") String to,
                     @Param("scanTypes") List<String> scanTypes);

    /**
     * 已审计问题数（审计状态非待审计）。
     * add by ydlixd 20261209：工作台原「待复核」卡片改为统计已审计数据。
     */
    @Select("<script>SELECT COUNT(*) FROM t_finding f JOIN t_scan_task t ON t.id=f.task_id " + taskFilter +
            " AND COALESCE(f.audit_status,'PENDING') &lt;&gt; 'PENDING'</script>")
    int auditedCount(@Param("projectId") Long projectId, @Param("status") String status,
                     @Param("sourceType") String sourceType,
                     @Param("from") String from, @Param("to") String to,
                     @Param("scanTypes") List<String> scanTypes);

    /** 待审计问题数（审计状态为空或 PENDING）。 */
    @Select("<script>SELECT COUNT(*) FROM t_finding f JOIN t_scan_task t ON t.id=f.task_id " + taskFilter +
            " AND COALESCE(f.audit_status,'PENDING') = 'PENDING'</script>")
    int pendingAuditCount(@Param("projectId") Long projectId, @Param("status") String status,
                          @Param("sourceType") String sourceType,
                          @Param("from") String from, @Param("to") String to,
                          @Param("scanTypes") List<String> scanTypes);

    @Select("SELECT COUNT(*) FROM t_project")
    int projectCount();

    @Select("SELECT COUNT(*) FROM t_repo")
    int repoCount();

    @Select("SELECT COUNT(*) FROM t_fix_session")
    int fixSessionCount();

    @Select("SELECT COALESCE(SUM(auto_fixed),0) FROM t_fix_session")
    int autoFixedTotal();

    @Select("SELECT COUNT(*) FROM t_fix_session WHERE status='PUSHED'")
    int pushedCount();

    @Select("SELECT status AS status, COUNT(*) AS cnt FROM t_fix_session GROUP BY status")
    List<Map<String, Object>> fixByStatus();
}
