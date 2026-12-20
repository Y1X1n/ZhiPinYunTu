package com.zhipinyuntu.resume.client;

import com.sun.net.httpserver.HttpServer;
import com.zhipinyuntu.common.error.BizException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * AiClient 单测（本地 HttpServer 桩）：诊断 / 附件解析请求格式与响应解析、失败映射（41003 / 41004）。
 */
class AiClientTest {

    private HttpServer server;
    private AiClient aiClient;
    private final AtomicReference<String> lastBody = new AtomicReference<>();
    private final AtomicReference<String> lastContentType = new AtomicReference<>();
    private final AtomicReference<String> lastPath = new AtomicReference<>();

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        aiClient = new AiClient(baseUrl);
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    private void respond(String path, int status, String json) {
        server.createContext(path, exchange -> {
            lastPath.set(exchange.getRequestURI().getPath());
            lastContentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            lastBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
    }

    @Test
    void diagnose_success_returnsDiagnosisMap() {
        respond("/api/ai/resume/diagnose", 200,
                "{\"completenessScore\":80,\"issues\":[],\"suggestions\":[],\"matchAdvice\":\"ok\",\"summary\":\"good\"}");

        Map<String, Object> result = aiClient.diagnose(Map.of("basic", Map.of("name", "张三")));

        assertThat(result).containsEntry("completenessScore", 80);
        assertThat(lastPath.get()).isEqualTo("/api/ai/resume/diagnose");
        assertThat(lastContentType.get()).startsWith("application/json");
        assertThat(lastBody.get()).contains("\"resume\"").contains("张三");
    }

    @Test
    void diagnose_invalidResponse_throws41003() {
        respond("/api/ai/resume/diagnose", 200, "{\"unexpected\":true}");
        assertThatThrownBy(() -> aiClient.diagnose(Map.of()))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(41003));
    }

    @Test
    void diagnose_upstream502_throws41003() {
        respond("/api/ai/resume/diagnose", 502,
                "{\"code\":\"AI_UPSTREAM_ERROR\",\"message\":\"upstream\",\"requirement\":\"AI-PRS-02\"}");
        assertThatThrownBy(() -> aiClient.diagnose(Map.of()))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(41003));
    }

    @Test
    void parse_success_sendsMultipartAndReturnsParsed() {
        respond("/api/ai/resume/parse", 200,
                "{\"parsed\":{\"basic\":{\"name\":\"张三\"},\"skills\":[\"Java\"]}}");

        Map<String, Object> parsed = aiClient.parseResume(new byte[]{'P', 'K', 3, 4}, "resume.docx", "trace-1");

        assertThat(parsed).containsKey("basic");
        @SuppressWarnings("unchecked")
        Map<String, Object> basic = (Map<String, Object>) parsed.get("basic");
        assertThat(basic).containsEntry("name", "张三");
        assertThat(lastPath.get()).isEqualTo("/api/ai/resume/parse");
        assertThat(lastContentType.get()).startsWith("multipart/form-data");
        assertThat(lastBody.get())
                .contains("name=\"file\"")
                .contains("filename=\"resume.docx\"")
                .contains("name=\"traceId\"")
                .contains("trace-1");
    }

    @Test
    void parse_422_throws41004() {
        respond("/api/ai/resume/parse", 422,
                "{\"code\":\"RESUME_PARSE_FAILED\",\"message\":\"非简历\",\"requirement\":\"AI-PRS-01\"}");
        assertThatThrownBy(() -> aiClient.parseResume(new byte[]{1, 2}, "resume.doc", null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(41004));
    }

    @Test
    void parse_missingParsed_throws41004() {
        respond("/api/ai/resume/parse", 200, "{\"other\":{}}");
        assertThatThrownBy(() -> aiClient.parseResume(new byte[]{1, 2}, "resume.pdf", null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(41004));
    }

    @Test
    void unreachableAiService_mapsTo41003And41004() {
        AiClient down = new AiClient("http://127.0.0.1:1");
        assertThatThrownBy(() -> down.diagnose(Map.of()))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(41003));
        assertThatThrownBy(() -> down.parseResume(new byte[]{1}, "resume.pdf", null))
                .isInstanceOfSatisfying(BizException.class, ex -> assertThat(ex.getCode()).isEqualTo(41004));
    }

    @Test
    void diagnose_utf8ChineseBody_preserved() {
        respond("/api/ai/resume/diagnose", 200, "{\"completenessScore\":1}");
        aiClient.diagnose(Map.of("selfEvaluation", "中文评价"));
        assertThat(lastBody.get()).contains("中文评价");
    }
}
