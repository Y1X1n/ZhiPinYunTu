package com.zhipinyuntu.job.dto;

import com.zhipinyuntu.job.domain.Job;

import java.time.OffsetDateTime;

/**
 * 本 HR 职位列表项（GET /api/job/jobs/mine，M1_CONTRACTS §4：职位卡片 + 状态/驳回原因/浏览投递数）。
 */
public record JobManageCard(
        long id,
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
        String status,
        String rejectReason,
        int viewCount,
        int applyCount,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {

    public static JobManageCard from(Job job) {
        return new JobManageCard(job.id(), job.companyId(), job.companyName(), job.title(), job.category(),
                job.city(), job.workType(), job.salaryMin(), job.salaryMax(), job.salaryNegotiable(),
                job.experience(), job.education(), job.status().name(), job.rejectReason(), job.viewCount(),
                job.applyCount(), job.createdAt(), job.updatedAt());
    }
}
