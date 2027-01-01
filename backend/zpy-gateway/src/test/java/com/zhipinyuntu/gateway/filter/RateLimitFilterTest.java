package com.zhipinyuntu.gateway.filter;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.gateway.ratelimit.RateLimitCounter;
import com.zhipinyuntu.gateway.ratelimit.RateLimitProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * RateLimitFilter 单测（M8-5 NFR-04 / 契约 §9）：用内存计数器替代 Redis，覆盖
 * 未超限放行、超限 429/60002、traceId 透传、OPTIONS 放行、非 /api 放行、auth 路径使用 auth 限流、
 * 非 auth 路径使用 default 限流、不同 IP 独立计数、Redis 异常 fail-open、限流关闭放行。
 */
class RateLimitFilterTest {

    private static final String IP = "10.0.0.8";
    private static final InetSocketAddress REMOTE = new InetSocketAddress(IP, 51234);
    private static final String TRACE_HEADER = "X-Trace-Id";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final AtomicBoolean chainCalled = new AtomicBoolean(false);
    private final GatewayFilterChain chain = exchange -> {
        chainCalled.set(true);
        return Mono.empty();
    };

    private RateLimitProperties properties;
    private InMemoryCounter counter;
    private RateLimitFilter filter;

    @BeforeEach
    void setUp() {
        properties = new RateLimitProperties();
        properties.setDefaultLimit(3L);
        properties.setDefaultWindowSeconds(60L);
        properties.setAuthLimit(2L);
        properties.setAuthWindowSeconds(60L);
        counter = new InMemoryCounter();
        filter = new RateLimitFilter(properties, providerOf(counter), objectMapper);
    }

    private MockServerWebExchange exchange(MockServerHttpRequest.BaseBuilder<?> builder) {
        return MockServerWebExchange.from(builder.remoteAddress(REMOTE).build());
    }

    @Test
    void order_isBetweenJwtFilterAndRouting() {
        assertThat(filter.getOrder()).isEqualTo(-80);
        assertThat(filter.getOrder()).isGreaterThan(-100);
    }

    @Test
    void underLimit_passesThroughAndCountsDefaultRuleKey() {
        for (int i = 1; i <= 3; i++) {
            chainCalled.set(false);
            MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("/api/job/jobs"));
            filter.filter(exchange, chain).block();
            assertThat(chainCalled).as("request %d", i).isTrue();
            assertThat(exchange.getResponse().getStatusCode()).isNull();
        }
        assertThat(counter.counts).containsEntry("zpy:rl:default:" + IP, 3L);
        assertThat(counter.windows).containsEntry("zpy:rl:default:" + IP, 60L);
        assertThat(counter.keys).containsOnly("zpy:rl:default:" + IP);
    }

    @Test
    void exceedingLimit_returns429WithCode60002AndJsonBody() throws Exception {
        for (int i = 1; i <= 3; i++) {
            filter.filter(exchange(MockServerHttpRequest.get("/api/job/jobs")), chain).block();
        }
        chainCalled.set(false);
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("/api/job/jobs"));

        filter.filter(exchange, chain).block();

        assertThat(chainCalled).isFalse();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(exchange.getResponse().getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        JsonNode json = objectMapper.readTree(exchange.getResponse().getBodyAsString().block());
        assertThat(json.get("code").asInt()).isEqualTo(60002);
        assertThat(json.get("message").asText()).isEqualTo("请求过于频繁，请稍后再试");
        assertThat(json.get("data").isNull()).isTrue();
        assertThat(json.get("traceId").asText()).matches("[0-9a-f]{32}");
        assertThat(exchange.getResponse().getHeaders().getFirst(TRACE_HEADER))
                .isEqualTo(json.get("traceId").asText());
    }

    @Test
    void exceedingLimit_echoesIncomingTraceIdAndRejectsUnsafeOne() throws Exception {
        properties.setDefaultLimit(1L);

        // 已携带合法 X-Trace-Id：429 响应体与响应头透传该 traceId
        filter.filter(exchange(MockServerHttpRequest.get("/api/job/jobs").header(TRACE_HEADER, "trace-abc_123")), chain)
                .block();
        chainCalled.set(false);
        MockServerWebExchange withTrace = exchange(MockServerHttpRequest.get("/api/job/jobs")
                .header(TRACE_HEADER, "trace-abc_123"));
        filter.filter(withTrace, chain).block();
        assertThat(chainCalled).isFalse();
        assertThat(withTrace.getResponse().getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        JsonNode json = objectMapper.readTree(withTrace.getResponse().getBodyAsString().block());
        assertThat(json.get("code").asInt()).isEqualTo(60002);
        assertThat(json.get("traceId").asText()).isEqualTo("trace-abc_123");
        assertThat(withTrace.getResponse().getHeaders().getFirst(TRACE_HEADER)).isEqualTo("trace-abc_123");

        // 非法 X-Trace-Id（含空格/感叹号）：丢弃并生成新的安全 traceId
        MockServerWebExchange unsafeTrace = exchange(MockServerHttpRequest.get("/api/job/jobs")
                .header(TRACE_HEADER, "bad trace!"));
        filter.filter(unsafeTrace, chain).block();
        JsonNode unsafeJson = objectMapper.readTree(unsafeTrace.getResponse().getBodyAsString().block());
        assertThat(unsafeJson.get("traceId").asText()).matches("[0-9a-f]{32}");
        assertThat(unsafeJson.get("traceId").asText()).isNotEqualTo("bad trace!");
    }

    @Test
    void optionsPreflight_passesThroughWithoutCounting() {
        chainCalled.set(false);
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.options("/api/user/auth/login"));

        filter.filter(exchange, chain).block();

        assertThat(chainCalled).isTrue();
        assertThat(exchange.getResponse().getStatusCode()).isNull();
        assertThat(counter.keys).isEmpty();
    }

    @Test
    void nonApiPaths_passThroughWithoutCounting() {
        for (String path : new String[]{"/fallback/service-unavailable", "/actuator/health", "/"}) {
            chainCalled.set(false);
            MockServerWebExchange exchange = exchange(MockServerHttpRequest.get(path));
            filter.filter(exchange, chain).block();
            assertThat(chainCalled).as("path %s", path).isTrue();
        }
        assertThat(counter.keys).isEmpty();
    }

    @Test
    void authPaths_useAuthLimitAndAuthKey() {
        String[] authPaths = {
                "/api/user/auth/login",
                "/api/user/auth/register",
                "/api/user/auth/code",
                "/api/user/auth/password/reset"
        };
        for (String path : authPaths) {
            RateLimitProperties authProps = new RateLimitProperties();
            authProps.setAuthLimit(2L);
            authProps.setAuthWindowSeconds(60L);
            authProps.setDefaultLimit(100L);
            InMemoryCounter authCounter = new InMemoryCounter();
            RateLimitFilter authFilter = new RateLimitFilter(authProps, providerOf(authCounter), objectMapper);

            // authLimit=2：前两次放行
            for (int i = 1; i <= 2; i++) {
                chainCalled.set(false);
                MockServerWebExchange exchange = exchange(MockServerHttpRequest.post(path));
                authFilter.filter(exchange, chain).block();
                assertThat(chainCalled).as("%s request %d", path, i).isTrue();
            }
            // 第三次超限 → 429 / 60002，使用 auth 桶
            chainCalled.set(false);
            MockServerWebExchange limited = exchange(MockServerHttpRequest.post(path));
            authFilter.filter(limited, chain).block();
            assertThat(chainCalled).as("%s limited", path).isFalse();
            assertThat(limited.getResponse().getStatusCode()).as("%s limited", path)
                    .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
            assertThat(authCounter.counts).as("path %s", path).containsEntry("zpy:rl:auth:" + IP, 3L);
            assertThat(authCounter.keys).as("path %s", path).containsOnly("zpy:rl:auth:" + IP);
        }
    }

    @Test
    void nonAuthPathsUnderApi_useDefaultRuleEvenOnAuthPrefix() {
        properties.setDefaultLimit(1L);
        properties.setAuthLimit(100L);
        String[] defaultPaths = {
                "/api/user/me",
                "/api/user/auth/profile",          // 与 auth 路径前缀相近但不在白名单
                "/api/user/auth/password",          // password/reset 的父路径不在白名单
                "/api/company/companies/mine"
        };
        for (String path : defaultPaths) {
            properties.setDefaultLimit(1L);
            InMemoryCounter localCounter = new InMemoryCounter();
            RateLimitProperties localProps = new RateLimitProperties();
            localProps.setDefaultLimit(1L);
            localProps.setAuthLimit(100L);
            RateLimitFilter localFilter = new RateLimitFilter(localProps, providerOf(localCounter), objectMapper);

            chainCalled.set(false);
            localFilter.filter(exchange(MockServerHttpRequest.get(path)), chain).block();
            assertThat(chainCalled).as("%s first", path).isTrue();

            MockServerWebExchange second = exchange(MockServerHttpRequest.get(path));
            localFilter.filter(second, chain).block();
            assertThat(second.getResponse().getStatusCode()).as("%s second", path)
                    .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
            assertThat(localCounter.counts).as("path %s", path).containsEntry("zpy:rl:default:" + IP, 2L);
            assertThat(localCounter.keys).as("path %s", path).doesNotContain("zpy:rl:auth:" + IP);
        }
    }

    @Test
    void differentIps_haveIndependentBuckets() {
        properties.setDefaultLimit(1L);

        filter.filter(exchange(MockServerHttpRequest.get("/api/job/jobs")), chain).block();

        chainCalled.set(false);
        MockServerWebExchange sameIp = exchange(MockServerHttpRequest.get("/api/job/jobs"));
        filter.filter(sameIp, chain).block();
        assertThat(chainCalled).isFalse();
        assertThat(sameIp.getResponse().getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);

        chainCalled.set(false);
        MockServerWebExchange otherIp = MockServerWebExchange.from(MockServerHttpRequest.get("/api/job/jobs")
                .remoteAddress(new InetSocketAddress("10.0.0.9", 40000)).build());
        filter.filter(otherIp, chain).block();
        assertThat(chainCalled).isTrue();
        assertThat(counter.counts).containsEntry("zpy:rl:default:" + IP, 2L);
        assertThat(counter.counts).containsEntry("zpy:rl:default:10.0.0.9", 1L);
    }

    @Test
    void redisError_failOpenAndPassThrough() {
        counter.failure = new RuntimeException("redis down");

        chainCalled.set(false);
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("/api/job/jobs"));
        filter.filter(exchange, chain).block();

        assertThat(chainCalled).isTrue();
        assertThat(exchange.getResponse().getStatusCode()).isNull();
    }

    @Test
    void synchronousCounterException_failOpenAndPassThrough() {
        counter.throwSync = true;

        chainCalled.set(false);
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.post("/api/user/auth/login"));
        filter.filter(exchange, chain).block();

        assertThat(chainCalled).isTrue();
        assertThat(exchange.getResponse().getStatusCode()).isNull();
    }

    @Test
    void emptyCounterResult_failOpenAndPassThrough() {
        counter.empty = true;

        chainCalled.set(false);
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("/api/job/jobs"));
        filter.filter(exchange, chain).block();

        assertThat(chainCalled).isTrue();
        assertThat(exchange.getResponse().getStatusCode()).isNull();
    }

    @Test
    void disabled_passesThroughWithoutCounting() {
        properties.setEnabled(false);

        chainCalled.set(false);
        MockServerWebExchange exchange = exchange(MockServerHttpRequest.post("/api/user/auth/login"));
        filter.filter(exchange, chain).block();

        assertThat(chainCalled).isTrue();
        assertThat(exchange.getResponse().getStatusCode()).isNull();
        assertThat(counter.keys).isEmpty();
    }

    @Test
    void missingCounterBean_passesThrough() {
        RateLimitFilter noCounterFilter = new RateLimitFilter(properties, providerOf(null), objectMapper);
        chainCalled.set(false);

        noCounterFilter.filter(exchange(MockServerHttpRequest.get("/api/job/jobs")), chain).block();

        assertThat(chainCalled).isTrue();
    }

    private static ObjectProvider<RateLimitCounter> providerOf(RateLimitCounter counter) {
        return new ObjectProvider<>() {
            @Override
            public RateLimitCounter getObject() {
                if (counter == null) {
                    throw new IllegalStateException("no RateLimitCounter bean");
                }
                return counter;
            }

            @Override
            public RateLimitCounter getIfAvailable() {
                return counter;
            }
        };
    }

    /** 单测用内存计数器：模拟固定窗口累计（不自动过期），可切换为异步错误 / 同步抛出 / 空结果。 */
    @Test
    void behindTrustedProxy_usesXRealIpSoClientsAreNotCollapsedIntoOneBucket() {
        // 直连方 10.0.0.8 是内网反向代理；4 个不同真实客户端 IP 各 1 次请求，defaultLimit=3 时不能因坍缩成同一键而误限流
        String[] realIps = {"203.0.113.1", "203.0.113.2", "203.0.113.3", "203.0.113.4"};
        for (String realIp : realIps) {
            MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("/api/job/jobs").header("X-Real-IP", realIp));
            filter.filter(exchange, chain).block();
            assertThat(exchange.getResponse().getStatusCode()).as(realIp).isNotEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        }
    }

    @Test
    void directExternalClient_ignoresSpoofedXRealIpHeader() {
        // 外部客户端直连网关（公网 remoteAddress）：忽略其伪造的 X-Real-IP，仍按真实 remoteAddress 限流
        InetSocketAddress publicRemote = new InetSocketAddress("198.51.100.7", 40000);
        for (int i = 1; i <= 4; i++) {
            MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/job/jobs")
                    .remoteAddress(publicRemote).header("X-Real-IP", "203.0.113." + i).build());
            filter.filter(exchange, chain).block();
            if (i <= 3) {
                assertThat(exchange.getResponse().getStatusCode()).as("request " + i).isNotEqualTo(HttpStatus.TOO_MANY_REQUESTS);
            } else {
                assertThat(exchange.getResponse().getStatusCode()).as("request " + i).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
            }
        }
    }

    @Test
    void invalidXRealIpValueFallsBackToRemoteAddress() {
        assertThat(RateLimitFilter.isValidIpLiteral("203.0.113.9")).isTrue();
        assertThat(RateLimitFilter.isValidIpLiteral("2001:db8::1")).isTrue();
        assertThat(RateLimitFilter.isValidIpLiteral("evil.example.com")).isFalse();
        assertThat(RateLimitFilter.isValidIpLiteral("1.2.3")).isFalse();
        assertThat(RateLimitFilter.isValidIpLiteral("")).isFalse();
        // 非法头值被忽略 → 回退到代理 IP，与未携带头时行为一致（defaultLimit=3，第 4 次 429）
        for (int i = 1; i <= 4; i++) {
            MockServerWebExchange exchange = exchange(MockServerHttpRequest.get("/api/job/jobs").header("X-Real-IP", "not-an-ip"));
            filter.filter(exchange, chain).block();
            if (i == 4) {
                assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
            }
        }
    }

    private static final class InMemoryCounter implements RateLimitCounter {
        final Map<String, Long> counts = new ConcurrentHashMap<>();
        final Map<String, Long> windows = new ConcurrentHashMap<>();
        final List<String> keys = new CopyOnWriteArrayList<>();
        volatile RuntimeException failure;
        volatile boolean throwSync;
        volatile boolean empty;

        @Override
        public Mono<Long> increment(String key, long windowSeconds) {
            if (throwSync) {
                throw new IllegalStateException("redis unavailable (sync)");
            }
            if (failure != null) {
                return Mono.error(failure);
            }
            if (empty) {
                return Mono.empty();
            }
            keys.add(key);
            windows.put(key, windowSeconds);
            return Mono.just(counts.merge(key, 1L, Long::sum));
        }
    }
}
