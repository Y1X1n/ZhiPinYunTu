package com.zhipinyuntu.application.dto;

import java.time.OffsetDateTime;

/**
 * 本企业 Offer 列表项（HR；M2_CONTRACTS §1.4 GET /api/application/offers）：
 * {@code {id, applicationId, jobId, jobTitle, seekerName, position, status, validUntil, sentAt, respondedAt}}。
 *
 * @author zhipinyuntu
 */
public record OfferHrListItem(
        long id,
        long applicationId,
        long jobId,
        String jobTitle,
        String seekerName,
        String position,
        String status,
        OffsetDateTime validUntil,
        OffsetDateTime sentAt,
        OffsetDateTime respondedAt) {
}
