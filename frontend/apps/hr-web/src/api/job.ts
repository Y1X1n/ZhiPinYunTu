import { get, post, request } from '@zpy/shared';
import type { PageResult } from '@zpy/shared';

/**
 * 职位服务 HR 接口（/api/job，见 docs/M1_CONTRACTS.md §4）：
 * - GET  /api/job/jobs/mine                 本 HR 发布的职位分页列表
 * - POST /api/job/jobs                      新建职位草稿
 * - PUT  /api/job/jobs/{id}                 更新职位（仅 DRAFT / REJECTED）
 * - GET  /api/job/jobs/{id}/manage          本人职位详情（含 description / profile / 最新 review）
 * - POST /api/job/jobs/{id}/generate        AI 生成职位描述与岗位画像
 * - POST /api/job/jobs/{id}/submit          提交发布（内容风控审核）
 * - POST /api/job/jobs/{id}/pause|resume|offline  暂停 / 恢复 / 下线
 */
export type JobStatus =
  | 'DRAFT'
  | 'REVIEWING'
  | 'REJECTED'
  | 'PUBLISHED'
  | 'PAUSED'
  | 'OFFLINE'
  | 'EXPIRED';

export type WorkType = 'FULL_TIME' | 'PART_TIME' | 'INTERN';

/** 岗位画像能力维度（AI-JOB-01） */
export interface JobProfileDimension {
  name: string;
  /** 权重（0-1） */
  weight: number;
  requirement: string;
}

/** 岗位画像（职位 profile 字段） */
export interface JobProfile {
  skills: string[];
  dimensions: JobProfileDimension[];
  summary: string;
}

/** 内容风控审核命中项 */
export interface JobReviewHitItem {
  category?: string | null;
  keyword?: string | null;
  reason?: string | null;
}

/** 职位最新风控审核记录（manage 详情内） */
export interface JobReview {
  riskLevel: 'LOW' | 'MEDIUM' | 'HIGH' | string | null;
  hitItems: JobReviewHitItem[] | null;
  summary: string | null;
  decision: 'APPROVE' | 'REJECT' | string | null;
  reason: string | null;
}

/** 职位卡片（GET /api/job/jobs/mine 列表项） */
export interface JobCard {
  id: number;
  title: string;
  category: string | null;
  city: string | null;
  workType: WorkType | null;
  salaryMin: number | null;
  salaryMax: number | null;
  salaryNegotiable: boolean;
  experience: string | null;
  education: string | null;
  status: JobStatus;
  rejectReason: string | null;
  viewCount: number;
  applyCount: number;
  createdAt: string;
  /** 更新时间（契约职位卡片未强制包含，缺失时前端回退 createdAt） */
  updatedAt?: string | null;
}

/** 职位完整详情（POST / PUT 返回、GET manage 返回） */
export interface JobDetail extends JobCard {
  companyId?: number;
  companyName?: string;
  hrUserId?: number;
  headcount: number | null;
  deadline: string | null;
  description: string | null;
  profile: JobProfile | null;
  /** GET /api/job/jobs/{id}/manage 返回的最新审核记录（兼容 review / latestReview 两种键名） */
  review?: JobReview | null;
  latestReview?: JobReview | null;
}

/** 职位基础字段（POST /api/job/jobs 请求体） */
export interface JobBasePayload {
  title: string;
  category: string | null;
  city: string;
  workType: WorkType | null;
  salaryMin: number | null;
  salaryMax: number | null;
  salaryNegotiable: boolean;
  experience: string | null;
  education: string | null;
  headcount: number | null;
  deadline: string | null;
}

/** PUT /api/job/jobs/{id} 请求体（可改全部字段，含 description / profile） */
export interface JobUpdatePayload extends JobBasePayload {
  description: string | null;
  profile: JobProfile | null;
}

/** POST /api/job/jobs/{id}/generate 返回 */
export interface JobGenerateResult {
  description: string;
  profile: JobProfile;
}

export interface MyJobsQuery {
  status?: JobStatus;
  page?: number;
  pageSize?: number;
}

/** 本 HR 发布的职位分页列表（可按状态筛选） */
export function fetchMyJobs(query: MyJobsQuery = {}): Promise<PageResult<JobCard>> {
  return get<PageResult<JobCard>>('/job/jobs/mine', {
    status: query.status,
    page: query.page,
    pageSize: query.pageSize,
  });
}

/** 创建职位草稿（要求 HR 已有企业资料） */
export function createJob(payload: JobBasePayload): Promise<JobDetail> {
  return post<JobDetail>('/job/jobs', payload);
}

/** 更新职位（仅 DRAFT / REJECTED 可编辑） */
export function updateJob(id: number, payload: JobUpdatePayload): Promise<JobDetail> {
  return request<JobDetail>(`/job/jobs/${id}`, { method: 'PUT', body: payload });
}

/** 本人职位详情（含 description / profile / 最新 review） */
export function fetchJobManage(id: number): Promise<JobDetail> {
  return get<JobDetail>(`/job/jobs/${id}/manage`);
}

/** AI 生成职位描述与岗位画像（结果同时写入职位） */
export function generateJobContent(id: number): Promise<JobGenerateResult> {
  return post<JobGenerateResult>(`/job/jobs/${id}/generate`);
}

/** 提交发布（触发内容风控审核，进入 REVIEWING） */
export function submitJob(id: number): Promise<JobDetail> {
  return post<JobDetail>(`/job/jobs/${id}/submit`);
}

/** 暂停招聘（PUBLISHED → PAUSED） */
export function pauseJob(id: number): Promise<JobDetail> {
  return post<JobDetail>(`/job/jobs/${id}/pause`);
}

/** 恢复招聘（PAUSED → PUBLISHED） */
export function resumeJob(id: number): Promise<JobDetail> {
  return post<JobDetail>(`/job/jobs/${id}/resume`);
}

/** 下线职位（PUBLISHED / PAUSED → OFFLINE） */
export function offlineJob(id: number): Promise<JobDetail> {
  return post<JobDetail>(`/job/jobs/${id}/offline`);
}
