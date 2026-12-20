import { get, post } from '@zpy/shared';
import type { PageResult } from '@zpy/shared';
import type { LatestInviteSummary } from './interview';
import type { OfferSummary } from './offer';

/**
 * 投递服务 HR 接口（/api/application，见 docs/M1_CONTRACTS.md §6、docs/M2_CONTRACTS.md §1.5）：
 * - GET  /api/application/applications?jobId=&status=&page=&pageSize=   本企业候选人列表
 * - GET  /api/application/applications/{id}                            投递详情（HR 视角，含评分与理由 + M2 摘要字段）
 * - POST /api/application/applications/{id}/reject                     标记不合适
 */
export type ApplicationStatus =
  | 'SUBMITTED'
  | 'MATCHING'
  | 'TO_REVIEW'
  | 'CHATTING'
  | 'INVITED'
  | 'INTERVIEWING'
  | 'INTERVIEW_DONE'
  | 'OFFER_SENT'
  | 'ACCEPTED'
  | 'DECLINED'
  | 'OFFER_EXPIRED'
  | 'REJECTED';

export type MatchStatus = 'PENDING' | 'RUNNING' | 'DONE' | 'FAILED';

/** 候选人列表项（GET /api/application/applications） */
export interface ApplicationListItem {
  id: number;
  jobId: number;
  jobTitle: string;
  seekerUserId: number;
  seekerName: string | null;
  status: ApplicationStatus;
  matchStatus: MatchStatus | null;
  matchScore: number | null;
  createdAt: string;
  updatedAt?: string | null;
}

/** 匹配分维度（AI-MTC-02：技能 / 经验 / 学历 / 薪资 / 城市，0-100） */
export interface MatchDimensions {
  skill?: number | null;
  experience?: number | null;
  education?: number | null;
  salary?: number | null;
  city?: number | null;
}

/** 投递状态时间线条目 */
export interface ApplicationTimelineItem {
  id?: number;
  fromStatus: ApplicationStatus | null;
  toStatus: ApplicationStatus;
  operatorType?: string | null;
  remark?: string | null;
  createdAt: string;
}

/** 简历快照：基本信息 */
export interface ResumeBasic {
  name?: string | null;
  phone?: string | null;
  email?: string | null;
  gender?: string | null;
  birthday?: string | null;
}

/** 简历快照：求职意向 */
export interface ResumeIntent {
  expectedCity?: string | null;
  expectedCategory?: string | null;
  expectedSalaryMin?: number | null;
  expectedSalaryMax?: number | null;
  workType?: string | null;
}

/** 简历快照：教育经历 */
export interface ResumeEducation {
  school?: string | null;
  major?: string | null;
  degree?: string | null;
  startDate?: string | null;
  endDate?: string | null;
}

/** 简历快照：工作经历 */
export interface ResumeExperience {
  company?: string | null;
  title?: string | null;
  startDate?: string | null;
  endDate?: string | null;
  description?: string | null;
}

/** 简历快照：项目经历 */
export interface ResumeProject {
  name?: string | null;
  role?: string | null;
  startDate?: string | null;
  endDate?: string | null;
  description?: string | null;
}

/** 投递时固化的简历快照（结构见 M1_CONTRACTS §5） */
export interface ResumeSnapshot {
  basic?: ResumeBasic | null;
  intent?: ResumeIntent | null;
  educations?: ResumeEducation[] | null;
  experiences?: ResumeExperience[] | null;
  projects?: ResumeProject[] | null;
  skills?: string[] | null;
  selfEvaluation?: string | null;
}

/** 投递详情（HR 视角，GET /api/application/applications/{id}） */
export interface ApplicationDetail {
  id: number;
  jobId: number;
  jobTitle: string;
  companyName?: string | null;
  status: ApplicationStatus;
  matchStatus: MatchStatus | null;
  resumeSnapshot: ResumeSnapshot | null;
  timeline: ApplicationTimelineItem[] | null;
  createdAt: string;
  updatedAt?: string | null;
  seekerUserId?: number;
  seekerName?: string | null;
  matchScore: number | null;
  matchDimensions: MatchDimensions | null;
  matchReason: string | null;
  /** M2：该投递的沟通会话 id（尚未发起沟通 / 字段缺失时为 null） */
  conversationId?: number | null;
  /** M2：最新面试邀约摘要（未发起邀约 / 字段缺失时为 null） */
  latestInvite?: LatestInviteSummary | null;
  /** M2：Offer 摘要（未发放 Offer / 字段缺失时为 null） */
  offer?: OfferSummary | null;
}

export interface ApplicationsQuery {
  jobId?: number;
  status?: ApplicationStatus;
  page?: number;
  pageSize?: number;
}

/** 本企业投递候选人分页列表（后端默认按 match_score DESC NULLS LAST, created_at DESC） */
export function fetchApplications(
  query: ApplicationsQuery = {},
): Promise<PageResult<ApplicationListItem>> {
  return get<PageResult<ApplicationListItem>>('/application/applications', {
    jobId: query.jobId,
    status: query.status,
    page: query.page,
    pageSize: query.pageSize,
  });
}

/** 候选人投递详情（HR 视角：含 seekerUserId / matchScore / matchDimensions / matchReason） */
export function fetchApplicationDetail(id: number | string): Promise<ApplicationDetail> {
  return get<ApplicationDetail>(`/application/applications/${id}`);
}

/** 标记不合适（M2 允许状态：TO_REVIEW / CHATTING / INVITED / INTERVIEWING / INTERVIEW_DONE / OFFER_EXPIRED / DECLINED） */
export function rejectApplication(id: number | string, remark?: string): Promise<unknown> {
  const trimmed = remark?.trim();
  return post<unknown>(`/application/applications/${id}/reject`, trimmed ? { remark: trimmed } : {});
}
