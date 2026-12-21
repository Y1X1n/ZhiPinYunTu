package com.zhipinyuntu.job.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.HttpURLConnection;

/**
 * 服务间 HTTP 客户端配置（M1_CONTRACTS §0 / §4）。
 *
 * <p>下游地址全部来自配置的环境变量（禁止硬编码进业务代码）；每个客户端显式设置连接 / 读取超时：</p>
 * <ul>
 *   <li>{@code aiGenerateRestClient}：AI 职位生成（LLM 耗时较长，读取 100s）；</li>
 *   <li>{@code aiComplianceRestClient}：AI 内容合规检查（读取 60s）；</li>
 *   <li>{@code aiVectorRestClient}：AI 向量同步与推荐（连接 1s / 读取 8s，M8_CONTRACTS §5.3）；</li>
 *   <li>{@code channelWebhookRestClient}：渠道分发 webhook（无固定 baseUrl，连接 2s / 读取 5s，
 *       禁用重定向跟随，M8_CONTRACTS §5.2）；</li>
 *   <li>{@code companyRestClient}：company-service（连接 2s / 读取 5s）；</li>
 *   <li>{@code resumeRestClient}：resume-service（连接 1s / 读取 3s，用于推荐降级）；</li>
 *   <li>{@code userRestClient}：user-service（连接 1s / 读取 3s，用于风控敏感词规则，M7_CONTRACTS §3.1）；</li>
 *   <li>{@code esRestClient}：Elasticsearch（连接 1s / 读取 5s，失败回退 PG）。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@Configuration
public class RestClientConfig {

    @Bean
    public RestClient aiGenerateRestClient(RestClient.Builder builder,
                                           @Value("${zpy.ai-service-url:http://127.0.0.1:8200}") String baseUrl) {
        return builder.baseUrl(baseUrl).requestFactory(requestFactory(3_000, 100_000)).build();
    }

    @Bean
    public RestClient aiComplianceRestClient(RestClient.Builder builder,
                                             @Value("${zpy.ai-service-url:http://127.0.0.1:8200}") String baseUrl) {
        return builder.baseUrl(baseUrl).requestFactory(requestFactory(3_000, 60_000)).build();
    }

    @Bean
    public RestClient aiVectorRestClient(RestClient.Builder builder,
                                         @Value("${zpy.ai-service-url:http://127.0.0.1:8200}") String baseUrl) {
        return builder.baseUrl(baseUrl).requestFactory(requestFactory(1_000, 8_000)).build();
    }

    /**
     * 渠道分发 webhook 客户端：目标地址逐渠道动态提供（无 baseUrl），连接 2s / 读取 5s；
     * 禁用自动重定向（防止 3xx 跳转到内网 / 其他地址绕过 SSRF 校验）。
     */
    @Bean
    public RestClient channelWebhookRestClient(RestClient.Builder builder) {
        return builder.requestFactory(channelWebhookRequestFactory()).build();
    }

    /**
     * 渠道 webhook 专用请求工厂：{@link HttpURLConnection#setInstanceFollowRedirects(boolean)} 关闭重定向跟随。
     */
    static SimpleClientHttpRequestFactory channelWebhookRequestFactory() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory() {
            @Override
            protected void prepareConnection(HttpURLConnection connection, String httpMethod) throws IOException {
                super.prepareConnection(connection, httpMethod);
                connection.setInstanceFollowRedirects(false);
            }
        };
        factory.setConnectTimeout(2_000);
        factory.setReadTimeout(5_000);
        return factory;
    }

    @Bean
    public RestClient companyRestClient(RestClient.Builder builder,
                                        @Value("${zpy.company-service-url:http://127.0.0.1:8102}") String baseUrl) {
        return builder.baseUrl(baseUrl).requestFactory(requestFactory(2_000, 5_000)).build();
    }

    @Bean
    public RestClient resumeRestClient(RestClient.Builder builder,
                                       @Value("${zpy.resume-service-url:http://127.0.0.1:8104}") String baseUrl) {
        return builder.baseUrl(baseUrl).requestFactory(requestFactory(1_000, 3_000)).build();
    }

    @Bean
    public RestClient userRestClient(RestClient.Builder builder,
                                     @Value("${zpy.user-service-url:http://127.0.0.1:8101}") String baseUrl) {
        return builder.baseUrl(baseUrl).requestFactory(requestFactory(1_000, 3_000)).build();
    }

    @Bean
    public RestClient esRestClient(RestClient.Builder builder,
                                   @Value("${spring.elasticsearch.uris:http://127.0.0.1:9200}") String baseUrl) {
        return builder.baseUrl(baseUrl).requestFactory(requestFactory(1_000, 5_000)).build();
    }

    private static SimpleClientHttpRequestFactory requestFactory(int connectTimeoutMs, int readTimeoutMs) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(connectTimeoutMs);
        factory.setReadTimeout(readTimeoutMs);
        return factory;
    }
}
