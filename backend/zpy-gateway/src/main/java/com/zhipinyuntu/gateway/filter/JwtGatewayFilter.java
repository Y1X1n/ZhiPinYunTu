package com.zhipinyuntu.gateway.filter;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.auth.JwtService;
import com.zhipinyuntu.common.error.BizException;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.common.trace.TraceContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 网关统一 JWT 校验过滤器（WebFlux {@link GlobalFilter}，ACC-02 / DEV_STANDARDS §4.6）。
 *
 * <ul>
 *   <li>仅作用于 {@code /api/**}；放行 {@code /api/*}{@code /health}、{@code /api/user/auth/register}、
 *       {@code /api/user/auth/login}（以及 CORS 预检 OPTIONS）；非 /api 路径（如 /actuator/**）直接放行；</li>
 *   <li>要求请求头 {@code Authorization: Bearer <token>} 且用 {@code zpy.jwt.secret} 验签通过；</li>
 *   <li>不通过直接返回 HTTP 401 + {@code Result} JSON（code 20001，含 traceId）；通过则透传，不改写业务头。</li>
 * </ul>
 *
 * @author zhipinyuntu
 */
@Component
public class JwtGatewayFilter implements GlobalFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(JwtGatewayFilter.class);
    private static final String BEARER_PREFIX = "Bearer ";
    private static final Set<String> PUBLIC_PATHS = Set.of("/api/user/auth/register", "/api/user/auth/login");
    private static final Pattern HEALTH_PATH = Pattern.compile("^/api/[^/]+/health$");
    private static final Pattern SAFE_TRACE_ID = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");

    private final JwtService jwtService;
    private final ObjectMapper objectMapper;

    public JwtGatewayFilter(JwtService jwtService, ObjectMapper objectMapper) {
        this.jwtService = jwtService;
        this.objectMapper = objectMapper;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        String path = request.getURI().getPath();
        if (!requiresAuth(path) || HttpMethod.OPTIONS.equals(request.getMethod())) {
            return chain.filter(exchange);
        }
        String header = request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
        if (header == null || header.length() <= BEARER_PREFIX.length()
                || !header.regionMatches(true, 0, BEARER_PREFIX, 0, BEARER_PREFIX.length())) {
            log.debug("网关拒绝未携带 Bearer Token 的请求: {} {}", request.getMethod(), path);
            return unauthorized(exchange);
        }
        try {
            jwtService.parse(header.substring(BEARER_PREFIX.length()).trim());
            return chain.filter(exchange);
        } catch (BizException ex) {
            log.debug("网关拒绝无效 Token 的请求: {} {} code={}", request.getMethod(), path, ex.getCode());
            return unauthorized(exchange);
        }
    }

    private boolean requiresAuth(String path) {
        if (path == null || !path.startsWith("/api/")) {
            return false;
        }
        if (PUBLIC_PATHS.contains(path) || HEALTH_PATH.matcher(path).matches()) {
            return false;
        }
        return true;
    }

    private Mono<Void> unauthorized(ServerWebExchange exchange) {
        ServerHttpResponse response = exchange.getResponse();
        String traceId = resolveTraceId(exchange.getRequest().getHeaders().getFirst(TraceContext.TRACE_ID_HEADER));
        Result<Void> body = new Result<>(CommonErrorCode.UNAUTHENTICATED.code(),
                CommonErrorCode.UNAUTHENTICATED.message(), null, traceId);
        byte[] bytes;
        try {
            bytes = objectMapper.writeValueAsBytes(body);
        } catch (JsonProcessingException ex) {
            // 理论上不会发生：Result 为简单 record；兜底手写 JSON（traceId 已校验为安全字符）
            bytes = ("{\"code\":20001,\"message\":\"" + CommonErrorCode.UNAUTHENTICATED.message()
                    + "\",\"data\":null,\"traceId\":\"" + traceId + "\"}").getBytes(StandardCharsets.UTF_8);
        }
        response.setStatusCode(HttpStatus.UNAUTHORIZED);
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
        // 在路由转发（NettyRoutingFilter，Integer.MAX_VALUE）之前执行
        return -100;
    }
}
