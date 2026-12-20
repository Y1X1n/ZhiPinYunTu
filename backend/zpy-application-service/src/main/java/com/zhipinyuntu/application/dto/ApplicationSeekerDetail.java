package com.zhipinyuntu.application.dto;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * 投递详情（求职者本人视角；M1_CONTRACTS §6 GET /api/application/applications/{id}；不含评分与理由，D8）。
 *
 * @author zhipinyuntu
 */
public record ApplicationSeekerDetail(
        long id,
        long jobId,
        String jobTitle,
        String companyName,
        String status,
        String matchStatus,
        JsonNode resumeSnapshot,
        List<ApplicationTimelineItem> timeline,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {
}
