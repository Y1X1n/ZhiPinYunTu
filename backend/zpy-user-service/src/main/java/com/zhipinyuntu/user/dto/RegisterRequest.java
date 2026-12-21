package com.zhipinyuntu.user.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * 注册请求（ACC-01）：手机号 + 密码 + 角色（仅 SEEKER / HR，禁止注册 ADMIN）；昵称可选。
 *
 * <p>M8：新增可选 {@code code}（REGISTER 场景短信验证码），仅当 {@code zpy.auth.register-require-code=true}
 * 时必填并校验。</p>
 *
 * @author zhipinyuntu
 */
public record RegisterRequest(

        @NotBlank(message = "手机号不能为空")
        @Pattern(regexp = "^1[3-9]\\d{9}$", message = "手机号格式不正确")
        String phone,

        @NotBlank(message = "密码不能为空")
        @Size(min = 8, max = 64, message = "密码长度需为 8-64 位")
        String password,

        @NotBlank(message = "角色不能为空")
        @Pattern(regexp = "SEEKER|HR", message = "角色仅支持 SEEKER 或 HR")
        String role,

        @Size(max = 64, message = "昵称不超过 64 个字符")
        String nickname,

        String code
) {
}
