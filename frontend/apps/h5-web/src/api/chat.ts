import { get, post } from '@zpy/shared';
import type { PageResult } from '@zpy/shared';
import type { ChatMessage, ChatMessagesResult, ConversationItem, EntityId } from './types';

/** GET /api/application/conversations/mine：本人沟通会话分页列表（按最后消息时间倒序） */
export function getMyConversations(params: {
  page?: number;
  pageSize?: number;
}): Promise<PageResult<ConversationItem>> {
  return get<PageResult<ConversationItem>>('/application/conversations/mine', {
    page: params.page ?? 1,
    pageSize: params.pageSize ?? 20,
  });
}

/**
 * GET /api/application/conversations/{id}/messages：
 * - 省略 afterId → 返回最近 limit 条（升序）；
 * - 提供 afterId → 返回 id > afterId 的最多 limit 条（升序）。
 */
export function getConversationMessages(
  id: EntityId,
  params: { afterId?: EntityId | null; limit?: number } = {},
): Promise<ChatMessagesResult> {
  const afterId =
    params.afterId === null || params.afterId === undefined ? undefined : String(params.afterId);
  return get<ChatMessagesResult>(
    `/application/conversations/${encodeURIComponent(String(id))}/messages`,
    {
      afterId,
      limit: params.limit ?? 50,
    },
  );
}

/** POST /api/application/conversations/{id}/messages：发送消息（去空白后 1–2000 字） */
export function sendConversationMessage(id: EntityId, content: string): Promise<ChatMessage> {
  return post<ChatMessage>(
    `/application/conversations/${encodeURIComponent(String(id))}/messages`,
    { content },
  );
}

/** POST /api/application/conversations/{id}/read：把对方发来的消息置为已读 */
export function markConversationRead(id: EntityId): Promise<{ updated: number }> {
  return post<{ updated: number }>(
    `/application/conversations/${encodeURIComponent(String(id))}/read`,
  );
}
