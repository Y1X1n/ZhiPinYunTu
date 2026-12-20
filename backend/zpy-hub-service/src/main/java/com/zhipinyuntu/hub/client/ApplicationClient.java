package com.zhipinyuntu.hub.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zhipinyuntu.common.auth.AuthInterceptor;
import com.zhipinyuntu.common.trace.TraceContext;
import com.zhipinyuntu.hub.config.HubProperties;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * application-service 内部接口客户端（{@code @InternalApi}，X-Internal-Token；M1_CONTRACTS §7 / M2_CONTRACTS §2）。
 *
 * <ul>
 *   <li>{@code POST /api/application/internal/applications/{id}/match-status}：通知进入匹配评估；</li>
 *   <li>{@code POST /api/application/internal/applications/{id}/match-result}：回写匹配结果（成功 / 失败）；</li>
 *   <li>{@code PUT /api/application/internal/interview-invites/{id}/questions}：回写 AI 面试题（M2）；</li>
 *   <li>{@code POST /api/application/internal/interview-invites/{id}/report}：回写 AI 面试评估报告（M2）。</li>
 * </ul>
 *
 * <p>失败（连接 / 超时 / 非 2xx / {@code Result.code != 0}）抛出 {@link UpstreamException}，
 * 由调用方按 best-effort 或终失败路径处理。</p>
 *
 * @author zhipinyuntu
 */
@Component
public class ApplicationClient {

    /** 单请求超时（内部接口仅做 DB 操作，10s 足够）。 */
    static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);

    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final String baseUrl;
    private final String internalToken;

    public ApplicationClient(ObjectMapper objectMapper, HubProperties properties) {
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .version(HttpClient.Version.HTTP_1_1)
                .build();
        this.baseUrl = trimTrailingSlash(properties.getApplicationServiceUrl());
        this.internalToken = properties.getInternalToken();
    }

    /**
     * 通知投递服务进入匹配评估（body {@code {status:"RUNNING"}}）。
     */
    public void matchStatus(String applicationId, String traceId) {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("status", "RUNNING");
        String encodedId = URLEncoder.encode(applicationId, StandardCharsets.UTF_8).replace("+", "%20");
        send("POST", baseUrl + "/api/application/internal/applications/" + encodedId + "/match-status",
                "match-status", body, traceId);
    }

    /**
     * 回写匹配成功结果：{@code {success:true, score, dimensions, reason}}。
     */
    public void matchResultSuccess(String applicationId, JsonNode aiResult, String traceId) {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("success", true);
        body.set("score", aiResult.get("score"));
        body.set("dimensions", aiResult.get("dimensions"));
        JsonNode reason = aiResult.get("reason");
        if (reason != null && !reason.isNull()) {
            body.set("reason", reason);
        }
        matchResult(applicationId, body, traceId);
    }

    /**
     * 回写匹配失败结果：{@code {success:false, error}}。
     */
    public void matchResultFailure(String applicationId, String error, String traceId) {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("success", false);
        body.put("error", error == null ? "匹配评估失败" : error);
        matchResult(applicationId, body, traceId);
    }

    /**
     * 回写 AI 面试题（M2）：{@code PUT /api/application/internal/interview-invites/{id}/questions}
     * body {@code {questions:[{index, text, dimension, difficulty?}]}}。
     */
    public void putInterviewQuestions(String inviteId, JsonNode questions, String traceId) {
        ObjectNode body = objectMapper.createObjectNode();
        body.set("questions", questions);
        String encodedId = URLEncoder.encode(inviteId, StandardCharsets.UTF_8).replace("+", "%20");
        send("PUT", baseUrl + "/api/application/internal/interview-invites/" + encodedId + "/questions",
                "interview-questions", body, traceId);
    }

    /**
     * 回写 AI 面试评估报告（M2）：{@code POST /api/application/internal/interview-invites/{id}/report}
     * body {@code {report:{...}, itemScores:[...]}}。
     */
    public void postInterviewReport(String inviteId, JsonNode report, JsonNode itemScores, String traceId) {
        ObjectNode body = objectMapper.createObjectNode();
        body.set("report", report);
        body.set("itemScores", itemScores);
        String encodedId = URLEncoder.encode(inviteId, StandardCharsets.UTF_8).replace("+", "%20");
        send("POST", baseUrl + "/api/application/internal/interview-invites/" + encodedId + "/report",
                "interview-report", body, traceId);
    }

    private void matchResult(String applicationId, ObjectNode body, String traceId) {
        String encodedId = URLEncoder.encode(applicationId, StandardCharsets.UTF_8).replace("+", "%20");
        send("POST", baseUrl + "/api/application/internal/applications/" + encodedId + "/match-result",
                "match-result", body, traceId);
    }

    private void send(String method, String url, String action, JsonNode body, String traceId) {
        try {
            HttpRequest.BodyPublisher publisher = HttpRequest.BodyPublishers.ofString(
                    objectMapper.writeValueAsString(body), StandardCharsets.UTF_8);
            HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                    .timeout(REQUEST_TIMEOUT)
                    .header("Content-Type", "application/json; charset=utf-8")
                    .header("Accept", "application/json")
                    .header(AuthInterceptor.INTERNAL_TOKEN_HEADER, internalToken);
            if ("PUT".equals(method)) {
                builder.PUT(publisher);
            } else {
                builder.POST(publisher);
            }
            if (traceId != null && !traceId.isBlank()) {
                builder.header(TraceContext.TRACE_ID_HEADER, traceId);
            }
            HttpResponse<String> response = httpClient.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JsonNode json = null;
            if (response.body() != null && !response.body().isBlank()) {
                try {
                    json = objectMapper.readTree(response.body());
                } catch (Exception ignored) {
                    // 非 JSON 响应体，按失败处理
                }
            }
            int code = json != null && json.isObject() && json.has("code") && json.get("code").canConvertToInt()
                    ? json.get("code").asInt() : -1;
            if (response.statusCode() < 200 || response.statusCode() >= 300 || code != 0) {
                String message = json != null && json.isObject() && json.hasNonNull("message")
                        ? json.get("message").asText() : "";
                throw new UpstreamException("application-service " + action + " 失败: status=" + response.statusCode()
                        + " code=" + code + (message.isBlank() ? "" : " message=" + message));
            }
        } catch (UpstreamException ex) {
            throw ex;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new UpstreamException("application-service " + action + " 被中断");
        } catch (Exception ex) {
            throw new UpstreamException("application-service " + action + " 调用失败: " + ex, ex);
        }
    }

    private static String trimTrailingSlash(String url) {
        return url != null && url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
