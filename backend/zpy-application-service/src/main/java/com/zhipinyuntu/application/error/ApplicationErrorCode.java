package com.zhipinyuntu.application.error;

import com.zhipinyuntu.common.error.ErrorCode;

/**
 * 投递服务错误码（与 docs/error-codes.md 对齐；M1_CONTRACTS §6 定义 40030，
 * 40010（职位不存在）与 41001（简历不存在）为下游已登记错误码透传）。
 *
 * @author zhipinyuntu
 */
public enum ApplicationErrorCode implements ErrorCode {

    /** 投递记录不存在。 */
    APPLICATION_NOT_FOUND(40030, "投递记录不存在"),
    /** 职位不存在（job-service 内部接口 40010 透传）。 */
    JOB_NOT_FOUND(40010, "职位不存在"),
    /** 简历不存在（resume-service 41001 透传）。 */
    RESUME_NOT_FOUND(41001, "简历不存在");

    private final int code;
    private final String message;

    ApplicationErrorCode(int code, String message) {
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
