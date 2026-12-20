package com.zhipinyuntu.job.domain;

import java.time.OffsetDateTime;

/**
 * 职位举报记录（表 {@code job_svc.reports}，M3_CONTRACTS §3）。
 *
 * <p>{@code job_title} 为举报提交时的职位名称快照；{@code handled_by / handle_note / handled_at}
 * 在管理端处置（RESOLVE / DISMISS）时回填。</p>
 *
 * @author zhipinyuntu
 */
public record Report(
        long id,
        long jobId,
        String jobTitle,
        long reporterUserId,
        String reason,
        String detail,
        String status,
        Long handledBy,
        String handleNote,
        OffsetDateTime handledAt,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {
}
