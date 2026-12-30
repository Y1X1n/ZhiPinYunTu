package com.zhipinyuntu.talent.coach.event;

import com.zhipinyuntu.common.mq.EventPublisher;
import com.zhipinyuntu.talent.coach.CoachConstants;
import com.zhipinyuntu.talent.coach.service.CoachInternalService;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * COACH 异步事件发送封装（必须在数据库事务提交后调用）。
 */
@Component
public class CoachEventPublisher {

    private final EventPublisher eventPublisher;

    private final CoachInternalService reports;

    public CoachEventPublisher(EventPublisher eventPublisher, CoachInternalService reports) {
        this.eventPublisher = eventPublisher;
        this.reports = reports;
    }

    public void publishCompleted(long sessionId, String taskToken) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("sessionId", sessionId);
        payload.put("taskToken", taskToken);
        try {
            var receipt = eventPublisher.publishWithReceipt(CoachConstants.TOPIC_COACH_COMPLETED,
                    CoachConstants.EVENT_TYPE_COACH_COMPLETED, payload);
            if (receipt.isCompletedExceptionally()) {
                reports.deliveryFailed(sessionId, taskToken);
            } else {
                // Do not run JDBC on the Kafka producer thread.
                receipt.exceptionallyAsync(error -> {
                    reports.deliveryFailed(sessionId, taskToken);
                    return null;
                });
            }
        } catch (RuntimeException serializationOrSetupFailure) {
            reports.deliveryFailed(sessionId, taskToken);
        }
    }
}
