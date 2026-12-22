package com.zhipinyuntu.talent.coach.event;

import com.zhipinyuntu.common.mq.EventPublisher;
import com.zhipinyuntu.talent.coach.CoachConstants;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * COACH 异步事件发送封装（必须在数据库事务提交后调用）。
 */
@Component
public class CoachEventPublisher {

    private final EventPublisher eventPublisher;

    public CoachEventPublisher(EventPublisher eventPublisher) {
        this.eventPublisher = eventPublisher;
    }

    public void publishCompleted(long sessionId, String taskToken) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("sessionId", sessionId);
        payload.put("taskToken", taskToken);
        eventPublisher.publish(CoachConstants.TOPIC_COACH_COMPLETED,
                CoachConstants.EVENT_TYPE_COACH_COMPLETED, payload);
    }
}
