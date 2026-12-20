import { get, post, request } from '@zpy/shared';
import type { PageResult } from '@zpy/shared';

/**
 * 招聘会管理端接口（M3_CONTRACTS §1 `/api/fair` 管理端部分）：
 * - 招聘会 CRUD / 发布 / 下线：/api/fair/admin/fairs...
 * - 参展报名审核：/api/fair/admin/participations...
 * 请求统一经 `@zpy/shared` 的 request 封装（baseURL `/api`、自动带 token、失败抛 ApiError）。
 */

/** 招聘会类型（§1：CAMPUS / SOCIAL） */
export type FairType = 'CAMPUS' | 'SOCIAL';

/** 招聘会状态（§1：DRAFT 草稿 / PUBLISHED 已发布 / OFFLINE 已下线） */
export type FairStatus = 'DRAFT' | 'PUBLISHED' | 'OFFLINE';

/** 参展报名状态（§1：PENDING / APPROVED / REJECTED） */
export type ParticipationStatus = 'PENDING' | 'APPROVED' | 'REJECTED';

/** GET /api/fair/admin/fairs 列表项（§1：全部状态招聘会，含可选 companyCount / pendingCount） */
export interface AdminFairListItem {
  id: number;
  title: string;
  type: FairType | string;
  startAt: string;
  endAt: string;
  location: string | null;
  onlineUrl: string | null;
  description: string | null;
  coverUrl: string | null;
  status: FairStatus | string;
  /** 已通过审核的参展企业数（可选） */
  companyCount?: number | null;
  /** 待审核的参展报名数（可选） */
  pendingCount?: number | null;
  createdAt?: string | null;
  updatedAt?: string | null;
}

export interface AdminFairListParams {
  /** 招聘会状态；空字符串/未传表示全部状态 */
  status?: FairStatus | string;
  page: number;
  pageSize: number;
}

/** 招聘会列表（§1：GET /api/fair/admin/fairs?status=&page=&pageSize=） */
export function fetchAdminFairs(
  params: AdminFairListParams,
): Promise<PageResult<AdminFairListItem>> {
  return get<PageResult<AdminFairListItem>>('/fair/admin/fairs', {
    status: params.status ? params.status : undefined,
    page: params.page,
    pageSize: params.pageSize,
  });
}

/** 新建 / 编辑招聘会请求体（§1：POST /api/fair/admin/fairs；PUT /api/fair/admin/fairs/{id}） */
export interface FairUpsertPayload {
  title: string;
  type: FairType;
  /** ISO-8601 时间 */
  startAt: string;
  /** ISO-8601 时间（须晚于 startAt，否则 10002） */
  endAt: string;
  location?: string;
  onlineUrl?: string;
  description?: string;
  coverUrl?: string;
}

/** 新建招聘会（§1：POST /api/fair/admin/fairs，建 DRAFT） */
export function createAdminFair(payload: FairUpsertPayload): Promise<AdminFairListItem> {
  return post<AdminFairListItem>('/fair/admin/fairs', payload);
}

/** 编辑招聘会（§1：PUT /api/fair/admin/fairs/{id}，仅 DRAFT/PUBLISHED 可改，OFFLINE → 42002） */
export function updateAdminFair(
  id: number | string,
  payload: FairUpsertPayload,
): Promise<AdminFairListItem> {
  return request<AdminFairListItem>(`/fair/admin/fairs/${encodeURIComponent(String(id))}`, {
    method: 'PUT',
    body: payload,
  });
}

/** 发布招聘会（§1：POST /api/fair/admin/fairs/{id}/publish，仅 DRAFT → PUBLISHED） */
export function publishAdminFair(id: number | string): Promise<unknown> {
  return post<unknown>(`/fair/admin/fairs/${encodeURIComponent(String(id))}/publish`);
}

/** 下线招聘会（§1：POST /api/fair/admin/fairs/{id}/offline，仅 PUBLISHED → OFFLINE） */
export function offlineAdminFair(id: number | string): Promise<unknown> {
  return post<unknown>(`/fair/admin/fairs/${encodeURIComponent(String(id))}/offline`);
}

/** GET /api/fair/admin/participations 报名审核列表项（§1） */
export interface AdminParticipationItem {
  id: number;
  fairId: number;
  fairTitle: string | null;
  companyId: number;
  companyName: string | null;
  status: ParticipationStatus | string;
  rejectReason: string | null;
  createdAt: string | null;
}

export interface AdminParticipationListParams {
  /** 报名状态；空字符串表示全部（不传 status 参数） */
  status: ParticipationStatus | '';
  page: number;
  pageSize: number;
}

/**
 * 参展报名审核队列（§1：GET /api/fair/admin/participations?status=PENDING&page=&pageSize=）。
 * 契约仅定义 PENDING/APPROVED/REJECTED 三种状态值，未定义「全部」参数值；
 * 选择「全部」时不带 status 参数（由后端按默认值或空值处理）。
 */
export function fetchAdminParticipations(
  params: AdminParticipationListParams,
): Promise<PageResult<AdminParticipationItem>> {
  return get<PageResult<AdminParticipationItem>>('/fair/admin/participations', {
    status: params.status ? params.status : undefined,
    page: params.page,
    pageSize: params.pageSize,
  });
}

/** 通过参展报名（§1：POST /api/fair/admin/participations/{id}/approve，仅 PENDING → APPROVED） */
export function approveAdminParticipation(id: number | string): Promise<unknown> {
  return post<unknown>(
    `/fair/admin/participations/${encodeURIComponent(String(id))}/approve`,
  );
}

/** 驳回参展报名（§1：POST /api/fair/admin/participations/{id}/reject，body { reason } 必填） */
export function rejectAdminParticipation(
  id: number | string,
  reason: string,
): Promise<unknown> {
  return post<unknown>(
    `/fair/admin/participations/${encodeURIComponent(String(id))}/reject`,
    { reason },
  );
}
