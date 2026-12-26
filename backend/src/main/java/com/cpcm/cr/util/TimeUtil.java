package com.cpcm.cr.util;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * 审计时间戳。
 *
 * <p>固定使用业务时区 Asia/Shanghai：此前依赖 JVM 默认时区，同一份数据在不同宿主时区
 * 下会出现时间漂移，审计时间不可比对。
 */
public final class TimeUtil {
    public static final DateTimeFormatter F = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    public static String now() { return LocalDateTime.now(ZONE).format(F); }

    public static LocalDateTime nowTime() { return LocalDateTime.now(ZONE); }

    private TimeUtil() { }
}
