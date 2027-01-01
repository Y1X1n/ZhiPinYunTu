package com.zhipinyuntu.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.zhipinyuntu.gateway.ratelimit.RateLimitProperties;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.timelimiter.TimeLimiterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.cloud.gateway.config.GatewayProperties;
import org.springframework.cloud.gateway.config.HttpClientProperties;
import org.springframework.cloud.gateway.filter.FilterDefinition;
import org.springframework.cloud.gateway.route.RouteDefinition;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 网关集成测试（M8-5 NFR-04）：真实启动 WebFlux 网关上下文（随机端口、Nacos 关闭、限流关闭以隔离外部 Redis），
 * 验证：
 * <ul>
 *   <li>新增依赖（响应式 Redis、Resilience4j CircuitBreaker）与 {@code application.yml} 配置正确绑定
 *       （httpclient 超时、default-filters CircuitBreaker、resilience4j configs.default、限流属性）；</li>
 *   <li>{@code /fallback/service-unavailable} 无需鉴权即返回 503 + code 60003；</li>
 *   <li>经测试路由指向本地桩下游：正常 200 透传；下游 500 触发 fallback（503/60003）并计入熔断失败，
 *       连续失败后熔断器打开（OPEN）并短路（不再打到下游）。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "NACOS_ENABLED=false",
                // 集成测试不依赖外部真实 Redis：关闭限流（RedisRateLimitCounter 条件组件不注册，RateLimitFilter 放行）
                "zpy.gateway.rate-limit.enabled=false"
        })
@Import(GatewayIntegrationTest.TestRoutes.class)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class GatewayIntegrationTest {

    private static final AtomicInteger OK_HITS = new AtomicInteger();
    private static final AtomicInteger BOOM_HITS = new AtomicInteger();
    private static final HttpServer DOWNSTREAM = startDownstream();

    @LocalServerPort
    private int port;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private ReactiveStringRedisTemplate redisTemplate;
    @Autowired
    private CircuitBreakerRegistry circuitBreakerRegistry;
    @Autowired
    private TimeLimiterRegistry timeLimiterRegistry;
    @Autowired
    private GatewayProperties gatewayProperties;
    @Autowired
    private HttpClientProperties httpClientProperties;
    @Autowired
    private RateLimitProperties rateLimitProperties;

    private static HttpServer startDownstream() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/api/test-downstream/ok", exchange -> {
                OK_HITS.incrementAndGet();
                byte[] body = "{\"code\":0,\"message\":\"ok\",\"data\":{\"up\":true},\"traceId\":\"stub\"}"
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            });
            server.createContext("/api/test-downstream/boom", exchange -> {
                BOOM_HITS.incrementAndGet();
                byte[] body = "{\"code\":60999,\"message\":\"boom\",\"data\":null,\"traceId\":\"stub\"}"
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(500, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            });
            server.start();
            return server;
        } catch (IOException ex) {
            throw new IllegalStateException("无法启动桩下游服务", ex);
        }
    }

    @DynamicPropertySource
    static void registerDownstreamUrl(DynamicPropertyRegistry registry) {
        registry.add("test.downstream.url", () -> "http://127.0.0.1:" + DOWNSTREAM.getAddress().getPort());
    }

    @AfterAll
    static void stopDownstream() {
        DOWNSTREAM.stop(0);
    }

    private WebTestClient client() {
        return WebTestClient.bindToServer()
                .baseUrl("http://127.0.0.1:" + port)
                .responseTimeout(Duration.ofSeconds(30))
                .build();
    }

    @Test
    @Order(1)
    void contextLoads_andConfigurationIsBound() {
        // 响应式 Redis 模板（Lettuce 懒连接，不要求 Redis 已启动）
        assertThat(redisTemplate).isNotNull();
        // 集成测试显式关闭限流，避免访问外部 Redis
        assertThat(rateLimitProperties.isEnabled()).isFalse();

        // httpclient 超时（契约 §9）
        assertThat(httpClientProperties.getConnectTimeout()).isEqualTo(3000);
        assertThat(httpClientProperties.getResponseTimeout()).isEqualTo(Duration.ofSeconds(90));

        // 熔断器按路由独立命名：不再使用全局 default-filters 共用 zpyBackend（避免某一下游故障拖垮全部服务）
        assertThat(gatewayProperties.getDefaultFilters()).isEmpty();
        assertThat(gatewayProperties.getRoutes()).isNotEmpty();
        for (RouteDefinition route : gatewayProperties.getRoutes()) {
            List<FilterDefinition> breakers = route.getFilters().stream()
                    .filter(f -> "CircuitBreaker".equals(f.getName())).toList();
            assertThat(breakers).as("route %s must have a CircuitBreaker filter", route.getId()).hasSize(1);
            FilterDefinition circuitBreaker = breakers.get(0);
            assertThat(circuitBreaker.getArgs())
                    .as("route %s breaker name", route.getId())
                    .containsEntry("name", route.getId())
                    .containsEntry("fallbackUri", "forward:/fallback/service-unavailable");
            assertThat(circuitBreaker.getArgs().get("statusCodes")).contains("500");
        }

        // resilience4j.circuitbreaker.configs.default 绑定为注册表默认配置（zpyBackend 未单独命名 → 使用默认配置）
        CircuitBreakerConfig cbConfig = circuitBreakerRegistry.getDefaultConfig();
        assertThat(cbConfig.getSlidingWindowSize()).isEqualTo(20);
        assertThat(cbConfig.getMinimumNumberOfCalls()).isEqualTo(10);
        assertThat(cbConfig.getFailureRateThreshold()).isEqualTo(50f);
        // waitDurationInOpenState=10s（resilience4j 2.2 以 IntervalFunction 暴露，apply(1) 返回毫秒）
        assertThat(cbConfig.getWaitIntervalFunctionInOpenState().apply(1)).isEqualTo(10_000L);
        assertThat(cbConfig.getPermittedNumberOfCallsInHalfOpenState()).isEqualTo(5);
        assertThat(cbConfig.isAutomaticTransitionFromOpenToHalfOpenEnabled()).isTrue();

        // resilience4j.timelimiter.configs.default.timeoutDuration=90s（Gateway CircuitBreaker 默认仅 1s）
        assertThat(timeLimiterRegistry.getDefaultConfig().getTimeoutDuration()).isEqualTo(Duration.ofSeconds(90));
    }

    @Test
    @Order(2)
    void fallbackEndpoint_returns503WithoutAuth() throws Exception {
        EntityExchangeResult<byte[]> result = client().get().uri("/fallback/service-unavailable")
                .header("X-Trace-Id", "trace-int-001")
                .exchange()
                .expectStatus().isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
                .expectBody().returnResult();

        JsonNode json = objectMapper.readTree(result.getResponseBody());
        assertThat(json.get("code").asInt()).isEqualTo(60003);
        assertThat(json.get("message").asText()).isEqualTo("服务暂不可用，请稍后重试");
        assertThat(json.get("data").isNull()).isTrue();
        assertThat(json.get("traceId").asText()).isEqualTo("trace-int-001");
    }

    @Test
    @Order(3)
    void healthyDownstream_passesThroughCircuitBreaker() throws Exception {
        Integer before = OK_HITS.get();
        EntityExchangeResult<byte[]> result = client().get().uri("/api/test-downstream/ok")
                .exchange()
                .expectStatus().isOk()
                .expectBody().returnResult();

        assertThat(OK_HITS.get()).isEqualTo(before + 1);
        JsonNode json = objectMapper.readTree(result.getResponseBody());
        assertThat(json.get("code").asInt()).isEqualTo(0);
        assertThat(json.get("data").get("up").asBoolean()).isTrue();
    }

    @Test
    @Order(4)
    void downstream500_triggersFallback_thenCircuitBreakerOpensAndShortCircuits() throws Exception {
        int attempts = 15;
        for (int i = 1; i <= attempts; i++) {
            EntityExchangeResult<byte[]> result = client().get().uri("/api/test-downstream/boom")
                    .header("X-Trace-Id", "trace-boom-" + i)
                    .exchange()
                    .expectStatus().isEqualTo(HttpStatus.SERVICE_UNAVAILABLE)
                    .expectBody().returnResult();

            JsonNode json = objectMapper.readTree(result.getResponseBody());
            assertThat(json.get("code").asInt()).as("attempt %d", i).isEqualTo(60003);
            assertThat(json.get("message").asText()).as("attempt %d", i).isEqualTo("服务暂不可用，请稍后重试");
            assertThat(json.get("data").isNull()).as("attempt %d", i).isTrue();
            assertThat(json.get("traceId").asText()).as("attempt %d", i).isEqualTo("trace-boom-" + i);
        }

        // 连续 500（＞ minimumNumberOfCalls=10、失败率 100% ≥ 50%）后熔断器打开：
        // 后续请求不再打到下游桩，直接由 fallback 返回 503/60003
        assertThat(BOOM_HITS.get()).isLessThan(attempts);
        assertThat(BOOM_HITS.get()).isLessThanOrEqualTo(10);
        CircuitBreaker breaker = circuitBreakerRegistry.circuitBreaker("zpyBackend");
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);
    }

    /** 测试专用路由：指向本地桩下游（/api/test-downstream/ok → 200，/api/test-downstream/boom → 500），挂载与生产一致的 CircuitBreaker 过滤器配置。 */
    @TestConfiguration
    static class TestRoutes {

        @Bean
        RouteLocator testDownstreamRoutes(RouteLocatorBuilder builder,
                                          @Value("${test.downstream.url}") String downstreamUrl) {
            return builder.routes()
                    .route("test-downstream-ok", r -> r.path("/api/test-downstream/ok")
                            .filters(f -> f.circuitBreaker(c -> c.setName("zpyBackend")
                                    .setFallbackUri("forward:/fallback/service-unavailable")
                                    .addStatusCode("500")))
                            .uri(downstreamUrl))
                    .route("test-downstream-boom", r -> r.path("/api/test-downstream/boom")
                            .filters(f -> f.circuitBreaker(c -> c.setName("zpyBackend")
                                    .setFallbackUri("forward:/fallback/service-unavailable")
                                    .addStatusCode("500")))
                            .uri(downstreamUrl))
                    .build();
        }
    }
}
