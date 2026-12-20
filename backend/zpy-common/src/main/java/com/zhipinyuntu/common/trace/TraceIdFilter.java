package com.zhipinyuntu.common.trace;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * traceId 过滤器：优先沿用请求头 {@code X-Trace-Id}，否则生成新值；
 * 写入 MDC 与响应头，请求结束后清理，避免线程复用串号。
 *
 * <p>仅允许字母/数字/中划线/下划线且长度不超过 64 的外部 traceId，防止日志注入。</p>
 *
 * @author zhipinyuntu
 */
public class TraceIdFilter extends OncePerRequestFilter {

    private static final int MAX_TRACE_ID_LENGTH = 64;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String traceId = resolveTraceId(request.getHeader(TraceContext.TRACE_ID_HEADER));
        TraceContext.put(traceId);
        response.setHeader(TraceContext.TRACE_ID_HEADER, traceId);
        try {
            filterChain.doFilter(request, response);
        } finally {
            TraceContext.clear();
        }
    }

    private String resolveTraceId(String headerValue) {
        if (headerValue == null) {
            return TraceContext.newTraceId();
        }
        String trimmed = headerValue.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_TRACE_ID_LENGTH || !isSafe(trimmed)) {
            return TraceContext.newTraceId();
        }
        return trimmed;
    }

    private boolean isSafe(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean allowed = (c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '-' || c == '_';
            if (!allowed) {
                return false;
            }
        }
        return true;
    }
}
