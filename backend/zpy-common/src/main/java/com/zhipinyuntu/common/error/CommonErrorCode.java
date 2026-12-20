package com.zhipinyuntu.common.error;

/**
 * 通用错误码常量，与 {@code docs/error-codes.md} 逐项对齐。
 *
 * <p>修改错误码或提示文案时必须同步更新 {@code docs/error-codes.md}（DEV_STANDARDS §4.2）。</p>
 *
 * @author zhipinyuntu
 */
public enum CommonErrorCode implements ErrorCode {

    /** 成功。 */
    SUCCESS(0, "ok"),

    // ---- 10xxx 通用 / 参数校验 / 请求错误 ----
    /** 必填参数缺失。 */
    PARAM_MISSING(10001, "必填参数缺失"),
    /** 参数格式错误。 */
    PARAM_INVALID(10002, "参数格式错误"),

    // ---- 20xxx 认证 / 鉴权 / 会话 ----
    /** 未登录或 Token 失效。 */
    UNAUTHENTICATED(20001, "未登录或 Token 失效"),
    /** 无权限访问。 */
    FORBIDDEN(20003, "无权限访问"),
    /** 手机号或密码错误。 */
    INVALID_CREDENTIALS(20004, "手机号或密码错误"),
    /** 账号已禁用。 */
    ACCOUNT_DISABLED(20005, "账号已禁用"),
    /** 手机号已注册。 */
    PHONE_ALREADY_REGISTERED(20006, "手机号已注册"),

    // ---- 30xxx 企业 / 入驻 / 审核 ----
    /** 企业未认证，不可发布职位（HR-JOB-03）。 */
    COMPANY_NOT_VERIFIED(30001, "企业未认证，不可发布职位"),
    /** 企业认证审核中，不可重复提交（HR-ENT-03）。 */
    COMPANY_AUDIT_PENDING(30002, "企业认证审核中，不可重复提交"),

    // ---- 40xxx 职位 / 投递 / 面试 / Offer / 状态机 ----
    /** 您已投递过该职位（JS-JOB-04）。 */
    APPLICATION_DUPLICATED(40001, "您已投递过该职位"),
    /** 职位已下线或已过期（JS-JOB-03/04）。 */
    JOB_OFFLINE(40002, "职位已下线或已过期"),
    /** 非法状态流转。 */
    INVALID_STATE_TRANSITION(40003, "非法状态流转"),
    /** 并发冲突，请重试。 */
    CONCURRENT_CONFLICT(40004, "并发冲突，请重试"),

    // ---- 50xxx AI 服务 / 外部模型 / 语音 ----
    /** 模型调用超时。 */
    AI_TIMEOUT(50001, "模型调用超时"),
    /** 语音识别失败，可改用文字作答（AI-VOC-01）。 */
    ASR_FAILED(50002, "语音识别失败，可改用文字作答"),
    /** 评分/报告生成中。 */
    AI_PROCESSING(50003, "评分/报告生成中"),
    /** 骨架占位（仅开发期返回 HTTP 501，对应 AI 服务 NOT_IMPLEMENTED）。 */
    NOT_IMPLEMENTED(50099, "功能尚未实现"),

    // ---- 60xxx 文件 / 存储 / 限流 / 系统 ----
    /** 文件类型不支持。 */
    FILE_TYPE_NOT_ALLOWED(60001, "文件类型不支持"),
    /** 请求过于频繁，请稍后再试。 */
    RATE_LIMITED(60002, "请求过于频繁，请稍后再试"),
    /** 服务暂不可用。 */
    SERVICE_UNAVAILABLE(60003, "服务暂不可用"),
    /** 系统繁忙，请稍后再试（未知异常兜底）。 */
    INTERNAL_ERROR(60999, "系统繁忙，请稍后再试");

    private final int code;
    private final String message;

    CommonErrorCode(int code, String message) {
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
