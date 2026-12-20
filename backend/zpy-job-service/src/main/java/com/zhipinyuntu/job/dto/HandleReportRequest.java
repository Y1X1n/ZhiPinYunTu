package com.zhipinyuntu.job.dto;

/**
 * 举报处置请求（POST /api/job/admin/reports/{id}/handle，M3_CONTRACTS §3）。
 *
 * @param action     RESOLVE（举报成立）/ DISMISS（忽略举报）
 * @param offlineJob 仅 RESOLVE 生效：true 且职位为 PUBLISHED/PAUSED 时同步下架职位
 * @param note       处理备注（选填）
 */
public record HandleReportRequest(String action, Boolean offlineJob, String note) {
}
