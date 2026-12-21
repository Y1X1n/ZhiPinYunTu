import { get, post, request } from '@zpy/shared';
import type { PageResult } from '@zpy/shared';
import type {
  EntityId,
  NotificationItem,
  NotificationPreference,
  NotificationPreferenceItem,
  UnreadCountResult,
} from './types';

/** GET /api/notify/notifications：当前用户站内信（按 createdAt 倒序） */
export function getNotifications(params: {
  page?: number;
  pageSize?: number;
  unreadOnly?: boolean;
}): Promise<PageResult<NotificationItem>> {
  return get<PageResult<NotificationItem>>('/notify/notifications', {
    page: params.page ?? 1,
    pageSize: params.pageSize ?? 20,
    unreadOnly: params.unreadOnly ?? false,
  });
}

/** GET /api/notify/notifications/unread-count：未读数量 */
export function getUnreadCount(): Promise<UnreadCountResult> {
  return get<UnreadCountResult>('/notify/notifications/unread-count');
}

/** POST /api/notify/notifications/{id}/read：标记单条已读 */
export function markNotificationRead(id: EntityId): Promise<{ id: EntityId; isRead: boolean }> {
  return post<{ id: EntityId; isRead: boolean }>(
    `/notify/notifications/${encodeURIComponent(String(id))}/read`,
  );
}

/** POST /api/notify/notifications/read-all：全部标为已读 */
export function markAllNotificationsRead(): Promise<{ updated: number }> {
  return post<{ updated: number }>('/notify/notifications/read-all');
}

/**
 * GET /api/notify/preferences：当前用户通知偏好（M8 §3.2，5 个固定分类，无记录默认开启）。
 * 返回 [{category, name, description, enabled}]。
 */
export function getNotificationPreferences(): Promise<NotificationPreference[]> {
  return get<NotificationPreference[]>('/notify/preferences');
}

/**
 * PUT /api/notify/preferences：更新通知偏好（body {items:[{category, enabled}]}，1–5 项），
 * 返回与 GET 相同的完整偏好列表。
 */
export function updateNotificationPreferences(
  items: NotificationPreferenceItem[],
): Promise<NotificationPreference[]> {
  return request<NotificationPreference[]>('/notify/preferences', {
    method: 'PUT',
    body: { items },
  });
}
