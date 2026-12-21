package com.zhipinyuntu.user.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 账号注销请求（M8 个人中心）：需校验当前登录密码。
 *
 * @author zhipinyuntu
 */
public record DeactivateRequest(

        @NotBlank(message = "密码不能为空")
        String password
) {
}
