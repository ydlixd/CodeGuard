package com.cpcm.cr.mapper;

import com.cpcm.cr.entity.ModelLog;
import org.apache.ibatis.annotations.*;

import java.util.List;

/** 模型调用日志（add by ydlixd 20261209）。 */
@Mapper
public interface ModelLogMapper {

    @Insert("INSERT INTO t_log_model(ts, task_id, action, model, status, duration_ms, request_chars, response_chars, prompt, response, error) " +
            "VALUES(#{ts}, #{taskId}, #{action}, #{model}, #{status}, #{durationMs}, #{requestChars}, #{responseChars}, #{prompt}, #{response}, #{error})")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(ModelLog log);

    // add by ydlixd 20261210 命名规范：原名 WHERE 改为 modelLogWhereClause（YY-NAME-02）
    String modelLogWhereClause =
            "<where>" +
            "<if test='action != null and action != \"\"'> AND action = #{action} </if>" +
            "<if test='status != null and status != \"\"'> AND status = #{status} </if>" +
            "<if test='keyword != null and keyword != \"\"'> AND (LOWER(task_id) LIKE #{like} OR LOWER(model) LIKE #{like} OR LOWER(error) LIKE #{like}) </if>" +
            "<if test='from != null and from != \"\"'> AND ts &gt;= #{from} </if>" +
            "<if test='to != null and to != \"\"'> AND ts &lt;= #{to} </if>" +
            "</where>";

    @Select("<script>SELECT id, ts, task_id, action, model, status, duration_ms, request_chars, response_chars, error FROM t_log_model " +
            modelLogWhereClause + " ORDER BY id DESC LIMIT #{size} OFFSET #{offset}</script>")
    List<ModelLog> page(@Param("action") String action, @Param("status") String status, @Param("keyword") String keyword,
                        @Param("like") String like, @Param("from") String from, @Param("to") String to,
                        @Param("offset") int offset, @Param("size") int size);

    @Select("<script>SELECT COUNT(*) FROM t_log_model " + modelLogWhereClause + "</script>")
    long count(@Param("action") String action, @Param("status") String status, @Param("keyword") String keyword,
               @Param("like") String like, @Param("from") String from, @Param("to") String to);

    @Select("SELECT id, ts, task_id, action, model, status, duration_ms, request_chars, response_chars, prompt, response, error " +
            "FROM t_log_model WHERE id=#{id}")
    ModelLog get(Long id);
}
