package com.zhipinyuntu.application.dto;

import java.time.OffsetDateTime;

/**
 * HR 候选人列表项（M1_CONTRACTS §6 GET /api/application/applications）。
 *
 * @author zhipinyuntu
 */
public record ApplicationHrListItem(
        long id,
        long jobId,
        String jobTitle,
        long seekerUserId,
        String seekerName,
        String status,
        String matchStatus,
        Integer matchScore,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {
}
