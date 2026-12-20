package com.zhipinyuntu.application.dto;

import java.time.LocalDate;
import java.time.OffsetDateTime;

/**
 * Offer（HR 本企业视角；M2_CONTRACTS §1.4 GET /api/application/offers/{id}：求职者视角字段 + {@code seekerName}）。
 *
 * @author zhipinyuntu
 */
public record OfferHrView(
        long id,
        long applicationId,
        String jobTitle,
        String companyName,
        long seekerUserId,
        String seekerName,
        String position,
        String salaryDetail,
        LocalDate onboardDate,
        String workLocation,
        OffsetDateTime validUntil,
        String remark,
        String status,
        OffsetDateTime sentAt,
        OffsetDateTime respondedAt) {
}
