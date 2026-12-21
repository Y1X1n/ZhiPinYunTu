import { get, post, request } from '@zpy/shared';
import type { PageResult } from '@zpy/shared';

/**
 * 管理端系统配置接口（M7_CONTRACTS §2）：
 * - 数据字典：GET/POST/PUT/DELETE /api/user/admin/system/dicts...
 * - 公告管理：GET/POST/PUT/DELETE /api/user/admin/system/announcements...
 * - 风控规则：GET/PUT /api/user/admin/system/risk-config
 * - 敏感词库：GET/POST/PUT/DELETE /api/user/admin/system/sensitive-words...、批量添加
 * 全部要求 system:manage；请求统一经 `@zpy/shared` 的 request 封装（baseURL `/api`）。
 */

/** 字典类型目录项（§2.2：{type, name}） */
export interface DictType {
  type: string;
  name: string;
}

/** 字典项（§2.2：DictItem） */
export interface DictItem {
  id: number;
  type: string;
  typeName: string;
  label: string;
  sortOrder: number;
  enabled: boolean;
  createdAt: string | null;
  updatedAt: string | null;
}

/** GET /api/user/admin/system/dicts 返回（§2.2：{types, items}） */
export interface DictListResult {
  types: DictType[];
  items: DictItem[];
}

/** 新建字典项请求体（§2.2：POST /api/user/admin/system/dicts） */
export interface DictItemCreatePayload {
  type: string;
  label: string;
  sortOrder?: number;
}

/** 编辑字典项请求体（§2.2：PUT /api/user/admin/system/dicts/{id}，部分更新） */
export interface DictItemUpdatePayload {
  label?: string;
  sortOrder?: number;
  enabled?: boolean;
}

/** 公告类型（§2.3：NOTICE 公告 / BANNER 横幅） */
export type AnnouncementType = 'NOTICE' | 'BANNER';

/** 公告项（§2.3：AnnouncementItem） */
export interface AnnouncementItem {
  id: number;
  title: string;
  content: string;
  type: AnnouncementType | string;
  linkUrl: string | null;
  enabled: boolean;
  sortOrder: number;
  startAt: string | null;
  endAt: string | null;
  createdAt: string | null;
  updatedAt: string | null;
}

export interface AnnouncementListParams {
  /** 类型过滤；空字符串/未传表示全部 */
  type?: AnnouncementType | string;
  /** 状态过滤；undefined 表示全部 */
  enabled?: boolean;
  /** 关键词：对 title 模糊匹配 */
  keyword?: string;
  page: number;
  pageSize: number;
}

/**
 * 新建 / 全量更新公告请求体（§2.3）：
 * - POST：type 缺省 NOTICE、enabled 缺省 false、sortOrder 缺省 0；
 * - PUT：全量替换，title/content/type 必填；linkUrl/startAt/endAt 传 null 表示清空；
 *   enabled/sortOrder 缺省沿用原值；
 * - startAt/endAt 为 ISO-8601 带时区字符串。
 */
export interface AnnouncementUpsertPayload {
  title: string;
  content: string;
  type: AnnouncementType;
  linkUrl?: string | null;
  enabled?: boolean;
  sortOrder?: number;
  startAt?: string | null;
  endAt?: string | null;
}

/** 敏感词风险等级（§2.4：HIGH / MEDIUM / LOW） */
export type SensitiveWordLevel = 'HIGH' | 'MEDIUM' | 'LOW';

/** 敏感词项（§2.4：SensitiveWordItem） */
export interface SensitiveWordItem {
  id: number;
  word: string;
  category: string;
  level: SensitiveWordLevel | string;
  enabled: boolean;
  createdAt: string | null;
  updatedAt: string | null;
}

export interface SensitiveWordListParams {
  /** 关键词：对 word 模糊匹配 */
  keyword?: string;
  /** 风险等级过滤；空字符串/未传表示全部 */
  level?: SensitiveWordLevel | string;
  /** 状态过滤；undefined 表示全部 */
  enabled?: boolean;
  page: number;
  pageSize: number;
}

/** 新建敏感词请求体（§2.4：POST /api/user/admin/system/sensitive-words） */
export interface SensitiveWordCreatePayload {
  word: string;
  category?: string;
  level?: SensitiveWordLevel;
}

/** 编辑敏感词请求体（§2.4：PUT /api/user/admin/system/sensitive-words/{id}，部分更新） */
export interface SensitiveWordUpdatePayload {
  word?: string;
  category?: string;
  level?: SensitiveWordLevel;
  enabled?: boolean;
}

/** 批量添加敏感词请求体（§2.4：POST .../sensitive-words/batch，words 1–200 项） */
export interface SensitiveWordBatchPayload {
  words: string[];
  category?: string;
  level?: SensitiveWordLevel;
}

/** 批量添加敏感词返回（§2.4：{created, skipped}） */
export interface SensitiveWordBatchResult {
  created: number;
  skipped: number;
}

/** 风控规则配置（§2.4：GET/PUT /api/user/admin/system/risk-config） */
export interface RiskConfig {
  sensitiveEnabled: boolean;
  blockOnHigh: boolean;
  updatedAt: string | null;
}

export interface RiskConfigUpdatePayload {
  sensitiveEnabled: boolean;
  blockOnHigh: boolean;
}

function itemPath(id: number | string): string {
  return encodeURIComponent(String(id));
}

/* ========================================================================== */
/* 数据字典（§2.2）                                                             */
/* ========================================================================== */

/** 字典列表（§2.2：GET /api/user/admin/system/dicts?type=；type 空=全部） */
export function fetchDicts(type?: string): Promise<DictListResult> {
  return get<DictListResult>('/user/admin/system/dicts', {
    type: type ? type : undefined,
  });
}

/** 新建字典项（§2.2：POST /api/user/admin/system/dicts） */
export function createDictItem(payload: DictItemCreatePayload): Promise<DictItem> {
  return post<DictItem>('/user/admin/system/dicts', payload);
}

/** 编辑字典项（§2.2：PUT /api/user/admin/system/dicts/{id}，部分更新） */
export function updateDictItem(
  id: number | string,
  payload: DictItemUpdatePayload,
): Promise<DictItem> {
  return request<DictItem>(`/user/admin/system/dicts/${itemPath(id)}`, {
    method: 'PUT',
    body: payload,
  });
}

/** 删除字典项（§2.2：DELETE /api/user/admin/system/dicts/{id}，成功 data:null） */
export function deleteDictItem(id: number | string): Promise<null> {
  return request<null>(`/user/admin/system/dicts/${itemPath(id)}`, { method: 'DELETE' });
}

/* ========================================================================== */
/* 公告管理（§2.3）                                                             */
/* ========================================================================== */

/** 公告列表（§2.3：GET /api/user/admin/system/announcements，created_at DESC, id DESC） */
export function fetchAnnouncements(
  params: AnnouncementListParams,
): Promise<PageResult<AnnouncementItem>> {
  const keyword = params.keyword?.trim();
  return get<PageResult<AnnouncementItem>>('/user/admin/system/announcements', {
    type: params.type ? params.type : undefined,
    enabled: params.enabled === undefined ? undefined : params.enabled,
    keyword: keyword ? keyword : undefined,
    page: params.page,
    pageSize: params.pageSize,
  });
}

/** 新建公告（§2.3：POST /api/user/admin/system/announcements，enabled 缺省 false 草稿） */
export function createAnnouncement(
  payload: AnnouncementUpsertPayload,
): Promise<AnnouncementItem> {
  return post<AnnouncementItem>('/user/admin/system/announcements', payload);
}

/** 编辑公告（§2.3：PUT /api/user/admin/system/announcements/{id}，全量替换） */
export function updateAnnouncement(
  id: number | string,
  payload: AnnouncementUpsertPayload,
): Promise<AnnouncementItem> {
  return request<AnnouncementItem>(`/user/admin/system/announcements/${itemPath(id)}`, {
    method: 'PUT',
    body: payload,
  });
}

/** 删除公告（§2.3：DELETE /api/user/admin/system/announcements/{id}，成功 data:null） */
export function deleteAnnouncement(id: number | string): Promise<null> {
  return request<null>(`/user/admin/system/announcements/${itemPath(id)}`, {
    method: 'DELETE',
  });
}

/* ========================================================================== */
/* 风控规则（§2.4）                                                             */
/* ========================================================================== */

/** 风控规则配置（§2.4：GET /api/user/admin/system/risk-config） */
export function fetchRiskConfig(): Promise<RiskConfig> {
  return get<RiskConfig>('/user/admin/system/risk-config');
}

/** 保存风控规则配置（§2.4：PUT /api/user/admin/system/risk-config，两个开关均必填） */
export function updateRiskConfig(payload: RiskConfigUpdatePayload): Promise<RiskConfig> {
  return request<RiskConfig>('/user/admin/system/risk-config', {
    method: 'PUT',
    body: payload,
  });
}

/** 敏感词列表（§2.4：GET /api/user/admin/system/sensitive-words，created_at DESC, id DESC） */
export function fetchSensitiveWords(
  params: SensitiveWordListParams,
): Promise<PageResult<SensitiveWordItem>> {
  const keyword = params.keyword?.trim();
  return get<PageResult<SensitiveWordItem>>('/user/admin/system/sensitive-words', {
    keyword: keyword ? keyword : undefined,
    level: params.level ? params.level : undefined,
    enabled: params.enabled === undefined ? undefined : params.enabled,
    page: params.page,
    pageSize: params.pageSize,
  });
}

/** 添加敏感词（§2.4：POST /api/user/admin/system/sensitive-words） */
export function createSensitiveWord(
  payload: SensitiveWordCreatePayload,
): Promise<SensitiveWordItem> {
  return post<SensitiveWordItem>('/user/admin/system/sensitive-words', payload);
}

/** 编辑敏感词（§2.4：PUT /api/user/admin/system/sensitive-words/{id}，部分更新） */
export function updateSensitiveWord(
  id: number | string,
  payload: SensitiveWordUpdatePayload,
): Promise<SensitiveWordItem> {
  return request<SensitiveWordItem>(`/user/admin/system/sensitive-words/${itemPath(id)}`, {
    method: 'PUT',
    body: payload,
  });
}

/** 删除敏感词（§2.4：DELETE /api/user/admin/system/sensitive-words/{id}，成功 data:null） */
export function deleteSensitiveWord(id: number | string): Promise<null> {
  return request<null>(`/user/admin/system/sensitive-words/${itemPath(id)}`, {
    method: 'DELETE',
  });
}

/** 批量添加敏感词（§2.4：POST .../sensitive-words/batch，返回 {created, skipped}） */
export function batchAddSensitiveWords(
  payload: SensitiveWordBatchPayload,
): Promise<SensitiveWordBatchResult> {
  return post<SensitiveWordBatchResult>('/user/admin/system/sensitive-words/batch', payload);
}
