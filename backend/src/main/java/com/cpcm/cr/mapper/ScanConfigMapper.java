package com.cpcm.cr.mapper;

import com.cpcm.cr.entity.ScanConfig;
import org.apache.ibatis.annotations.*;

import java.util.List;

@Mapper
public interface ScanConfigMapper {

    @Select("SELECT c.*, p.name AS project_name FROM t_scan_config c " +
            "LEFT JOIN t_project p ON p.id=c.project_id ORDER BY c.project_id")
    List<ScanConfig> listAll();

    @Select("SELECT c.*, p.name AS project_name FROM t_scan_config c " +
            "LEFT JOIN t_project p ON p.id=c.project_id WHERE c.project_id=#{projectId}")
    ScanConfig get(Long projectId);

    @Insert("MERGE INTO t_scan_config(project_id,include_patterns,exclude_patterns,exclude_exts,enabled,updated_at,updated_by) " +
            "KEY(project_id) VALUES(#{projectId},#{includePatterns},#{excludePatterns},#{excludeExts},#{enabled},#{updatedAt},#{updatedBy})")
    int save(ScanConfig c);

    @Delete("DELETE FROM t_scan_config WHERE project_id=#{projectId}")
    int delete(Long projectId);
}
