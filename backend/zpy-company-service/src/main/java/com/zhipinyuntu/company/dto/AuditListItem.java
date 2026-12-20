package com.zhipinyuntu.company.dto;

import java.time.OffsetDateTime;

/**
 * 管理端审核队列条目（GET /api/company/admin/audits）。
 */
public record AuditListItem(
        long id,
        String name,
        String creditCode,
        String industry,
        String scale,
        String city,
        String certStatus,
        OffsetDateTime submittedAt,
        String rejectReason) {
}
