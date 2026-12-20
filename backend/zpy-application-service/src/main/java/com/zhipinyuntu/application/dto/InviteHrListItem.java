package com.zhipinyuntu.application.dto;

import java.time.OffsetDateTime;

/**
 * 本企业邀约列表项（HR；M2_CONTRACTS §1.2 GET /api/application/interview-invites）。
 *
 * @author zhipinyuntu
 */
public record InviteHrListItem(
        long id,
        long applicationId,
        long jobId,
        String jobTitle,
        long seekerUserId,
        String seekerName,
        String status,
        OffsetDateTime confirmDeadline,
        OffsetDateTime answerDeadline,
        boolean questionsReady,
        boolean reportReady,
        OffsetDateTime createdAt) {
}
