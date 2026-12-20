import { get, post } from '@zpy/shared';
import type { PageResult } from '@zpy/shared';

/**
 * 沟通（站内会话 / 消息）接口（/api/application，见 docs/M2_CONTRACTS.md §1.1）：
 * - POST /api/application/applications/{id}/conversation              获取或创建投递会话（幂等）
 * - GET  /api/application/conversations/mine?page=&pageSize=          我的会话列表（HR 视角 peerName=候选人姓名）
 * - GET  /api/application/conversations/{id}/messages?afterId=&limit= 消息列表（无 afterId 取最近 limit 条；升序）
 * - POST /api/application/conversations/{id}/messages                发送消息 {content}
 * - POST /api/application/conversations/{id}/read                    将对方消息标为已读
 */

/** 会话对象（POST .../conversation 返回） */
export interface Conversation {
  id: number;
  applicationId: number;
  hrUserId: number;
  seekerUserId: number;
  lastMessageAt: string | null;
  createdAt: string;
}

/** 会话列表项（GET /api/application/conversations/mine） */
export interface ConversationListItem {
  id: number;
  applicationId: number;
  jobTitle: string | null;
  companyName?: string | null;
  /** HR 视角为候选人姓名（简历快照 basic.name） */
  peerName: string | null;
  lastMessagePreview: string | null;
  lastMessageAt: string | null;
  unreadCount: number;
}

/** 聊天消息（senderRole：HR / SEEKER） */
export interface ChatMessage {
  id: number;
  conversationId: number;
  senderId: number;
  senderRole: string;
  content: string;
  isRead: boolean;
  createdAt: string;
}

/** GET .../messages 响应：items 升序，latestId 为当前最大消息 id（无消息时可能为 null） */
export interface ConversationMessagesResult {
  items: ChatMessage[];
  latestId: number | null;
}

/** POST .../read 响应 */
export interface ConversationReadResult {
  updated: number;
}

export interface ConversationsQuery {
  page?: number;
  pageSize?: number;
}

export interface ConversationMessagesQuery {
  afterId?: number | null;
  limit?: number;
}

/** 获取或创建该投递的会话（幂等；终态投递后端返回 40003） */
export function startConversation(applicationId: number | string): Promise<Conversation> {
  return post<Conversation>(`/application/applications/${applicationId}/conversation`);
}

/** 我的会话列表（HR 看自己发起的会话；按 last_message_at DESC NULLS LAST, id DESC） */
export function fetchMyConversations(
  query: ConversationsQuery = {},
): Promise<PageResult<ConversationListItem>> {
  return get<PageResult<ConversationListItem>>('/application/conversations/mine', {
    page: query.page ?? 1,
    pageSize: query.pageSize ?? 50,
  });
}

/** 会话消息：省略 afterId 返回最近 limit 条（升序）；提供 afterId 返回 id > afterId 的最多 limit 条（升序） */
export function fetchConversationMessages(
  conversationId: number | string,
  query: ConversationMessagesQuery = {},
): Promise<ConversationMessagesResult> {
  return get<ConversationMessagesResult>(`/application/conversations/${conversationId}/messages`, {
    afterId: query.afterId ?? undefined,
    limit: query.limit,
  });
}

/** 发送消息（content 去首尾空白后 1–2000 字），返回入库后的消息对象 */
export function sendConversationMessage(
  conversationId: number | string,
  content: string,
): Promise<ChatMessage> {
  return post<ChatMessage>(`/application/conversations/${conversationId}/messages`, { content });
}

/** 将会话中对方发来的消息标为已读 */
export function markConversationRead(
  conversationId: number | string,
): Promise<ConversationReadResult> {
  return post<ConversationReadResult>(`/application/conversations/${conversationId}/read`);
}
