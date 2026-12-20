package com.zhipinyuntu.job.dto;

import com.zhipinyuntu.job.domain.Report;

import java.time.OffsetDateTime;

/**
 * 管理端举报记录视图（GET /api/job/admin/reports 与 POST /api/job/admin/reports/{id}/handle，M3_CONTRACTS §3）。
 *
 * @param jobTitle       举报时职位名称快照
 * @param reporterUserId 举报人 uid
 * @param handleNote     处理备注
 * @param handledAt      处理时间
 */
public record ReportView(
        long id,
        long jobId,
        String jobTitle,
        long reporterUserId,
        String reason,
        String detail,
        String status,
        OffsetDateTime createdAt,
        Long handledBy,
        String handleNote,
        OffsetDateTime handledAt) {

    public static ReportView from(Report report) {
        return new ReportView(report.id(), report.jobId(), report.jobTitle(), report.reporterUserId(),
                report.reason(), report.detail(), report.status(), report.createdAt(), report.handledBy(),
                report.handleNote(), report.handledAt());
    }
}
