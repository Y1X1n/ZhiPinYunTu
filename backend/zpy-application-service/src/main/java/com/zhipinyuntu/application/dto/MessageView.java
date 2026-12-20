package com.zhipinyuntu.application.dto;

import com.zhipinyuntu.application.domain.Message;

import java.time.OffsetDateTime;

/**
 * 聊天消息（M2_CONTRACTS §1.1：{@code {id, conversationId, senderId, senderRole, content, isRead, createdAt}}）。
 *
 * @author zhipinyuntu
 */
public record MessageView(
        long id,
        long conversationId,
        long senderId,
        String senderRole,
        String content,
        boolean isRead,
        OffsetDateTime createdAt) {

    public static MessageView from(Message message) {
        return new MessageView(message.id(), message.conversationId(), message.senderId(), message.senderRole(),
                message.content(), message.isRead(), message.createdAt());
    }
}
