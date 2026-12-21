package com.zhipinyuntu.gateway.filter;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.common.trace.TraceContext;
import com.zhipinyuntu.gateway.ratelimit.RateLimitCounter;
import com.zhipinyuntu.gateway.ratelimit.RateLimitProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 网关限流过滤器（WebFlux {@link GlobalFilter}，M8-5 NFR-04 / 契约 §9）。
 *
 * <ul>
 *   <li>执行顺序 -80：在 {@link JwtGatewayFilter}（-100）之后、路由转发之前（无效 Token 不占用限流配额）；</li>
 *   <li>仅作用于 {@code /api/**}；非 /api 路径（/fallback/**、/actuator/**）与 CORS 预检 OPTIONS 直接放行；</li>
 *   <li>规则：认证敏感路径（{@code /api/user/auth/login}、{@code /api/user/auth/register}、
 *       {@code /api/user/auth/code}、{@code /api/user/auth/password/reset}）使用 {@code auth} 限额，
 *       其余使用 {@code default} 限额；固定窗口 key = {@code zpy:rl:{rule}:{ip}}（ip 取 remoteAddress）；</li>
 *   <li>超限：HTTP 429 + {@code Result} JSON（code 60002「请求过于频繁，请稍后再试」，含 traceId，透传或新生成
 *       {@code X-Trace-Id}）；</li>
 *   <li>Redis 异常 / 计数器缺失（配置关闭）时 fail-open：记 warn 日志并放行，不阻断业务请求。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@Component
public class RateLimitFilter implements GlobalFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(RateLimitFilter.class);

    /** 过滤器顺序：介于 JwtGatewayFilter（-100）与路由转发（Integer.MAX_VALUE）之间。 */
    public static final int ORDER = -80;

    /** 限流 key 前缀：{@code zpy:rl:{rule}:{ip}}。 */
    static final String KEY_PREFIX = "zpy:rl:";
    /** 普通规则名。 */
    static final String RULE_DEFAULT = "default";
    /** 认证敏感路径规则名。 */
    static final String RULE_AUTH = "auth";

    private static final String API_PREFIX = "/api/";
    private static final String UNKNOWN_IP = "unknown";
    private static final long FAIL_OPEN_COUNT = -1L;
    private static final Pattern SAFE_TRACE_ID = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");

    /** 认证敏感路径集合（使用 auth 限额）。 */
    private static final Set<String> AUTH_PATHS = Set.of(
            "/api/user/auth/login",
            "/api/user/auth/register",
            "/api/user/auth/code",
            "/api/user/auth/password/reset");

    private final RateLimitProperties properties;
    private final ObjectProvider<RateLimitCounter> counterProvider;
    private final ObjectMapper objectMapper;

    public RateLimitFilter(RateLimitProperties properties, ObjectProvider<RateLimitCounter> counterProvider,
                           ObjectMapper objectMapper) {
        this.properties = properties;
        this.counterProvider = counterProvider;
        this.objectMapper = objectMapper;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        String path = request.getURI().getPath();
        if (path == null || !path.startsWith(API_PREFIX) || HttpMethod.OPTIONS.equals(request.getMethod())) {
            return chain.filter(exchange);
        }
        if (!properties.isEnabled()) {
            return chain.filter(exchange);
        }
        RateLimitCounter counter = counterProvider.getIfAvailable();
        if (counter == null) {
            return chain.filter(exchange);
        }
        boolean authRule = AUTH_PATHS.contains(path);
        String rule = authRule ? RULE_AUTH : RULE_DEFAULT;
        long limit = authRule ? properties.getAuthLimit() : properties.getDefaultLimit();
        long windowSeconds = authRule ? properties.getAuthWindowSeconds() : properties.getDefaultWindowSeconds();
        String key = KEY_PREFIX + rule + ":" + resolveClientIp(request);

        // 仅对计数阶段做异常兜底（Mono.defer 同时捕获同步抛出与异步错误）；下游链路的异常不在此处吞掉
        return Mono.defer(() -> counter.increment(key, windowSeconds))
                .defaultIfEmpty(FAIL_OPEN_COUNT)
                .onErrorResume(ex -> {
                    log.warn("网关限流计数失败，放行请求（fail-open）: key={} error={}", key, ex.toString());
                    return Mono.just(FAIL_OPEN_COUNT);
                })
                .flatMap(count -> {
                    if (count != FAIL_OPEN_COUNT && count > limit) {
                        log.debug("网关限流触发: key={} count={} limit={}", key, count, limit);
                        return tooManyRequests(exchange);
                    }
                    return chain.filter(exchange);
                });
    }

    private String resolveClientIp(ServerHttpRequest request) {
        InetSocketAddress remote = request.getRemoteAddress();
        if (remote == null) {
            return UNKNOWN_IP;
        }
        return remote.getAddress() != null ? remote.getAddress().getHostAddress() : remote.getHostString();
    }

    private Mono<Void> tooManyRequests(ServerWebExchange exchange) {
        ServerHttpResponse response = exchange.getResponse();
        String traceId = resolveTraceId(exchange.getRequest().getHeaders().getFirst(TraceContext.TRACE_ID_HEADER));
        Result<Void> body = new Result<>(CommonErrorCode.RATE_LIMITED.code(), CommonErrorCode.RATE_LIMITED.message(),
                null, traceId);
        byte[] bytes;
        try {
            bytes = objectMapper.writeValueAsBytes(body);
        } catch (JsonProcessingException ex) {
            // 理论上不会发生：Result 为简单 record；兜底手写 JSON（traceId 已校验为安全字符）
            bytes = ("{\"code\":" + CommonErrorCode.RATE_LIMITED.code() + ",\"message\":\""
                    + CommonErrorCode.RATE_LIMITED.message() + "\",\"data\":null,\"traceId\":\"" + traceId + "\"}")
                    .getBytes(StandardCharsets.UTF_8);
        }
        response.setStatusCode(HttpStatus.TOO_MANY_REQUESTS);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        response.getHeaders().set(TraceContext.TRACE_ID_HEADER, traceId);
        DataBuffer buffer = response.bufferFactory().wrap(bytes);
        return response.writeWith(Mono.just(buffer));
    }

    private String resolveTraceId(String headerValue) {
        if (headerValue != null && SAFE_TRACE_ID.matcher(headerValue).matches()) {
            return headerValue;
        }
        return TraceContext.newTraceId();
    }

    @Override
    public int getOrder() {
        return ORDER;
    }
}
