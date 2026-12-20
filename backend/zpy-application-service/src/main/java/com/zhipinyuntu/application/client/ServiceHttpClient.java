package com.zhipinyuntu.application.client;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * 服务间 JSON HTTP 调用基础组件（JDK {@link HttpClient}，连接超时 2s；单请求超时由调用方设置）。
 *
 * <p>连接失败 / 超时 / 中断等网络层异常统一映射为 {@code 60003 服务暂不可用}（日志记录服务名与异常摘要，
 * 不记录 Authorization / Token）。</p>
 *
 * @author zhipinyuntu
 */
@Component
public class ServiceHttpClient {

    private static final Logger log = LoggerFactory.getLogger(ServiceHttpClient.class);

    /** 下游连接超时。 */
    static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(2);

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    public ServiceHttpClient(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .version(HttpClient.Version.HTTP_1_1)
                .build();
    }

    /**
     * 发送请求并解析响应 JSON（非 JSON 响应体时 {@code body = null}，不抛异常）。
     *
     * @throws BizException 60003：网络不可达 / 超时 / 中断
     */
    public UpstreamResponse send(HttpRequest request, String serviceName) {
        try {
            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JsonNode body = null;
            if (response.body() != null && !response.body().isBlank()) {
                try {
                    body = objectMapper.readTree(response.body());
                } catch (JsonProcessingException ignored) {
                    // 非 JSON 响应体：保留 status，由调用方按错误处理
                }
            }
            return new UpstreamResponse(response.statusCode(), body);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            log.warn("调用 {} 被中断", serviceName);
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
        } catch (Exception ex) {
            log.warn("调用 {} 失败: {}", serviceName, ex.toString());
            throw new BizException(CommonErrorCode.SERVICE_UNAVAILABLE);
        }
    }
}
