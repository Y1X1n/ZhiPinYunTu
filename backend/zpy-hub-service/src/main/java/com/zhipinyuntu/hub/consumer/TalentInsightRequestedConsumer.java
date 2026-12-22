package com.zhipinyuntu.hub.consumer;

import com.zhipinyuntu.hub.service.TalentAiTaskProcessor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * 国金盘点洞察请求事件消费者（TALENT_CONTRACTS §5）：订阅 {@code zpy.talent.insight.requested}（group {@code zpy-hub}），
 * 委托 {@link TalentAiTaskProcessor#handleInventoryInsightRequested(String)}；异常吞掉防 Kafka 无限重投。
 *
 * @author zhipinyuntu
 */
@Component
public class TalentInsightRequestedConsumer {

    /** 订阅 Topic。 */
    public static final String TOPIC = "zpy.talent.insight.requested";
    /** 消费组。 */
    public static final String GROUP_ID = "zpy-hub";

    private static final Logger log = LoggerFactory.getLogger(TalentInsightRequestedConsumer.class);

    private final TalentAiTaskProcessor processor;

    public TalentInsightRequestedConsumer(TalentAiTaskProcessor processor) {
        this.processor = processor;
    }

    @KafkaListener(topics = TOPIC, groupId = GROUP_ID)
    public void onEvent(String message) {
        try {
            processor.handleInventoryInsightRequested(message);
        } catch (Exception ex) {
            log.error("消费 {} 事件异常（已忽略，避免无限重投）", TOPIC, ex);
        }
    }
}
