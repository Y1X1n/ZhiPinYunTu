import { get, post, request } from '@zpy/shared';
import type { PageResult } from '@zpy/shared';
import type {
  EntityId,
  FavoriteJobItem,
  FavoriteToggleResult,
  JobCard,
  JobDetail,
  JobSort,
  RecommendResult,
} from './types';

/** GET /api/job/jobs/search 查询参数 */
export interface JobSearchQuery {
  keyword?: string;
  city?: string;
  category?: string;
  workType?: string;
  salaryMin?: number;
  salaryMax?: number;
  experience?: string;
  education?: string;
  sort?: JobSort;
  page?: number;
  pageSize?: number;
}

/** GET /api/job/favorites/mine 查询参数 */
export interface MyFavoritesQuery {
  page?: number;
  pageSize?: number;
}

/** GET /api/job/jobs/search：公开职位搜索（ES，仅 PUBLISHED） */
export function searchJobs(query: JobSearchQuery): Promise<PageResult<JobCard>> {
  return get<PageResult<JobCard>>('/job/jobs/search', {
    keyword: query.keyword?.trim() || undefined,
    city: query.city?.trim() || undefined,
    category: query.category?.trim() || undefined,
    workType: query.workType?.trim() || undefined,
    salaryMin: query.salaryMin,
    salaryMax: query.salaryMax,
    experience: query.experience?.trim() || undefined,
    education: query.education?.trim() || undefined,
    sort: query.sort ?? 'latest',
    page: query.page ?? 1,
    pageSize: query.pageSize ?? 10,
  });
}

/** GET /api/job/jobs/{id}：公开职位详情（仅 PUBLISHED 可见，否则 40002） */
export function getJobDetail(id: EntityId): Promise<JobDetail> {
  return get<JobDetail>(`/job/jobs/${encodeURIComponent(String(id))}`);
}

/** GET /api/job/jobs/recommend?limit=10：求职者个性化推荐（SEEKER） */
export function getRecommendJobs(limit = 10): Promise<RecommendResult> {
  return get<RecommendResult>('/job/jobs/recommend', { limit });
}

/**
 * POST /api/job/jobs/{jobId}/favorite：收藏职位（M4_CONTRACTS §1）。
 * 幂等（已收藏直接成功）；职位不存在 40010；职位非 PUBLISHED 40002。
 */
export function favoriteJob(jobId: EntityId): Promise<FavoriteToggleResult> {
  return post<FavoriteToggleResult>(`/job/jobs/${encodeURIComponent(String(jobId))}/favorite`);
}

/** DELETE /api/job/jobs/{jobId}/favorite：取消收藏（幂等；返回 `{jobId, favorited: false}`） */
export function unfavoriteJob(jobId: EntityId): Promise<FavoriteToggleResult> {
  return request<FavoriteToggleResult>(`/job/jobs/${encodeURIComponent(String(jobId))}/favorite`, {
    method: 'DELETE',
  });
}

/** GET /api/job/favorites/mine：本人收藏列表（按收藏时间倒序，含已下线职位；id 即职位 id） */
export function getMyFavorites(query: MyFavoritesQuery = {}): Promise<PageResult<FavoriteJobItem>> {
  return get<PageResult<FavoriteJobItem>>('/job/favorites/mine', {
    page: query.page ?? 1,
    pageSize: query.pageSize ?? 10,
  });
}
