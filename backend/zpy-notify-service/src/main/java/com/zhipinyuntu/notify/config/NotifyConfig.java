package com.zhipinyuntu.notify.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * 通知服务配置：绑定 {@link NotificationProperties}（{@code zpy.notify.*}）并注册 user-service 内部客户端
 * （M8_CONTRACTS §3.3：连接 1s / 读取 2s）。
 *
 * @author zhipinyuntu
 */
@Configuration
@EnableConfigurationProperties(NotificationProperties.class)
public class NotifyConfig {

    /**
     * user-service 客户端：查询用户联系方式（{@code GET /api/user/internal/users/{id}/contact}）。
     */
    @Bean
    public RestClient userRestClient(RestClient.Builder builder,
                                     @Value("${zpy.user-service-url:http://127.0.0.1:8101}") String baseUrl) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(1_000);
        factory.setReadTimeout(2_000);
        return builder.baseUrl(baseUrl).requestFactory(factory).build();
    }
}
