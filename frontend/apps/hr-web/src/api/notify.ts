import { get, request } from '@zpy/shared';

/**
 * 通知偏好接口（/api/notify/preferences，见 docs/M8_CONTRACTS.md §3.2）：
 * - GET  /api/notify/preferences  返回 5 个固定分类（顺序固定）及当前启用状态
 * - PUT  /api/notify/preferences  body {items: [{category, enabled}]}（1-5 项），返回同 GET 结构
 */

/** 通知分类（顺序固定：APPLICATION → OFFER → MESSAGE → COMPANY → SYSTEM） */
export type NotificationCategory = 'APPLICATION' | 'OFFER' | 'MESSAGE' | 'COMPANY' | 'SYSTEM';

/** 通知偏好条目 */
export interface NotificationPreferenceItem {
  category: NotificationCategory;
  name: string;
  description: string;
  enabled: boolean;
}

/** PUT /api/notify/preferences 单项 */
export interface NotificationPreferenceUpdate {
  category: NotificationCategory;
  enabled: boolean;
}

/** 获取通知偏好（无记录默认 enabled=true） */
export function getNotificationPreferences(): Promise<NotificationPreferenceItem[]> {
  return get<NotificationPreferenceItem[]>('/notify/preferences');
}

/** 更新通知偏好（提交 1-5 项），返回更新后的完整偏好列表 */
export function updateNotificationPreferences(
  items: NotificationPreferenceUpdate[],
): Promise<NotificationPreferenceItem[]> {
  return request<NotificationPreferenceItem[]>('/notify/preferences', {
    method: 'PUT',
    body: { items },
  });
}
