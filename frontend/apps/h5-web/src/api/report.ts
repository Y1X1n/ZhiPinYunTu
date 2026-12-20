import { post } from '@zpy/shared';
import type { EntityId, ReportJobPayload, ReportJobResult } from './types';

/**
 * POST /api/job/jobs/{id}/report：举报职位（M3_CONTRACTS §3，登录任意角色）。
 * body `{reason*, detail?}`；同用户同职位已有 PENDING 举报时幂等返回已有记录。
 */
export function reportJob(id: EntityId, payload: ReportJobPayload): Promise<ReportJobResult> {
  const detail = payload.detail?.trim();
  return post<ReportJobResult>(`/job/jobs/${encodeURIComponent(String(id))}/report`, {
    reason: payload.reason.trim(),
    detail: detail || undefined,
  });
}
