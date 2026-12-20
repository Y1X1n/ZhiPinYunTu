package com.zhipinyuntu.common.error;

/**
 * 业务异常：携带已登记的错误码，由 {@link GlobalExceptionHandler} 统一转换为 {@code Result}。
 *
 * <p>约定：业务分支失败一律抛出本异常（禁止裸抛 Error / RuntimeException 变成 500）。</p>
 *
 * @author zhipinyuntu
 */
public class BizException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final int code;

    public BizException(ErrorCode errorCode) {
        this(errorCode.code(), errorCode.message());
    }

    public BizException(ErrorCode errorCode, String message) {
        this(errorCode.code(), message);
    }

    public BizException(int code, String message) {
        super(message);
        this.code = code;
    }

    public int getCode() {
        return code;
    }
}
