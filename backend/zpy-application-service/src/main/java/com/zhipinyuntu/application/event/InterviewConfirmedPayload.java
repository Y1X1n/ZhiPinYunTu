package com.zhipinyuntu.application.event;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * 面试邀约确认事件负载（Kafka topic {@code zpy.interview.confirmed}，eventType {@code interview.confirmed}；
 * M2_CONTRACTS §0.2，由 hub-service 消费生成面试题）。
 *
 * <p>信封由 {@code EventPublisher} 统一构造：{@code {eventId, eventType, occurredAt, traceId, payload}}；
 * {@code payload = {inviteId, applicationId, job:{title, description, profile, city, category, experience,
 * education}, resume:<投递快照>, focus}}。</p>
 *
 * @param inviteId      邀约 id
 * @param applicationId 投递 id
 * @param job           职位信息（出题所需字段，来自 job-service 快照；取不到时仅含标题）
 * @param resume        投递时固化的简历快照
 * @param focus         HR 指定的考察重点（可空）
 * @author zhipinyuntu
 */
public record InterviewConfirmedPayload(
        long inviteId,
        long applicationId,
        ConfirmedJob job,
        JsonNode resume,
        String focus) {

    /**
     * 事件中的职位信息（与 M2_CONTRACTS §0.2 严格一致）。
     */
    public record ConfirmedJob(
            String title,
            String description,
            JsonNode profile,
            String city,
            String category,
            String experience,
            String education) {
    }
}
