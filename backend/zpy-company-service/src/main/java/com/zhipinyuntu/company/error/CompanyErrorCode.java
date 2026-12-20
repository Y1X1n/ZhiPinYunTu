package com.zhipinyuntu.company.error;

import com.zhipinyuntu.common.error.ErrorCode;

/**
 * 企业服务错误码（与 docs/error-codes.md 对齐，M1_CONTRACTS §2）。
 *
 * @author zhipinyuntu
 */
public enum CompanyErrorCode implements ErrorCode {

    /** 企业资料不存在（含未认证通过的企业主页对外不可见）。 */
    COMPANY_NOT_FOUND(30003, "企业资料不存在"),
    /** 请完善企业资料与资质后再提交（缺 name/creditCode/city 或 qualFiles 为空）。 */
    COMPANY_INFO_INCOMPLETE(30004, "请完善企业资料与资质后再提交"),
    /** 当前认证状态不可执行该操作。 */
    COMPANY_AUDIT_STATE_INVALID(30005, "当前认证状态不可执行该操作"),
    /** 该用户已是企业成员（M5_CONTRACTS §0）。 */
    MEMBER_ALREADY_EXISTS(30010, "该用户已是企业成员"),
    /** 企业成员不存在（M5_CONTRACTS §0）。 */
    MEMBER_NOT_FOUND(30011, "企业成员不存在"),
    /** 仅招聘端 HR 账号可加入企业（M5_CONTRACTS §0）。 */
    MEMBER_USER_INVALID(30012, "仅招聘端 HR 账号可加入企业"),
    /** 企业已被冻结，暂不可发布职位（M6_CONTRACTS §0）。 */
    COMPANY_FROZEN(30013, "企业已被冻结，暂不可发布职位"),
    /** 用户不存在（复用 user-service 已登记码 21001；内部按手机号查询无结果 / 调用失败）。 */
    USER_NOT_FOUND(21001, "用户不存在"),
    /** 文件上传失败（对象存储异常）。 */
    FILE_UPLOAD_FAILED(60004, "文件上传失败"),
    /** 文件大小超出限制（> 10MB）。 */
    FILE_TOO_LARGE(60005, "文件大小超出限制");

    private final int code;
    private final String message;

    CompanyErrorCode(int code, String message) {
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
