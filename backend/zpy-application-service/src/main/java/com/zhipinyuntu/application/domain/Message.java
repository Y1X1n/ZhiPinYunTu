package com.zhipinyuntu.application.domain;

import java.time.OffsetDateTime;

/**
 * 沟通消息（application_svc.messages；M2_CONTRACTS §1.1）。
 *
 * @param id             消息 id
 * @param conversationId 会话 id
 * @param senderId       发送者 uid
 * @param senderRole     发送者角色（HR / SEEKER）
 * @param content        消息内容（1–2000 字）
 * @param isRead         接收方是否已读
 * @param createdAt      发送时间
 * @author zhipinyuntu
 */
public record Message(
        long id,
        long conversationId,
        long senderId,
        String senderRole,
        String content,
        boolean isRead,
        OffsetDateTime createdAt) {
}
