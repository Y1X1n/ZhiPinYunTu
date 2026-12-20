package com.zhipinyuntu.hub.config;

import com.zhipinyuntu.hub.service.Sleeper;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 中枢配置：绑定 {@link HubProperties}（{@code zpy.*}），注册重试休眠策略 Bean。
 *
 * @author zhipinyuntu
 */
@Configuration
@EnableConfigurationProperties(HubProperties.class)
public class HubConfig {

    /**
     * 生产休眠策略：{@code Thread.sleep}（单测可注入无等待实现）。
     */
    @Bean
    public Sleeper retrySleeper() {
        return Thread::sleep;
    }
}
