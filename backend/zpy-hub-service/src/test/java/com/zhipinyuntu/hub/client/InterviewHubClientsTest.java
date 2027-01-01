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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 中枢 M2 客户端单测（本地 HttpServer 桩）：ApplicationClient 的 interview-invites questions（PUT）/ report（POST）
 * 与 AiInterviewClient 的 questions / score / report 请求格式、鉴权头与失败映射。
 */
class InterviewHubClientsTest {

    private static final String INTERNAL_TOKEN = "hub-internal-token";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private HttpServer server;
    private String baseUrl;
    private HubProperties properties;
    private final Map<String, String> lastBodies = new ConcurrentHashMap<>();
    private final Map<String, String> lastHeaders = new ConcurrentHashMap<>();

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();

        server.createContext("/api/application/internal/interview-invites/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            lastBodies.put(path, new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            lastHeaders.put(path + ":method", String.valueOf(exchange.getRequestMethod()));
            lastHeaders.put(path + ":token", String.valueOf(exchange.getRequestHeaders().getFirst("X-Internal-Token")));
            lastHeaders.put(path + ":trace", String.valueOf(exchange.getRequestHeaders().getFirst("X-Trace-Id")));
            if (path.contains("/999/")) {
                respond(exchange, 200, "{\"code\":40040,\"message\":\"面试邀约不存在\",\"data\":null}");
                return;
            }
            if (path.endsWith("/questions")) {
                respond(exchange, 200, "{\"code\":0,\"message\":\"ok\",\"data\":{\"id\":500,\"questionsReady\":true}}");
                return;
            }
            respond(exchange, 200, "{\"code\":0,\"message\":\"ok\",\"data\":{\"id\":500,\"reportReady\":true}}");
        });

        server.createContext("/api/ai/interview/questions", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            lastBodies.put("/api/ai/interview/questions", body);
            lastHeaders.put("/api/ai/interview/questions:token", String.valueOf(exchange.getRequestHeaders().getFirst("X-Internal-Token")));
            if (body.contains("\"title\":\"BAD\"")) {
                respond(exchange, 502, "{\"code\":\"AI_UPSTREAM_ERROR\",\"message\":\"upstream\"}");
                return;
            }
            if (body.contains("\"title\":\"INVALID\"")) {
                respond(exchange, 200, "{\"questions\":[]}");
                return;
            }
            respond(exchange, 200, "{\"questions\":[{\"index\":0,\"text\":\"q0\",\"dimension\":\"专业能力\"},"
                    + "{\"index\":1,\"text\":\"q1\",\"dimension\":\"经验匹配\"}]}");
        });

        server.createContext("/api/ai/interview/score", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            lastBodies.put("/api/ai/interview/score", body);
            lastHeaders.put("/api/ai/interview/score:token", String.valueOf(exchange.getRequestHeaders().getFirst("X-Internal-Token")));
            if (body.contains("\"text\":\"BAD\"")) {
                respond(exchange, 504, "{\"code\":\"AI_TIMEOUT\",\"message\":\"timeout\"}");
                return;
            }
            if (body.contains("\"text\":\"INVALID\"")) {
                respond(exchange, 200, "{\"score\":\"high\"}");
                return;
            }
            respond(exchange, 200, "{\"dimension\":\"专业能力\",\"score\":85,\"coveredPoints\":[\"JVM\"],"
                    + "\"comment\":\"回答清晰\"}");
        });

        server.createContext("/api/ai/interview/report", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            lastBodies.put("/api/ai/interview/report", body);
            lastHeaders.put("/api/ai/interview/report:token", String.valueOf(exchange.getRequestHeaders().getFirst("X-Internal-Token")));
            if (body.contains("\"jobTitle\":\"BAD\"")) {
                respond(exchange, 502, "{\"code\":\"AI_UPSTREAM_ERROR\",\"message\":\"upstream\"}");
                return;
            }
            if (body.contains("\"jobTitle\":\"INVALID\"")) {
                respond(exchange, 200, "{\"overallScore\":\"x\"}");
                return;
            }
            respond(exchange, 200, "{\"overallScore\":82,\"dimensionScores\":[],\"strengths\":[],\"risks\":[],"
                    + "\"suggestion\":\"HIRE\",\"summary\":\"ok\"}");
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

    // ------------------------------------------------------------------
    // ApplicationClient
    // ------------------------------------------------------------------

    @Test
    void putInterviewQuestions_sendsPutWithTokenAndQuestionsBody() throws Exception {
        ApplicationClient client = new ApplicationClient(objectMapper, properties);
        JsonNode questions = objectMapper.readTree("[{\"index\":0,\"text\":\"q0\",\"dimension\":\"专业能力\"}]");

        client.putInterviewQuestions("500", questions, "trace-1");

        String path = "/api/application/internal/interview-invites/500/questions";
        assertThat(lastHeaders.get(path + ":method")).isEqualTo("PUT");
        assertThat(lastHeaders.get(path + ":token")).isEqualTo(INTERNAL_TOKEN);
        assertThat(lastHeaders.get(path + ":trace")).isEqualTo("trace-1");
        JsonNode body = objectMapper.readTree(lastBodies.get(path));
        assertThat(body.path("questions").isArray()).isTrue();
        assertThat(body.path("questions").get(0).path("text").asText()).isEqualTo("q0");
    }

    @Test
    void postInterviewReport_sendsPostWithReportAndItemScores() throws Exception {
        ApplicationClient client = new ApplicationClient(objectMapper, properties);
        JsonNode report = objectMapper.readTree("{\"overallScore\":82,\"suggestion\":\"HIRE\"}");
        JsonNode itemScores = objectMapper.readTree("[{\"index\":0,\"score\":85}]");

        client.postInterviewReport("500", report, itemScores, "trace-2");

        String path = "/api/application/internal/interview-invites/500/report";
        assertThat(lastHeaders.get(path + ":method")).isEqualTo("POST");
        assertThat(lastHeaders.get(path + ":token")).isEqualTo(INTERNAL_TOKEN);
        JsonNode body = objectMapper.readTree(lastBodies.get(path));
        assertThat(body.path("report").path("overallScore").asInt()).isEqualTo(82);
        assertThat(body.path("itemScores").get(0).path("score").asInt()).isEqualTo(85);
    }

    @Test
    void interviewInviteCallbacks_nonZeroCode_throwUpstreamException() throws Exception {
        ApplicationClient client = new ApplicationClient(objectMapper, properties);
        JsonNode body = objectMapper.createObjectNode();

        assertThatThrownBy(() -> client.putInterviewQuestions("999", body, "trace-3"))
                .isInstanceOf(UpstreamException.class)
                .hasMessageContaining("40040");
        assertThatThrownBy(() -> client.postInterviewReport("999", body, body, "trace-3"))
                .isInstanceOf(UpstreamException.class)
                .hasMessageContaining("40040");
    }

    // ------------------------------------------------------------------
    // AiInterviewClient
    // ------------------------------------------------------------------

    @Test
    void questions_returnsQuestionsAndAddsTraceId() throws Exception {
        AiInterviewClient client = new AiInterviewClient(objectMapper, properties);
        ObjectNode body = objectMapper.createObjectNode();
        body.putObject("job").put("title", "Java后端");
        body.putObject("resume").put("id", "r-1");

        JsonNode result = client.questions(body, "trace-q");

        assertThat(result.path("questions").size()).isEqualTo(2);
        assertThat(lastHeaders.get("/api/ai/interview/questions:token")).isEqualTo(INTERNAL_TOKEN);
        assertThat(objectMapper.readTree(lastBodies.get("/api/ai/interview/questions")).path("traceId").asText())
                .isEqualTo("trace-q");
    }

    @Test
    void questions_non200OrInvalidStructure_throwUpstreamException() {
        AiInterviewClient client = new AiInterviewClient(objectMapper, properties);
        ObjectNode bad = objectMapper.createObjectNode();
        bad.putObject("job").put("title", "BAD");
        ObjectNode invalid = objectMapper.createObjectNode();
        invalid.putObject("job").put("title", "INVALID");

        assertThatThrownBy(() -> client.questions(bad, "t1")).isInstanceOf(UpstreamException.class)
                .hasMessageContaining("status=502");
        assertThatThrownBy(() -> client.questions(invalid, "t1")).isInstanceOf(UpstreamException.class)
                .hasMessageContaining("questions");
    }

    @Test
    void score_returnsScoreAndValidatesStructure() throws Exception {
        AiInterviewClient client = new AiInterviewClient(objectMapper, properties);
        ObjectNode ok = objectMapper.createObjectNode();
        ok.putObject("question").put("index", 0).put("text", "请介绍 JVM").put("dimension", "专业能力");
        ok.put("answer", "堆、栈、方法区");

        JsonNode result = client.score(ok, "trace-s");

        assertThat(result.path("score").asInt()).isEqualTo(85);
        assertThat(lastHeaders.get("/api/ai/interview/score:token")).isEqualTo(INTERNAL_TOKEN);
        assertThat(result.path("dimension").asText()).isEqualTo("专业能力");

        ObjectNode bad = objectMapper.createObjectNode();
        bad.putObject("question").put("text", "BAD");
        ObjectNode invalid = objectMapper.createObjectNode();
        invalid.putObject("question").put("text", "INVALID");
        assertThatThrownBy(() -> client.score(bad, "t2")).isInstanceOf(UpstreamException.class)
                .hasMessageContaining("status=504");
        assertThatThrownBy(() -> client.score(invalid, "t2")).isInstanceOf(UpstreamException.class)
                .hasMessageContaining("score");
    }

    @Test
    void report_returnsReportAndValidatesStructure() throws Exception {
        AiInterviewClient client = new AiInterviewClient(objectMapper, properties);
        ObjectNode ok = objectMapper.createObjectNode();
        ok.put("jobTitle", "Java后端");

        JsonNode result = client.report(ok, "trace-r");

        assertThat(result.path("overallScore").asInt()).isEqualTo(82);
        assertThat(lastHeaders.get("/api/ai/interview/report:token")).isEqualTo(INTERNAL_TOKEN);
        assertThat(result.path("suggestion").asText()).isEqualTo("HIRE");

        ObjectNode bad = objectMapper.createObjectNode();
        bad.put("jobTitle", "BAD");
        ObjectNode invalid = objectMapper.createObjectNode();
        invalid.put("jobTitle", "INVALID");
        assertThatThrownBy(() -> client.report(bad, "t3")).isInstanceOf(UpstreamException.class)
                .hasMessageContaining("status=502");
        assertThatThrownBy(() -> client.report(invalid, "t3")).isInstanceOf(UpstreamException.class)
                .hasMessageContaining("overallScore");
    }
}
