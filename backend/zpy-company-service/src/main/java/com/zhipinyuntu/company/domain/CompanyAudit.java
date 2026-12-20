package com.zhipinyuntu.company.domain;

import java.time.OffsetDateTime;

/**
 * 企业认证审核记录（对应 {@code company_svc.company_audits}，只追加不可改）。
 *
 * @author zhipinyuntu
 */
public record CompanyAudit(
        long id,
        long companyId,
        String action,
        String reason,
        Long auditorId,
        OffsetDateTime createdAt) {
}
