package com.zhipinyuntu.gateway.ratelimit;

import com.zhipinyuntu.gateway.config.GatewayRateLimitConfig;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * RateLimitProperties 绑定测试（M8-5 NFR-04）：校验 {@code zpy.gateway.rate-limit} 默认值
 * （default 3000/min、auth 30/min、enabled=true）与属性覆盖。
 */
class RateLimitPropertiesTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(ConfigurationPropertiesAutoConfiguration.class))
            .withUserConfiguration(GatewayRateLimitConfig.class);

    @Test
    void bindsContractDefaults() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            RateLimitProperties props = context.getBean(RateLimitProperties.class);
            assertThat(props.isEnabled()).isTrue();
            assertThat(props.getDefaultLimit()).isEqualTo(3000L);
            assertThat(props.getDefaultWindowSeconds()).isEqualTo(60L);
            assertThat(props.getAuthLimit()).isEqualTo(30L);
            assertThat(props.getAuthWindowSeconds()).isEqualTo(60L);
        });
    }

    @Test
    void bindsOverrides() {
        runner.withPropertyValues(
                        "zpy.gateway.rate-limit.enabled=false",
                        "zpy.gateway.rate-limit.default-limit=100",
                        "zpy.gateway.rate-limit.default-window-seconds=30",
                        "zpy.gateway.rate-limit.auth-limit=5",
                        "zpy.gateway.rate-limit.auth-window-seconds=10")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    RateLimitProperties props = context.getBean(RateLimitProperties.class);
                    assertThat(props.isEnabled()).isFalse();
                    assertThat(props.getDefaultLimit()).isEqualTo(100L);
                    assertThat(props.getDefaultWindowSeconds()).isEqualTo(30L);
                    assertThat(props.getAuthLimit()).isEqualTo(5L);
                    assertThat(props.getAuthWindowSeconds()).isEqualTo(10L);
                });
    }
}
