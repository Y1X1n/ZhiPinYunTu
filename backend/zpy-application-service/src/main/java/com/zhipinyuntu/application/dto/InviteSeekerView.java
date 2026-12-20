package com.zhipinyuntu.application.dto;

import java.time.OffsetDateTime;

/**
 * 邀约（求职者视角；M2_CONTRACTS §1.2：不含 report / 评分，D8）。
 *
 * @author zhipinyuntu
 */
public record InviteSeekerView(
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
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {
}
