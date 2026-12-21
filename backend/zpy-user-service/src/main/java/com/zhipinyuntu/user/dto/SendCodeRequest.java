package com.zhipinyuntu.user.dto;

/**
 * 发送验证码请求（M8 ACC-02 / ACC-06）：scene 为 REGISTER 或 RESET_PASSWORD；account 为手机号或邮箱。
 *
 * @author zhipinyuntu
 */
public record SendCodeRequest(String scene, String account) {
}
