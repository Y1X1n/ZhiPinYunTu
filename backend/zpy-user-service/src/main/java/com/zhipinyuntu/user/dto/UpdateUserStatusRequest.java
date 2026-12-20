package com.zhipinyuntu.user.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/**
 * 管理端启用 / 禁用用户请求（M3_CONTRACTS §4 ADM-USR-01）：status 仅支持 ACTIVE / DISABLED。
 *
 * @author zhipinyuntu
 */
public record UpdateUserStatusRequest(

        @NotBlank(message = "状态不能为空")
        @Pattern(regexp = "ACTIVE|DISABLED", message = "状态仅支持 ACTIVE 或 DISABLED")
        String status
) {
}
