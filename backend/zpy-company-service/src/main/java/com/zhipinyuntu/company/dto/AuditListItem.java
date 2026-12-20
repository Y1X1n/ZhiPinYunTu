package com.zhipinyuntu.company.dto;

import java.time.OffsetDateTime;

/**
 * 管理端审核队列条目（GET /api/company/admin/audits）；M6 新增 {@code frozen}（企业是否已冻结）。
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
        String rejectReason,
        boolean frozen) {
}
