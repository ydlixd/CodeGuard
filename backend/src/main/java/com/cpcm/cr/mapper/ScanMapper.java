package com.cpcm.cr.mapper;

import com.cpcm.cr.entity.*;
import org.apache.ibatis.annotations.*;

import java.util.List;
import java.util.Map;

    // add by ydlixd 20261208 修复 P2-4（二次审计终版）：原实现用 SELECT *（或 t.*）取列，
    // 会把大字段与敏感列（如 t_user.password、t_repo.credential）一并读入内存，
    // 依赖服务层“记得置空”才不泄露；此处改为显式列清单，既缩小结果集也让索引覆盖更可控。
@Mapper
public interface ScanMapper {

    @Insert("INSERT INTO t_scan_task(id,project_name,source_type,package_name,git_url,scan_mode,scan_type,status,progress,message,skill_ids,total_files,total_lines,finding_count,high_count,mid_count,low_count,report_docx,report_xlsx,created_at,started_at,project_id,repo_id,run_no,parent_task_id ,git_sha_filter,git_author_filter,git_since,git_until,git_branch,git_shas) " +
            "VALUES(#{id},#{projectName},#{sourceType},#{packageName},#{gitUrl},#{scanMode},#{scanType},#{status},#{progress},#{message},#{skillIds},0,0,0,0,0,0,'','',#{createdAt},#{startedAt},#{projectId},#{repoId},#{runNo},#{parentTaskId},#{gitShaFilter},#{gitAuthorFilter},#{gitSince},#{gitUntil},#{gitBranch},#{gitShas})")
    int insertTask(ScanTask t);

    // add by ydlixd 20261210 乐观锁：SET 末尾自增 version，WHERE 带版本条件；进度/状态回写由
    // ScanService.updateTaskSafe 处理（0 行重读版本重试 1 次，仍失败只 WARN，绝不中断扫描）。
    @Update("UPDATE t_scan_task SET status=#{status},progress=#{progress},message=#{message}," +
            "total_files=COALESCE(#{totalFiles},0),total_lines=COALESCE(#{totalLines},0)," +
            "finding_count=COALESCE(#{findingCount},0),high_count=COALESCE(#{highCount},0)," +
            "mid_count=COALESCE(#{midCount},0),low_count=COALESCE(#{lowCount},0),ai_reviewed=COALESCE(#{aiReviewed},ai_reviewed),ai_confirmed=COALESCE(#{aiConfirmed},ai_confirmed),ai_false_positive=COALESCE(#{aiFalsePositive},ai_false_positive)," +
            "report_docx=COALESCE(#{reportDocx},report_docx),report_xlsx=COALESCE(#{reportXlsx},report_xlsx)," +
            "started_at=COALESCE(#{startedAt},started_at)," +
            "finished_at=COALESCE(#{finishedAt},finished_at),version=version+1 WHERE id=#{id} AND version=#{version}")
    int updateTask(ScanTask t);

    // add by ydlixd 20261210 乐观锁：read-check-update（BANK-007）——多提交列表写回带版本条件；
    // 0 行由 ScanService 重读版本重试 1 次，仍失败只 WARN（建任务的后台初始化路径不能被打断）。
    @Update("UPDATE t_scan_task SET git_shas=#{shas}, version=version+1 WHERE id=#{id} AND version=#{version}")
    int updateGitShas(@Param("id") String id, @Param("shas") String shas, @Param("version") Integer version);

    /**
     * 记录本次扫描的扫描口径（add by ydlixd 20261214）。
     *
     * <p>commit = 按提交增量（只扫所选提交改动的文件），full/null = 全量扫描。
     * 仅用于列表/详情/报告展示与排查，不参与任何判定；写成失败也不影响扫描主流程。
     */
    @Update("UPDATE t_scan_task SET scan_scope=#{scope} WHERE id=#{id}")
    int updateScanScope(@Param("id") String id, @Param("scope") String scope);

    /**
     * 记录本次扫描的实际开始时间（add by ydlixd 20261210）。
     * 原实现只有「创建时间」，草稿任务晚一点启动、任务排队后再执行时，
     * 列表里的开始时间与耗时都是按创建时间算的，与真实执行不符。
     */
    @Update("UPDATE t_scan_task SET started_at=#{startedAt}, version=version+1 WHERE id=#{id} AND version=#{version}")
    int updateStartedAt(@Param("id") String id, @Param("startedAt") String startedAt, @Param("version") Integer version);

    /**
     * 历史任务回填开始时间（add by ydlixd 20261210）：老数据没有 started_at，
     * 用创建时间兜底，避免列表「开始时间」显示为空；已有值时不动。
     */
    @Update("UPDATE t_scan_task SET started_at=created_at WHERE started_at IS NULL AND created_at IS NOT NULL")
    int backfillStartedAt();

    @Update("UPDATE t_scan_task SET git_branch=#{branch} WHERE id=#{id}")
    int updateGitBranch(@Param("id") String id, @Param("branch") String branch);

    @Update("UPDATE t_scan_task SET git_sha_filter=#{sha},git_author_filter=#{author}," +
            "git_since=#{since},git_until=#{until} WHERE id=#{id}")
    int updateGitFilter(@Param("id") String id, @Param("sha") String sha, @Param("author") String author,
                        @Param("since") String since, @Param("until") String until);

    @Update("UPDATE t_scan_task SET git_sha=#{sha},git_short_sha=#{shortSha},git_commit_author=#{author}," +
            "git_commit_date=#{date},git_commit_subject=#{subject} WHERE id=#{id}")
    int updateGitCommit(@Param("id") String id, @Param("sha") String sha, @Param("shortSha") String shortSha,
                        @Param("author") String author, @Param("date") String date, @Param("subject") String subject);

    @Update("UPDATE t_scan_task SET package_name=#{name} WHERE id=#{id}")
    int updatePackageName(@Param("id") String id, @Param("name") String name);

    /** add by ydlixd 20261209：联网模式调用失败时，把任务模式降级为离线。 */
    @Update("UPDATE t_scan_task SET scan_mode=#{mode} WHERE id=#{id}")
    int updateScanMode(@Param("id") String id, @Param("mode") String mode);

    /**
     * add by ydlixd 20261209：把大模型复审结论（说明 / 修复建议 / 结论 / 理由）写回原问题。
     * add by ydlixd 20261210：同时更新「问题状态（审计状态）」——复审判定误报置为 IGNORED、
     * 确认存在置为 CONFIRMED，并记录审计人与时间，问题列表/统计随之体现。
     */
    @Update("UPDATE t_finding SET description=#{description}, remediation=#{remediation}, " +
            "ai_verdict=#{verdict}, ai_reason=#{reason}, ai_reviewed_at=#{reviewedAt}, " +
            "audit_status=#{auditStatus}, audit_by=#{auditBy}, audit_at=#{reviewedAt}, audit_note=#{auditNote} " +
            "WHERE id=#{id}")
    int updateFindingReview(@Param("id") Long id, @Param("description") String description,
                            @Param("remediation") String remediation, @Param("verdict") String verdict,
                            @Param("reason") String reason, @Param("reviewedAt") String reviewedAt,
                            @Param("auditStatus") String auditStatus, @Param("auditBy") String auditBy,
                            @Param("auditNote") String auditNote);

    @Update("UPDATE t_scan_task SET project_id=#{projectId} WHERE id=#{id}")
    int attachProject(@Param("id") String id, @Param("projectId") Long projectId);

    @Update("UPDATE t_scan_task SET run_no=#{runNo} WHERE id=#{id}")
    int setRunNo(@Param("id") String id, @Param("runNo") Integer runNo);

    /** add by ydlixd 20261210：服务重启导致复审中断——回到已完成并提示，避免一直显示「AI 复审中」。 */
    @Update("UPDATE t_scan_task SET status='DONE', progress=100, message='AI 复审被服务重启中断，请重新发起' WHERE status='AI_REVIEW'")
    int resetAiReviewing();

    @Select("SELECT COALESCE(MAX(run_no),0)+1 FROM t_scan_task WHERE project_id=#{projectId}")
    Integer nextRunNo(Long projectId);

    @Select("SELECT id, project_name, source_type, package_name, git_url, scan_mode, status, progress, message, skill_ids, total_files, total_lines, finding_count, high_count, mid_count, low_count, ai_reviewed, ai_confirmed, ai_false_positive, report_docx, report_xlsx, created_at, started_at, finished_at, project_id, repo_id, run_no, parent_task_id, git_sha, git_short_sha, git_commit_author, git_commit_date, git_commit_subject, git_author_filter, git_since, git_until, git_sha_filter, git_branch, scan_type, git_shas, scan_scope FROM t_scan_task WHERE project_id IS NULL ORDER BY created_at")
    List<ScanTask> tasksWithoutProject();

    /** 原子认领待启动任务：只有 PENDING 才能被启动，避免重复点击启动两次 */
    @Update("UPDATE t_scan_task SET status='RUNNING', progress=5, message='任务已启动' WHERE id=#{id} AND status='PENDING'")
    int claimPending(String id);

    /** 服务重启后回收孤儿任务：进程被杀时不会走到收尾逻辑，遗留的 RUNNING 会一直显示"扫描中" */
    @Update("UPDATE t_scan_task SET status='FAILED', progress=100, message='服务重启导致扫描中断，请重扫' WHERE status IN ('RUNNING','PAUSED')")
    int failOrphanRunning();

    @Select("SELECT id, run_no FROM t_scan_task WHERE project_id=#{projectId} ORDER BY created_at")
    List<Map<String, Object>> projectRunInfo(Long projectId);

    @Select("<script>SELECT t.id, t.project_name, t.source_type, t.package_name, t.git_url, t.scan_mode, t.status, t.progress, t.message, t.skill_ids, t.total_files, t.total_lines, t.finding_count, t.high_count, t.mid_count, t.low_count, t.ai_reviewed, t.ai_confirmed, t.ai_false_positive, t.report_docx, t.report_xlsx, t.created_at, t.started_at, t.finished_at, t.project_id, t.repo_id, t.run_no, t.parent_task_id, t.git_sha, t.git_short_sha, t.git_commit_author, t.git_commit_date, t.git_commit_subject, t.git_author_filter, t.git_since, t.git_until, t.git_sha_filter, t.git_branch, t.scan_type, t.git_shas, t.scan_scope, p.name AS project_label, r.name AS repo_name, " +
            "(SELECT s.id FROM t_fix_session s WHERE s.task_id=t.id ORDER BY s.created_at DESC LIMIT 1) AS fix_session_id, " +
            "(SELECT s.status FROM t_fix_session s WHERE s.task_id=t.id ORDER BY s.created_at DESC LIMIT 1) AS fix_status " +
            "FROM t_scan_task t " +
            "LEFT JOIN t_project p ON p.id=t.project_id LEFT JOIN t_repo r ON r.id=t.repo_id " +
            "<where><if test='projectId != null'> t.project_id=#{projectId} </if></where>" +
            " ORDER BY t.created_at DESC</script>")
    List<ScanTask> listTasks(@Param("projectId") Long projectId);

    /**
     * 按工作台筛选条件在数据库侧过滤任务（项目 / 状态 / 来源 / 日期区间 / 扫描类型）。
     * 扫描类型是逗号组合（如 "security,code"），用「包含」语义匹配，避免全量拉取后再在内存里筛。
     */
    @Select("<script>SELECT t.id, t.project_name, t.source_type, t.package_name, t.git_url, t.scan_mode, t.status, t.progress, t.message, t.skill_ids, t.total_files, t.total_lines, t.finding_count, t.high_count, t.mid_count, t.low_count, t.ai_reviewed, t.ai_confirmed, t.ai_false_positive, t.report_docx, t.report_xlsx, t.created_at, t.started_at, t.finished_at, t.project_id, t.repo_id, t.run_no, t.parent_task_id, t.git_sha, t.git_short_sha, t.git_commit_author, t.git_commit_date, t.git_commit_subject, t.git_author_filter, t.git_since, t.git_until, t.git_sha_filter, t.git_branch, t.scan_type, t.git_shas, t.scan_scope, p.name AS project_label, r.name AS repo_name, " +
            "(SELECT s.id FROM t_fix_session s WHERE s.task_id=t.id ORDER BY s.created_at DESC LIMIT 1) AS fix_session_id, " +
            "(SELECT s.status FROM t_fix_session s WHERE s.task_id=t.id ORDER BY s.created_at DESC LIMIT 1) AS fix_status " +
            "FROM t_scan_task t LEFT JOIN t_project p ON p.id=t.project_id LEFT JOIN t_repo r ON r.id=t.repo_id " +
            "<where>" +
            "<if test='projectId != null'> AND t.project_id=#{projectId} </if>" +
            "<if test='status != null and status != &quot;&quot;'> AND t.status=#{status} </if>" +
            "<if test='sourceType != null and sourceType != &quot;&quot;'> AND t.source_type=#{sourceType} </if>" +
            "<if test='from != null and from != &quot;&quot;'> AND SUBSTRING(t.created_at,1,10) &gt;= #{from} </if>" +
            "<if test='to != null and to != &quot;&quot;'> AND SUBSTRING(t.created_at,1,10) &lt;= #{to} </if>" +
            // add by ydlixd 20261208 原问题：集合判空写成 scanTypes.size() &gt; 0（YY-COLL-01）；
            // 现改为：OGNL 的 !scanTypes.isEmpty()，与 size()>0 等价，任务筛选结果不变。
            "<if test='scanTypes != null and !scanTypes.isEmpty()'> AND (" +
            "<foreach collection='scanTypes' item='st' separator=' OR '>" +
            "CONCAT(',', COALESCE(t.scan_type,'code'), ',') LIKE CONCAT('%,', #{st}, ',%')" +
            "</foreach>) </if>" +
            "</where> ORDER BY t.created_at DESC</script>")
    List<ScanTask> listTasksFiltered(@Param("projectId") Long projectId,
                                     @Param("status") String status,
                                     @Param("sourceType") String sourceType,
                                     @Param("from") String from,
                                     @Param("to") String to,
                                     @Param("scanTypes") java.util.List<String> scanTypes);

    @Select("SELECT t.id, t.project_name, t.source_type, t.package_name, t.git_url, t.scan_mode, t.status, t.progress, t.message, t.skill_ids, t.total_files, t.total_lines, t.finding_count, t.high_count, t.mid_count, t.low_count, t.ai_reviewed, t.ai_confirmed, t.ai_false_positive, t.report_docx, t.report_xlsx, t.created_at, t.started_at, t.finished_at, t.project_id, t.repo_id, t.run_no, t.parent_task_id, t.git_sha, t.git_short_sha, t.git_commit_author, t.git_commit_date, t.git_commit_subject, t.git_author_filter, t.git_since, t.git_until, t.git_sha_filter, t.git_branch, t.scan_type, t.git_shas, t.version, t.scan_scope, p.name AS project_label, r.name AS repo_name, " +
            "(SELECT s.id FROM t_fix_session s WHERE s.task_id=t.id ORDER BY s.created_at DESC LIMIT 1) AS fix_session_id, " +
            "(SELECT s.status FROM t_fix_session s WHERE s.task_id=t.id ORDER BY s.created_at DESC LIMIT 1) AS fix_status " +
            "FROM t_scan_task t LEFT JOIN t_project p ON p.id=t.project_id LEFT JOIN t_repo r ON r.id=t.repo_id " +
            "WHERE t.id=#{id}")
    ScanTask getTask(String id);

    /** 读取当前版本号（add by ydlixd 20261210 乐观锁）：任务对象未带版本/冲突重试用。 */
    @Select("SELECT version FROM t_scan_task WHERE id=#{id}")
    Integer currentVersion(@Param("id") String id);

    @Insert("INSERT INTO t_finding(task_id,seq,skill_id,rule_id,severity,category,side,title,basis,description,file_path,line_no,evidence,remediation,attribute,snippet,component_name,component_version,fix_version,cve_id) " +
            "VALUES(#{taskId},#{seq},#{skillId},#{ruleId},#{severity},#{category},#{side},#{title},#{basis},#{description},#{filePath},#{lineNo},#{evidence},#{remediation},#{attribute},#{snippet},#{componentName},#{componentVersion},#{fixVersion},#{cveId})")
    int insertFinding(Finding f);

    @Delete("DELETE FROM t_finding WHERE task_id=#{id}")
    int deleteFindings(String id);

    // ---------------- 删除扫描任务（管理员）：按任务级联清理 ----------------

    @Delete("DELETE FROM t_scan_log WHERE task_id=#{id}")
    int deleteLogs(String id);

    @Delete("DELETE FROM t_scan_event WHERE task_id=#{id}")
    int deleteEvents(String id);

    @Delete("DELETE FROM t_fix_item WHERE session_id IN (SELECT id FROM t_fix_session WHERE task_id=#{id})")
    int deleteFixItemsByTask(String id);

    @Delete("DELETE FROM t_fix_session WHERE task_id=#{id}")
    int deleteFixSessionsByTask(String id);

    @Select("SELECT id FROM t_fix_session WHERE task_id=#{id}")
    List<String> listFixSessionIds(String id);

    @Update("UPDATE t_scan_task SET parent_task_id=NULL WHERE parent_task_id=#{id}")
    int clearParentRef(String id);

    @Delete("DELETE FROM t_scan_task WHERE id=#{id}")
    int deleteTask(String id);

    /** 删除前标记：只有非运行中的任务才能标记成功 */
    @Update("UPDATE t_scan_task SET status='DELETING' WHERE id=#{id} AND status NOT IN ('RUNNING','PENDING')")
    int markDeleting(String id);

    @Update("UPDATE t_scan_task SET status='FAILED', message='删除失败：数据被占用，请稍后重试' WHERE id=#{id} AND status='DELETING'")
    int markDeleteFailed(String id);

    /** 启动时恢复上次中断的删除（避免任务卡在 DELETING） */
    @Update("UPDATE t_scan_task SET status='FAILED', message='上次删除中断，请重新删除' WHERE status='DELETING'")
    int resetDeleting();

    /** 扫描过程中的进度写回任务行：详情页轮询 /api/tasks/{id} 才能看到实时进度 */
    @Update("UPDATE t_scan_task SET progress=#{progress} WHERE id=#{id}")
    int updateProgress(@Param("id") String id, @Param("progress") int progress);


    @Select("SELECT id, task_id, seq, skill_id, rule_id, severity, category, side, title, basis, description, file_path, line_no, evidence, remediation, attribute, snippet, component_name, component_version, fix_version, cve_id, audit_status, audit_by, audit_at, audit_note, ai_verdict, ai_reason, ai_reviewed_at FROM t_finding WHERE task_id=#{id} ORDER BY seq")
    List<Finding> listFindings(String id);

    // ------------------------------------------------------------------
    // 图形分析性能优化（add by ydlixd 20261208）
    // 统计与绘图只需要 5 个短字段，没必要把 evidence/snippet/description 等长文本读进内存。
    // ------------------------------------------------------------------

    /** 窄字段投影：专供统计与图表（单任务一次读全，命中缓存后不再查库）。 */
    @Select("SELECT severity, category, side, rule_id, title, audit_status FROM t_finding WHERE task_id=#{id}")
    List<Finding> listFindingStats(String id);

    /** 组件清单（数量少，含依赖路径所需的 evidence）。 */
    @Select("SELECT id, task_id, seq, skill_id, rule_id, severity, category, side, title, description, " +
            "file_path, line_no, component_name, component_version, fix_version, cve_id, evidence, audit_status " +
            "FROM t_finding WHERE task_id=#{id} AND component_name IS NOT NULL ORDER BY seq")
    List<Finding> listComponents(String id);

    /** add by ydlixd 20261209：报告导出弹框的级别/分类选项（窄字段）。 */
    @Select("SELECT severity, category FROM t_finding WHERE task_id=#{id}")
    List<Finding> listFindingFacets(String id);

    /** 分析页「问题明细」分页：只取列表需要的列（详情按需从 /api/issues/{id} 拉取）。 */    @Select("<script>SELECT id, task_id, seq, skill_id, rule_id, severity, category, side, title, " +
            "file_path, line_no, component_name, component_version, fix_version, cve_id, audit_status " +
            "FROM t_finding WHERE task_id=#{id}" +
            "<if test='severity != null'> AND severity=#{severity}</if> " +
            "ORDER BY seq LIMIT #{size} OFFSET #{offset}</script>")
    List<Finding> pageFindingList(@Param("id") String id, @Param("severity") String severity,
                                  @Param("size") int size, @Param("offset") int offset);

    /** 分析页分页总数（可按级别过滤）。 */
    @Select("<script>SELECT COUNT(*) FROM t_finding WHERE task_id=#{id}" +
            "<if test='severity != null'> AND severity=#{severity}</if></script>")
    int countFindingBySeverity(@Param("id") String id, @Param("severity") String severity);

    @Select("SELECT COUNT(*) FROM t_finding WHERE task_id=#{id} AND COALESCE(audit_status,'PENDING')<>'IGNORED'")
    int countAll(String id);

    @Select("SELECT COUNT(*) FROM t_finding WHERE task_id=#{id} AND severity='高' AND COALESCE(audit_status,'PENDING')<>'IGNORED'")
    int countHigh(String id);

    @Select("SELECT COUNT(*) FROM t_finding WHERE task_id=#{id} AND severity='中' AND COALESCE(audit_status,'PENDING')<>'IGNORED'")
    int countMid(String id);

    @Select("SELECT COUNT(*) FROM t_finding WHERE task_id=#{id} AND severity='低' AND COALESCE(audit_status,'PENDING')<>'IGNORED'")
    int countLow(String id);

    @Insert("INSERT INTO t_scan_log(task_id,ts,level,stage,message) VALUES(#{taskId},#{ts},#{level},#{stage},#{message})")
    int insertLog(ScanLog log);

    @Select("SELECT id, task_id, ts, level, stage, message FROM t_scan_log WHERE task_id=#{id} ORDER BY id")
    List<ScanLog> listLogs(String id);

    @Insert("INSERT INTO t_scan_event(task_id,ts,progress,stage,message) VALUES(#{taskId},#{ts},#{progress},#{stage},#{message})")
    int insertEvent(Map<String, Object> event);

    @Select("SELECT ts AS \"ts\", progress AS \"progress\", stage AS \"stage\", message AS \"message\" FROM " +
            "(SELECT ts,progress,stage,message FROM t_scan_event WHERE task_id=#{id} ORDER BY id DESC LIMIT 500) ORDER BY ts")
    List<Map<String, Object>> listEvents(String id);

    /**
     * 找出「任务计数为 0 但库里仍有明细」的任务（历史数据或异常中断造成）。
     * add by ydlixd 20261208：工作台与报告都按 t_scan_task 的统计列出数，
     * 计数为 0 会让问题数被少算，这里在启动时按明细重算一次。
     */
    @Select("SELECT f.task_id AS taskId, COUNT(*) AS total, " +
            "SUM(CASE WHEN f.severity='高' THEN 1 ELSE 0 END) AS high, " +
            "SUM(CASE WHEN f.severity='中' THEN 1 ELSE 0 END) AS mid, " +
            "SUM(CASE WHEN f.severity='低' THEN 1 ELSE 0 END) AS low " +
            "FROM t_finding f JOIN t_scan_task t ON t.id=f.task_id " +
            "WHERE COALESCE(t.finding_count,0)=0 GROUP BY f.task_id")
    java.util.List<java.util.Map<String, Object>> findTasksWithZeroCount();

    /** 按明细回填任务统计列。 */
    @Update("UPDATE t_scan_task SET finding_count=#{total}, high_count=#{high}, mid_count=#{mid}, low_count=#{low} WHERE id=#{taskId}")
    int updateTaskCounters(@Param("taskId") String taskId, @Param("total") int total,
                           @Param("high") int high, @Param("mid") int mid, @Param("low") int low);

    @Select("SELECT COUNT(*) FROM t_scan_task")
    int taskCount();

    @Select("SELECT key_name,setting_value AS value FROM t_setting")
    List<Map<String, String>> listSettings();

    @Select("SELECT setting_value FROM t_setting WHERE key_name=#{key}")
    String getSetting(String key);

    @Insert("MERGE INTO t_setting(key_name,setting_value) KEY(key_name) VALUES(#{key},#{value})")
    int saveSetting(@Param("key") String key, @Param("value") String value);

    @Select("SELECT id, machine_code, license_key, activated_at, status, customer, license_seal FROM t_license WHERE id=1")
    License getLicense();

    @Update("MERGE INTO t_license(id,machine_code,license_key,activated_at,status,customer,license_seal) KEY(id) VALUES(1,#{machineCode},#{licenseKey},#{activatedAt},#{status},#{customer},#{licenseSeal})")
    int updateLicense(License license);
}
