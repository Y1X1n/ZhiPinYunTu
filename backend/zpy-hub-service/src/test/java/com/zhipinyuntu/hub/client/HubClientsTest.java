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
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 中枢下游客户端单测（本地 HttpServer 桩）：ApplicationClient（match-status / match-result）与
 * AiEvaluateClient（/api/ai/matching/evaluate）的请求格式、鉴权头与失败映射。
 */
class HubClientsTest {

    private static final String INTERNAL_TOKEN = "hub-internal-token";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private HttpServer server;
    private String baseUrl;
    private HubProperties properties;
    private final Map<String, String> lastBodies = new ConcurrentHashMap<>();
    private final Map<String, String> lastHeaders = new ConcurrentHashMap<>();
    private final AtomicInteger aiCalls = new AtomicInteger();

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();

        server.createContext("/api/application/internal/applications/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            lastBodies.put(path, new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            lastHeaders.put(path + ":token", String.valueOf(exchange.getRequestHeaders().getFirst("X-Internal-Token")));
            lastHeaders.put(path + ":method", String.valueOf(exchange.getRequestMethod()));
            lastHeaders.put(path + ":trace", String.valueOf(exchange.getRequestHeaders().getFirst("X-Trace-Id")));
            if (path.contains("/999999999/")) {
                respond(exchange, 200, "{\"code\":40030,\"message\":\"投递记录不存在\",\"data\":null}");
                return;
            }
            if (path.endsWith("/match-status")) {
                respond(exchange, 200, "{\"code\":0,\"message\":\"ok\",\"data\":{\"id\":1001,\"status\":\"MATCHING\",\"matchStatus\":\"RUNNING\"}}");
                return;
            }
            respond(exchange, 200, "{\"code\":0,\"message\":\"ok\",\"data\":{\"id\":1001,\"status\":\"TO_REVIEW\",\"matchScore\":85,\"matchStatus\":\"DONE\"}}");
        });

        server.createContext("/api/ai/matching/evaluate", exchange -> {
            aiCalls.incrementAndGet();
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            lastBodies.put("/api/ai/matching/evaluate", body);
            lastHeaders.put("/api/ai/matching/evaluate:token", String.valueOf(exchange.getRequestHeaders().getFirst("X-Internal-Token")));
            if (body.contains("\"title\":\"BAD\"")) {
                respond(exchange, 502, "{\"code\":\"AI_UPSTREAM_ERROR\",\"message\":\"upstream\"}");
                return;
            }
            if (body.contains("\"title\":\"INVALID\"")) {
                respond(exchange, 200, "{\"score\":\"high\",\"dimensions\":{}}");
                return;
            }
            respond(exchange, 200, "{\"score\":85,\"dimensions\":{\"skill\":90,\"experience\":80,\"education\":75,\"salary\":85,\"city\":95},\"reason\":\"匹配\"}");
        });
        server.start();
        properties = new HubProperties();
        properties.setApplicationServiceUrl(baseUrl);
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

    @Test
    void applicationClient_matchStatus_postsRunningWithInternalToken() {
        ApplicationClient client = new ApplicationClient(objectMapper, properties);

        client.matchStatus("1001", "trace-a");

        String path = "/api/application/internal/applications/1001/match-status";
        assertThat(lastHeaders.get(path + ":method")).isEqualTo("POST");
        assertThat(lastHeaders.get(path + ":token")).isEqualTo(INTERNAL_TOKEN);
        assertThat(lastHeaders.get(path + ":trace")).isEqualTo("trace-a");
        assertThat(lastBodies.get(path)).isEqualTo("{\"status\":\"RUNNING\"}");
    }

    @Test
    void applicationClient_matchResultSuccess_postsScoreDimensionsReason() {
        ApplicationClient client = new ApplicationClient(objectMapper, properties);
        JsonNode result = readTree("{\"score\":85,\"dimensions\":{\"skill\":90,\"experience\":80,\"education\":75,\"salary\":85,\"city\":95},\"reason\":\"匹配\"}");

        client.matchResultSuccess("1001", result, "trace-b");

        String path = "/api/application/internal/applications/1001/match-result";
        assertThat(lastBodies.get(path))
                .contains("\"success\":true")
                .contains("\"score\":85")
                .contains("\"skill\":90")
                .contains("\"reason\":\"匹配\"");
        assertThat(lastHeaders.get(path + ":token")).isEqualTo(INTERNAL_TOKEN);
    }

    @Test
    void applicationClient_matchResultFailure_postsSuccessFalseAndError() {
        ApplicationClient client = new ApplicationClient(objectMapper, properties);

        client.matchResultFailure("1001", "AI 超时", "trace-c");

        String path = "/api/application/internal/applications/1001/match-result";
        assertThat(lastBodies.get(path)).contains("\"success\":false").contains("\"error\":\"AI 超时\"");
    }

    @Test
    void applicationClient_nonZeroCode_throwsUpstreamException() {
        ApplicationClient client = new ApplicationClient(objectMapper, properties);
        JsonNode result = readTree("{\"score\":85,\"dimensions\":{},\"reason\":\"r\"}");

        assertThatThrownBy(() -> client.matchResultSuccess("999999999", result, "trace-d"))
                .isInstanceOfSatisfying(UpstreamException.class,
                        ex -> assertThat(ex.getMessage()).contains("40030").contains("投递记录不存在"));
    }

    @Test
    void applicationClient_unreachable_throwsUpstreamException() {
        properties.setApplicationServiceUrl("http://127.0.0.1:1");
        ApplicationClient client = new ApplicationClient(objectMapper, properties);

        assertThatThrownBy(() -> client.matchStatus("1001", "trace-e"))
                .isInstanceOf(UpstreamException.class);
    }

    @Test
    void aiEvaluateClient_success_returnsResultAndSendsTraceAndFields() {
        AiEvaluateClient client = new AiEvaluateClient(objectMapper, properties);
        ObjectNode body = objectMapper.createObjectNode();
        body.put("applicationId", 1001L);
        body.putObject("job").put("title", "Java后端");
        body.putObject("resume").put("id", "r-1");
        body.put("traceId", "trace-f");

        JsonNode result = client.evaluate(body, "trace-f");

        assertThat(result.path("score").asInt()).isEqualTo(85);
        assertThat(result.path("dimensions").path("skill").asInt()).isEqualTo(90);
        assertThat(result.path("reason").asText()).isEqualTo("匹配");
        assertThat(lastBodies.get("/api/ai/matching/evaluate"))
                .contains("\"applicationId\":1001")
                .contains("\"title\":\"Java后端\"")
                .contains("\"traceId\":\"trace-f\"");
        // AI 评估端点现已要求内部 Token（鉴权先于 body 校验），Hub 客户端必须携带
        assertThat(lastHeaders.get("/api/ai/matching/evaluate:token")).isEqualTo(INTERNAL_TOKEN);
    }

    @Test
    void aiEvaluateClient_upstreamErrorAndInvalidStructure_throwUpstreamException() {
        AiEvaluateClient client = new AiEvaluateClient(objectMapper, properties);

        ObjectNode bad = objectMapper.createObjectNode();
        bad.putObject("job").put("title", "BAD");
        assertThatThrownBy(() -> client.evaluate(bad, "t1"))
                .isInstanceOfSatisfying(UpstreamException.class, ex -> assertThat(ex.getMessage()).contains("502"));

        ObjectNode invalid = objectMapper.createObjectNode();
        invalid.putObject("job").put("title", "INVALID");
        assertThatThrownBy(() -> client.evaluate(invalid, "t2"))
                .isInstanceOfSatisfying(UpstreamException.class, ex -> assertThat(ex.getMessage()).contains("score"));
    }

    @Test
    void aiEvaluateClient_unreachable_throwsUpstreamException() {
        properties.setAiServiceUrl("http://127.0.0.1:1");
        AiEvaluateClient client = new AiEvaluateClient(objectMapper, properties);
        ObjectNode body = objectMapper.createObjectNode();
        body.putObject("job").put("title", "Java后端");

        assertThatThrownBy(() -> client.evaluate(body, "t3")).isInstanceOf(UpstreamException.class);
    }

    private JsonNode readTree(String json) {
        try {
            return objectMapper.readTree(json);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}
