package com.zhipinyuntu.application.error;

import com.zhipinyuntu.common.error.ErrorCode;

/**
 * 投递服务错误码（与 docs/error-codes.md 对齐；M1_CONTRACTS §6 定义 40030，
 * M2_CONTRACTS §0.1 定义 40040–40050；40010（职位不存在）与 41001（简历不存在）为下游已登记错误码透传）。
 *
 * @author zhipinyuntu
 */
public enum ApplicationErrorCode implements ErrorCode {

    /** 投递记录不存在。 */
    APPLICATION_NOT_FOUND(40030, "投递记录不存在"),
    /** 职位不存在（job-service 内部接口 40010 透传）。 */
    JOB_NOT_FOUND(40010, "职位不存在"),
    /** 简历不存在（resume-service 41001 透传）。 */
    RESUME_NOT_FOUND(41001, "简历不存在"),

    // ---- M2 回程闭环（M2_CONTRACTS §0.1） ----
    /** 面试邀约不存在。 */
    INVITE_NOT_FOUND(40040, "面试邀约不存在"),
    /** 当前邀约状态不可执行该操作。 */
    INVITE_STATE_INVALID(40041, "当前邀约状态不可执行该操作"),
    /** 面试邀约已过期。 */
    INVITE_EXPIRED(40042, "面试邀约已过期"),
    /** 面试题目正在准备中，请稍后重试。 */
    INTERVIEW_NOT_READY(40043, "面试题目正在准备中，请稍后重试"),
    /** 面试不可作答（未开始/已完成/状态异常）。 */
    INTERVIEW_SESSION_STATE_INVALID(40044, "面试不可作答（未开始/已完成/状态异常）"),
    /** Offer 不存在。 */
    OFFER_NOT_FOUND(40045, "Offer 不存在"),
    /** 须完成 AI 面试并生成报告后方可发放 Offer（D9）。 */
    OFFER_REQUIRES_INTERVIEW(40046, "须完成 AI 面试并生成报告后方可发放 Offer"),
    /** 当前 Offer 状态不可执行该操作。 */
    OFFER_STATE_INVALID(40047, "当前 Offer 状态不可执行该操作"),
    /** Offer 已过期。 */
    OFFER_EXPIRED(40048, "Offer 已过期"),
    /** 会话不存在。 */
    CONVERSATION_NOT_FOUND(40049, "会话不存在"),
    /** 面试评估报告生成中，请稍后重试。 */
    REPORT_NOT_READY(40050, "面试评估报告生成中，请稍后重试"),
    /** 面试录音不存在（M8_CONTRACTS §0 / §7：录音回放 S3 缺失或读取失败）。 */
    RECORDING_NOT_FOUND(40051, "面试录音不存在"),

    /** 文件大小超出限制（面试录音 ≤5MB；与 company-service 60005 对齐）。 */
    FILE_TOO_LARGE(60005, "文件大小超出限制");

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
