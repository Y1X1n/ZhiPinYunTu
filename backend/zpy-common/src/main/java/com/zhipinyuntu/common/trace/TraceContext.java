package com.zhipinyuntu.common.trace;

import org.slf4j.MDC;

import java.util.UUID;

/**
 * traceId 上下文（基于 SLF4J MDC 的轻量实现）。
 *
 * <p>Servlet 请求由 {@code TraceIdFilter} 从请求头 {@code X-Trace-Id} 读取（缺失则生成），
 * 写入 MDC 并回写响应头；{@link com.zhipinyuntu.common.result.Result} 的 traceId 字段、
 * 业务日志（logback pattern 中使用 {@code %X{traceId}}）共用同一值。</p>
 *
 * @author zhipinyuntu
 */
public final class TraceContext {

    /** 跨服务传递 traceId 的请求/响应头。 */
    public static final String TRACE_ID_HEADER = "X-Trace-Id";
    /** MDC 中 traceId 的键名。 */
    public static final String MDC_KEY = "traceId";

    private TraceContext() {
    }

    /**
     * 当前线程的 traceId，不存在时返回 {@code null}。
     */
    public static String current() {
        return MDC.get(MDC_KEY);
    }

    /**
     * 当前线程的 traceId，不存在时生成新的 32 位十六进制串（不写入 MDC）。
     */
    public static String currentOrCreate() {
        String traceId = current();
        return (traceId != null && !traceId.isBlank()) ? traceId : newTraceId();
    }

    public static String newTraceId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    public static void put(String traceId) {
        MDC.put(MDC_KEY, traceId);
    }

    public static void clear() {
        MDC.remove(MDC_KEY);
    }
}
