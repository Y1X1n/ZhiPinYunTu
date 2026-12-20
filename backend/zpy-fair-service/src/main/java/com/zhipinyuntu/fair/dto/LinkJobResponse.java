package com.zhipinyuntu.fair.dto;

/**
 * 关联 / 解除职位返回（POST /api/fair/fairs/{fairId}/jobs、DELETE /api/fair/fairs/{fairId}/jobs/{jobId}，M3_CONTRACTS §1）。
 *
 * @param fairId 招聘会 id
 * @param jobId  职位 id
 * @author zhipinyuntu
 */
public record LinkJobResponse(long fairId, long jobId) {
}
