package com.zhipinyuntu.user.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 更换手机号请求（M8 个人中心）：新手机号 + 当前登录密码校验。
 *
 * @author zhipinyuntu
 */
public record UpdatePhoneRequest(

        @NotBlank(message = "手机号不能为空")
        String newPhone,

        @NotBlank(message = "密码不能为空")
        String password
) {
}
