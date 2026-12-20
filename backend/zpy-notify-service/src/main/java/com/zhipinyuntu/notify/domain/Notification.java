package com.zhipinyuntu.notify.domain;

import java.time.OffsetDateTime;

/**
 * 站内信 / 通知（对应 {@code notify_svc.notifications}）。
 *
 * @author zhipinyuntu
 */
public record Notification(
        long id,
        long userId,
        String type,
        String title,
        String content,
        String channel,
        boolean isRead,
        OffsetDateTime createdAt,
        String eventId) {
}
