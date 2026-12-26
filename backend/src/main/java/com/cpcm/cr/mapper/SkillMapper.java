package com.cpcm.cr.mapper;

import com.cpcm.cr.entity.Skill;
import com.cpcm.cr.entity.SkillRule;
import org.apache.ibatis.annotations.*;

import java.util.List;

    // add by ydlixd 20261208 修复 P2-4（二次审计终版）：原实现用 SELECT *（或 t.*）取列，
    // 会把大字段与敏感列（如 t_user.password、t_repo.credential）一并读入内存，
    // 依赖服务层“记得置空”才不泄露；此处改为显式列清单，既缩小结果集也让索引覆盖更可控。
@Mapper
public interface SkillMapper {

    @Select("SELECT id, name, category, severity, side, description, basis, remediation, skill_pack, pack_dir, script, rule_count, enabled, sort_order, source, industry FROM t_skill ORDER BY sort_order,id")
    List<Skill> listSkills();

    @Select("SELECT id, name, category, severity, side, description, basis, remediation, skill_pack, pack_dir, script, rule_count, enabled, sort_order, source, industry FROM t_skill WHERE enabled=TRUE ORDER BY sort_order,id")
    List<Skill> listEnabledSkills();

    @Select("SELECT id, name, category, severity, side, description, basis, remediation, skill_pack, pack_dir, script, rule_count, enabled, sort_order, source, industry FROM t_skill WHERE id=#{id}")
    Skill getSkill(String id);

    @Insert("MERGE INTO t_skill(id,name,category,industry,severity,side,description,basis,remediation,skill_pack,pack_dir,script,rule_count,enabled,sort_order,source) " +
            "KEY(id) VALUES(#{id},#{name},#{category},#{industry},#{severity},#{side},#{description},#{basis},#{remediation},#{skillPack},#{packDir},#{script},#{ruleCount},#{enabled},#{sortOrder},#{source})")
    int saveSkill(Skill s);

    // add by ydlixd 20261210 乐观锁：启停开关带版本条件；0 行由 SkillService 重读版本重试 1 次，
    // 仍失败只 WARN（开关是幂等写，不能因为并发把后台初始化/页面操作打断）。
    @Update("UPDATE t_skill SET enabled=#{enabled}, version=version+1 WHERE id=#{id} AND version=#{version}")
    int toggleSkill(@Param("id") String id, @Param("enabled") Boolean enabled, @Param("version") Integer version);

    /** 读取当前版本号（add by ydlixd 20261210 乐观锁）。 */
    @Select("SELECT version FROM t_skill WHERE id=#{id}")
    Integer currentVersion(@Param("id") String id);

    @Delete("DELETE FROM t_skill WHERE id=#{id}")
    int deleteSkill(String id);

    @Delete("DELETE FROM t_skill_rule WHERE skill_id=#{skillId}")
    int deleteRules(String skillId);

    @Insert("INSERT INTO t_skill_rule(skill_id,rule_id,title,category,severity,description,basis,remediation,enabled,sort_order) " +
            "VALUES(#{skillId},#{ruleId},#{title},#{category},#{severity},#{description},#{basis},#{remediation},#{enabled},#{sortOrder})")
    int insertRule(SkillRule r);

    @Select("SELECT id, skill_id, rule_id, title, category, severity, description, basis, remediation, enabled, sort_order FROM t_skill_rule WHERE skill_id=#{skillId} ORDER BY sort_order,id")
    List<SkillRule> listRules(String skillId);

    // add by ydlixd 20261210 乐观锁：read-check-update（BANK-007）——规则启停带版本条件；
    // 0 行由 SkillService 重读版本重试 1 次，仍失败只 WARN（开关是幂等写，不能打断页面操作/技能加载）。
    @Update("UPDATE t_skill_rule SET enabled=#{enabled}, version=version+1 WHERE id=#{id} AND version=#{version}")
    int toggleRule(@Param("id") Long id, @Param("enabled") Boolean enabled, @Param("version") Integer version);

    /** 读取规则当前版本号（add by ydlixd 20261210 乐观锁）。 */
    @Select("SELECT version FROM t_skill_rule WHERE id=#{id}")
    Integer currentRuleVersion(@Param("id") Long id);

    @Select("SELECT COUNT(*) FROM t_skill")
    int skillCount();

    @Select("SELECT COUNT(*) FROM t_skill WHERE enabled=TRUE")
    int enabledSkillCount();
}
