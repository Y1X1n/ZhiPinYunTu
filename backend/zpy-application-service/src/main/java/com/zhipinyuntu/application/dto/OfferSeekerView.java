package com.zhipinyuntu.application.dto;

import java.time.LocalDate;
import java.time.OffsetDateTime;

/**
 * Offer（求职者视角；M2_CONTRACTS §1.4：{@code {id, applicationId, jobTitle, companyName, position,
 * salaryDetail, onboardDate, workLocation, validUntil, remark, status, sentAt, respondedAt}}）。
 *
 * @author zhipinyuntu
 */
public record OfferSeekerView(
        long id,
        long applicationId,
        String jobTitle,
        String companyName,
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
