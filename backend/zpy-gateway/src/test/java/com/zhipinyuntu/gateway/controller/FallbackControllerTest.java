package com.zhipinyuntu.gateway.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * FallbackController 单测（M8-5 NFR-04 / 契约 §9）：降级接口返回 HTTP 503 + Result JSON（code 60003，
 * message「服务暂不可用，请稍后重试」，含 traceId），任意方法可用，traceId 透传或新生成。
 */
class FallbackControllerTest {

    private static final String TRACE_HEADER = "X-Trace-Id";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final WebTestClient client = WebTestClient.bindToController(new FallbackController()).build();

    @Test
    void serviceUnavailable_returns503WithCode60003() throws Exception {
        EntityExchangeResult<byte[]> result = client.get().uri("/fallback/service-unavailable")
                .exchange()
                .expectStatus().isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
                .expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_JSON)
                .expectBody().returnResult();

        JsonNode json = objectMapper.readTree(result.getResponseBody());
        assertThat(json.get("code").asInt()).isEqualTo(60003);
        assertThat(json.get("message").asText()).isEqualTo("服务暂不可用，请稍后重试");
        assertThat(json.get("data").isNull()).isTrue();
        assertThat(json.get("traceId").asText()).matches("[0-9a-f]{32}");
        assertThat(result.getResponseHeaders().getFirst(TRACE_HEADER)).isEqualTo(json.get("traceId").asText());
    }

    @Test
    void serviceUnavailable_acceptsAnyHttpMethod() throws Exception {
        EntityExchangeResult<byte[]> result = client.post().uri("/fallback/service-unavailable")
                .exchange()
                .expectStatus().isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
                .expectBody().returnResult();

        JsonNode json = objectMapper.readTree(result.getResponseBody());
        assertThat(json.get("code").asInt()).isEqualTo(60003);
        assertThat(json.get("message").asText()).isEqualTo("服务暂不可用，请稍后重试");
    }

    @Test
    void serviceUnavailable_echoesIncomingTraceId() throws Exception {
        EntityExchangeResult<byte[]> result = client.get().uri("/fallback/service-unavailable")
                .header(TRACE_HEADER, "trace-fallback_01")
                .exchange()
                .expectStatus().isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
                .expectBody().returnResult();

        JsonNode json = objectMapper.readTree(result.getResponseBody());
        assertThat(json.get("code").asInt()).isEqualTo(60003);
        assertThat(json.get("traceId").asText()).isEqualTo("trace-fallback_01");
        assertThat(result.getResponseHeaders().getFirst(TRACE_HEADER)).isEqualTo("trace-fallback_01");
    }

    @Test
    void serviceUnavailable_ignoresUnsafeTraceHeader() throws Exception {
        EntityExchangeResult<byte[]> result = client.get().uri("/fallback/service-unavailable")
                .header(TRACE_HEADER, "bad trace!<script>")
                .exchange()
                .expectStatus().isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
                .expectBody().returnResult();

        JsonNode json = objectMapper.readTree(result.getResponseBody());
        String traceId = json.get("traceId").asText();
        assertThat(traceId).matches("[0-9a-f]{32}");
        assertThat(traceId).isNotEqualTo("bad trace!<script>");
        assertThat(result.getResponseHeaders().getFirst(TRACE_HEADER)).isEqualTo(traceId);
    }
}
