package com.zhipinyuntu.job.dto;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.zhipinyuntu.job.domain.Job;
import com.zhipinyuntu.job.domain.JobReview;

import java.time.LocalDate;
import java.time.OffsetDateTime;

/**
 * 职位完整详情响应（HR 创建/更新/提交/暂停/恢复/下线/manage 与管理端职位详情共用，M1_CONTRACTS §4）。
 *
 * <p>字段为前端 hr-web JobDetail 与 admin-web AdminJobDetail 的超集；{@code review} 为最新审核记录（无则 null）。</p>
 */
public record JobDetailResponse(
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
        String status,
        String rejectReason,
        LocalDate deadline,
        int viewCount,
        int applyCount,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt,
        ReviewView review) {

    private static final JsonNode EMPTY_ARRAY = JsonNodeFactory.instance.arrayNode();

    public static JobDetailResponse from(Job job, JobReview latestReview) {
        return new JobDetailResponse(job.id(), job.hrUserId(), job.companyId(), job.companyName(), job.title(),
                job.category(), job.city(), job.workType(), job.salaryMin(), job.salaryMax(),
                job.salaryNegotiable(), job.experience(), job.education(), job.headcount(), job.description(),
                job.profile(), job.status().name(), job.rejectReason(), job.deadline(), job.viewCount(),
                job.applyCount(), job.createdAt(), job.updatedAt(), ReviewView.from(latestReview, EMPTY_ARRAY));
    }
}
