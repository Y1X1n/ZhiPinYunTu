package com.zhipinyuntu.application.event;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;

/**
 * AI 面试完成事件负载（Kafka topic {@code zpy.interview.completed}，eventType {@code interview.completed}；
 * M2_CONTRACTS §0.2，由 hub-service 消费逐题评分并生成评估报告）。
 *
 * <p>信封由 {@code EventPublisher} 统一构造；{@code payload = {inviteId, applicationId, job:{title},
 * resume:<投递快照>, items:[{index, question, dimension, answer, followupQuestion?, followupAnswer?}]}}。</p>
 *
 * @param inviteId      邀约 id
 * @param applicationId 投递 id
 * @param job           职位信息（仅 title）
 * @param resume        投递时固化的简历快照
 * @param items         逐题问答记录
 * @author zhipinyuntu
 */
public record InterviewCompletedPayload(
        long inviteId,
        long applicationId,
        CompletedJob job,
        JsonNode resume,
        List<CompletedItem> items) {

    /**
     * 事件中的职位信息（仅标题）。
     */
    public record CompletedJob(String title) {
    }

    /**
     * 逐题问答记录（followupQuestion / followupAnswer 仅在非空时输出）。
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record CompletedItem(
            int index,
            String question,
            String dimension,
            String answer,
            String followupQuestion,
            String followupAnswer) {
    }
}
