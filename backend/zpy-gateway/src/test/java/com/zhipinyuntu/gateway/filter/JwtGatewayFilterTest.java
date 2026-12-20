package com.zhipinyuntu.gateway.filter;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.auth.JwtService;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * JwtGatewayFilter 单测：放行白名单 / 缺 Token 401 / 无效 Token 401 / 有效 Token 透传。
 */
class JwtGatewayFilterTest {

    private static final String SECRET = "test-secret-0123456789-0123456789-abcdef";

    private final JwtService jwtService = new JwtService(SECRET, 2);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final JwtGatewayFilter filter = new JwtGatewayFilter(jwtService, objectMapper);

    private final AtomicBoolean chainCalled = new AtomicBoolean(false);
    private final GatewayFilterChain chain = exchange -> {
        chainCalled.set(true);
        return Mono.empty();
    };

    private MockServerWebExchange exchange(MockServerHttpRequest.BaseBuilder<?> builder) {
        return MockServerWebExchange.from(builder.build());
    }

    @Test
    void publicPaths_passWithoutToken() {
        for (String path : new String[]{"/api/user/auth/register", "/api/user/auth/login", "/api/user/health"}) {
            chainCalled.set(false);
            MockServerWebExchange exchange = exchange(MockServerHttpRequest.post(path));
            filter.filter(exchange, chain).block();
            assertThat(chainCalled).as("path %s", path).isTrue();
        }
    }

    @Test
    void nonApiPath_passesWithoutToken() {
        chainCalled.set(false);
        filter.filter(exchange(MockServerHttpRequest.get("/actuator/health")), chain).block();
        assertThat(chainCalled).isTrue();
    }

    @Test
    void protectedPathWithoutToken_returns401Code20001() throws Exception {
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("/api/user/me"));

        filter.filter(exchange, chain).block();

        assertThat(chainCalled).isFalse();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        String body = exchange.getResponse().getBodyAsString().block();
        JsonNode json = objectMapper.readTree(body);
        assertThat(json.get("code").asInt()).isEqualTo(20001);
        assertThat(json.get("data").isNull()).isTrue();
        assertThat(json.get("traceId").asText()).isNotBlank();
    }

    @Test
    void protectedPathWithInvalidToken_returns401() {
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("/api/job/jobs")
                .header("Authorization", "Bearer invalid.token"));
        filter.filter(exchange, chain).block();
        assertThat(chainCalled).isFalse();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void protectedPathWithValidToken_passesThrough() {
        String token = jwtService.createToken(1L, "SEEKER").token();
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("/api/user/me")
                .header("Authorization", "Bearer " + token));

        filter.filter(exchange, chain).block();

        assertThat(chainCalled).isTrue();
    }
}
