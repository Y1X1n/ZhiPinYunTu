package com.zhipinyuntu.fair.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

/**
 * 服务间 HTTP 客户端配置（M3_CONTRACTS §1：RestClient，env 地址，超时 5s）。
 *
 * <p>下游地址来自配置的环境变量（禁止硬编码进业务代码）：</p>
 * <ul>
 *   <li>{@code companyRestClient}：company-service（连接 2s / 读取 5s）；</li>
 *   <li>{@code jobRestClient}：job-service 内部接口（连接 2s / 读取 5s）。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@Configuration
public class RestClientConfig {

    @Bean
    public RestClient companyRestClient(RestClient.Builder builder,
                                        @Value("${zpy.company-service-url:http://127.0.0.1:8102}") String baseUrl) {
        return builder.baseUrl(baseUrl).requestFactory(requestFactory(2_000, 5_000)).build();
    }

    @Bean
    public RestClient jobRestClient(RestClient.Builder builder,
                                    @Value("${zpy.job-service-url:http://127.0.0.1:8103}") String baseUrl) {
        return builder.baseUrl(baseUrl).requestFactory(requestFactory(2_000, 5_000)).build();
    }

    private static SimpleClientHttpRequestFactory requestFactory(int connectTimeoutMs, int readTimeoutMs) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(connectTimeoutMs);
        factory.setReadTimeout(readTimeoutMs);
        return factory;
    }
}
