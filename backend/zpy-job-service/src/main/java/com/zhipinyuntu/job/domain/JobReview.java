package com.zhipinyuntu.job.domain;

import com.fasterxml.jackson.databind.JsonNode;

import java.time.OffsetDateTime;

/**
 * 内容风控审核记录（表 {@code job_svc.job_reviews}，只追加；M1_CONTRACTS §4）。
 *
 * <p>提交发布时插入一条 {@code decision=null} 的记录（riskLevel/hitItems/summary 来自 AI-CRC-01）；
 * 管理端通过/驳回时回填 {@code decision/reason/reviewerId}。</p>
 *
 * @author zhipinyuntu
 */
public record JobReview(
        long id,
        long jobId,
        String riskLevel,
        JsonNode hitItems,
        String summary,
        String decision,
        String reason,
        Long reviewerId,
        OffsetDateTime createdAt) {

    /** 审核结论：通过。 */
    public static final String DECISION_APPROVE = "APPROVE";
    /** 审核结论：驳回。 */
    public static final String DECISION_REJECT = "REJECT";

    /**
     * 返回回填审核结论后的副本（不修改原记录）。
     */
    public JobReview withDecision(String newDecision, String newReason, Long newReviewerId) {
        return new JobReview(id, jobId, riskLevel, hitItems, summary, newDecision, newReason, newReviewerId,
                createdAt);
    }
}
