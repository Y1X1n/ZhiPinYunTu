import { get } from '@zpy/shared';
import type { PageResult } from '@zpy/shared';
import type { EntityId, FairDetail, FairListItem } from './types';

/** GET /api/fair/fairs 查询参数 */
export interface FairListQuery {
  /** CAMPUS / SOCIAL，缺省不过滤 */
  type?: string;
  page?: number;
  pageSize?: number;
}

/** GET /api/fair/fairs?type=&page=&pageSize=10：公开招聘会分页列表（仅 PUBLISHED，start_at DESC） */
export function listFairs(query: FairListQuery = {}): Promise<PageResult<FairListItem>> {
  return get<PageResult<FairListItem>>('/fair/fairs', {
    type: query.type?.trim() || undefined,
    page: query.page ?? 1,
    pageSize: query.pageSize ?? 10,
  });
}

/** GET /api/fair/fairs/{id}：公开招聘会详情（仅 PUBLISHED，否则 42001 FAIR_NOT_FOUND） */
export function getFairDetail(id: EntityId): Promise<FairDetail> {
  return get<FairDetail>(`/fair/fairs/${encodeURIComponent(String(id))}`);
}
