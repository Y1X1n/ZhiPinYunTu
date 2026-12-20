package com.zhipinyuntu.job.dto;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.OffsetDateTime;

/**
 * 管理端职位审核队列列表项（GET /api/job/admin/reviews，ADM-CRC-01，M1_CONTRACTS §4）。
 *
 * @param submittedAt 提交审核时间（取 jobs.updated_at）
 * @param riskLevel   最新审核记录风险等级（无记录时 null）
 * @param hitItems    最新审核记录命中项
 */
public record ReviewQueueItem(
        long jobId,
        String title,
        String companyName,
        String city,
        String category,
        Integer salaryMin,
        Integer salaryMax,
        OffsetDateTime submittedAt,
        String riskLevel,
        JsonNode hitItems) {
}
