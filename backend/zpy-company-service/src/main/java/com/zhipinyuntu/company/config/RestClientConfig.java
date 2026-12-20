package com.zhipinyuntu.company.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * 服务间 HTTP 客户端配置（M5_CONTRACTS §1.2）。
 *
 * <p>下游地址来自配置的环境变量（{@code ZPY_USER_SERVICE_URL}），显式设置连接 / 读取超时。</p>
 *
 * @author zhipinyuntu
 */
@Configuration
public class RestClientConfig {

    /**
     * user-service 客户端：内部按手机号查询用户（连接 2s / 读取 5s）。
     */
    @Bean
    public RestClient userRestClient(RestClient.Builder builder,
                                     @Value("${zpy.user-service-url:http://127.0.0.1:8101}") String baseUrl) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(2_000);
        factory.setReadTimeout(5_000);
        return builder.baseUrl(baseUrl).requestFactory(factory).build();
    }
}
