import { get } from '@zpy/shared';
import type { PageResult } from '@zpy/shared';

/**
 * 管理端操作日志聚合与中枢任务观测接口（M4_CONTRACTS §3.2、§3.3、§5.3）：
 * - 操作日志：GET /api/analytics/admin/audit-logs?type=&page=&pageSize=
 * - 中枢任务：GET /api/hub/admin/tasks?status=&taskType=&keyword=&page=&pageSize=
 * 请求统一经 `@zpy/shared` 的 request 封装（baseURL `/api`、自动带 token、失败抛 ApiError）。
 */

/** 操作日志来源类型（§3.2 type；M8_CONTRACTS §4.1 追加 USER_WARN / ADMIN_OP；GJ-SEC 追加 TALENT_AUDIT） */
export type AuditLogType =
  | 'COMPANY_AUDIT'
  | 'JOB_REVIEW'
  | 'REPORT_HANDLE'
  | 'USER_STATUS'
  | 'USER_WARN'
  | 'ADMIN_OP'
  | 'TALENT_AUDIT';

/** 操作日志对象类型（§3.2 targetType；M8_CONTRACTS §4.1 追加 SYSTEM；TALENT_AUDIT 为业务 target_type 字符串） */
export type AuditTargetType = 'COMPANY' | 'JOB' | 'REPORT' | 'USER' | 'SYSTEM';

/** GET /api/analytics/admin/audit-logs 列表项（§3.2；id 为跨源唯一字符串，如 "COMPANY_AUDIT-12"） */
export interface AuditLogItem {
  id: string;
  logType: AuditLogType | string;
  /** 操作人用户 ID（SUBMIT 等系统/用户自提交场景可为空） */
  actorId: number | string | null;
  targetType: AuditTargetType | string;
  targetId: number | string | null;
  summary: string | null;
  detail: string | null;
  createdAt: string | null;
}

export interface AuditLogQuery {
  /** 来源类型过滤；空字符串/未传表示全部 */
  type?: AuditLogType | string;
  page: number;
  pageSize: number;
}

/** 操作日志聚合列表（§3.2：GET /api/analytics/admin/audit-logs，跨表只读聚合，created_at DESC） */
export function getAuditLogs(params: AuditLogQuery): Promise<PageResult<AuditLogItem>> {
  return get<PageResult<AuditLogItem>>('/analytics/admin/audit-logs', {
    type: params.type ? params.type : undefined,
    page: params.page,
    pageSize: params.pageSize,
  });
}

/** 中枢任务类型（§3.3 taskType） */
export type HubTaskType = 'MATCH_EVALUATE' | 'INTERVIEW_QUESTIONS' | 'INTERVIEW_EVALUATE';

/** 中枢任务状态（§3.3 status） */
export type HubTaskStatus = 'PENDING' | 'RUNNING' | 'DONE' | 'FAILED';

/** GET /api/hub/admin/tasks 列表项（§3.3） */
export interface HubTaskItem {
  id: number | string;
  taskType: HubTaskType | string;
  bizId: string | number | null;
  status: HubTaskStatus | string;
  retryCount: number | null;
  errorMsg: string | null;
  traceId: string | null;
  /** output 原样 JSON / 对象，可为 null */
  output: unknown;
  createdAt: string | null;
  updatedAt: string | null;
}

export interface HubTaskQuery {
  /** 状态过滤；空字符串/未传表示全部 */
  status?: HubTaskStatus | string;
  /** 任务类型过滤；空字符串/未传表示全部 */
  taskType?: HubTaskType | string;
  /** 关键词：对 bizId 模糊匹配 */
  keyword?: string;
  page: number;
  pageSize: number;
}

/** 中枢任务观测列表（§3.3：GET /api/hub/admin/tasks，created_at DESC） */
export function getHubTasks(params: HubTaskQuery): Promise<PageResult<HubTaskItem>> {
  const keyword = params.keyword?.trim();
  return get<PageResult<HubTaskItem>>('/hub/admin/tasks', {
    status: params.status ? params.status : undefined,
    taskType: params.taskType ? params.taskType : undefined,
    keyword: keyword ? keyword : undefined,
    page: params.page,
    pageSize: params.pageSize,
  });
}
