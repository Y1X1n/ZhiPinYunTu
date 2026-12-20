package com.zhipinyuntu.job.dto;

/**
 * 提交职位举报请求（POST /api/job/jobs/{id}/report，M3_CONTRACTS §3）。
 *
 * <p>校验在服务层完成（去空白后 reason 1–100 字、detail ≤ 1000 字，否则 10002）。</p>
 *
 * @param reason 举报原因（必填，去空白后 1–100 字）
 * @param detail 补充说明（选填，≤ 1000 字）
 */
public record CreateReportRequest(String reason, String detail) {
}
