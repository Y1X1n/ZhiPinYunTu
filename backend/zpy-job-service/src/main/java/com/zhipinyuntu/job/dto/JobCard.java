package com.zhipinyuntu.job.dto;

import com.zhipinyuntu.job.domain.Job;

import java.time.OffsetDateTime;

/**
 * 公开职位卡片（搜索 / 推荐结果项，M1_CONTRACTS §4）。
 */
public record JobCard(
        long id,
        String title,
        long companyId,
        String companyName,
        String city,
        String category,
        String workType,
        Integer salaryMin,
        Integer salaryMax,
        boolean salaryNegotiable,
        String experience,
        String education,
        OffsetDateTime createdAt) {

    public static JobCard from(Job job) {
        return new JobCard(job.id(), job.title(), job.companyId(), job.companyName(), job.city(),
                job.category(), job.workType(), job.salaryMin(), job.salaryMax(), job.salaryNegotiable(),
                job.experience(), job.education(), job.createdAt());
    }
}
