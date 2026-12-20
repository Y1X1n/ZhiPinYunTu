package com.zhipinyuntu.job.dto;

/**
 * 提交举报响应（POST /api/job/jobs/{id}/report，M3_CONTRACTS §3）。
 *
 * <p>首次提交返回新建记录；同一用户对同一职位已有 PENDING 举报时幂等返回已有记录。</p>
 *
 * @param id     举报记录 id
 * @param jobId  被举报职位 id
 * @param status 举报状态（PENDING）
 */
public record ReportCreatedResponse(long id, long jobId, String status) {
}
