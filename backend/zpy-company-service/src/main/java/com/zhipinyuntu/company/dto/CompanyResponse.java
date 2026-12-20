package com.zhipinyuntu.company.dto;

import com.zhipinyuntu.company.domain.Company;
import com.zhipinyuntu.company.domain.QualFile;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * 公司对象（前端 / 管理端共用，M1_CONTRACTS §2）。
 */
public record CompanyResponse(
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
        String certStatus,
        String rejectReason,
        OffsetDateTime submittedAt,
        OffsetDateTime reviewedAt,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {

    public static CompanyResponse from(Company c) {
        return new CompanyResponse(
                c.id(), c.ownerUserId(), c.name(), c.creditCode(), c.industry(), c.scale(),
                c.city(), c.address(), c.description(), c.logoUrl(),
                c.qualFiles() == null ? List.of() : c.qualFiles(),
                c.certStatus().name(), c.rejectReason(),
                c.submittedAt(), c.reviewedAt(), c.createdAt(), c.updatedAt());
    }
}
