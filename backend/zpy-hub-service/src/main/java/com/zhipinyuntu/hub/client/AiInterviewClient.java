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
 * AI 面试能力客户端（M2_CONTRACTS §2 / §3）：
 *
 * <ul>
 *   <li>{@code POST /api/ai/interview/questions}（AI-INT-01，出题；超时 90s）；</li>
 *   <li>{@code POST /api/ai/interview/score}（AI-INT-03，逐题评分；超时 60s）；</li>
 *   <li>{@code POST /api/ai/interview/report}（AI-INT-04，评估报告；超时 90s）。</li>
 * </ul>
 *
 * <p>响应体即 AI 数据本身（无 {@code Result} 信封）；返回结构不合法视同失败（交由上层重试 / 判终失败）。</p>
 *
 * @author zhipinyuntu
 */
@Component
public class AiInterviewClient {

    /** 出题请求超时（M2_CONTRACTS §2：90s）。 */
    static final Duration QUESTIONS_TIMEOUT = Duration.ofSeconds(90);
    /** 逐题评分请求超时（M2_CONTRACTS §2：60s）。 */
    static final Duration SCORE_TIMEOUT = Duration.ofSeconds(60);
    /** 评估报告请求超时（AI 内部对 DeepSeek 读超时 60s，此处放宽到 90s）。 */
    static final Duration REPORT_TIMEOUT = Duration.ofSeconds(90);

    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final String baseUrl;
    private final String internalToken;

    public AiInterviewClient(ObjectMapper objectMapper, HubProperties properties) {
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
     * 面试出题（AI-INT-01）：返回 {@code {questions:[{index, text, dimension, difficulty?}]}}。
     *
     * @throws UpstreamException 调用失败 / 超时 / 非 200 / 返回结构不合法
     */
    public JsonNode questions(JsonNode requestBody, String traceId) {
        JsonNode json = post("/api/ai/interview/questions", requestBody, traceId, QUESTIONS_TIMEOUT, "AI 面试出题");
        JsonNode questions = json.get("questions");
        if (questions == null || !questions.isArray() || questions.isEmpty()) {
            throw new UpstreamException("AI 面试出题返回结构不合法（questions）");
        }
        return json;
    }

    /**
     * 作答评分（AI-INT-03）：返回 {@code {dimension, score, coveredPoints, comment}}。
     *
     * @throws UpstreamException 调用失败 / 超时 / 非 200 / 返回结构不合法
     */
    public JsonNode score(JsonNode requestBody, String traceId) {
        JsonNode json = post("/api/ai/interview/score", requestBody, traceId, SCORE_TIMEOUT, "AI 作答评分");
        JsonNode score = json.get("score");
        if (score == null || !score.isNumber() || score.asInt() < 0 || score.asInt() > 100) {
            throw new UpstreamException("AI 作答评分返回结构不合法（score）");
        }
        return json;
    }

    /**
     * 评估报告（AI-INT-04）：返回 {@code {overallScore, dimensionScores, strengths, risks, suggestion, summary}}。
     *
     * @throws UpstreamException 调用失败 / 超时 / 非 200 / 返回结构不合法
     */
    public JsonNode report(JsonNode requestBody, String traceId) {
        JsonNode json = post("/api/ai/interview/report", requestBody, traceId, REPORT_TIMEOUT, "AI 面试评估报告");
        JsonNode overall = json.get("overallScore");
        if (overall == null || !overall.isNumber()) {
            throw new UpstreamException("AI 面试评估报告返回结构不合法（overallScore）");
        }
        return json;
    }

    private JsonNode post(String path, JsonNode requestBody, String traceId, Duration timeout, String label) {
        try {
            ObjectNode body = requestBody.deepCopy();
            if (traceId != null && !traceId.isBlank()) {
                body.put("traceId", traceId);
            }
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                    .timeout(timeout)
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
                throw new UpstreamException(label + "失败: status=" + response.statusCode()
                        + " body=" + abbreviate(raw, 200));
            }
            JsonNode json;
            try {
                json = objectMapper.readTree(raw);
            } catch (Exception ex) {
                throw new UpstreamException(label + "响应非 JSON: " + abbreviate(raw, 200));
            }
            if (json == null || !json.isObject()) {
                throw new UpstreamException(label + "响应非对象");
            }
            return json;
        } catch (UpstreamException ex) {
            throw ex;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new UpstreamException(label + "被中断");
        } catch (Exception ex) {
            throw new UpstreamException(label + "调用失败: " + ex, ex);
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
