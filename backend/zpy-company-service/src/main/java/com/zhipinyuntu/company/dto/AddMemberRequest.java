package com.zhipinyuntu.company.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/**
 * 邀请企业成员请求（POST /api/company/members，M5_CONTRACTS §1.2）：body {@code {phone*}}。
 *
 * @param phone 被邀请用户的 11 位手机号
 */
public record AddMemberRequest(

        @NotBlank(message = "手机号不能为空")
        @Pattern(regexp = "^1[3-9]\\d{9}$", message = "手机号格式不正确")
        String phone) {
}
