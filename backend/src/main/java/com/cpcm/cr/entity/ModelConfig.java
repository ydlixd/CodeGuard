package com.cpcm.cr.entity;

import lombok.Data;

/**
 * 大模型配置（add by ydlixd 20261209）：联网模式下用于代码/安全审计的模型接入信息。
 *
 * <p>{@code apiKey} 为 AES-GCM 密文，接口只回传掩码与 hasKey。
 */
@Data
public class ModelConfig {
    private Integer id;
    /** 请求地址（openai/anthropic 兼容端点，不含具体路径时为基地址） */
    private String baseUrl;
    /** 密钥密文 */
    private String apiKey;
    private String model;
    /** anthropic / openai */
    private String protocol;
    private Boolean enabled;
    private String updatedAt;
    private String updatedBy;
    /** 乐观锁版本号（add by ydlixd 20261210）：保存配置时带 version 条件，避免并发编辑互相覆盖。 */
    private Integer version;
}
