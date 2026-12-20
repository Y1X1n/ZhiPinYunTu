package com.zhipinyuntu.job.dto;

import com.fasterxml.jackson.databind.JsonNode;
import com.zhipinyuntu.job.domain.Job;

import java.time.OffsetDateTime;

/**
 * 公开职位详情响应（GET /api/job/jobs/{id}，仅 PUBLISHED 可见，M1_CONTRACTS §4）。
 *
 * <p>同时作为 Redis 详情缓存（key {@code zpy:job:detail:{id}}，TTL 120s）的 JSON 载体。</p>
 */
public record JobPublicDetailResponse(
        long id,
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
        long companyId,
        String companyName,
        String status,
        int viewCount,
        int applyCount,
        OffsetDateTime createdAt) {

    public static JobPublicDetailResponse from(Job job, int currentViewCount) {
        return new JobPublicDetailResponse(job.id(), job.title(), job.category(), job.city(), job.workType(),
                job.salaryMin(), job.salaryMax(), job.salaryNegotiable(), job.experience(), job.education(),
                job.headcount(), job.description(), job.profile(), job.companyId(), job.companyName(),
                job.status().name(), currentViewCount, job.applyCount(), job.createdAt());
    }

    /**
     * 返回更新浏览数后的副本（用于缓存命中时同步 DB 最新浏览数）。
     */
    public JobPublicDetailResponse withViewCount(int newViewCount) {
        return new JobPublicDetailResponse(id, title, category, city, workType, salaryMin, salaryMax,
                salaryNegotiable, experience, education, headcount, description, profile, companyId,
                companyName, status, newViewCount, applyCount, createdAt);
    }
}
