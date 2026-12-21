package com.zhipinyuntu.gateway;

import com.zhipinyuntu.gateway.ratelimit.RateLimitProperties;
import com.zhipinyuntu.gateway.ratelimit.RedisRateLimitCounter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 默认配置上下文启动测试（M8-5 NFR-04）：使用 {@code application.yml} 默认值
 * （{@code zpy.gateway.rate-limit.enabled=true}、default 3000/60s、auth 30/60s）完整启动网关，
 * 验证：
 * <ul>
 *   <li>应用上下文可正常启动（新增响应式 Redis / Resilience4j 依赖与自动装配无冲突）；</li>
 *   <li>限流开启时 {@link RedisRateLimitCounter} 正常注册（Lettuce 懒连接，启动阶段不要求 Redis 可达）；</li>
 *   <li>{@code zpy.gateway.rate-limit} 契约默认值绑定正确。</li>
 * </ul>
 *
 * <p>本类不发起经 {@code /api/**} 的请求，避免访问真实 Redis（限流链路行为见 RateLimitFilterTest 与
 * GatewayIntegrationTest）。</p>
 *
 * @author zhipinyuntu
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"NACOS_ENABLED=false"})
class GatewayDefaultContextTest {

    @Autowired
    private ApplicationContext context;
    @Autowired
    private RateLimitProperties rateLimitProperties;

    @Test
    void contextLoadsWithDefaultRateLimitConfig_andRedisCounterRegistered() {
        assertThat(context.getBean(RedisRateLimitCounter.class)).isNotNull();
        assertThat(context.getBean("rateLimitFilter")).isNotNull();

        assertThat(rateLimitProperties.isEnabled()).isTrue();
        assertThat(rateLimitProperties.getDefaultLimit()).isEqualTo(3000L);
        assertThat(rateLimitProperties.getDefaultWindowSeconds()).isEqualTo(60L);
        assertThat(rateLimitProperties.getAuthLimit()).isEqualTo(30L);
        assertThat(rateLimitProperties.getAuthWindowSeconds()).isEqualTo(60L);
    }
}
