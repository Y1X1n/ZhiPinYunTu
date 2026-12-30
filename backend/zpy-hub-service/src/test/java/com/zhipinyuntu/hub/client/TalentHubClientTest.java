package com.zhipinyuntu.hub.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.zhipinyuntu.hub.config.HubProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link TalentHubClient} 本地 HttpServer 桩单测：验证请求 URL、X-Internal-Token / JSON Content-Type 请求头、
 * GET Result 校验与 traceId 补齐、AI 裸 JSON 解析与 403/5xx/422 可重试性区分、回写 code==0 / code!=0 处理。
 */
class TalentHubClientTest {

    private static final String INTERNAL_TOKEN = "hub-talent-internal-token";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ConcurrentLinkedQueue<Recorded> requests = new ConcurrentLinkedQueue<>();

    private HttpServer server;
    private String baseUrl;
    private HubProperties properties;

    private record Recorded(String method, String path, String token, String contentType, String traceHeader, String body, String coachTask) {
    }

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();

        server.createContext("/api/talent/internal/", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String path = exchange.getRequestURI().getPath();
            requests.add(new Recorded(exchange.getRequestMethod(), path,
                    exchange.getRequestHeaders().getFirst("X-Internal-Token"),
                    exchange.getRequestHeaders().getFirst("Content-Type"),
                    exchange.getRequestHeaders().getFirst("X-Trace-Id"), body,
                    exchange.getRequestHeaders().getFirst("X-Coach-Report-Task")));

            if ("GET".equals(exchange.getRequestMethod())) {
                if (path.contains("/2001/")) {
                    respond(exchange, 200, "{\"code\":40401,\"message\":\"会话不存在\",\"data\":null}");
                } else if (path.contains("/2002/")) {
                    respond(exchange, 200, "{\"code\":0,\"message\":\"ok\",\"data\":null}");
                } else if (path.contains("/2003/")) {
                    respond(exchange, 200, "{\"code\":0,\"message\":\"ok\",\"data\":[1,2]}");
                } else if (path.contains("/2004/")) {
                    respond(exchange, 503, "{\"code\":50300,\"message\":\"暂不可用\"}");
                } else if (path.contains("/2005/")) {
                    respond(exchange, 200, "not-json");
                } else if ("checkOnly=true".equals(exchange.getRequestURI().getQuery()) && path.contains("/1001/")) {
                    boolean match = "current".equals(exchange.getRequestHeaders().getFirst("X-Coach-Report-Task"));
                    respond(exchange, 200, "{\"code\":0,\"data\":{\"applied\":"+match+"}}");
                } else if (path.endsWith("/1001/eval-input")) {
                    respond(exchange, 200, "{\"code\":0,\"message\":\"ok\",\"data\":{\"sessionId\":1001,\"turns\":[{\"turnNo\":1}]}}");
                } else if (path.endsWith("/1002/eval-input")) {
                    respond(exchange, 200, "{\"code\":0,\"data\":{\"sessionId\":1002,\"traceId\":\"inner-trace\"}}");
                } else if (path.endsWith("/insight-input")) {
                    respond(exchange, 200, "{\"code\":0,\"data\":{\"batchId\":100,\"dataHash\":\"dh-100\"}}");
                } else {
                    respond(exchange, 200, "{\"code\":0,\"data\":{\"planId\":300}}");
                }
                return;
            }

            // POST 回写
            if (path.contains("/9001/")) {
                respond(exchange, 200, "{\"code\":40020,\"message\":\"taskToken 已失效\",\"data\":null}");
            } else if (path.contains("/9002/")) {
                respond(exchange, 500, "{\"code\":50000,\"message\":\"内部错误\"}");
            } else if (path.contains("/9003/")) {
                // 下游幂等忽略迟到回写：仍返回 code=0、data=null
                respond(exchange, 200, "{\"code\":0,\"message\":\"ok\",\"data\":null}");
            } else {
                respond(exchange, 200, "{\"code\":0,\"message\":\"ok\",\"data\":{\"accepted\":true}}");
            }
        });

        server.createContext("/api/ai/coach/evaluate", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requests.add(new Recorded(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                    exchange.getRequestHeaders().getFirst("X-Internal-Token"),
                    exchange.getRequestHeaders().getFirst("Content-Type"),
                    exchange.getRequestHeaders().getFirst("X-Trace-Id"), body,
                    exchange.getRequestHeaders().getFirst("X-Coach-Report-Task")));
            if (body.contains("\"tag\":\"forbid\"")) {
                respond(exchange, 403, "{\"code\":\"FORBIDDEN\",\"message\":\"token invalid\"}");
            } else if (body.contains("\"tag\":\"503\"")) {
                respond(exchange, 503, "{\"code\":\"AI_LLM_UNAVAILABLE\",\"message\":\"model overloaded\"}");
            } else if (body.contains("\"tag\":\"502\"")) {
                respond(exchange, 502, "{\"code\":\"AI_UPSTREAM_ERROR\"}");
            } else if (body.contains("\"tag\":\"422\"")) {
                respond(exchange, 422, "{\"code\":\"VALIDATION_ERROR\"}");
            } else if (body.contains("\"tag\":\"badjson\"")) {
                respond(exchange, 200, "this is not json");
            } else if (body.contains("\"tag\":\"array\"")) {
                respond(exchange, 200, "[1,2,3]");
            } else {
                respond(exchange, 200, "{\"overallScore\":86.5,\"dimensionScores\":[{\"dimensionCode\":\"COVERAGE\"}],"
                        + "\"checkpoints\":[],\"guardReport\":{\"totalItems\":1},\"model\":\"deepseek-chat\","
                        + "\"promptVersion\":\"AI-CCH-02:v1\"}");
            }
        });

        server.createContext("/api/ai/talent-insight/inventory", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requests.add(new Recorded(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                    exchange.getRequestHeaders().getFirst("X-Internal-Token"),
                    exchange.getRequestHeaders().getFirst("Content-Type"),
                    exchange.getRequestHeaders().getFirst("X-Trace-Id"), body,
                    exchange.getRequestHeaders().getFirst("X-Coach-Report-Task")));
            respond(exchange, 200, "{\"factsSummary\":\"高潜 30%\",\"summarySource\":\"AI\",\"guardReport\":{\"droppedClues\":0}}");
        });

        server.createContext("/api/ai/talent-insight/development", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requests.add(new Recorded(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                    exchange.getRequestHeaders().getFirst("X-Internal-Token"),
                    exchange.getRequestHeaders().getFirst("Content-Type"),
                    exchange.getRequestHeaders().getFirst("X-Trace-Id"), body,
                    exchange.getRequestHeaders().getFirst("X-Coach-Report-Task")));
            respond(exchange, 200, "{\"outcomeType\":\"DRAFT\",\"stages\":[],\"guardReport\":{\"droppedItems\":0}}");
        });

        server.start();
        properties = new HubProperties();
        properties.setTalentServiceUrl(baseUrl);
        properties.setAiServiceUrl(baseUrl);
        properties.setInternalToken(INTERNAL_TOKEN);
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private static void respond(HttpExchange exchange, int status, String json) throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    // ------------------------------------------------------------------
    // GET 拉输入
    // ------------------------------------------------------------------

    @Test
    void fetchCoachInput_getsWithTokenAndJsonContentTypeAndFillsTraceId() {
        TalentHubClient client = new TalentHubClient(objectMapper, properties);

        ObjectNode data = client.fetchCoachInput(1001L, "test-attempt", "trace-get-1");

        assertThat(data.path("sessionId").asInt()).isEqualTo(1001);
        assertThat(data.path("traceId").asText()).isEqualTo("trace-get-1");
        assertThat(requests).hasSize(1);
        Recorded r = requests.peek();
        assertThat(r.method()).isEqualTo("GET");
        assertThat(r.coachTask()).isEqualTo("test-attempt");
        assertThat(data.has("taskToken")).isFalse();
        assertThat(r.path()).isEqualTo("/api/talent/internal/coach-sessions/1001/eval-input");
        assertThat(r.token()).isEqualTo(INTERNAL_TOKEN);
        assertThat(r.contentType()).startsWith("application/json");
        assertThat(r.traceHeader()).isEqualTo("trace-get-1");
    }

    @Test
    void fetchCoachInput_preservesExistingTraceIdAndUsesCorrectPathsForAllTypes() {
        TalentHubClient client = new TalentHubClient(objectMapper, properties);

        ObjectNode coachData = client.fetchCoachInput(1002L, "test-attempt", "env-trace");
        ObjectNode invData = client.fetchInventoryInput(100L, "env-trace-i");
        ObjectNode devData = client.fetchDevPlanInput(300L, "env-trace-d");

        assertThat(coachData.path("traceId").asText()).isEqualTo("inner-trace");
        assertThat(invData.path("traceId").asText()).isEqualTo("env-trace-i");
        assertThat(invData.path("dataHash").asText()).isEqualTo("dh-100");
        assertThat(devData.path("traceId").asText()).isEqualTo("env-trace-d");

        List<String> paths = requests.stream().map(Recorded::path).toList();
        assertThat(paths).containsExactly(
                "/api/talent/internal/coach-sessions/1002/eval-input",
                "/api/talent/internal/inventory-batches/100/insight-input",
                "/api/talent/internal/dev-plans/300/ai-input");
        assertThat(requests).allSatisfy(r -> {
            assertThat(r.method()).isEqualTo("GET");
            assertThat(r.token()).isEqualTo(INTERNAL_TOKEN);
        });
    }

    @Test
    void fetchInput_nonZeroCodeOrNullOrNonObjectData_throwsNonRetryableTalentHubException() {
        TalentHubClient client = new TalentHubClient(objectMapper, properties);

        assertThatThrownBy(() -> client.fetchCoachInput(2001L, "test-attempt", "t"))
                .isInstanceOfSatisfying(TalentHubException.class, ex -> {
                    assertThat(ex.isRetryable()).isFalse();
                    assertThat(ex.getMessage()).contains("40401");
                });
        assertThatThrownBy(() -> client.fetchCoachInput(2002L, "test-attempt", "t"))
                .isInstanceOfSatisfying(TalentHubException.class, ex -> assertThat(ex.isRetryable()).isFalse());
        assertThatThrownBy(() -> client.fetchCoachInput(2003L, "test-attempt", "t"))
                .isInstanceOfSatisfying(TalentHubException.class, ex -> assertThat(ex.isRetryable()).isFalse());
        assertThatThrownBy(() -> client.fetchCoachInput(2005L, "test-attempt", "t"))
                .isInstanceOfSatisfying(TalentHubException.class, ex -> assertThat(ex.isRetryable()).isFalse());
    }

    @Test
    void fetchInput_http503_throwsRetryableTalentHubException() {
        TalentHubClient client = new TalentHubClient(objectMapper, properties);

        assertThatThrownBy(() -> client.fetchCoachInput(2004L, "test-attempt", "t"))
                .isInstanceOfSatisfying(TalentHubException.class, ex -> {
                    assertThat(ex.isRetryable()).isTrue();
                    assertThat(ex.getStatusCode()).isEqualTo(503);
                });
    }

    // ------------------------------------------------------------------
    // POST AI 裸 JSON
    // ------------------------------------------------------------------

    @Test
    void aiMethods_postBareJsonWithTokenAndReturnParsedObject() throws Exception {
        TalentHubClient client = new TalentHubClient(objectMapper, properties);
        ObjectNode req = objectMapper.createObjectNode().put("traceId", "t-ai").put("sessionId", 1001L);

        JsonNode coach = client.coachEvaluate(req, "t-ai");
        JsonNode inv = client.inventoryInsight(req, "t-ai");
        JsonNode dev = client.devPlan(req, "t-ai");

        assertThat(coach.path("overallScore").asDouble()).isEqualTo(86.5d);
        assertThat(inv.path("summarySource").asText()).isEqualTo("AI");
        assertThat(dev.path("outcomeType").asText()).isEqualTo("DRAFT");
        assertThat(requests).extracting(Recorded::path).containsExactly(
                "/api/ai/coach/evaluate",
                "/api/ai/talent-insight/inventory",
                "/api/ai/talent-insight/development");
        assertThat(requests).allSatisfy(r -> {
            assertThat(r.method()).isEqualTo("POST");
            assertThat(r.token()).isEqualTo(INTERNAL_TOKEN);
            assertThat(r.contentType()).startsWith("application/json");
        });
        assertThat(objectMapper.readTree(requests.poll().body()).path("sessionId").asLong()).isEqualTo(1001L);
    }

    @Test
    void aiPost_403NonRetryable_5xxRetryable_422NonRetryable() {
        TalentHubClient client = new TalentHubClient(objectMapper, properties);

        assertThatThrownBy(() -> client.coachEvaluate(objectMapper.createObjectNode().put("tag", "forbid"), "t"))
                .isInstanceOfSatisfying(TalentHubException.class, ex -> {
                    assertThat(ex.isRetryable()).isFalse();
                    assertThat(ex.getStatusCode()).isEqualTo(403);
                    assertThat(ex.getMessage()).contains("403");
                });
        assertThatThrownBy(() -> client.coachEvaluate(objectMapper.createObjectNode().put("tag", "503"), "t"))
                .isInstanceOfSatisfying(TalentHubException.class, ex -> {
                    assertThat(ex.isRetryable()).isTrue();
                    assertThat(ex.getStatusCode()).isEqualTo(503);
                });
        assertThatThrownBy(() -> client.coachEvaluate(objectMapper.createObjectNode().put("tag", "502"), "t"))
                .isInstanceOfSatisfying(TalentHubException.class, ex -> assertThat(ex.isRetryable()).isTrue());
        assertThatThrownBy(() -> client.coachEvaluate(objectMapper.createObjectNode().put("tag", "422"), "t"))
                .isInstanceOfSatisfying(TalentHubException.class, ex -> {
                    assertThat(ex.isRetryable()).isFalse();
                    assertThat(ex.getStatusCode()).isEqualTo(422);
                });
    }

    @Test
    void aiPost_nonJsonOrNonObjectResponse_throwsTalentHubException() {
        TalentHubClient client = new TalentHubClient(objectMapper, properties);

        assertThatThrownBy(() -> client.coachEvaluate(objectMapper.createObjectNode().put("tag", "badjson"), "t"))
                .isInstanceOf(TalentHubException.class);
        assertThatThrownBy(() -> client.coachEvaluate(objectMapper.createObjectNode().put("tag", "array"), "t"))
                .isInstanceOf(TalentHubException.class);
    }

    @Test
    void aiPost_connectionRefused_throwsRetryableNetworkException() {
        properties.setAiServiceUrl("http://127.0.0.1:1");
        TalentHubClient client = new TalentHubClient(objectMapper, properties);

        assertThatThrownBy(() -> client.coachEvaluate(objectMapper.createObjectNode(), "t"))
                .isInstanceOfSatisfying(TalentHubException.class, ex -> {
                    assertThat(ex.isRetryable()).isTrue();
                    assertThat(ex.getStatusCode()).isNull();
                });
    }

    @Test
    void aiPost_fillsTraceIdIntoBodyWhenMissing() throws Exception {
        TalentHubClient client = new TalentHubClient(objectMapper, properties);
        ObjectNode req = objectMapper.createObjectNode().put("sessionId", 1001L);

        client.coachEvaluate(req, "auto-trace");

        Recorded r = requests.peek();
        JsonNode sent = objectMapper.readTree(r.body());
        assertThat(sent.path("traceId").asText()).isEqualTo("auto-trace");
        assertThat(r.traceHeader()).isEqualTo("auto-trace");
    }

    // ------------------------------------------------------------------
    // POST 回写
    // ------------------------------------------------------------------

    @Test
    void callbacks_postExpectedUrlsWithTokenAndBodyVerbatim() {
        TalentHubClient client = new TalentHubClient(objectMapper, properties);
        ObjectNode coachBody = objectMapper.createObjectNode().put("taskToken", "tok1").put("status", "DONE");
        coachBody.putObject("report").put("summary", "报告正文");
        ObjectNode invBody = objectMapper.createObjectNode().put("taskToken", "tok2").put("dataHash", "dh9").put("status", "FAILED");
        invBody.put("errorMessage", "AI 503");
        ObjectNode devBody = objectMapper.createObjectNode().put("taskToken", "tok3").put("status", "DONE");
        devBody.putObject("planResult").put("outcomeType", "DRAFT");

        client.postCoachReportResult(1001L, coachBody, "t-cb1");
        client.postInventoryInsightResult(100L, invBody, "t-cb2");
        client.postDevPlanResult(300L, devBody, "t-cb3");

        List<Recorded> list = List.copyOf(requests);
        assertThat(list).extracting(Recorded::path).containsExactly(
                "/api/talent/internal/coach-sessions/1001/report-result",
                "/api/talent/internal/inventory-batches/100/insight-result",
                "/api/talent/internal/dev-plans/300/ai-result");
        for (int i = 0; i < 3; i++) {
            Recorded r = list.get(i);
            assertThat(r.method()).isEqualTo("POST");
            assertThat(r.token()).isEqualTo(INTERNAL_TOKEN);
            assertThat(r.contentType()).startsWith("application/json");
        }
        assertThat(readJson(list.get(0).body())).isEqualTo(coachBody);
        assertThat(readJson(list.get(1).body())).isEqualTo(invBody);
        assertThat(readJson(list.get(2).body())).isEqualTo(devBody);
    }

    @Test
    void callback_codeNonZeroOrHttp500_throwsFailureWhileCodeZeroNullDataSucceeds() {
        TalentHubClient client = new TalentHubClient(objectMapper, properties);
        ObjectNode body = objectMapper.createObjectNode().put("taskToken", "tok").put("status", "DONE");

        assertThatThrownBy(() -> client.postCoachReportResult(9001L, body, "t1"))
                .isInstanceOfSatisfying(TalentHubException.class, ex -> {
                    assertThat(ex.getMessage()).contains("40020");
                    assertThat(ex.isRetryable()).isFalse();
                });
        assertThatThrownBy(() -> client.postInventoryInsightResult(9002L, body, "t2"))
                .isInstanceOf(TalentHubException.class);
        assertThatCode(() -> client.postDevPlanResult(9003L, body, "t3")).doesNotThrowAnyException();
        assertThatThrownBy(() -> client.postDevPlanResult(9001L, body, "t4"))
                .isInstanceOf(TalentHubException.class);
    }

    @Test
    void timeoutConstants_matchContract() {
        assertThat(TalentHubClient.CONNECT_TIMEOUT).isEqualTo(Duration.ofSeconds(3));
        assertThat(TalentHubClient.INPUT_TIMEOUT).isEqualTo(Duration.ofSeconds(15));
        assertThat(TalentHubClient.COACH_AI_TIMEOUT).isEqualTo(Duration.ofSeconds(150));
        assertThat(TalentHubClient.INVENTORY_AI_TIMEOUT).isEqualTo(Duration.ofSeconds(120));
        assertThat(TalentHubClient.DEV_PLAN_AI_TIMEOUT).isEqualTo(Duration.ofSeconds(120));
        assertThat(TalentHubClient.CALLBACK_TIMEOUT).isEqualTo(Duration.ofSeconds(15));
    }

    private JsonNode readJson(String json) {
        try {
            return objectMapper.readTree(json);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    @Test
    void coachTaskCheckRequiresAnExplicitResultAndCarriesAttemptOnlyInHeader() {
        var client = new TalentHubClient(objectMapper, properties);
        assertThat(client.isCurrentCoachTask(1001L,"current","gate")).isTrue();
        assertThat(client.isCurrentCoachTask(1001L,"previous","gate")).isFalse();
        assertThatThrownBy(() -> client.isCurrentCoachTask(1002L,"current","gate"))
                .isInstanceOf(TalentHubException.class);
        assertThat(requests.peek().path()).doesNotContain("current");
    }
}
