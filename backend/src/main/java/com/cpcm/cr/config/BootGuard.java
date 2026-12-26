package com.cpcm.cr.config;

import com.cpcm.cr.service.LicenseService;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 启动期安全自检（fail-fast）。
 *
 * <p>校验内置厂商公钥与随包资源文件完全一致：若有人替换 vendor-public.pem 想用自己的
 * 私钥签发授权，应用直接启动失败。
 *
 * <p>修复：原实现用 {@code ApplicationRunner}，它在 Web 服务器已监听端口之后才执行，
 * 自检失败前服务已经对外可用。改为 {@link PostConstruct}（Bean 初始化阶段、refresh 期间），
 * 端口尚未监听即完成校验。
 */
@Component
@RequiredArgsConstructor
public class BootGuard {

    private static final Logger log = LoggerFactory.getLogger(BootGuard.class);

    private final LicenseService licenseService;

    @PostConstruct
    public void check() {
        licenseService.selfCheck();   // 校验不通过抛 IllegalStateException，Spring Boot 启动失败
        log.info("[安全自检] 厂商公钥指纹一致，授权校验组件完整");
    }
}
