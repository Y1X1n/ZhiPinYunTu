package com.zhipinyuntu.job.dto;

/**
 * 内部投递计数响应（POST /api/job/internal/jobs/{id}/apply-count，@InternalApi，M1_CONTRACTS §4）。
 *
 * @param id         职位 id
 * @param applyCount 自增后的投递数
 */
public record ApplyCountResponse(long id, int applyCount) {
}
