package com.zhipinyuntu.gateway.filter;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.common.trace.TraceContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 内部接口外部边界拦截（GJ-SEC-05）：禁止外部经网关访问任何业务服务的内部回写接口及仅供 Java 后端调用的 AI 私有接口。
 *
 * <p>在 JWT 过滤器之前执行，无论请求是否携带 JWT 一律返回 HTTP 403 + code 20003；
 * Java 后端调用方直连内网端口并携带 {@code X-Internal-Token}，不经过网关。
 * 内部 Token 只作为第二道防线，不能依赖部署方是否更换了默认值。</p>
 *
 * <p>拦截规则（路径先做归一化，防 {@code /.}、{@code //}、{@code %2e} 等绕过）：</p>
 * <ul>
 *   <li>任意服务：{@code /api/<service>/internal/**}</li>
 *   <li>AI 私有接口：{@code /api/ai/coach/**}、{@code /api/ai/talent-kb/**}、{@code /api/ai/talent-insight/**}、
 *       {@code /api/ai/kg/build}、{@code /api/ai/matching/evaluate}、{@code /api/ai/interview/questions|score|report}</li>
 * </ul>
 * {@code /api/ai/kg/recall}、{@code /api/ai/matching/embed|embed/remove|recommend} 保持可达：前者是登录态公开接口，
 * 后者由 AI 服务自身校验 {@code X-Internal-Token}（回归用例断言其 403 FORBIDDEN 响应体）。
 */
@Component
public class InternalBoundaryFilter implements GlobalFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(InternalBoundaryFilter.class);

    /** 任意业务服务的内部接口：/api/<service>/internal 或其子路径 */
    static final Pattern INTERNAL_PATH = Pattern.compile("^/api/[^/]+/internal(/.*)?$");

    static final List<String> BLOCKED_PREFIXES = List.of(
            "/api/ai/coach",
            "/api/ai/talent-kb",
            "/api/ai/talent-insight"
    );

    static final List<String> BLOCKED_EXACT = List.of(
            "/api/ai/kg/build",
            "/api/ai/matching/evaluate",
            "/api/ai/interview/questions",
            "/api/ai/interview/score",
            "/api/ai/interview/report"
    );

    private final ObjectMapper objectMapper;

    public InternalBoundaryFilter(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String path = exchange.getRequest().getURI().getPath();
        if (path == null || HttpMethod.OPTIONS.equals(exchange.getRequest().getMethod())) {
            return chain.filter(exchange);
        }
        String normalized = normalize(path);
        if (isBlocked(normalized)) {
            log.warn("网关拦截外部访问内部接口: {} {}", exchange.getRequest().getMethod(), normalized);
            return forbidden(exchange);
        }
        return chain.filter(exchange);
    }

    static boolean isBlocked(String normalizedPath) {
        if (INTERNAL_PATH.matcher(normalizedPath).matches()) {
            return true;
        }
        for (String prefix : BLOCKED_PREFIXES) {
            if (normalizedPath.equals(prefix) || normalizedPath.startsWith(prefix + "/")) {
                return true;
            }
        }
        return BLOCKED_EXACT.contains(normalizedPath);
    }

    /** 折叠多余斜杠、剔除 "." 与 ".." 段，并去掉末尾斜杠，返回以 "/" 开头的规范路径。 */
    static String normalize(String path) {
        String[] segments = path.split("/");
        List<String> out = new ArrayList<>();
        for (String seg : segments) {
            if (seg.isEmpty() || ".".equals(seg)) {
                continue;
            }
            if ("..".equals(seg)) {
                if (!out.isEmpty()) {
                    out.remove(out.size() - 1);
                }
                continue;
            }
            out.add(seg);
        }
        String joined = "/" + String.join("/", out);
        return joined.length() > 1 && joined.endsWith("/") ? joined.substring(0, joined.length() - 1) : joined;
    }

    private Mono<Void> forbidden(ServerWebExchange exchange) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(HttpStatus.FORBIDDEN);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        Result<Void> body = Result.fail(CommonErrorCode.FORBIDDEN);
        byte[] bytes;
        try {
            bytes = objectMapper.writeValueAsBytes(body);
        } catch (JsonProcessingException ex) {
            bytes = ("{\"code\":20003,\"message\":\"无权限访问\",\"data\":null,\"traceId\":\""
                    + TraceContext.currentOrCreate() + "\"}").getBytes(StandardCharsets.UTF_8);
        }
        DataBuffer buffer = response.bufferFactory().wrap(bytes);
        return response.writeWith(Mono.just(buffer));
    }

    @Override
    public int getOrder() {
        return -200;
    }
}
