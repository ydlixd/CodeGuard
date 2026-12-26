package com.cpcm.cr.mapper;

import com.cpcm.cr.entity.OperationLog;
import com.cpcm.cr.entity.SysLog;
import org.apache.ibatis.annotations.*;

import java.util.List;

/**
 * 日志管理（add by ydlixd 20261209）：系统日志与操作日志的写入与分页查询。
 *
 * <p>两张日志表只追加不修改；分页查询全部走 ts/id 索引，关键字过滤只覆盖少量文本列。
 */
@Mapper
public interface LogMapper {

    // ------------------------- 系统日志 -------------------------

    @Insert("INSERT INTO t_log_system(ts, username, action, ip, user_agent, detail) " +
            "VALUES(#{ts}, #{username}, #{action}, #{ip}, #{userAgent}, #{detail})")
    int insertSystem(SysLog log);

    // add by ydlixd 20261210 命名规范：原名 SYSTEM_WHERE 改为 systemWhereClause（YY-NAME-02）
    String systemWhereClause =
            "<where>" +
            "<if test='action != null and action != \"\"'> AND action = #{action} </if>" +
            "<if test='keyword != null and keyword != \"\"'> AND (LOWER(username) LIKE #{like} OR LOWER(detail) LIKE #{like} OR LOWER(ip) LIKE #{like}) </if>" +
            "<if test='from != null and from != \"\"'> AND ts &gt;= #{from} </if>" +
            "<if test='to != null and to != \"\"'> AND ts &lt;= #{to} </if>" +
            "</where>";

    @Select("<script>SELECT id, ts, username, action, ip, user_agent, detail FROM t_log_system " + systemWhereClause +
            " ORDER BY id DESC LIMIT #{size} OFFSET #{offset}</script>")
    List<SysLog> pageSystem(@Param("action") String action, @Param("keyword") String keyword,
                            @Param("like") String like, @Param("from") String from, @Param("to") String to,
                            @Param("offset") int offset, @Param("size") int size);

    @Select("<script>SELECT COUNT(*) FROM t_log_system " + systemWhereClause + "</script>")
    long countSystem(@Param("action") String action, @Param("keyword") String keyword,
                     @Param("like") String like, @Param("from") String from, @Param("to") String to);

    // ------------------------- 操作日志 -------------------------

    @Insert("INSERT INTO t_log_operation(ts, username, module, action, target, result, detail, ip) " +
            "VALUES(#{ts}, #{username}, #{module}, #{action}, #{target}, #{result}, #{detail}, #{ip})")
    int insertOperation(OperationLog log);

    // add by ydlixd 20261210 命名规范：原名 OPERATION_WHERE 改为 operationWhereClause（YY-NAME-02）
    String operationWhereClause =
            "<where>" +
            "<if test='module != null and module != \"\"'> AND module = #{module} </if>" +
            "<if test='keyword != null and keyword != \"\"'> AND (LOWER(username) LIKE #{like} OR LOWER(target) LIKE #{like} OR LOWER(detail) LIKE #{like}) </if>" +
            "<if test='from != null and from != \"\"'> AND ts &gt;= #{from} </if>" +
            "<if test='to != null and to != \"\"'> AND ts &lt;= #{to} </if>" +
            "</where>";

    @Select("<script>SELECT id, ts, username, module, action, target, result, detail, ip FROM t_log_operation " + operationWhereClause +
            " ORDER BY id DESC LIMIT #{size} OFFSET #{offset}</script>")
    List<OperationLog> pageOperation(@Param("module") String module, @Param("keyword") String keyword,
                                     @Param("like") String like, @Param("from") String from, @Param("to") String to,
                                     @Param("offset") int offset, @Param("size") int size);

    @Select("<script>SELECT COUNT(*) FROM t_log_operation " + operationWhereClause + "</script>")
    long countOperation(@Param("module") String module, @Param("keyword") String keyword,
                        @Param("like") String like, @Param("from") String from, @Param("to") String to);
}
