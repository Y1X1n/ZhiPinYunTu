import { get } from '@zpy/shared';
import type { ActiveAnnouncement } from './types';

/**
 * GET /api/user/announcements/active：生效公告（@PublicApi 无需登录，见 docs/M7_CONTRACTS.md §2.3）。
 * 仅返回 enabled 且处于生效期内的公告，按 sortOrder ASC, id DESC；无生效公告返回 []。
 */
export function fetchActiveAnnouncements(): Promise<ActiveAnnouncement[]> {
  return get<ActiveAnnouncement[]>('/user/announcements/active');
}
