package com.zhipinyuntu.job.dto;

import jakarta.validation.constraints.NotBlank;

/**
 * 管理端审核驳回请求（POST /api/job/admin/reviews/{jobId}/reject，M1_CONTRACTS §4）。
 *
 * @param reason 驳回原因（必填）
 */
public record RejectRequest(
        @NotBlank(message = "驳回原因不能为空")
        String reason) {
}
