package com.zhipinyuntu.hub.consumer;

import com.zhipinyuntu.hub.service.InterviewEvaluateProcessor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * AI 面试完成事件消费者（M2_CONTRACTS §2）：订阅 {@code zpy.interview.completed}（group {@code zpy-hub}）。
 *
 * <p>解析信封 → 幂等落 hub_tasks（INTERVIEW_EVALUATE）→ 逐题 AI 评分（单题重试 1 次）→ AI 评估报告
 * （重试 2 次）→ 内部 POST 回写 report/itemScores → 更新 hub_task DONE/FAILED。任何异常均在本类吞掉并记日志，
 * 不向外抛出（避免 Kafka 无限重投）。</p>
 *
 * @author zhipinyuntu
 */
@Component
public class InterviewCompletedConsumer {

    /** 订阅 Topic：AI 面试完成事件（M2_CONTRACTS §0.2）。 */
    public static final String TOPIC_INTERVIEW_COMPLETED = "zpy.interview.completed";
    /** 消费组。 */
    public static final String GROUP_ID = "zpy-hub";

    private static final Logger log = LoggerFactory.getLogger(InterviewCompletedConsumer.class);

    private final InterviewEvaluateProcessor processor;

    public InterviewCompletedConsumer(InterviewEvaluateProcessor processor) {
        this.processor = processor;
    }

    /**
     * 消费单条 Kafka 消息（UTF-8 JSON 字符串信封）。异常一律吞掉并记日志（防无限重投）。
     */
    @KafkaListener(topics = TOPIC_INTERVIEW_COMPLETED, groupId = GROUP_ID)
    public void onEvent(String message) {
        try {
            processor.handle(message);
        } catch (Exception ex) {
            String preview = message == null ? "null"
                    : (message.length() <= 200 ? message : message.substring(0, 200) + "...");
            log.error("消费面试完成事件异常（已忽略，避免无限重投）: message={}", preview, ex);
        }
    }
}
