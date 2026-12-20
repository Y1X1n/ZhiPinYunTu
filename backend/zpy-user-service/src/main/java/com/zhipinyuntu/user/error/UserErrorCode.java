package com.zhipinyuntu.user.error;

import com.zhipinyuntu.common.error.ErrorCode;

/**
 * 用户服务错误码（与 docs/error-codes.md 对齐，M3_CONTRACTS §0.1）。
 *
 * <p>通用错误码（10002 / 20003 / 20004 / 20005 / 20006 等）复用 {@code CommonErrorCode}。</p>
 *
 * @author zhipinyuntu
 */
public enum UserErrorCode implements ErrorCode {

    /** 用户不存在。 */
    USER_NOT_FOUND(21001, "用户不存在");

    private final int code;
    private final String message;

    UserErrorCode(int code, String message) {
        this.code = code;
        this.message = message;
    }

    @Override
    public int code() {
        return code;
    }

    @Override
    public String message() {
        return message;
    }
}
