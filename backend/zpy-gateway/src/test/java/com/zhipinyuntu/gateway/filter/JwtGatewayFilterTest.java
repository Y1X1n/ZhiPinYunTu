package com.zhipinyuntu.gateway.filter;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.auth.JwtService;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * JwtGatewayFilter 单测（M1_CONTRACTS §1.4 调整后行为）：
 * <ul>
 *   <li>无 Authorization 头：无论是否公开路径均直接放行（下游 @PublicApi / AuthInterceptor 最终鉴权）；</li>
 *   <li>带 Authorization 头：验签通过才放行，无效 / 过期 / 格式错误 / 签名不符一律 401 code 20001；</li>
 *   <li>非 /api 路径与 OPTIONS 预检直接放行。</li>
 * </ul>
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
    void withoutAuthorization_passesThroughEvenForProtectedPath() {
        for (String path : new String[]{"/api/user/me", "/api/company/companies/mine", "/api/notify/notifications"}) {
            chainCalled.set(false);
            MockServerWebExchange exchange = exchange(MockServerHttpRequest.get(path));
            filter.filter(exchange, chain).block();
            assertThat(chainCalled).as("path %s", path).isTrue();
            assertThat(exchange.getResponse().getStatusCode()).as("path %s", path).isNull();
        }
    }

    @Test
    void publicPaths_withoutToken_passThrough() {
        for (String path : new String[]{"/api/user/auth/register", "/api/user/auth/login",
                "/api/user/health", "/api/company/companies/1"}) {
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
    void optionsPreflight_passesThrough() {
        chainCalled.set(false);
        filter.filter(exchange(MockServerHttpRequest.options("/api/company/companies/mine")), chain).block();
        assertThat(chainCalled).isTrue();
    }

    @Test
    void authorizationWithInvalidToken_returns401Code20001() throws Exception {
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("/api/job/jobs")
                .header("Authorization", "Bearer invalid.token"));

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
    void authorizationWithMalformedHeader_returns401Code20001() throws Exception {
        for (String header : new String[]{"Basic abc", "Bearer ", "Bearer", "raw-token"}) {
            chainCalled.set(false);
            MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("/api/company/companies/mine")
                    .header("Authorization", header));
            filter.filter(exchange, chain).block();
            assertThat(chainCalled).as("header %s", header).isFalse();
            assertThat(exchange.getResponse().getStatusCode()).as("header %s", header)
                    .isEqualTo(HttpStatus.UNAUTHORIZED);
            String body = exchange.getResponse().getBodyAsString().block();
            assertThat(objectMapper.readTree(body).get("code").asInt()).as("header %s", header).isEqualTo(20001);
        }
    }

    @Test
    void authorizationWithExpiredToken_returns401() {
        String expired = Jwts.builder()
                .subject("1")
                .claim("uid", 1L)
                .claim("role", "SEEKER")
                .issuedAt(Date.from(Instant.now().minusSeconds(7200)))
                .expiration(Date.from(Instant.now().minusSeconds(3600)))
                .signWith(Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8)), Jwts.SIG.HS256)
                .compact();
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("/api/user/me")
                .header("Authorization", "Bearer " + expired));

        filter.filter(exchange, chain).block();

        assertThat(chainCalled).isFalse();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void authorizationWithTokenSignedByOtherSecret_returns401() {
        JwtService other = new JwtService("other-secret-0123456789-0123456789-xyzxyz", 2);
        String token = other.createToken(1L, "HR").token();
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("/api/company/companies/mine")
                .header("Authorization", "Bearer " + token));

        filter.filter(exchange, chain).block();

        assertThat(chainCalled).isFalse();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void authorizationWithValidToken_passesThrough() {
        String token = jwtService.createToken(1L, "SEEKER").token();
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("/api/user/me")
                .header("Authorization", "Bearer " + token));

        filter.filter(exchange, chain).block();

        assertThat(chainCalled).isTrue();
        assertThat(exchange.getResponse().getStatusCode()).isNull();
    }

    @Test
    void authorizationWithValidToken_passesThroughOnPublicPathToo() {
        String token = jwtService.createToken(1L, "HR").token();
        chainCalled.set(false);
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.post("/api/company/companies/1")
                .header("Authorization", "Bearer " + token));

        filter.filter(exchange, chain).block();

        assertThat(chainCalled).isTrue();
    }

    @Test
    void aiPath_withoutAuthorization_returns401Code20001() throws Exception {
        chainCalled.set(false);
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.post("/api/ai/qa/chat"));

        filter.filter(exchange, chain).block();

        assertThat(chainCalled).isFalse();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        String body = exchange.getResponse().getBodyAsString().block();
        assertThat(objectMapper.readTree(body).get("code").asInt()).isEqualTo(20001);
    }

    @Test
    void aiPath_withValidToken_passesThrough() {
        chainCalled.set(false);
        String token = jwtService.createToken(5L, "SEEKER").token();
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.post("/api/ai/qa/chat")
                .header("Authorization", "Bearer " + token));

        filter.filter(exchange, chain).block();

        assertThat(chainCalled).isTrue();
        assertThat(exchange.getResponse().getStatusCode()).isNull();
    }
}
