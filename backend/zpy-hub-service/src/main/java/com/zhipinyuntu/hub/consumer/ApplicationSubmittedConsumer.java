package com.zhipinyuntu.hub.consumer;

import com.zhipinyuntu.hub.service.MatchEvaluateProcessor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * 投递成功事件消费者（M1_CONTRACTS §7）：订阅 {@code zpy.application.submitted}（group {@code zpy-hub}）。
 *
 * <p>解析信封 → 幂等落 hub_tasks → match-status → AI 匹配评估（重试 2 次）→ match-result 回写 →
 * 更新 hub_task DONE/FAILED。任何异常均在本类吞掉并记日志，不向外抛出（避免 Kafka 无限重投）。</p>
 *
 * @author zhipinyuntu
 */
@Component
public class ApplicationSubmittedConsumer {

    /** 订阅 Topic：投递成功事件（DEV_STANDARDS §6.3）。 */
    public static final String TOPIC_APPLICATION_SUBMITTED = "zpy.application.submitted";
    /** 消费组。 */
    public static final String GROUP_ID = "zpy-hub";

    private static final Logger log = LoggerFactory.getLogger(ApplicationSubmittedConsumer.class);

    private final MatchEvaluateProcessor processor;

    public ApplicationSubmittedConsumer(MatchEvaluateProcessor processor) {
        this.processor = processor;
    }

    /**
     * 消费单条 Kafka 消息（UTF-8 JSON 字符串信封）。异常一律吞掉并记日志（防无限重投）。
     */
    @KafkaListener(topics = TOPIC_APPLICATION_SUBMITTED, groupId = GROUP_ID)
    public void onEvent(String message) {
        try {
            processor.handle(message);
        } catch (Exception ex) {
            String preview = message == null ? "null"
                    : (message.length() <= 200 ? message : message.substring(0, 200) + "...");
            log.error("消费投递事件异常（已忽略，避免无限重投）: message={}", preview, ex);
        }
    }
}
