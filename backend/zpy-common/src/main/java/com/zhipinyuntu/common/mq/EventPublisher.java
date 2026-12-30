package com.zhipinyuntu.common.mq;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.common.trace.TraceContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;

import java.time.OffsetDateTime;
import java.util.concurrent.CompletableFuture;
import java.util.UUID;

/**
 * Kafka 事件发布器（M1_CONTRACTS §1.3 / DEV_STANDARDS §6.3）。
 *
 * <p>消息信封（UTF-8 JSON 字符串，消息 key = eventId）：</p>
 * <pre>{@code
 * { "eventId": "<uuid>", "eventType": "notify.event", "occurredAt": "2026-12-20T23:00:00+08:00",
 *   "traceId": "<TraceContext 或 UUID>", "payload": { ... } }
 * }</pre>
 *
 * <p>由 {@code EventPublisherAutoConfiguration} 自动装配：classpath 存在 spring-kafka 且存在
 * {@code KafkaTemplate} bean 时生效（如 company/job/application 等生产者服务）。</p>
 *
 * @author zhipinyuntu
 */
public class EventPublisher {

    /** 站内信事件 Topic（notify-service 消费）。 */
    public static final String NOTIFY_TOPIC = "zpy.notify.event";
    /** 站内信事件类型。 */
    public static final String NOTIFY_EVENT_TYPE = "notify.event";

    private static final Logger log = LoggerFactory.getLogger(EventPublisher.class);

    private final KafkaTemplate<String, String> kafkaTemplate;
    private final ObjectMapper objectMapper;

    public EventPublisher(KafkaTemplate<String, String> kafkaTemplate, ObjectMapper objectMapper) {
        this.kafkaTemplate = kafkaTemplate;
        this.objectMapper = objectMapper;
    }

    /**
     * 发布事件：构造信封并以 {@code KafkaTemplate.send(topic, eventId, json)} 发送。
     *
     * <p>发送为异步 best-effort：异步失败 / 发送异常只记 error 日志，不抛出（通知类事件不阻塞主业务结果）。</p>
     *
     * @param topic     Kafka Topic（如 {@code zpy.notify.event}）
     * @param eventType 事件类型（如 {@code notify.event}）
     * @param payload   业务负载（Jackson 序列化为 JSON）
     */
    public void publish(String topic, String eventType, Object payload) {
        publishWithReceipt(topic, eventType, payload);
    }

    /** Broker acknowledgement only. Business completion is tracked separately by the caller. */
    public CompletableFuture<Void> publishWithReceipt(String topic, String eventType, Object payload) {
        if (topic == null || topic.isBlank()) {
            throw new IllegalArgumentException("topic 不能为空");
        }
        if (eventType == null || eventType.isBlank()) {
            throw new IllegalArgumentException("eventType 不能为空");
        }
        String eventId = UUID.randomUUID().toString();
        EventEnvelope envelope = new EventEnvelope(
                eventId,
                eventType,
                OffsetDateTime.now().toString(),
                TraceContext.currentOrCreate(),
                payload);
        String json;
        try {
            json = objectMapper.writeValueAsString(envelope);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Kafka 事件序列化失败: eventType=" + eventType, ex);
        }
        try {
            return kafkaTemplate.send(topic, eventId, json).whenComplete((result, ex) -> {
                if (ex != null) {
                    log.error("Kafka 事件发送失败 topic={} eventType={} eventId={}",
                            topic, eventType, eventId, ex);
                } else {
                    log.debug("Kafka 事件已发送 topic={} eventType={} eventId={}", topic, eventType, eventId);
                }
            }).thenApply(result -> (Void) null);
        } catch (RuntimeException ex) {
            log.error("Kafka 事件发送异常 topic={} eventType={} eventId={}", topic, eventType, eventId, ex);
            return CompletableFuture.failedFuture(ex);
        }
    }

    /**
     * 发送站内信通知事件：等价于向 {@code zpy.notify.event} 发 {@code eventType="notify.event"}、
     * {@code payload={userId,type,title,content}}。
     */
    public void notifyUser(long userId, String type, String title, String content) {
        publish(NOTIFY_TOPIC, NOTIFY_EVENT_TYPE, new NotifyPayload(userId, type, title, content));
    }

    /**
     * Kafka 消息信封。
     */
    public record EventEnvelope(String eventId, String eventType, String occurredAt, String traceId, Object payload) {
    }

    /**
     * 站内信通知负载（notify-service 消费解析）。
     */
    public record NotifyPayload(long userId, String type, String title, String content) {
    }
}
