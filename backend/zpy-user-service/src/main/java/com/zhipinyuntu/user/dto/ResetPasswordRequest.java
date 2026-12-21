package com.zhipinyuntu.user.dto;

/**
 * 找回密码重置请求（M8 ACC-06）：account 为手机号或邮箱；newPassword 8-64；code 为 RESET_PASSWORD 验证码。
 *
 * @author zhipinyuntu
 */
public record ResetPasswordRequest(String account, String code, String newPassword) {
}
