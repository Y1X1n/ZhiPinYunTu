package com.zhipinyuntu.application.dto;

import java.time.OffsetDateTime;

/**
 * 我的会话列表项（M2_CONTRACTS §1.1 GET /api/application/conversations/mine）。
 *
 * <p>HR 视角 peerName=简历快照 basic.name；SEEKER 视角 peerName=companyName；
 * unreadCount=对方发来且未读条数；lastMessagePreview=最后一条消息预览（前 100 字）。</p>
 *
 * @author zhipinyuntu
 */
public record ConversationMineItem(
        long id,
        long applicationId,
        String jobTitle,
        String companyName,
        String peerName,
        String lastMessagePreview,
        OffsetDateTime lastMessageAt,
        long unreadCount) {
}
