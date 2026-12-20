package com.zhipinyuntu.application.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;

/**
 * 职位快照（job-service 内部接口 {@code GET /api/job/internal/jobs/{id}} 返回的 data；M1_CONTRACTS §4）。
 *
 * @author zhipinyuntu
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record JobSnapshot(
        Long id,
        Long hrUserId,
        Long companyId,
        String companyName,
        String title,
        String description,
        JsonNode profile,
        String city,
        String category,
        String workType,
        Integer salaryMin,
        Integer salaryMax,
        Boolean salaryNegotiable,
        String experience,
        String education,
        String status) {
}
