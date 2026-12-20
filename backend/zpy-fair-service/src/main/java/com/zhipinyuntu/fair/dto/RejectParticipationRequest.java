package com.zhipinyuntu.fair.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 驳回参展报名请求（POST /api/fair/admin/participations/{id}/reject，M3_CONTRACTS §1）：body {@code {reason*}}。
 *
 * @param reason 驳回原因（必填）
 * @author zhipinyuntu
 */
public record RejectParticipationRequest(
        @NotBlank(message = "驳回原因不能为空")
        String reason) {
}
