package com.zhipinyuntu.job.domain;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.LocalDate;
import java.time.OffsetDateTime;

/**
 * 职位聚合（表 {@code job_svc.jobs}，M1_CONTRACTS §4）。
 *
 * <p>{@code profile} 为岗位画像 JSONB（{@code {skills[], dimensions[{name,weight,requirement}], summary}}）。</p>
 *
 * @author zhipinyuntu
 */
public record Job(
        long id,
        Long hrUserId,
        long companyId,
        String companyName,
        String title,
        String category,
        String city,
        String workType,
        Integer salaryMin,
        Integer salaryMax,
        boolean salaryNegotiable,
        String experience,
        String education,
        Integer headcount,
        String description,
        JsonNode profile,
        JobStatus status,
        String rejectReason,
        LocalDate deadline,
        Long fairId,
        int viewCount,
        int applyCount,
        int version,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {
}
