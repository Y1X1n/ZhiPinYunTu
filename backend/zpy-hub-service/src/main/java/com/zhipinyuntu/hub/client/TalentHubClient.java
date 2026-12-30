package com.zhipinyuntu.hub.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zhipinyuntu.common.auth.AuthInterceptor;
import com.zhipinyuntu.common.trace.TraceContext;
import com.zhipinyuntu.hub.config.HubProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * 国金人才域 Hub 下游客户端（TALENT_CONTRACTS §5 / §7.1）：
 *
 * <ul>
 *   <li>GET {@code talent-service} 拉取 AI 输入快照（connect 3s / read 15s；{@code Result} 包装，
 *       校验 HTTP 2xx + {@code code==0} + {@code data} 为非空 JSON 对象，缺 traceId 时补信封 traceId）；</li>
 *   <li>POST AI FastAPI 裸 JSON（connect 3s；read：coach/evaluate 150s，talent-insight/inventory 与
 *       talent-insight/development 120s；校验 2xx 且返回合法 JSON 对象，403 标记不可重试，网络/超时/5xx 可重试）；</li>
 *   <li>POST {@code talent-service} 回写业务结果（connect 3s / read 15s；校验 2xx 且 {@code code==0}，
 *       {@code code!=0} 记 warn 并抛出失败异常表示回写未生效，不在客户端内重发）。</li>
 * </ul>
 *
 * <p>非 final 普通 Spring Bean，公开实例方法可直接被 Mockito Mock，便于 Processor 单测注入。</p>
 *
 * @author zhipinyuntu
 */
@Component
public class TalentHubClient {

    private static final Logger log = LoggerFactory.getLogger(TalentHubClient.class);

    /** HTTP 连接超时（全部调用统一 3s）。 */
    public static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(3);
    /** GET 拉输入快照超时（read 15s）。 */
    public static final Duration INPUT_TIMEOUT = Duration.ofSeconds(15);
    /** 对练报告评估 AI 超时（read 150s）。 */
    public static final Duration COACH_AI_TIMEOUT = Duration.ofSeconds(150);
    /** 盘点洞察 AI 超时（read 120s）。 */
    public static final Duration INVENTORY_AI_TIMEOUT = Duration.ofSeconds(120);
    /** 发展建议 AI 超时（read 120s）。 */
    public static final Duration DEV_PLAN_AI_TIMEOUT = Duration.ofSeconds(120);
    /** 业务回写回调超时（read 15s）。 */
    public static final Duration CALLBACK_TIMEOUT = Duration.ofSeconds(15);

    public static final String AI_PATH_COACH_EVALUATE = "/api/ai/coach/evaluate";
    public static final String AI_PATH_INVENTORY_INSIGHT = "/api/ai/talent-insight/inventory";
    public static final String AI_PATH_DEV_PLAN = "/api/ai/talent-insight/development";

    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final String talentBaseUrl;
    private final String aiBaseUrl;
    private final String internalToken;

    public TalentHubClient(ObjectMapper objectMapper, HubProperties properties) {
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .version(HttpClient.Version.HTTP_1_1)
                .build();
        this.talentBaseUrl = trimTrailingSlash(
                isBlank(properties.getTalentServiceUrl()) ? "http://127.0.0.1:8110" : properties.getTalentServiceUrl());
        this.aiBaseUrl = trimTrailingSlash(
                isBlank(properties.getAiServiceUrl()) ? "http://127.0.0.1:8200" : properties.getAiServiceUrl());
        this.internalToken = properties.getInternalToken();
    }

    // ------------------------------------------------------------------
    // 1. GET 拉输入快照（Result 包装）
    // ------------------------------------------------------------------

    /** 拉取对练报告 AI 输入：{@code GET /api/talent/internal/coach-sessions/{sessionId}/eval-input}。 */
    public ObjectNode fetchCoachInput(long sessionId, String taskToken, String traceId) {
        if (taskToken == null || taskToken.isBlank()) throw new IllegalArgumentException("missing coach task");
        return getInput("/api/talent/internal/coach-sessions/" + sessionId + "/eval-input", traceId, taskToken);
    }

    /** Check just the active report attempt after waiting for a model permit. */
    public boolean isCurrentCoachTask(long sessionId, String taskToken, String traceId) {
        if (taskToken == null || taskToken.isBlank()) throw new IllegalArgumentException("missing coach task");
        var data = getInput("/api/talent/internal/coach-sessions/" + sessionId + "/eval-input?checkOnly=true",
                traceId, taskToken);
        if (!data.path("applied").isBoolean()) {
            throw new TalentHubException("未能确认当前对练任务", false, null);
        }
        return data.get("applied").booleanValue();
    }

    /** 拉取盘点洞察 AI 输入：{@code GET /api/talent/internal/inventory-batches/{batchId}/insight-input}。 */
    public ObjectNode fetchInventoryInput(long batchId, String traceId) {
        return getInput("/api/talent/internal/inventory-batches/" + batchId + "/insight-input", traceId);
    }

    /** 拉取发展建议 AI 输入：{@code GET /api/talent/internal/dev-plans/{planId}/ai-input}。 */
    public ObjectNode fetchDevPlanInput(long planId, String traceId) {
        return getInput("/api/talent/internal/dev-plans/" + planId + "/ai-input", traceId);
    }

    // ------------------------------------------------------------------
    // 2. POST AI FastAPI（裸 JSON）
    // ------------------------------------------------------------------

    /** {@code POST {aiBaseUrl}/api/ai/coach/evaluate}（read 150s）。 */
    public JsonNode coachEvaluate(JsonNode requestBody, String traceId) {
        return postAi(AI_PATH_COACH_EVALUATE, requestBody, traceId, COACH_AI_TIMEOUT, "AI 对练报告评估");
    }

    /** {@code POST {aiBaseUrl}/api/ai/talent-insight/inventory}（read 120s）。 */
    public JsonNode inventoryInsight(JsonNode requestBody, String traceId) {
        return postAi(AI_PATH_INVENTORY_INSIGHT, requestBody, traceId, INVENTORY_AI_TIMEOUT, "AI 盘点洞察");
    }

    /** {@code POST {aiBaseUrl}/api/ai/talent-insight/development}（read 120s）。 */
    public JsonNode devPlan(JsonNode requestBody, String traceId) {
        return postAi(AI_PATH_DEV_PLAN, requestBody, traceId, DEV_PLAN_AI_TIMEOUT, "AI 发展建议");
    }

    // ------------------------------------------------------------------
    // 3. POST talent-service 回写（Result 包装）
    // ------------------------------------------------------------------

    /** 回写对练报告：{@code POST /api/talent/internal/coach-sessions/{sessionId}/report-result}。 */
    public void postCoachReportResult(long sessionId, JsonNode body, String traceId) {
        postCallback("/api/talent/internal/coach-sessions/" + sessionId + "/report-result",
                body, traceId, "对练报告结果回写");
    }

    /** 回写盘点洞察：{@code POST /api/talent/internal/inventory-batches/{batchId}/insight-result}。 */
    public void postInventoryInsightResult(long batchId, JsonNode body, String traceId) {
        postCallback("/api/talent/internal/inventory-batches/" + batchId + "/insight-result",
                body, traceId, "盘点洞察结果回写");
    }

    /** 回写发展建议：{@code POST /api/talent/internal/dev-plans/{planId}/ai-result}。 */
    public void postDevPlanResult(long planId, JsonNode body, String traceId) {
        postCallback("/api/talent/internal/dev-plans/" + planId + "/ai-result",
                body, traceId, "发展建议结果回写");
    }

    // ------------------------------------------------------------------
    // 内部实现
    // ------------------------------------------------------------------

    private ObjectNode getInput(String path, String traceId) {
        return getInput(path, traceId, null);
    }

    private ObjectNode getInput(String path, String traceId, String coachTask) {
        String label = "talent-service 拉取输入快照";
        try {
            var builder = baseBuilder(talentBaseUrl + path, traceId, INPUT_TIMEOUT);
            if (coachTask != null) builder.header("X-Coach-Report-Task", coachTask);
            HttpRequest request = builder.GET().build();
            HttpResponse<String> response = freshClient().send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int status = response.statusCode();
            String raw = response.body();
            if (status < 200 || status >= 300) {
                throw new TalentHubException(label + "失败: status=" + status + " body=" + abbreviate(raw, 200),
                        isRetryableHttpStatus(status), status);
            }
            JsonNode root = parseJsonObject(raw, label, status);
            if (!isSuccessCode(root)) {
                log.warn("{} 返回非成功 code: path={} code={} message={}", label, path, root.path("code"),
                        root.path("message").asText(""));
                throw new TalentHubException(label + " Result.code 非 0: code=" + root.path("code")
                        + " message=" + root.path("message").asText(""), false, status);
            }
            JsonNode data = root.get("data");
            if (data == null || !data.isObject()) {
                throw new TalentHubException(label + " data 为空或非 JSON 对象: path=" + path, false, status);
            }
            ObjectNode dataObj = ((ObjectNode) data).deepCopy();
            JsonNode existingTrace = dataObj.get("traceId");
            if (traceId != null && !traceId.isBlank()
                    && (existingTrace == null || existingTrace.isNull() || existingTrace.asText().isBlank())) {
                dataObj.put("traceId", traceId);
            }
            return dataObj;
        } catch (TalentHubException ex) {
            throw ex;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new TalentHubException(label + "被中断", false, null, ex);
        } catch (HttpTimeoutException ex) {
            throw new TalentHubException(label + "超时: " + ex.getMessage(), true, null, ex);
        } catch (IOException ex) {
            log.warn("{} IO 调用失败 type={} msg={}", label, ex.getClass().getName(), ex.getMessage(), ex);
            throw new TalentHubException(label + "网络异常: " + ex.getMessage(), true, null, ex);
        } catch (Exception ex) {
            throw new TalentHubException(label + "调用异常: " + ex.getMessage(), false, null, ex);
        }
    }

    private JsonNode postAi(String path, JsonNode requestBody, String traceId, Duration timeout, String label) {
        if (requestBody == null || !requestBody.isObject()) {
            throw new TalentHubException(label + " 请求体必须为 JSON 对象", false, null);
        }
        try {
            ObjectNode body = ((ObjectNode) requestBody).deepCopy();
            JsonNode existingTrace = body.get("traceId");
            if (traceId != null && !traceId.isBlank()
                    && (existingTrace == null || existingTrace.isNull() || existingTrace.asText().isBlank())) {
                body.put("traceId", traceId);
            }
            HttpRequest request = baseBuilder(aiBaseUrl + path, traceId, timeout)
                    .POST(HttpRequest.BodyPublishers.ofString(
                            objectMapper.writeValueAsString(body), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = freshClient().send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int status = response.statusCode();
            String raw = response.body();
            if (status < 200 || status >= 300) {
                boolean retryable = status != 403 && isRetryableHttpStatus(status);
                throw new TalentHubException(label + "失败: status=" + status + " body=" + abbreviate(raw, 200),
                        retryable, status);
            }
            return parseJsonObject(raw, label, status);
        } catch (TalentHubException ex) {
            throw ex;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new TalentHubException(label + "被中断", false, null, ex);
        } catch (HttpTimeoutException ex) {
            throw new TalentHubException(label + "超时: " + ex.getMessage(), true, null, ex);
        } catch (IOException ex) {
            log.warn("{} IO 调用失败 type={} msg={}", label, ex.getClass().getName(), ex.getMessage(), ex);
            throw new TalentHubException(label + "网络异常: " + ex.getMessage(), true, null, ex);
        } catch (Exception ex) {
            throw new TalentHubException(label + "调用异常: " + ex.getMessage(), false, null, ex);
        }
    }

    private void postCallback(String path, JsonNode body, String traceId, String label) {
        try {
            HttpRequest request = baseBuilder(talentBaseUrl + path, traceId, CALLBACK_TIMEOUT)
                    .POST(HttpRequest.BodyPublishers.ofString(
                            objectMapper.writeValueAsString(body), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response = freshClient().send(request,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            int status = response.statusCode();
            String raw = response.body();
            if (status < 200 || status >= 300) {
                log.warn("{} HTTP 状态非 2xx，回写未生效: path={} status={} body={}", label, path, status, abbreviate(raw, 200));
                throw new TalentHubException(label + "失败: status=" + status + " body=" + abbreviate(raw, 200),
                        false, status);
            }
            JsonNode json = null;
            if (raw != null && !raw.isBlank()) {
                try {
                    json = objectMapper.readTree(raw);
                } catch (Exception ignored) {
                    // 非 JSON 响应按未生效处理
                }
            }
            if (json == null || !json.isObject() || !isSuccessCode(json)) {
                log.warn("{} 返回 code!=0 或响应非 Result，回写未生效: path={} status={} body={}",
                        label, path, status, abbreviate(raw, 200));
                String codeText = json != null && json.isObject() ? json.path("code").asText() : "non-json";
                String message = json != null && json.isObject() ? json.path("message").asText("") : "";
                throw new TalentHubException(label + " 回写未生效: code=" + codeText + " status=" + status
                        + (message.isBlank() ? "" : " message=" + message), false, status);
            }
        } catch (TalentHubException ex) {
            throw ex;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            log.warn("{} 被中断，回写结果未知: path={}", label, path);
            throw new TalentHubException(label + "被中断", false, null, ex);
        } catch (Exception ex) {
            log.warn("{} 调用异常，回写未确认成功: path={} error={}", label, path, ex.getMessage());
            throw new TalentHubException(label + "调用失败: " + ex.getMessage(), false, null, ex);
        }
    }

    /** 每次请求独立 HttpClient（不跨请求池化连接），彻底避免对端服务重启后复用陈旧 keep-alive 死连接。 */
    private HttpClient freshClient() {
        return HttpClient.newBuilder()
                .connectTimeout(CONNECT_TIMEOUT)
                .version(HttpClient.Version.HTTP_1_1)
                .build();
    }

    private HttpRequest.Builder baseBuilder(String url, String traceId, Duration timeout) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .timeout(timeout)
                .header(AuthInterceptor.INTERNAL_TOKEN_HEADER, internalToken == null ? "" : internalToken)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json");
        if (traceId != null && !traceId.isBlank()) {
            builder.header(TraceContext.TRACE_ID_HEADER, traceId);
        }
        return builder;
    }

    private JsonNode parseJsonObject(String raw, String label, Integer status) {
        if (raw == null || raw.isBlank()) {
            throw new TalentHubException(label + " 响应为空", false, status);
        }
        JsonNode json;
        try {
            json = objectMapper.readTree(raw);
        } catch (Exception ex) {
            throw new TalentHubException(label + " 响应非合法 JSON: " + abbreviate(raw, 200), false, status, ex);
        }
        if (json == null || !json.isObject()) {
            throw new TalentHubException(label + " 响应非 JSON 对象: " + abbreviate(raw, 200), false, status);
        }
        return json;
    }

    private static boolean isSuccessCode(JsonNode root) {
        JsonNode code = root.get("code");
        return code != null && code.isNumber() && code.asInt() == 0;
    }

    private static boolean isRetryableHttpStatus(int status) {
        return status >= 500 || status == 408 || status == 429;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String trimTrailingSlash(String url) {
        return url != null && url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    private static String abbreviate(String value, int max) {
        if (value == null) {
            return "";
        }
        String single = value.replaceAll("\\s+", " ").trim();
        return single.length() <= max ? single : single.substring(0, max) + "...";
    }
}
