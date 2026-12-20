package com.zhipinyuntu.notify.consumer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.notify.service.NotificationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * 站内信事件消费者（NTF-02，M1_CONTRACTS §3）。
 *
 * <p>订阅 {@code zpy.notify.event}（group {@code zpy-notify}），解析信封
 * {@code {eventId, eventType, occurredAt, traceId, payload:{userId,type,title,content}}}
 * → 插入 {@code notifications}（{@code event_id=eventId}，重复 eventId 忽略；{@code channel=IN_APP}）。</p>
 *
 * <p>消费异常只记日志不抛出（避免 Kafka 容器无限重试 / 阻塞后续消息）。</p>
 *
 * @author zhipinyuntu
 */
@Component
public class NotificationEventConsumer {

    public static final String TOPIC_NOTIFY_EVENT = "zpy.notify.event";
    public static final String GROUP_ID = "zpy-notify";

    private static final Logger log = LoggerFactory.getLogger(NotificationEventConsumer.class);

    private final NotificationService notificationService;
    private final ObjectMapper objectMapper;

    public NotificationEventConsumer(NotificationService notificationService, ObjectMapper objectMapper) {
        this.notificationService = notificationService;
        this.objectMapper = objectMapper;
    }

    /**
     * 消费单条 Kafka 消息（UTF-8 JSON 字符串）。任何异常均在方法内吞掉并记日志。
     */
    @KafkaListener(topics = TOPIC_NOTIFY_EVENT, groupId = GROUP_ID)
    public void onEvent(String message) {
        try {
            handle(message);
        } catch (Exception ex) {
            log.error("消费通知事件异常，已忽略: message={}", abbreviate(message), ex);
        }
    }

    private void handle(String message) throws Exception {
        if (message == null || message.isBlank()) {
            log.warn("忽略空通知事件消息");
            return;
        }
        JsonNode root = objectMapper.readTree(message);
        String eventId = text(root, "eventId");
        if (eventId == null) {
            log.warn("忽略缺少 eventId 的通知事件: {}", abbreviate(message));
            return;
        }
        JsonNode payload = root.path("payload");
        long userId = payload.path("userId").asLong(0L);
        String type = text(payload, "type");
        String title = text(payload, "title");
        String content = text(payload, "content");
        if (userId <= 0 || type == null || title == null) {
            log.warn("忽略字段不完整的通知事件: eventId={}", eventId);
            return;
        }
        boolean inserted = notificationService.createFromEvent(eventId, userId, type, title, content);
        if (inserted) {
            log.info("已写入站内信: eventId={} userId={} type={}", eventId, userId, type);
        } else {
            log.info("通知事件重复（eventId 已存在），已忽略: eventId={}", eventId);
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        String text = value.asText();
        return text == null || text.isBlank() ? null : text;
    }

    private static String abbreviate(String value) {
        if (value == null) {
            return null;
        }
        return value.length() <= 200 ? value : value.substring(0, 200) + "...";
    }
}
