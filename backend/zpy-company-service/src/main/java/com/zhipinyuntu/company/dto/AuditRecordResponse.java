package com.zhipinyuntu.company.dto;

import com.zhipinyuntu.company.domain.CompanyAudit;

import java.time.OffsetDateTime;

/**
 * 审核记录条目（{@code {id,action,reason,auditorId,createdAt}}）。
 */
public record AuditRecordResponse(
        long id,
        String action,
        String reason,
        Long auditorId,
        OffsetDateTime createdAt) {

    public static AuditRecordResponse from(CompanyAudit audit) {
        return new AuditRecordResponse(audit.id(), audit.action(), audit.reason(),
                audit.auditorId(), audit.createdAt());
    }
}
