package com.zhipinyuntu.analytics.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.zhipinyuntu.analytics.dto.InsightResponse;
import com.zhipinyuntu.common.error.BizException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * AiInsightClient 单测（本地 HttpServer 桩）：AI-ANL-01 请求 body（scope + stats）与路径、响应解析、
 * 非 2xx / 非 JSON / 缺字段 → 60003、超时 → 50001、连接失败 → 60003。
 */
class AiInsightClientTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private HttpServer server;
    private String baseUrl;
    private final AtomicReference<String> mode = new AtomicReference<>("OK");
    private final AtomicReference<String> lastBody = new AtomicReference<>();
    private final AtomicReference<String> lastMethod = new AtomicReference<>();
    private final AtomicReference<String> lastContentType = new AtomicReference<>();

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/api/ai/analysis/insight", exchange -> {
            lastMethod.set(exchange.getRequestMethod());
            lastContentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            lastBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            switch (mode.get()) {
                case "OK" -> respond(exchange, 200, "{\"summary\":\" 平台运行稳健 \","
                        + "\"highlights\":[\"亮点A\",\"亮点B\"],\"suggestions\":[\"建议1\",\"建议2\"]}");
                case "NOT_IMPLEMENTED" -> respond(exchange, 501,
                        "{\"code\":\"NOT_IMPLEMENTED\",\"message\":\"M3 待实现（P1）\",\"requirement\":\"AI-ANL-01\"}");
                case "BAD_BODY" -> respond(exchange, 200, "{\"summary\":\"只有总结\"}");
                case "BAD_ITEMS" -> respond(exchange, 200,
                        "{\"summary\":\"s\",\"highlights\":[1],\"suggestions\":[]}");
                case "INVALID_JSON" -> respond(exchange, 200, "not-json");
                case "SLOW" -> {
                    try {
                        Thread.sleep(1500);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                    respond(exchange, 200, "{\"summary\":\"slow\",\"highlights\":[],\"suggestions\":[]}");
                }
                default -> respond(exchange, 500, "{\"code\":\"LLM_ERROR\",\"message\":\"err\"}");
            }
        });
        server.start();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private static void respond(com.sun.net.httpserver.HttpExchange exchange, int status, String json)
            throws IOException {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json;charset=UTF-8");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static void assertBizCode(Runnable call, int expectedCode) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(BizException.class,
                ex -> assertThat(ex.getCode()).isEqualTo(expectedCode));
    }

    @Test
    void insight_postsScopeAndStatsAndParsesResponse() throws Exception {
        AiInsightClient client = new AiInsightClient(objectMapper, baseUrl);

        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("jobs", Map.of("total", 3));
        InsightResponse response = client.insight("HR", stats);

        assertThat(response.summary()).isEqualTo("平台运行稳健");
        assertThat(response.highlights()).containsExactly("亮点A", "亮点B");
        assertThat(response.suggestions()).containsExactly("建议1", "建议2");
        assertThat(lastMethod.get()).isEqualTo("POST");
        assertThat(lastContentType.get()).startsWith("application/json");
        JsonNode sent = objectMapper.readTree(lastBody.get());
        assertThat(sent.get("scope").asText()).isEqualTo("HR");
        assertThat(sent.get("stats").get("jobs").get("total").asInt()).isEqualTo(3);
    }

    @Test
    void insight_non2xxResponse_mapsTo60003() {
        mode.set("NOT_IMPLEMENTED");
        AiInsightClient client = new AiInsightClient(objectMapper, baseUrl);

        assertBizCode(() -> client.insight("PLATFORM", Map.of()), 60003);
    }

    @Test
    void insight_invalidOrIncompleteBody_mapsTo60003() {
        AiInsightClient client = new AiInsightClient(objectMapper, baseUrl);

        mode.set("BAD_BODY");
        assertBizCode(() -> client.insight("HR", Map.of()), 60003);

        mode.set("BAD_ITEMS");
        assertBizCode(() -> client.insight("HR", Map.of()), 60003);

        mode.set("INVALID_JSON");
        assertBizCode(() -> client.insight("HR", Map.of()), 60003);
    }

    @Test
    void insight_timeout_mapsTo50001() {
        mode.set("SLOW");
        AiInsightClient client = new AiInsightClient(objectMapper, baseUrl,
                Duration.ofSeconds(1), Duration.ofMillis(250));

        assertBizCode(() -> client.insight("HR", Map.of()), 50001);
    }

    @Test
    void insight_connectionRefused_mapsTo60003() {
        AiInsightClient client = new AiInsightClient(objectMapper, "http://127.0.0.1:1");

        assertBizCode(() -> client.insight("PLATFORM", Map.of("users", List.of())), 60003);
    }
}
