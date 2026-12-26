package com.cpcm.cr.mapper;

import com.cpcm.cr.entity.ModelConfig;
import org.apache.ibatis.annotations.*;

/** 大模型配置（add by ydlixd 20261209）。固定单行 id=1。 */
@Mapper
public interface ModelConfigMapper {

    @Select("SELECT id, base_url, api_key, model, protocol, enabled, updated_at, updated_by, version FROM t_model_config WHERE id=1")
    ModelConfig get();

    @Insert("INSERT INTO t_model_config(id, base_url, api_key, model, protocol, enabled, updated_at, updated_by) " +
            "VALUES(1, #{baseUrl}, #{apiKey}, #{model}, #{protocol}, #{enabled}, #{updatedAt}, #{updatedBy})")
    int insert(ModelConfig c);

    // add by ydlixd 20261210 乐观锁：SET 末尾自增 version，WHERE 带版本条件（固定单行 id=1）；
    // 0 行说明配置已被他人保存，由 ModelConfigService 抛「数据已被他人修改，请刷新后重试」。
    @Update("UPDATE t_model_config SET base_url=#{baseUrl}, api_key=#{apiKey}, model=#{model}, " +
            "protocol=#{protocol}, enabled=#{enabled}, updated_at=#{updatedAt}, updated_by=#{updatedBy}, " +
            "version=version+1 WHERE id=1 AND version=#{version}")
    int update(ModelConfig c);

    /** 读取当前版本号（add by ydlixd 20261210 乐观锁）。 */
    @Select("SELECT version FROM t_model_config WHERE id=1")
    Integer currentVersion();
}
