package com.zhipinyuntu.company.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 驳回企业认证请求体：{@code {reason}}（必填）。
 */
public record RejectRequest(
        @NotBlank(message = "驳回原因不能为空")
        String reason) {
}
