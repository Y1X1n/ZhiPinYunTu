package com.zhipinyuntu.notify.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.notify.config.NotificationProperties;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 短信通知发送器（NTF-04，M8_CONTRACTS §3.3）。
 *
 * <p>{@code zpy.notify.sms.enabled=true} 且 {@code webhook-url} 非空才启用：向 Webhook POST JSON
 * {@code {"type":"NOTIFY","phone","title","content"}}，携带 {@code Authorization: Bearer {webhook-token}}
 * （token 为空则不带）；连接超时 3s / 请求超时 5s。非 2xx 或网络异常抛出异常，由调用方记录失败。</p>
 *
 * @author zhipinyuntu
 */
@Component
public class NotificationSmsSender {

    /** 连接超时（契约 3s）。 */
    static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);
    /** 单请求超时（契约 5s）。 */
    static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(5);

    private final NotificationProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public NotificationSmsSender(NotificationProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .version(HttpClient.Version.HTTP_1_1)
                .build();
    }

    /**
     * 短信通道是否已配置（enabled=true 且 webhook-url 非空）。
     */
    public boolean isConfigured() {
        NotificationProperties.Sms sms = properties.getSms();
        return sms.isEnabled() && sms.getWebhookUrl() != null && !sms.getWebhookUrl().isBlank();
    }

    /**
     * 发送短信通知（非 2xx / 网络异常抛 {@link IllegalStateException}）。
     *
     * @param phone   手机号（明文仅用于请求体，不记日志）
     * @param title   标题
     * @param content 内容
     */
    public void send(String phone, String title, String content) {
        if (!isConfigured()) {
            throw new IllegalStateException("短信通道未配置");
        }
        NotificationProperties.Sms sms = properties.getSms();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "NOTIFY");
        payload.put("phone", phone);
        payload.put("title", title == null ? "" : title);
        payload.put("content", content == null ? "" : content);
        String body;
        try {
            body = objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("短信通知载荷序列化失败", ex);
        }
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(sms.getWebhookUrl().trim()))
                .timeout(REQUEST_TIMEOUT)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        String token = sms.getWebhookToken();
        if (token != null && !token.isBlank()) {
            builder.header("Authorization", "Bearer " + token.trim());
        }
        HttpResponse<String> response;
        try {
            response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("短信通知请求被中断", ex);
        } catch (IOException ex) {
            throw new IllegalStateException("短信通知请求失败: " + ex.getClass().getSimpleName(), ex);
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IllegalStateException("短信通知服务返回非 2xx: " + response.statusCode());
        }
    }
}
