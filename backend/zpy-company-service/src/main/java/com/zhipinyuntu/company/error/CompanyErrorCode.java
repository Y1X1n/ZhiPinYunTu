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
