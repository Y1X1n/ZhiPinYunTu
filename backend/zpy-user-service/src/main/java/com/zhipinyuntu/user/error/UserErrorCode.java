package com.zhipinyuntu.user.error;

import com.zhipinyuntu.common.error.ErrorCode;

/**
 * 用户服务错误码（与 docs/error-codes.md 对齐，M3_CONTRACTS §0.1 / M7_CONTRACTS §4 / M8_CONTRACTS §0）。
 *
 * <p>通用错误码（10002 / 20003 / 20004 / 20005 / 20006 等）复用 {@code CommonErrorCode}。</p>
 *
 * @author zhipinyuntu
 */
public enum UserErrorCode implements ErrorCode {

    /** 账号不存在，请检查手机号或邮箱（M8 发码 / 找回密码）。 */
    ACCOUNT_NOT_FOUND(20008, "账号不存在，请检查手机号或邮箱"),
    /** 验证码错误或已过期（M8）。 */
    VERIFICATION_CODE_INVALID(20009, "验证码错误或已过期"),
    /** 验证码发送过于频繁，请稍后再试（M8 发码冷却 60s）。 */
    CODE_SEND_TOO_FREQUENT(20010, "验证码发送过于频繁，请稍后再试"),
    /** 用户不存在。 */
    USER_NOT_FOUND(21001, "用户不存在"),
    /** 管理员角色不存在（M7 ADM-USR-03）。 */
    ADMIN_ROLE_NOT_FOUND(21002, "管理员角色不存在"),
    /** 角色编码已存在（M7 ADM-USR-03）。 */
    ADMIN_ROLE_CODE_EXISTS(21003, "角色编码已存在"),
    /** 内置管理员角色不可修改或删除（M7 ADM-USR-03）。 */
    ADMIN_ROLE_BUILTIN(21004, "内置管理员角色不可修改或删除"),
    /** 该角色下仍有管理员账号，不可删除（M7 ADM-USR-03）。 */
    ADMIN_ROLE_IN_USE(21005, "该角色下仍有管理员账号，不可删除"),
    /** 该管理员账号受保护，不可执行此操作（M7 ADM-USR-02）。 */
    ADMIN_ACCOUNT_PROTECTED(21006, "该管理员账号受保护，不可执行此操作"),
    /** 配置记录不存在（M7 ADM-SYS：字典项 / 公告 / 敏感词）。 */
    CONFIG_NOT_FOUND(21007, "配置记录不存在"),
    /** 邮件服务未配置，请联系管理员（M8）。 */
    MAIL_NOT_CONFIGURED(21008, "邮件服务未配置，请联系管理员"),
    /** 短信服务未配置，请联系管理员（M8）。 */
    SMS_NOT_CONFIGURED(21009, "短信服务未配置，请联系管理员"),
    /** 邮箱已被使用（M8 绑定 / 修改邮箱）。 */
    EMAIL_ALREADY_USED(21010, "邮箱已被使用"),
    /** 验证码发送失败，请稍后重试（M8 上游通道发送失败）。 */
    CODE_SEND_FAILED(21011, "验证码发送失败，请稍后重试"),
    /** 文件上传失败（M8 头像上传；与公司/简历服务共用 60004）。 */
    FILE_UPLOAD_FAILED(60004, "文件上传失败"),
    /** 文件大小超出限制（M8 头像上传；与公司/简历服务共用 60005）。 */
    FILE_TOO_LARGE(60005, "文件大小超出限制");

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
