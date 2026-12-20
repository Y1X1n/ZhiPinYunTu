package com.zhipinyuntu.application.dto;

import java.time.OffsetDateTime;

/**
 * 本人邀约列表项（SEEKER；M2_CONTRACTS §1.2 GET /api/application/interview-invites/mine，不含 report / 评分，D8）。
 *
 * @author zhipinyuntu
 */
public record InviteSeekerListItem(
        long id,
        long applicationId,
        String jobTitle,
        String companyName,
        String status,
        String note,
        String focus,
        OffsetDateTime confirmDeadline,
        OffsetDateTime answerDeadline,
        boolean questionsReady,
        boolean reportReady,
        OffsetDateTime createdAt) {
}
