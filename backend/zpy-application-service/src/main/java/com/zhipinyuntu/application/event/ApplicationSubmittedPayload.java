package com.zhipinyuntu.application.event;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * 投递成功事件负载（Kafka topic {@code zpy.application.submitted}，eventType {@code application.submitted}；
 * M1_CONTRACTS §6 ⑤，由 hub-service 消费）。
 *
 * <p>信封由 {@code EventPublisher} 统一构造：{@code {eventId, eventType, occurredAt, traceId, payload}}；
 * {@code payload = {applicationId, seekerUserId, job:{id,title,companyName,description,profile,city,category,
 * workType,salaryMin,salaryMax,salaryNegotiable,experience,education,hrUserId}, resume:<快照>}}。</p>
 *
 * @param applicationId 投递 id
 * @param seekerUserId  求职者 uid
 * @param job           职位快照（匹配评估所需字段）
 * @param resume        简历快照（投递时固化）
 * @author zhipinyuntu
 */
public record ApplicationSubmittedPayload(
        long applicationId,
        long seekerUserId,
        SubmittedJob job,
        JsonNode resume) {

    /**
     * 事件中的职位快照字段（与 M1_CONTRACTS §6 ⑤ 严格一致）。
     */
    public record SubmittedJob(
            long id,
            String title,
            String companyName,
            String description,
            JsonNode profile,
            String city,
            String category,
            String workType,
            Integer salaryMin,
            Integer salaryMax,
            Boolean salaryNegotiable,
            String experience,
            String education,
            Long hrUserId) {
    }
}
