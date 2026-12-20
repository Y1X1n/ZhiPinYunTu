package com.zhipinyuntu.company.domain;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * 企业聚合（对应 {@code company_svc.companies}，第一版 1 企业 1 主 HR，D10）。
 *
 * @author zhipinyuntu
 */
public record Company(
        long id,
        long ownerUserId,
        String name,
        String creditCode,
        String industry,
        String scale,
        String city,
        String address,
        String description,
        String logoUrl,
        List<QualFile> qualFiles,
        CertStatus certStatus,
        String rejectReason,
        OffsetDateTime submittedAt,
        OffsetDateTime reviewedAt,
        Long reviewerId,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt,
        boolean frozen,
        OffsetDateTime frozenAt,
        String frozenReason) {
}
