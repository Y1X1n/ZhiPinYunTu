package com.zhipinyuntu.fair.dto;

import jakarta.validation.constraints.NotNull;

/**
 * 关联职位请求（POST /api/fair/fairs/{fairId}/jobs，M3_CONTRACTS §1）：body {@code {jobId*}}。
 *
 * @param jobId 职位 id（必填）
 * @author zhipinyuntu
 */
public record LinkJobRequest(
        @NotNull(message = "职位ID不能为空")
        Long jobId) {
}
