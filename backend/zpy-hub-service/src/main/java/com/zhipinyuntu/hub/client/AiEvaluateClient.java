package com.zhipinyuntu.hub.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zhipinyuntu.common.auth.AuthInterceptor;
import com.zhipinyuntu.hub.config.HubProperties;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * AI 匹配评估客户端（{@code POST /api/ai/matching/evaluate}，AI-MTC-02；超时 90s；M1_CONTRACTS §7）。
 *
 * <p>响应体即 AI 数据本身（无 {@code Result} 信封）：{@code {score, dimensions:{skill,experience,education,
 * salary,city}, reason}}；校验 score 为 0-100 数字且 dimensions 为对象，否则视为失败（交由上层重试）。</p>
 *
 * @author zhipinyuntu
 */
@Component
public class AiEvaluateClient {

    /** AI 评估请求超时（M1_CONTRACTS §7：90s）。 */
    static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(90);

    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final String baseUrl;
    private final String internalToken;

    public AiEvaluateClient(ObjectMapper objectMapper, HubProperties properties) {
        this.internalToken = properties.getInternalToken();
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .version(HttpClient.Version.HTTP_1_1)
                .build();
        String url = properties.getAiServiceUrl();
        this.baseUrl = url != null && url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    /**
     * 调用 AI 匹配评估。
     *
     * @param requestBody 请求体 {@code {applicationId, job:{...}, resume:{...}}}
     * @param traceId     链路追踪 ID（写入请求体可选字段 traceId）
     * @return AI 返回的评估结果 {@code {score, dimensions, reason}}
     * @throws UpstreamException 调用失败 / 超时 / 非 200 / 返回结构不合法
     */
    public JsonNode evaluate(JsonNode requestBody, String traceId) {
        try {
            ObjectNode body = requestBody.deepCopy();
            if (traceId != null && !traceId.isBlank()) {
                body.put("traceId", traceId);
            }
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/api/ai/matching/evaluate"))
                    .timeout(REQUEST_TIMEOUT)
                    .header("Content-Type", "application/json; charset=utf-8")
                    .header("Accept", "application/json")
                    .header(AuthInterceptor.INTERNAL_TOKEN_HEADER, internalToken)
                    .POST(HttpRequest.BodyPublishers.ofString(
                            objectMapper.writeValueAsString(body), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = httpClient.send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            String raw = response.body();
            if (response.statusCode() != 200 || raw == null || raw.isBlank()) {
                throw new UpstreamException("AI 匹配评估失败: status=" + response.statusCode()
                        + " body=" + abbreviate(raw, 200));
            }
            JsonNode json;
            try {
                json = objectMapper.readTree(raw);
            } catch (Exception ex) {
                throw new UpstreamException("AI 匹配评估响应非 JSON: " + abbreviate(raw, 200));
            }
            if (json == null || !json.isObject()) {
                throw new UpstreamException("AI 匹配评估响应非对象");
            }
            JsonNode score = json.get("score");
            JsonNode dimensions = json.get("dimensions");
            if (score == null || !score.isNumber() || score.asInt() < 0 || score.asInt() > 100) {
                throw new UpstreamException("AI 匹配评估返回结构不合法（score）");
            }
            if (dimensions == null || !dimensions.isObject()) {
                throw new UpstreamException("AI 匹配评估返回结构不合法（dimensions）");
            }
            return json;
        } catch (UpstreamException ex) {
            throw ex;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new UpstreamException("AI 匹配评估被中断");
        } catch (Exception ex) {
            throw new UpstreamException("AI 匹配评估调用失败: " + ex, ex);
        }
    }

    private static String abbreviate(String value, int max) {
        if (value == null) {
            return "";
        }
        String single = value.replaceAll("\\s+", " ").trim();
        return single.length() <= max ? single : single.substring(0, max) + "...";
    }
}
