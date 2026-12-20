package com.zhipinyuntu.job.dto;

import com.fasterxml.jackson.databind.JsonNode;
import com.zhipinyuntu.job.domain.Job;

/**
 * 内部职位快照响应（GET /api/job/internal/jobs/{id}，@InternalApi，M1_CONTRACTS §4）。
 *
 * <p>不分状态返回完整职位快照；application-service 投递与中枢匹配评估使用。</p>
 */
public record JobSnapshotResponse(
        long id,
        Long hrUserId,
        long companyId,
        String companyName,
        String title,
        String description,
        JsonNode profile,
        String city,
        String category,
        String workType,
        Integer salaryMin,
        Integer salaryMax,
        boolean salaryNegotiable,
        String experience,
        String education,
        String status) {

    public static JobSnapshotResponse from(Job job) {
        return new JobSnapshotResponse(job.id(), job.hrUserId(), job.companyId(), job.companyName(), job.title(),
                job.description(), job.profile(), job.city(), job.category(), job.workType(), job.salaryMin(),
                job.salaryMax(), job.salaryNegotiable(), job.experience(), job.education(), job.status().name());
    }
}
