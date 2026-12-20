package com.zhipinyuntu.fair.error;

import com.zhipinyuntu.common.error.ErrorCode;

/**
 * 招聘会服务错误码（与 docs/error-codes.md 对齐，M3_CONTRACTS §0.1 / §1）。
 *
 * <p>另复用 {@code CommonErrorCode}：30001 企业未认证、10002 参数格式错误、20003 无权限访问、
 * 60003 服务暂不可用；40012 请先完成企业入驻与认证为本服务复用登记码，定义于此。</p>
 *
 * @author zhipinyuntu
 */
public enum FairErrorCode implements ErrorCode {

    /** 招聘会不存在（含未发布的招聘会对外不可见）。 */
    FAIR_NOT_FOUND(42001, "招聘会不存在"),
    /** 当前招聘会状态不可执行该操作。 */
    FAIR_STATE_INVALID(42002, "当前招聘会状态不可执行该操作"),
    /** 请先报名参展并通过审核。 */
    FAIR_PARTICIPATION_REQUIRED(42003, "请先报名参展并通过审核"),
    /** 已报名该招聘会。 */
    FAIR_PARTICIPATION_EXISTS(42004, "已报名该招聘会"),
    /** 当前参展报名状态不可执行该操作。 */
    FAIR_PARTICIPATION_STATE_INVALID(42005, "当前参展报名状态不可执行该操作"),
    /** 该职位不存在或不属于本企业。 */
    FAIR_JOB_INVALID(42006, "该职位不存在或不属于本企业"),
    /** 仅可关联招聘中的职位。 */
    FAIR_JOB_NOT_PUBLISHED(42007, "仅可关联招聘中的职位"),
    /** 请先完成企业入驻与认证（HR 尚无企业资料；docs/error-codes.md 40012）。 */
    COMPANY_REQUIRED(40012, "请先完成企业入驻与认证");

    private final int code;
    private final String message;

    FairErrorCode(int code, String message) {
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
