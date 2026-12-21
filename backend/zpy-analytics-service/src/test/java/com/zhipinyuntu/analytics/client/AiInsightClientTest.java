package com.zhipinyuntu.analytics.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.zhipinyuntu.analytics.dto.ForecastResponse;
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
 * AiInsightClient 单测（本地 HttpServer 桩）：AI-ANL-01 洞察与 AI-ANL-02 预测的请求 body 与路径、响应解析、
 * 非 2xx / 非 JSON / 结构不合法 → 60003、超时 → 50001、连接失败 → 60003。
 */
class AiInsightClientTest {

    private static final String FORECAST_OK = """
            {"summary":" 未来 30 天需求稳中有升 ",
             "demandTrend":{"level":"RISING","score":72,"reasons":["近30天投递上升","职位发布活跃"]},
             "recruitmentDifficulty":{"level":"MEDIUM","score":55,"reasons":["面试转化率一般","平均响应 2.4 天"]},
             "timeToHire":{"estimatedDays":20,"rangeMin":14,"rangeMax":30,"basis":"基于历史面试与 Offer 周期"},
             "supplyGap":{"ratio":1.2,"conclusion":"供需基本平衡"},
             "risks":["高端岗位竞争加剧","响应时长偏长"],
             "actions":["加快初筛反馈","优化职位描述"]}
            """;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private HttpServer server;
    private String baseUrl;
    private final AtomicReference<String> mode = new AtomicReference<>("OK");
    private final AtomicReference<String> lastBody = new AtomicReference<>();
    private final AtomicReference<String> lastMethod = new AtomicReference<>();
    private final AtomicReference<String> lastContentType = new AtomicReference<>();
    private final AtomicReference<String> forecastMode = new AtomicReference<>("OK");
    private final AtomicReference<String> lastForecastBody = new AtomicReference<>();
    private final AtomicReference<String> lastForecastMethod = new AtomicReference<>();
    private final AtomicReference<String> lastForecastPath = new AtomicReference<>();
    private final AtomicReference<String> lastForecastContentType = new AtomicReference<>();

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
        server.createContext("/api/ai/analysis/forecast", exchange -> {
            lastForecastMethod.set(exchange.getRequestMethod());
            lastForecastPath.set(exchange.getRequestURI().getPath());
            lastForecastContentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            lastForecastBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            switch (forecastMode.get()) {
                case "OK" -> respond(exchange, 200, FORECAST_OK);
                case "NULL_RATIO" -> respond(exchange, 200, FORECAST_OK.replace("\"ratio\":1.2", "\"ratio\":null"));
                case "MISSING_RATIO" -> respond(exchange, 200,
                        FORECAST_OK.replace("\"ratio\":1.2,", ""));
                case "HTTP_502" -> respond(exchange, 502,
                        "{\"code\":\"AI_INVALID_OUTPUT\",\"message\":\"模型输出不合法\",\"requirement\":\"AI-ANL-02\"}");
                case "HTTP_422" -> respond(exchange, 422,
                        "{\"code\":\"VALIDATION_ERROR\",\"message\":\"stats 不能为空对象\",\"requirement\":\"AI-ANL-02\"}");
                case "BAD_SUMMARY" -> respond(exchange, 200,
                        FORECAST_OK.replace("\"summary\":\" 未来 30 天需求稳中有升 \"", "\"summary\":\"\""));
                case "BAD_TREND" -> respond(exchange, 200,
                        FORECAST_OK.replace("\"demandTrend\":{\"level\":\"RISING\",\"score\":72,"
                                + "\"reasons\":[\"近30天投递上升\",\"职位发布活跃\"]}", "\"demandTrend\":{}"));
                case "BAD_SCORE" -> respond(exchange, 200,
                        FORECAST_OK.replace("\"score\":72", "\"score\":\"high\""));
                case "BAD_TIME" -> respond(exchange, 200,
                        FORECAST_OK.replace("\"rangeMin\":14,", ""));
                case "BAD_GAP" -> respond(exchange, 200,
                        FORECAST_OK.replace("\"ratio\":1.2", "\"ratio\":\"1.2\""));
                case "BAD_RISKS" -> respond(exchange, 200,
                        FORECAST_OK.replace("[\"高端岗位竞争加剧\",\"响应时长偏长\"]", "[1,2]"));
                case "INVALID_JSON" -> respond(exchange, 200, "not-json");
                case "SLOW" -> {
                    try {
                        Thread.sleep(1500);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                    respond(exchange, 200, FORECAST_OK);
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

    // ------------------------------------------------------------------ 预测（AI-ANL-02 / M8 §4.2）

    @Test
    void forecast_postsScopeStatsAndHorizonDaysAndParsesFullResponse() throws Exception {
        AiInsightClient client = new AiInsightClient(objectMapper, baseUrl);

        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("jobs", Map.of("total", 12));
        stats.put("avgOfferResponseDays", 2.4);
        ForecastResponse response = client.forecast("HR", stats);

        assertThat(lastForecastMethod.get()).isEqualTo("POST");
        assertThat(lastForecastPath.get()).isEqualTo("/api/ai/analysis/forecast");
        assertThat(lastForecastContentType.get()).startsWith("application/json");
        JsonNode sent = objectMapper.readTree(lastForecastBody.get());
        assertThat(sent.get("scope").asText()).isEqualTo("HR");
        assertThat(sent.get("horizonDays").asInt()).isEqualTo(30);
        assertThat(sent.get("stats").get("jobs").get("total").asInt()).isEqualTo(12);
        assertThat(sent.get("stats").get("avgOfferResponseDays").asDouble()).isEqualTo(2.4);

        assertThat(response.summary()).isEqualTo("未来 30 天需求稳中有升");
        assertThat(response.demandTrend()).isEqualTo(new ForecastResponse.Signal(
                "RISING", 72, List.of("近30天投递上升", "职位发布活跃")));
        assertThat(response.recruitmentDifficulty()).isEqualTo(new ForecastResponse.Signal(
                "MEDIUM", 55, List.of("面试转化率一般", "平均响应 2.4 天")));
        assertThat(response.timeToHire()).isEqualTo(new ForecastResponse.TimeToHire(
                20, 14, 30, "基于历史面试与 Offer 周期"));
        assertThat(response.supplyGap()).isEqualTo(new ForecastResponse.SupplyGap(1.2, "供需基本平衡"));
        assertThat(response.risks()).containsExactly("高端岗位竞争加剧", "响应时长偏长");
        assertThat(response.actions()).containsExactly("加快初筛反馈", "优化职位描述");
    }

    @Test
    void forecast_nullOrMissingRatio_parsesAsNullSupplyGapRatio() {
        AiInsightClient client = new AiInsightClient(objectMapper, baseUrl);

        forecastMode.set("NULL_RATIO");
        ForecastResponse withNull = client.forecast("PLATFORM", Map.of("users", Map.of("seekers", 1)));
        assertThat(withNull.supplyGap().ratio()).isNull();
        assertThat(withNull.supplyGap().conclusion()).isEqualTo("供需基本平衡");

        forecastMode.set("MISSING_RATIO");
        ForecastResponse missing = client.forecast("PLATFORM", Map.of("users", Map.of("seekers", 1)));
        assertThat(missing.supplyGap().ratio()).isNull();
    }

    @Test
    void forecast_non2xxResponse_mapsTo60003() {
        AiInsightClient client = new AiInsightClient(objectMapper, baseUrl);

        forecastMode.set("HTTP_502");
        assertBizCode(() -> client.forecast("HR", Map.of("jobs", Map.of("total", 1))), 60003);

        forecastMode.set("HTTP_422");
        assertBizCode(() -> client.forecast("HR", Map.of("jobs", Map.of("total", 1))), 60003);
    }

    @Test
    void forecast_invalidOrIncompleteBody_mapsTo60003() {
        AiInsightClient client = new AiInsightClient(objectMapper, baseUrl);
        Map<String, Object> stats = Map.of("jobs", Map.of("total", 1));

        for (String bad : new String[]{"BAD_SUMMARY", "BAD_TREND", "BAD_SCORE", "BAD_TIME",
                "BAD_GAP", "BAD_RISKS", "INVALID_JSON"}) {
            forecastMode.set(bad);
            assertThatThrownBy(() -> client.forecast("HR", stats))
                    .as("mode %s", bad)
                    .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(60003));
        }
    }

    @Test
    void forecast_timeout_mapsTo50001() {
        forecastMode.set("SLOW");
        AiInsightClient client = new AiInsightClient(objectMapper, baseUrl,
                Duration.ofSeconds(1), Duration.ofMillis(250));

        assertBizCode(() -> client.forecast("HR", Map.of("jobs", Map.of("total", 1))), 50001);
    }

    @Test
    void forecast_connectionRefused_mapsTo60003() {
        AiInsightClient client = new AiInsightClient(objectMapper, "http://127.0.0.1:1");

        assertBizCode(() -> client.forecast("PLATFORM", Map.of("users", Map.of("seekers", 1))), 60003);
    }
}
