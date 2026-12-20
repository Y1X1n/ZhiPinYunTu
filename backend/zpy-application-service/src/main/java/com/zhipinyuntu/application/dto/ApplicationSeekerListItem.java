package com.zhipinyuntu.application.dto;

import java.time.OffsetDateTime;

/**
 * 本人投递列表项（M1_CONTRACTS §6 GET /api/application/applications/mine；不返回评分字段，D8）。
 *
 * @author zhipinyuntu
 */
public record ApplicationSeekerListItem(
        long id,
        long jobId,
        String jobTitle,
        String companyName,
        String status,
        String matchStatus,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {
}
