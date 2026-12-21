package com.zhipinyuntu.user.error;

import com.zhipinyuntu.common.error.ErrorCode;

/**
 * 用户服务错误码（与 docs/error-codes.md 对齐，M3_CONTRACTS §0.1 / M7_CONTRACTS §4）。
 *
 * <p>通用错误码（10002 / 20003 / 20004 / 20005 / 20006 等）复用 {@code CommonErrorCode}。</p>
 *
 * @author zhipinyuntu
 */
public enum UserErrorCode implements ErrorCode {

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
    CONFIG_NOT_FOUND(21007, "配置记录不存在");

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
