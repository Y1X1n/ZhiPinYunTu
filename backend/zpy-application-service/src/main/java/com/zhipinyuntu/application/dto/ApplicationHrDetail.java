package com.zhipinyuntu.application.dto;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * 投递详情（HR 本企业视角；M1_CONTRACTS §6 GET /api/application/applications/{id}：求职者视角字段
 * + {@code seekerUserId / matchScore / matchDimensions / matchReason}，另附 {@code seekerName}）。
 *
 * @author zhipinyuntu
 */
public record ApplicationHrDetail(
        long id,
        long jobId,
        String jobTitle,
        String companyName,
        long seekerUserId,
        String seekerName,
        String status,
        String matchStatus,
        JsonNode resumeSnapshot,
        List<ApplicationTimelineItem> timeline,
        Integer matchScore,
        JsonNode matchDimensions,
        String matchReason,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {
}
