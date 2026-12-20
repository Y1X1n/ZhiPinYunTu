package com.zhipinyuntu.company.dto;

import com.zhipinyuntu.company.domain.Company;
import com.zhipinyuntu.company.domain.QualFile;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * 公司对象（前端 / 管理端共用，M1_CONTRACTS §2；M5_CONTRACTS §1.2 新增 {@code myRole}；
 * M6_CONTRACTS §3 新增冻结字段 {@code frozen / frozenReason / frozenAt}）。
 *
 * <p>{@code myRole} 仅在「我的公司」语义下返回：{@code OWNER}（主 HR / owner）或 {@code MEMBER}（企业成员）；
 * 公开主页、管理端审核等其它场景为 {@code null}（不破坏既有字段）。</p>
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
        OffsetDateTime updatedAt,
        String myRole,
        boolean frozen,
        String frozenReason,
        OffsetDateTime frozenAt) {

    public static CompanyResponse from(Company c) {
        return from(c, null);
    }

    public static CompanyResponse from(Company c, String myRole) {
        return new CompanyResponse(
                c.id(), c.ownerUserId(), c.name(), c.creditCode(), c.industry(), c.scale(),
                c.city(), c.address(), c.description(), c.logoUrl(),
                c.qualFiles() == null ? List.of() : c.qualFiles(),
                c.certStatus().name(), c.rejectReason(),
                c.submittedAt(), c.reviewedAt(), c.createdAt(), c.updatedAt(),
                myRole,
                c.frozen(), c.frozenReason(), c.frozenAt());
    }
}
