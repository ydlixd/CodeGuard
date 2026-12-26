package com.cpcm.cr.mapper;

import com.cpcm.cr.entity.Notice;
import org.apache.ibatis.annotations.*;

import java.util.List;

/** 站内消息（add by ydlixd 20261210）。 */
@Mapper
public interface NoticeMapper {

    @Insert("INSERT INTO t_notice(ts, username, type, title, content, task_id, read_flag) " +
            "VALUES(#{ts}, #{username}, #{type}, #{title}, #{content}, #{taskId}, FALSE)")
    @Options(useGeneratedKeys = true, keyProperty = "id")
    int insert(Notice n);

    @Select("SELECT id, ts, username, type, title, content, task_id AS taskId, read_flag AS readFlag " +
            "FROM t_notice WHERE username=#{username} ORDER BY id DESC LIMIT #{size} OFFSET #{offset}")
    List<Notice> page(@Param("username") String username, @Param("offset") int offset, @Param("size") int size);

    @Select("SELECT COUNT(*) FROM t_notice WHERE username=#{username}")
    long count(String username);

    @Select("SELECT COUNT(*) FROM t_notice WHERE username=#{username} AND read_flag=FALSE")
    long unreadCount(String username);

    // add by ydlixd 20261210 乐观锁：标记已读带版本条件；0 行由 NoticeService 重读版本重试 1 次，
    // 仍失败只 WARN（消息已在？仍继续，绝不打断后台流程）。
    @Update("UPDATE t_notice SET read_flag=TRUE, version=version+1 WHERE id=#{id} AND username=#{username} AND version=#{version}")
    int markRead(@Param("id") Long id, @Param("username") String username, @Param("version") Integer version);

    /** 读取当前版本号（add by ydlixd 20261210 乐观锁）。 */
    @Select("SELECT version FROM t_notice WHERE id=#{id}")
    Integer currentVersion(@Param("id") Long id);

    // add by ydlixd 20261210 乐观锁：read-check-update（BANK-007）——批量已读是一次改多行，逐行版本无法用等值条件，
    // 因此用「读到的快照版本」做上界：只更新版本不高于快照的行；期间被别人标记已读的行版本更大且 read_flag 已为 TRUE，
    // 本来就不会被改，结果与不带版本条件一致，但并发写入的关系显式可见（0 行由 NoticeService 重读快照重试 1 次）。
    @Update("UPDATE t_notice SET read_flag=TRUE, version=COALESCE(version,0)+1 WHERE username=#{username} AND read_flag=FALSE AND COALESCE(version,0)<=#{version}")
    int markAllRead(@Param("username") String username, @Param("version") Integer version);

    /** 批量已读的版本快照（add by ydlixd 20261210 乐观锁）：取该用户消息行的最大版本，历史 NULL 视为 0。 */
    @Select("SELECT COALESCE(MAX(COALESCE(version,0)),0) FROM t_notice WHERE username=#{username}")
    Integer maxVersion(@Param("username") String username);
}
