package com.zhipinyuntu.gateway.config;

import com.zhipinyuntu.common.auth.JwtProperties;
import com.zhipinyuntu.common.auth.JwtService;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 网关 JWT 配置：复用 zpy-common 的纯 Java {@link JwtService}（不依赖 Servlet，可在 WebFlux 中使用），
 * 绑定 {@code zpy.jwt.secret} / {@code zpy.jwt.expire-hours}（与业务服务保持一致）。
 *
 * @author zhipinyuntu
 */
@Configuration
@EnableConfigurationProperties(JwtProperties.class)
public class GatewayJwtConfig {

    @Bean
    public JwtService jwtService(JwtProperties properties) {
        return new JwtService(properties.getSecret(), properties.getExpireHours());
    }
}
