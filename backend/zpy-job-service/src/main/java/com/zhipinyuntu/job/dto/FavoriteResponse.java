package com.zhipinyuntu.job.dto;

/**
 * 收藏 / 取消收藏职位响应（POST / DELETE /api/job/jobs/{jobId}/favorite，M4_CONTRACTS §1，JS-JOB-07）。
 *
 * @param jobId     职位 id
 * @param favorited 收藏后为 true，取消收藏后为 false
 */
public record FavoriteResponse(long jobId, boolean favorited) {
}
