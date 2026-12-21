package com.zhipinyuntu.user.client;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 短信通道（M8 ACC-02 / ACC-06）：webhook-url 非空即已配置；
 * {@code POST {webhook-url}} JSON {@code {"type":"CODE","phone":"...","code":"123456","scene":"RESET_PASSWORD"}}，
 * 头 {@code Authorization: Bearer {webhook-token}}（token 为空则不带）；超时 connect 3s / read 5s；
 * 非 2xx / 异常 → 抛出 {@link SmsSendException}（由调用方映射 21011）。
 *
 * @author zhipinyuntu
 */
@Component
public class SmsClient {

    /** 连接超时。 */
    static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);
    /** 读取超时。 */
    static final Duration READ_TIMEOUT = Duration.ofSeconds(5);

    private final String webhookUrl;
    private final String webhookToken;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;

    public SmsClient(@Value("${zpy.sms.webhook-url:}") String webhookUrl,
                     @Value("${zpy.sms.webhook-token:}") String webhookToken,
                     ObjectMapper objectMapper) {
        this.webhookUrl = webhookUrl == null ? "" : webhookUrl.trim();
        this.webhookToken = webhookToken == null ? "" : webhookToken.trim();
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .build();
    }

    /**
     * 是否已配置：webhook-url 非空。
     */
    public boolean configured() {
        return !webhookUrl.isEmpty();
    }

    /**
     * 发送验证码短信（HTTP webhook）。
     */
    public void sendCode(String phone, String code, String scene) {
        if (!configured()) {
            throw new IllegalStateException("短信服务未配置");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("type", "CODE");
        payload.put("phone", phone);
        payload.put("code", code);
        payload.put("scene", scene);
        String json;
        try {
            json = objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException ex) {
            throw new SmsSendException("序列化短信请求失败", ex);
        }
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(webhookUrl))
                    .timeout(READ_TIMEOUT)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8));
            if (!webhookToken.isEmpty()) {
                builder.header("Authorization", "Bearer " + webhookToken);
            }
            HttpResponse<Void> response = httpClient.send(builder.build(), HttpResponse.BodyHandlers.discarding());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new SmsSendException("短信通道返回非 2xx: " + response.statusCode());
            }
        } catch (SmsSendException ex) {
            throw ex;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new SmsSendException("短信发送被中断", ex);
        } catch (Exception ex) {
            throw new SmsSendException("短信发送失败", ex);
        }
    }

    /**
     * 短信通道发送失败异常（调用方统一映射 21011，日志不打印手机号 / 验证码明文）。
     */
    public static class SmsSendException extends RuntimeException {

        private static final long serialVersionUID = 1L;

        public SmsSendException(String message) {
            super(message);
        }

        public SmsSendException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
