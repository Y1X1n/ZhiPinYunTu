package com.zhipinyuntu.notify.consumer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhipinyuntu.notify.domain.NotificationCategory;
import com.zhipinyuntu.notify.service.NotificationChannelDispatcher;
import com.zhipinyuntu.notify.service.NotificationPreferenceService;
import com.zhipinyuntu.notify.service.NotificationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * 站内信事件消费者（NTF-02，M1_CONTRACTS §3；M8_CONTRACTS §3.2 通知偏好 + §3.3 邮件/短信通道）。
 *
 * <p>订阅 {@code zpy.notify.event}（group {@code zpy-notify}），解析信封
 * {@code {eventId, eventType, occurredAt, traceId, payload:{userId,type,title,content}}}：</p>
 * <ol>
 *   <li>先按 {@link NotificationCategory#classify(String)} 归类并查询用户偏好：{@code enabled=false}
 *       → 跳过（不写站内信、不发邮件/短信，记 info 日志）并直接返回；偏好查询异常时 fail-close：
 *       记 warn 日志并按「默认启用」继续写站内信（不因偏好表抖动丢通知）；</li>
 *   <li>启用 → 插入 {@code notifications}（{@code event_id=eventId}，重复 eventId 忽略；{@code channel=IN_APP}）；</li>
 *   <li>站内信首次写入成功 → best-effort 调用 {@link NotificationChannelDispatcher#dispatchAsync}
 *       异步分发邮件/短信（不阻塞消费线程；异常全部捕获记日志，不影响消费）。</li>
 * </ol>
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
    private final NotificationPreferenceService preferenceService;
    private final NotificationChannelDispatcher channelDispatcher;

    public NotificationEventConsumer(NotificationService notificationService,
                                     ObjectMapper objectMapper,
                                     NotificationPreferenceService preferenceService,
                                     NotificationChannelDispatcher channelDispatcher) {
        this.notificationService = notificationService;
        this.objectMapper = objectMapper;
        this.preferenceService = preferenceService;
        this.channelDispatcher = channelDispatcher;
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
        NotificationCategory category = NotificationCategory.classify(type);
        boolean enabled;
        try {
            enabled = preferenceService.isEnabled(userId, category);
        } catch (Exception ex) {
            // 偏好表抖动时 fail-close：按默认启用继续写站内信，避免丢失通知
            log.warn("查询通知偏好失败，按默认启用继续处理: eventId={} userId={} category={} error={}",
                    eventId, userId, category, ex.getClass().getSimpleName());
            enabled = true;
        }
        if (!enabled) {
            log.info("用户已关闭该分类通知，跳过: eventId={} userId={} type={} category={}",
                    eventId, userId, type, category);
            return;
        }
        boolean inserted = notificationService.createFromEvent(eventId, userId, type, title, content);
        if (!inserted) {
            log.info("通知事件重复（eventId 已存在），已忽略: eventId={}", eventId);
            return;
        }
        log.info("已写入站内信: eventId={} userId={} type={} category={}", eventId, userId, type, category);
        try {
            channelDispatcher.dispatchAsync(userId, type, title, content);
        } catch (Exception ex) {
            log.warn("通知通道分发异常（已忽略）: eventId={} userId={} type={} error={}",
                    eventId, userId, type, ex.getClass().getSimpleName());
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
