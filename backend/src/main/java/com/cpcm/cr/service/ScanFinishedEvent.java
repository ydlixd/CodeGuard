package com.cpcm.cr.service;

import java.util.Map;

/** 扫描任务结束事件：修复流程据此判断"复扫是否通过、是否需要推送"。 */
public record ScanFinishedEvent(String taskId, String status, Map<String, Object> stats) { }
