import { get, post, request } from '@zpy/shared';
import type { PageResult } from '@zpy/shared';

/**
 * 管理端渠道分发接口（M8_CONTRACTS §5.2，job-service，全部要求 system:manage）：
 * - 渠道列表：GET /api/job/admin/channels（含 stats，不返回 secret）
 * - 新建渠道：POST /api/job/admin/channels（name 1-50、webhookUrl ≤300 http(s)、secret 8-64）
 * - 编辑渠道：PUT /api/job/admin/channels/{id}（secret 缺省/空 = 不变；不存在 40016）
 * - 删除渠道：DELETE /api/job/admin/channels/{id}（级联删除分发 / 回传记录）
 * - 测试推送：POST /api/job/admin/channels/{id}/test（返回 {status, httpStatus, error}）
 * - 分发事件：GET /api/job/admin/channels/{id}/events?page=&pageSize=（分发 + 回传合并分页）
 * 请求统一经 `@zpy/shared` 的 request 封装（baseURL `/api`、自动带 token、失败抛 ApiError）。
 */

/** 渠道统计（§5.2：GET /api/job/admin/channels 列表项 stats） */
export interface ChannelStats {
  /** 分发总数（含成功与失败，测试推送 PING 也计入） */
  deliveries: number;
  success: number;
  failed: number;
  callbacks: number;
}

/** 分发渠道（§5.2；列表接口含 stats，新建 / 编辑响应不含 stats） */
export interface ChannelItem {
  id: number;
  name: string;
  webhookUrl: string;
  enabled: boolean;
  createdAt: string | null;
  updatedAt: string | null;
  stats?: ChannelStats | null;
}

/** 新建渠道请求体（§5.2：POST /api/job/admin/channels） */
export interface ChannelCreatePayload {
  name: string;
  webhookUrl: string;
  /** 签名密钥（8-64 位，用于 HMAC-SHA256 签名头） */
  secret: string;
  enabled?: boolean;
}

/** 编辑渠道请求体（§5.2：PUT /api/job/admin/channels/{id}，部分更新；secret 缺省/空 = 不变） */
export interface ChannelUpdatePayload {
  name?: string;
  webhookUrl?: string;
  secret?: string;
  enabled?: boolean;
}

/** 测试推送结果状态：SUCCESS / FAILED */
export type ChannelTestStatus = 'SUCCESS' | 'FAILED';

/** 测试推送结果（§5.2：POST /api/job/admin/channels/{id}/test） */
export interface ChannelTestResult {
  status: ChannelTestStatus | string;
  httpStatus: number | null;
  error: string | null;
}

/** 分发事件类型：DELIVERY 分发 / CALLBACK 回传 */
export type ChannelEventKind = 'DELIVERY' | 'CALLBACK';

/** 渠道事件项（§5.2：GET /api/job/admin/channels/{id}/events，分发与回传两表合并分页） */
export interface ChannelEvent {
  kind: ChannelEventKind | string;
  id: number;
  /** 分发：PUBLISH / OFFLINE / PING；回传：VIEW / APPLICATION / CLICK */
  event: string;
  /** 职位 ID（测试推送 PING 为 0） */
  jobId: number | string;
  /** 分发结果：SUCCESS / FAILED；回传无状态为 null */
  status: string | null;
  /** 分发 HTTP 状态码；回传为 null */
  httpStatus: number | null;
  /** 分发为错误信息，回传为 externalRef；均可为 null */
  detail: string | null;
  createdAt: string | null;
}

export interface ChannelEventQuery {
  page: number;
  pageSize: number;
}

function channelPath(id: number | string): string {
  return encodeURIComponent(String(id));
}

/** 渠道列表（§5.2：GET /api/job/admin/channels，按 id 升序，含 stats，不返回 secret） */
export function fetchChannels(): Promise<ChannelItem[]> {
  return get<ChannelItem[]>('/job/admin/channels');
}

/** 新建渠道（§5.2：POST /api/job/admin/channels） */
export function createChannel(payload: ChannelCreatePayload): Promise<ChannelItem> {
  return post<ChannelItem>('/job/admin/channels', payload);
}

/** 编辑渠道（§5.2：PUT /api/job/admin/channels/{id}，部分更新；secret 留空不变） */
export function updateChannel(
  id: number | string,
  payload: ChannelUpdatePayload,
): Promise<ChannelItem> {
  return request<ChannelItem>(`/job/admin/channels/${channelPath(id)}`, {
    method: 'PUT',
    body: payload,
  });
}

/** 删除渠道（§5.2：DELETE /api/job/admin/channels/{id}，级联删除 delivery / callback，成功 data:null） */
export function deleteChannel(id: number | string): Promise<null> {
  return request<null>(`/job/admin/channels/${channelPath(id)}`, { method: 'DELETE' });
}

/** 测试推送（§5.2：POST /api/job/admin/channels/{id}/test，同步发送 PING 并记录一条 delivery） */
export function testChannel(id: number | string): Promise<ChannelTestResult> {
  return post<ChannelTestResult>(`/job/admin/channels/${channelPath(id)}/test`);
}

/** 渠道事件列表（§5.2：GET /api/job/admin/channels/{id}/events?page=&pageSize=，created_at DESC, id DESC） */
export function fetchChannelEvents(
  id: number | string,
  params: ChannelEventQuery,
): Promise<PageResult<ChannelEvent>> {
  return get<PageResult<ChannelEvent>>(`/job/admin/channels/${channelPath(id)}/events`, {
    page: params.page,
    pageSize: params.pageSize,
  });
}
