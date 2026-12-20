import { get, post } from '@zpy/shared';
import type { PageResult } from '@zpy/shared';

/**
 * 职位举报处理管理端接口（M3_CONTRACTS §3 举报与处置）：
 * - 列表：GET /api/job/admin/reports?status=&page=&pageSize=
 * - 处置：POST /api/job/admin/reports/{id}/handle
 */

/** 举报状态（§3 reports.status：PENDING / RESOLVED / DISMISSED） */
export type ReportStatus = 'PENDING' | 'RESOLVED' | 'DISMISSED';

/** 处置动作（§3 handle body.action） */
export type ReportHandleAction = 'RESOLVE' | 'DISMISS';

/** GET /api/job/admin/reports 列表项（§3） */
export interface JobReportItem {
  id: number;
  jobId: number;
  jobTitle: string | null;
  reporterUserId: number | null;
  reason: string;
  detail: string | null;
  status: ReportStatus | string;
  createdAt: string | null;
  handledBy: number | null;
  handleNote: string | null;
  handledAt: string | null;
}

export interface AdminReportListParams {
  status: ReportStatus;
  page: number;
  pageSize: number;
}

/** 举报列表（§3：GET /api/job/admin/reports?status=PENDING&page=&pageSize=，created_at DESC） */
export function fetchAdminReports(
  params: AdminReportListParams,
): Promise<PageResult<JobReportItem>> {
  return get<PageResult<JobReportItem>>('/job/admin/reports', {
    status: params.status,
    page: params.page,
    pageSize: params.pageSize,
  });
}

/**
 * 处置举报请求体（§3）：
 * - RESOLVE：置 RESOLVED；offlineJob === true 且职位为 PUBLISHED/PAUSED 时执行下架；
 * - DISMISS：置 DISMISSED。
 */
export interface ReportHandlePayload {
  action: ReportHandleAction;
  offlineJob?: boolean;
  note?: string;
}

/** 处置举报（§3：POST /api/job/admin/reports/{id}/handle；不存在 40060、非 PENDING 40061） */
export function handleAdminReport(
  id: number | string,
  payload: ReportHandlePayload,
): Promise<JobReportItem> {
  return post<JobReportItem>(
    `/job/admin/reports/${encodeURIComponent(String(id))}/handle`,
    payload,
  );
}
