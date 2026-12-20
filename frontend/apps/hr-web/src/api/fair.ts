import { get, post, request } from '@zpy/shared';
import type { PageResult } from '@zpy/shared';
import type { JobStatus } from './job';

/**
 * 招聘会服务接口（/api/fair，见 docs/M3_CONTRACTS.md §1）：
 * - GET    /api/fair/fairs?type=&page=&pageSize=      已发布招聘会列表（公开）
 * - GET    /api/fair/fairs/{id}/my-fair                HR 视角招聘会详情（含本企业报名状态）
 * - POST   /api/fair/fairs/{id}/apply                 报名参展（认证通过企业）
 * - GET    /api/fair/my-fairs?page=&pageSize=          本企业招聘会报名记录
 * - POST   /api/fair/fairs/{fairId}/jobs               关联本企业招聘中职位
 * - DELETE /api/fair/fairs/{fairId}/jobs/{jobId}       解除职位关联
 */
export type FairType = 'CAMPUS' | 'SOCIAL';
export type FairStatus = 'DRAFT' | 'PUBLISHED' | 'OFFLINE';
export type ParticipationStatus = 'PENDING' | 'APPROVED' | 'REJECTED';

/** 招聘会概要（GET /api/fair/fairs 列表项） */
export interface FairSummary {
  id: number;
  title: string;
  type: FairType;
  startAt: string;
  endAt: string;
  location: string | null;
  onlineUrl: string | null;
  description: string | null;
  coverUrl: string | null;
  /** 已通过审核的参展企业数 */
  companyCount: number;
}

/** 招聘会信息（my-fair → fair：公开字段 + 招聘会状态） */
export interface FairInfo extends FairSummary {
  status: FairStatus;
}

/** 已关联职位（my-fair → jobs，取自 job-service 内部快照） */
export interface FairJobLink {
  jobId: number;
  title: string;
  status: JobStatus;
}

/** 本企业参展报名状态（my-fair → participation） */
export interface FairParticipation {
  status: ParticipationStatus;
  rejectReason: string | null;
  /** 兼容后端可能将关联职位内嵌于 participation 的实现（契约中 jobs 位于 my-fair 顶层） */
  jobs?: FairJobLink[] | null;
}

/** GET /api/fair/fairs/{fairId}/my-fair 返回（HR 视角） */
export interface MyFairDetail {
  fair: FairInfo;
  participation: FairParticipation | null;
  /** 本企业已关联的职位（契约 §1：顶层 jobs） */
  jobs?: FairJobLink[] | null;
}

/** 报名记录（POST /api/fair/fairs/{id}/apply 返回） */
export interface FairParticipationRecord {
  id: number;
  fairId: number;
  companyId: number;
  companyName: string | null;
  status: ParticipationStatus;
  rejectReason: string | null;
  createdAt: string;
}

/** 本企业招聘会报名记录（GET /api/fair/my-fairs 列表项） */
export interface MyFairItem {
  fairId: number;
  title: string;
  type: FairType;
  startAt: string;
  endAt: string;
  location: string | null;
  onlineUrl: string | null;
  fairStatus: FairStatus;
  participationStatus: ParticipationStatus;
  rejectReason: string | null;
}

/** 关联 / 解除职位返回 */
export interface FairJobResult {
  fairId: number;
  jobId: number;
}

export interface FairsQuery {
  type?: FairType;
  page?: number;
  pageSize?: number;
}

export interface MyFairsQuery {
  page?: number;
  pageSize?: number;
}

/** 已发布招聘会分页列表（后端按 start_at DESC） */
export function fetchFairs(query: FairsQuery = {}): Promise<PageResult<FairSummary>> {
  return get<PageResult<FairSummary>>('/fair/fairs', {
    type: query.type,
    page: query.page ?? 1,
    pageSize: query.pageSize ?? 10,
  });
}

/** HR 视角招聘会详情（含本企业报名状态与已关联职位） */
export function fetchMyFairDetail(fairId: number | string): Promise<MyFairDetail> {
  return get<MyFairDetail>(`/fair/fairs/${fairId}/my-fair`);
}

/** 报名参展（成功返回 PENDING 报名记录；错误 30001 未认证 / 40012 未入驻 / 42004 已报名） */
export function applyFair(fairId: number | string): Promise<FairParticipationRecord> {
  return post<FairParticipationRecord>(`/fair/fairs/${fairId}/apply`);
}

/** 本企业招聘会报名记录分页列表 */
export function fetchMyFairs(query: MyFairsQuery = {}): Promise<PageResult<MyFairItem>> {
  return get<PageResult<MyFairItem>>('/fair/my-fairs', {
    page: query.page ?? 1,
    pageSize: query.pageSize ?? 10,
  });
}

/** 关联职位到招聘会（需报名已通过审核，职位须为本企业招聘中职位；已关联幂等） */
export function addFairJob(fairId: number | string, jobId: number): Promise<FairJobResult> {
  return post<FairJobResult>(`/fair/fairs/${fairId}/jobs`, { jobId });
}

/** 解除本企业职位与招聘会的关联（无关联时幂等成功） */
export function removeFairJob(fairId: number | string, jobId: number): Promise<FairJobResult> {
  return request<FairJobResult>(`/fair/fairs/${fairId}/jobs/${jobId}`, { method: 'DELETE' });
}
