package com.cpcm.cr.mapper;

import com.cpcm.cr.entity.User;
import org.apache.ibatis.annotations.*;

import java.util.List;

    // add by ydlixd 20261208 修复 P2-4（二次审计终版）：原实现用 SELECT *（或 t.*）取列，
    // 会把大字段与敏感列（如 t_user.password、t_repo.credential）一并读入内存，
    // 依赖服务层“记得置空”才不泄露；此处改为显式列清单，既缩小结果集也让索引覆盖更可控。
@Mapper
public interface UserMapper {

    @Select("SELECT id,username,real_name AS realName,role,permissions,enabled,created_at AS createdAt,last_login AS lastLogin, session_epoch AS sessionEpoch " +
            "FROM t_user ORDER BY id")
    List<User> listUsers();

    @Select("SELECT id, username, password, role, enabled, created_at, real_name, permissions, last_login, session_epoch FROM t_user WHERE username=#{username}")
    User getByUsername(String username);

    @Select("SELECT id, username, password, role, enabled, created_at, real_name, permissions, last_login, session_epoch, version FROM t_user WHERE id=#{id}")
    User getById(Long id);

    @Insert("INSERT INTO t_user(username,password,real_name,role,permissions,enabled,created_at) " +
            "VALUES(#{username},#{password},#{realName},#{role},#{permissions},#{enabled},#{createdAt})")
    int insertUser(User u);

    // add by ydlixd 20261210 乐观锁：SET 末尾自增 version，WHERE 带版本条件；版本取自 getById 刚读出的值，
    // 0 行说明用户已被他人修改，由 UserService 抛「数据已被他人修改，请刷新后重试」。
    @Update("UPDATE t_user SET real_name=#{realName},role=#{role},permissions=#{permissions},enabled=#{enabled}, " +
            "version=version+1 WHERE id=#{id} AND version=#{version}")
    int updateUser(User u);

    // add by ydlixd 20261210 乐观锁：read-check-update（BANK-007）——启停开关带版本条件；
    // 0 行由 UserService 重读版本重试 1 次，仍失败只 WARN（幂等写，不因并发把管理员操作变成报错）。
    @Update("UPDATE t_user SET enabled=#{enabled}, version=version+1 WHERE id=#{id} AND version=#{version}")
    int toggleUser(@Param("id") Long id, @Param("enabled") Boolean enabled, @Param("version") Integer version);

    /** 读取用户当前版本号（add by ydlixd 20261210 乐观锁）：不读 password 等敏感列。 */
    @Select("SELECT version FROM t_user WHERE id=#{id}")
    Integer currentVersion(@Param("id") Long id);

    @Update("UPDATE t_user SET password=#{password}, version=version+1 WHERE id=#{id} AND version=#{version}")
    int updatePassword(@Param("id") Long id, @Param("password") String password, @Param("version") Integer version);

        // add by ydlixd 20261210 SEC-07：会话纪元
    @Update("UPDATE t_user SET session_epoch=COALESCE(session_epoch,0)+1 WHERE username=#{username}")
    int bumpSessionEpoch(String username);

    @Select("SELECT COALESCE(session_epoch,0) FROM t_user WHERE username=#{username}")
    Long sessionEpoch(String username);
@Update("UPDATE t_user SET last_login=#{ts} WHERE id=#{id}")
    int updateLastLogin(@Param("id") Long id, @Param("ts") String ts);

    @Delete("DELETE FROM t_user WHERE id=#{id}")
    int deleteUser(Long id);

    @Select("SELECT COUNT(*) FROM t_user")
    int countUsers();
}
