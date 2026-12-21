package com.zhipinyuntu.job.error;

import com.zhipinyuntu.common.error.ErrorCode;

/**
 * 职位服务错误码（与 docs/error-codes.md 对齐，M1_CONTRACTS §4）。
 *
 * @author zhipinyuntu
 */
public enum JobErrorCode implements ErrorCode {

    /** 企业已被冻结，暂不可发布职位（M6_CONTRACTS §0）。 */
    COMPANY_FROZEN(30013, "企业已被冻结，暂不可发布职位"),
    /** 职位不存在。 */
    JOB_NOT_FOUND(40010, "职位不存在"),
    /** 当前职位状态不可执行该操作。 */
    JOB_STATE_INVALID(40011, "当前职位状态不可执行该操作"),
    /** 请先完成企业入驻与认证（HR 尚无企业资料）。 */
    JOB_COMPANY_REQUIRED(40012, "请先完成企业入驻与认证"),
    /** 智能生成失败，请稍后重试（AI-JOB-01 调用失败 / 返回结构不完整）。 */
    AI_GENERATE_FAILED(40013, "智能生成失败，请稍后重试"),
    /** 审核任务不存在（职位无对应的风控审核记录）。 */
    JOB_REVIEW_NOT_FOUND(40014, "审核任务不存在"),
    /** 职位内容包含高风险敏感词，请修改后重试（M7_CONTRACTS §3.1，blockOnHigh）。 */
    JOB_SENSITIVE_BLOCKED(40015, "职位内容包含高风险敏感词，请修改后重试"),
    /** 分发渠道不存在（M8_CONTRACTS §0 / §5.2）。 */
    CHANNEL_NOT_FOUND(40016, "分发渠道不存在"),
    /** 举报记录不存在（M3）。 */
    REPORT_NOT_FOUND(40060, "举报记录不存在"),
    /** 该举报已处理（M3）。 */
    REPORT_STATE_INVALID(40061, "该举报已处理");

    private final int code;
    private final String message;

    JobErrorCode(int code, String message) {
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
