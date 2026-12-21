import { get, post, request } from '@zpy/shared';
import type { PageResult } from '@zpy/shared';

/**
 * 管理端管理员与角色 RBAC 接口（M7_CONTRACTS §0、§1）：
 * - 当前管理员：GET /api/user/admin/me（任意 ADMIN 可访问）
 * - 权限点目录 / 角色：GET/POST/PUT/DELETE /api/user/admin/roles...
 * - 管理员账号：GET/POST /api/user/admin/admins...、状态 / 角色 / 重置密码
 * 请求统一经 `@zpy/shared` 的 request 封装（baseURL `/api`、自动带 token、失败抛 ApiError）。
 */

/** 管理员账号状态（与 UserStatus 对齐：ACTIVE 正常 / DISABLED 已禁用） */
export type AdminAccountStatus = 'ACTIVE' | 'DISABLED';

/** GET /api/user/admin/me 当前管理员（§1.2） */
export interface AdminMe {
  id: number;
  phone: string;
  nickname: string | null;
  status: AdminAccountStatus | string;
  /** 当前绑定的角色 ID（无角色时可为 null，后端兜底 permissions: ["*"]） */
  roleId: number | null;
  roleCode: string | null;
  roleName: string | null;
  /** 当前角色是否为内置角色 */
  builtin: boolean;
  /** 权限点编码列表；`*` 表示全部权限 */
  permissions: string[];
}

/** GET /api/user/admin/roles/permissions 权限点定义（§0.1） */
export interface PermissionDef {
  code: string;
  name: string;
  group: string;
}

/** GET /api/user/admin/roles 角色项（§1.2） */
export interface AdminRole {
  id: number;
  code: string;
  name: string;
  description: string | null;
  /** 权限点编码列表；`SUPER_ADMIN` 为 ["*"] */
  permissions: string[];
  builtin: boolean;
  /** 引用该角色的 ADMIN 账号数 */
  userCount: number;
  createdAt: string | null;
  updatedAt: string | null;
}

/** GET /api/user/admin/admins 管理员账号项（§1.2，AdminAccountItem） */
export interface AdminAccount {
  id: number;
  phone: string;
  nickname: string | null;
  status: AdminAccountStatus | string;
  roleId: number | null;
  roleCode: string | null;
  roleName: string | null;
  builtin: boolean;
  createdAt: string | null;
}

export interface AdminAccountListParams {
  /** 关键词：对 phone / nickname 模糊匹配 */
  keyword?: string;
  /** 状态过滤；空字符串/未传表示全部 */
  status?: AdminAccountStatus | string;
  /** 角色 ID 过滤；空字符串/未传表示全部 */
  roleId?: number | string;
  page: number;
  pageSize: number;
}

/** 新建自定义角色请求体（§1.2：POST /api/user/admin/roles） */
export interface AdminRoleCreatePayload {
  code: string;
  name: string;
  description?: string;
  permissions: string[];
}

/** 编辑角色请求体（§1.2：PUT /api/user/admin/roles/{id}，部分更新；code 不可改） */
export interface AdminRoleUpdatePayload {
  name?: string;
  description?: string;
  permissions?: string[];
}

/** 新建管理员请求体（§1.2：POST /api/user/admin/admins） */
export interface AdminAccountCreatePayload {
  phone: string;
  nickname?: string;
  password: string;
  roleId: number;
}

function adminPath(id: number | string): string {
  return encodeURIComponent(String(id));
}

/** 当前管理员信息（§1.2：GET /api/user/admin/me，任意 ADMIN 可访问） */
export function fetchAdminMe(): Promise<AdminMe> {
  return get<AdminMe>('/user/admin/me');
}

/** 权限点目录（§1.2：GET /api/user/admin/roles/permissions，顺序同 §0.1） */
export function fetchPermissionDefs(): Promise<PermissionDef[]> {
  return get<PermissionDef[]>('/user/admin/roles/permissions');
}

/** 角色列表（§1.2：GET /api/user/admin/roles，排序 builtin DESC, id ASC） */
export function fetchAdminRoles(): Promise<AdminRole[]> {
  return get<AdminRole[]>('/user/admin/roles');
}

/** 新建自定义角色（§1.2：POST /api/user/admin/roles，builtin=false） */
export function createAdminRole(payload: AdminRoleCreatePayload): Promise<AdminRole> {
  return post<AdminRole>('/user/admin/roles', payload);
}

/** 编辑角色（§1.2：PUT /api/user/admin/roles/{id}，部分更新；code 不可改） */
export function updateAdminRole(
  id: number | string,
  payload: AdminRoleUpdatePayload,
): Promise<AdminRole> {
  return request<AdminRole>(`/user/admin/roles/${adminPath(id)}`, {
    method: 'PUT',
    body: payload,
  });
}

/** 删除角色（§1.2：DELETE /api/user/admin/roles/{id}，成功 data:null） */
export function deleteAdminRole(id: number | string): Promise<null> {
  return request<null>(`/user/admin/roles/${adminPath(id)}`, { method: 'DELETE' });
}

/** 管理员账号列表（§1.2：GET /api/user/admin/admins，created_at DESC, id DESC） */
export function fetchAdminAccounts(
  params: AdminAccountListParams,
): Promise<PageResult<AdminAccount>> {
  const keyword = params.keyword?.trim();
  const hasRoleId =
    params.roleId !== undefined &&
    params.roleId !== null &&
    String(params.roleId).trim() !== '';
  return get<PageResult<AdminAccount>>('/user/admin/admins', {
    keyword: keyword ? keyword : undefined,
    status: params.status ? params.status : undefined,
    roleId: hasRoleId ? params.roleId : undefined,
    page: params.page,
    pageSize: params.pageSize,
  });
}

/** 新建管理员账号（§1.2：POST /api/user/admin/admins，创建 role=ADMIN、status=ACTIVE 并绑定角色） */
export function createAdminAccount(payload: AdminAccountCreatePayload): Promise<AdminAccount> {
  return post<AdminAccount>('/user/admin/admins', payload);
}

/** 启用 / 禁用管理员账号（§1.2：POST /api/user/admin/admins/{id}/status） */
export function updateAdminAccountStatus(
  id: number | string,
  status: AdminAccountStatus,
): Promise<AdminAccount> {
  return post<AdminAccount>(`/user/admin/admins/${adminPath(id)}/status`, { status });
}

/** 修改管理员角色（§1.2：POST /api/user/admin/admins/{id}/role） */
export function updateAdminAccountRole(
  id: number | string,
  roleId: number,
): Promise<AdminAccount> {
  return post<AdminAccount>(`/user/admin/admins/${adminPath(id)}/role`, { roleId });
}

/** 重置管理员密码（§1.2：POST /api/user/admin/admins/{id}/reset-password，成功 data:null） */
export function resetAdminAccountPassword(
  id: number | string,
  newPassword: string,
): Promise<null> {
  return post<null>(`/user/admin/admins/${adminPath(id)}/reset-password`, { newPassword });
}
