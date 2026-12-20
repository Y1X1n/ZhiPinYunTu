package com.zhipinyuntu.application.dto;

import java.util.List;

/**
 * 消息列表响应（M2_CONTRACTS §1.1 GET /api/application/conversations/{id}/messages）：
 * {@code {items:[{id, conversationId, senderId, senderRole, content, isRead, createdAt}], latestId}}。
 *
 * <p>items 按 id 升序；latestId 为本次返回的最大消息 id（无消息时为 afterId 或 null）。</p>
 *
 * @author zhipinyuntu
 */
public record MessageListResponse(List<MessageView> items, Long latestId) {
}
