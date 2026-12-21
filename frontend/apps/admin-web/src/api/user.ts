import { get, post } from '@zpy/shared';
import type { PageResult, UserRole } from '@zpy/shared';

/**
 * 管理端用户管理接口（M3_CONTRACTS §4 ADM-USR-01 / M8_CONTRACTS §1.4）：
 * - 列表：GET /api/user/admin/users?role=&keyword=&status=&page=&pageSize=
 * - 启禁用：POST /api/user/admin/users/{id}/status
 * - 警告：POST /api/user/admin/users/{id}/warn
 */

/** 用户状态（§4：ACTIVE 正常 / DISABLED 已禁用） */
export type UserStatus = 'ACTIVE' | 'DISABLED';

/** GET /api/user/admin/users 列表项（§4，不含 password_hash） */
export interface AdminUserItem {
  id: number;
  phone: string;
  nickname: string | null;
  avatarUrl: string | null;
  role: UserRole | string;
  status: UserStatus | string;
  createdAt: string | null;
}

export interface AdminUserListParams {
  /** 角色过滤；空字符串/未传表示全部 */
  role?: UserRole | string;
  /** 状态过滤；空字符串/未传表示全部 */
  status?: UserStatus | string;
  /** 关键词：对 phone / nickname 模糊匹配 */
  keyword?: string;
  page: number;
  pageSize: number;
}

/** 用户列表（§4：GET /api/user/admin/users，created_at DESC） */
export function fetchAdminUsers(
  params: AdminUserListParams,
): Promise<PageResult<AdminUserItem>> {
  const keyword = params.keyword?.trim();
  return get<PageResult<AdminUserItem>>('/user/admin/users', {
    role: params.role ? params.role : undefined,
    status: params.status ? params.status : undefined,
    keyword: keyword ? keyword : undefined,
    page: params.page,
    pageSize: params.pageSize,
  });
}

/** 启用 / 禁用用户（§4：POST /api/user/admin/users/{id}/status；目标 role=ADMIN → 20003、不存在 21001） */
export function updateAdminUserStatus(
  id: number | string,
  status: UserStatus,
): Promise<AdminUserItem> {
  return post<AdminUserItem>(
    `/user/admin/users/${encodeURIComponent(String(id))}/status`,
    { status },
  );
}

/**
 * 向用户发送平台警告（M8_CONTRACTS §1.4：POST /api/user/admin/users/{id}/warn，body {reason} 1-200 字）：
 * - 目标不存在 21001、目标为管理员 20003、原因非法 10002；
 * - 成功后写入管理操作记录并通过站内信通知目标用户；成功返回 data:null。
 */
export function warnUser(id: number | string, reason: string): Promise<null> {
  return post<null>(`/user/admin/users/${encodeURIComponent(String(id))}/warn`, { reason });
}
