package com.zhipinyuntu.application.dto;

import java.time.OffsetDateTime;

/**
 * 会话对象（M2_CONTRACTS §1.1 POST /api/application/applications/{id}/conversation 返回
 * {@code {id, applicationId, hrUserId, seekerUserId, lastMessageAt, createdAt}}）。
 *
 * @author zhipinyuntu
 */
public record ConversationView(
        long id,
        long applicationId,
        long hrUserId,
        long seekerUserId,
        OffsetDateTime lastMessageAt,
        OffsetDateTime createdAt) {
}
