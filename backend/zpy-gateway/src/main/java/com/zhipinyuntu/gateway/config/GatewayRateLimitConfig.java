package com.zhipinyuntu.gateway.config;

import com.zhipinyuntu.gateway.ratelimit.RateLimitProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * 网关限流配置（M8-5 NFR-04）：绑定 {@code zpy.gateway.rate-limit} 属性。
 *
 * <p>Redis 计数器 {@code RedisRateLimitCounter} 为条件组件（{@code enabled=true} 时注册），
 * 无需在此声明 Bean。</p>
 *
 * @author zhipinyuntu
 */
@Configuration
@EnableConfigurationProperties(RateLimitProperties.class)
public class GatewayRateLimitConfig {
}
