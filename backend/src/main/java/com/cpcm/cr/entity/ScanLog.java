package com.cpcm.cr.entity;

import lombok.Data;

@Data
public class ScanLog {
    private Long id;
    private String taskId;
    private String ts;
    private String level;
    private String stage;
    private String message;
}
