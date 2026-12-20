package com.zhipinyuntu.company.dto;

import java.util.List;

/**
 * 管理端审核详情（GET /api/company/admin/audits/{companyId}）：
 * {@code {company, qualFileUrls, audits}}。
 */
public record AuditDetailResponse(
        CompanyResponse company,
        List<QualFileUrl> qualFileUrls,
        List<AuditRecordResponse> audits) {
}
