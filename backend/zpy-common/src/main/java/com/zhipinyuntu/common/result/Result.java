package com.zhipinyuntu.common.result;

import com.zhipinyuntu.common.error.ErrorCode;
import com.zhipinyuntu.common.trace.TraceContext;

/**
 * 后端统一响应体（DEV_STANDARDS §4.2）。
 *
 * <p>成功：{@code {"code":0,"message":"ok","data":{...},"traceId":"9f2a..."}}<br>
 * 失败：{@code {"code":40001,"message":"您已投递过该职位","data":null,"traceId":"9f2a..."}}</p>
 *
 * <p>traceId 取自请求头 {@code X-Trace-Id}（由 {@code TraceIdFilter} 写入 MDC），
 * 缺失时自动生成 32 位十六进制串。</p>
 *
 * @param <T> 业务数据类型
 * @author zhipinyuntu
 */
public record Result<T>(int code, String message, T data, String traceId) {

    /** 成功错误码，与 docs/error-codes.md 中 SUCCESS 一致。 */
    public static final int SUCCESS_CODE = 0;
    /** 成功默认提示文案。 */
    public static final String SUCCESS_MESSAGE = "ok";

    public static <T> Result<T> ok() {
        return ok(null);
    }

    public static <T> Result<T> ok(T data) {
        return new Result<>(SUCCESS_CODE, SUCCESS_MESSAGE, data, TraceContext.currentOrCreate());
    }

    public static <T> Result<T> fail(ErrorCode errorCode) {
        return fail(errorCode.code(), errorCode.message());
    }

    public static <T> Result<T> fail(ErrorCode errorCode, String message) {
        return fail(errorCode.code(), message);
    }

    public static <T> Result<T> fail(int code, String message) {
        return new Result<>(code, message, null, TraceContext.currentOrCreate());
    }
}
