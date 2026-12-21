package com.zhipinyuntu.gateway.controller;

import com.zhipinyuntu.common.error.CommonErrorCode;
import com.zhipinyuntu.common.result.Result;
import com.zhipinyuntu.common.trace.TraceContext;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;

import java.util.regex.Pattern;

/**
 * 网关降级控制器（M8-5 NFR-04 / 契约 §9）：下游不可用、超时、返回 500 或熔断器打开时，
 * 由 {@code CircuitBreaker} 过滤器转发到 {@code forward:/fallback/service-unavailable}。
 *
 * <p>返回 HTTP 503 + 统一 {@code Result} JSON（code 60003，message「服务暂不可用，请稍后重试」，含 traceId）。
 * 该路径不在 {@code /api/**} 下，不受 JwtGatewayFilter / RateLimitFilter 影响。</p>
 *
 * @author zhipinyuntu
 */
@RestController
@RequestMapping("/fallback")
public class FallbackController {

    /** 降级提示文案（契约 §9 指定）。 */
    public static final String MESSAGE_SERVICE_UNAVAILABLE = "服务暂不可用，请稍后重试";

    private static final Pattern SAFE_TRACE_ID = Pattern.compile("^[A-Za-z0-9_-]{1,64}$");

    /**
     * 服务不可用降级响应：接受任意 HTTP 方法（{@code CircuitBreaker} 过滤器转发时保留原始方法）。
     */
    @RequestMapping("/service-unavailable")
    public ResponseEntity<Result<Void>> serviceUnavailable(ServerWebExchange exchange) {
        ServerHttpRequest request = exchange.getRequest();
        String traceId = resolveTraceId(request.getHeaders().getFirst(TraceContext.TRACE_ID_HEADER));
        Result<Void> body = new Result<>(CommonErrorCode.SERVICE_UNAVAILABLE.code(), MESSAGE_SERVICE_UNAVAILABLE,
                null, traceId);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .contentType(MediaType.APPLICATION_JSON)
                .header(TraceContext.TRACE_ID_HEADER, traceId)
                .body(body);
    }

    private String resolveTraceId(String headerValue) {
        if (headerValue != null && SAFE_TRACE_ID.matcher(headerValue).matches()) {
            return headerValue;
        }
        return TraceContext.newTraceId();
    }
}
