import { get, post } from '@zpy/shared';
import type { PageResult } from '@zpy/shared';
import type { ApplicationDetail, ApplicationListItem, ApplyPayload, EntityId } from './types';

/** POST /api/application/applications：投递简历（body {jobId, resumeId}） */
export function applyForJob(payload: ApplyPayload): Promise<ApplicationDetail> {
  return post<ApplicationDetail>('/application/applications', payload);
}

/** GET /api/application/applications/mine：本人投递分页列表（不含匹配评分） */
export function getMyApplications(params: {
  page?: number;
  pageSize?: number;
}): Promise<PageResult<ApplicationListItem>> {
  return get<PageResult<ApplicationListItem>>('/application/applications/mine', {
    page: params.page ?? 1,
    pageSize: params.pageSize ?? 10,
  });
}

/** GET /api/application/applications/{id}：投递详情（候选人视角，不含评分与理由） */
export function getApplicationDetail(id: EntityId): Promise<ApplicationDetail> {
  return get<ApplicationDetail>(`/application/applications/${encodeURIComponent(String(id))}`);
}
