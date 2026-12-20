package com.zhipinyuntu.job.dto;

/**
 * 管理端违规下架请求（POST /api/job/admin/jobs/{jobId}/offline，M1_CONTRACTS §4）。
 *
 * @param reason 下架原因（选填）
 */
public record OfflineRequest(String reason) {
}
