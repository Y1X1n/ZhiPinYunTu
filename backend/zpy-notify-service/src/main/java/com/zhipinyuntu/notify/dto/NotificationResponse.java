package com.zhipinyuntu.notify.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.zhipinyuntu.notify.domain.Notification;

import java.time.OffsetDateTime;

/**
 * 站内信条目（NTF-01）：{@code {id,type,title,content,channel,isRead,createdAt}}。
 */
public record NotificationResponse(
        long id,
        String type,
        String title,
        String content,
        String channel,
        @JsonProperty("isRead") boolean isRead,
        OffsetDateTime createdAt) {

    public static NotificationResponse from(Notification n) {
        return new NotificationResponse(n.id(), n.type(), n.title(), n.content(),
                n.channel(), n.isRead(), n.createdAt());
    }
}
