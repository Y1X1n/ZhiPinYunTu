package com.zhipinyuntu.job.dto;

import com.fasterxml.jackson.databind.JsonNode;
import com.zhipinyuntu.job.domain.JobReview;

import java.time.OffsetDateTime;

/**
 * 最新风控审核记录视图（HR manage 详情 / 管理端职位详情内嵌，M1_CONTRACTS §4）。
 *
 * @param id         审核记录 id
 * @param riskLevel  风险等级（LOW / MEDIUM / HIGH，按 AI 返回存储）
 * @param hitItems   命中项数组
 * @param summary    审核摘要
 * @param decision   审核结论（APPROVE / REJECT / null 待审）
 * @param reason     驳回原因（通过时为空）
 * @param reviewerId 审核人 uid
 * @param createdAt  提交审核时间
 */
public record ReviewView(
        long id,
        String riskLevel,
        JsonNode hitItems,
        String summary,
        String decision,
        String reason,
        Long reviewerId,
        OffsetDateTime createdAt) {

    public static ReviewView from(JobReview review, JsonNode emptyArray) {
        if (review == null) {
            return null;
        }
        JsonNode items = review.hitItems() == null ? emptyArray : review.hitItems();
        return new ReviewView(review.id(), review.riskLevel(), items, review.summary(), review.decision(),
                review.reason(), review.reviewerId(), review.createdAt());
    }
}
