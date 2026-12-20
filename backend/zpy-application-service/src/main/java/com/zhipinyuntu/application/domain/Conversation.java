package com.zhipinyuntu.application.domain;

import java.time.OffsetDateTime;

/**
 * 沟通会话（application_svc.conversations；M2_CONTRACTS §1.1）。
 *
 * @param id             会话 id
 * @param applicationId  投递 id（唯一）
 * @param hrUserId       HR 参与者 uid
 * @param seekerUserId   求职者参与者 uid
 * @param lastMessageAt  最后一条消息时间（无消息为空）
 * @param createdAt      创建时间
 * @param updatedAt      更新时间
 * @author zhipinyuntu
 */
public record Conversation(
        long id,
        long applicationId,
        long hrUserId,
        long seekerUserId,
        OffsetDateTime lastMessageAt,
        OffsetDateTime createdAt,
        OffsetDateTime updatedAt) {

    /**
     * 当前用户是否为会话参与者。
     */
    public boolean isParticipant(long uid) {
        return hrUserId == uid || seekerUserId == uid;
    }

    /**
     * 对方（消息接收方）的 uid。
     */
    public long peerOf(long uid) {
        return hrUserId == uid ? seekerUserId : hrUserId;
    }
}
