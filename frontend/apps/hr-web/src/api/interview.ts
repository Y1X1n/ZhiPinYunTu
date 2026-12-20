import { get, post } from '@zpy/shared';
import type { PageResult } from '@zpy/shared';

/**
 * 面试邀约 / AI 面试评估报告 接口（/api/application，见 docs/M2_CONTRACTS.md §1.2）：
 * - POST /api/application/applications/{id}/interview-invites   发起面试邀约（HR）
 * - GET  /api/application/interview-invites?status=&page=&pageSize=  本企业邀约列表（HR）
 * - GET  /api/application/interview-invites/{id}               邀约详情（HR 视角含 seekerName / sessionProgress / report）
 * - POST /api/application/interview-invites/{id}/withdraw      撤回面试邀约（HR 本企业；M6_CONTRACTS §1）
 */
export type InviteStatus =
  | 'PENDING'
  | 'CONFIRMED'
  | 'COMPLETED'
  | 'DECLINED'
  | 'EXPIRED'
  | 'WITHDRAWN';

/** 评估结论（AI-INT-04） */
export type Suggestion = 'HIRE' | 'CONSIDER' | 'NO_HIRE';

/** 投递详情内嵌的最新邀约摘要（GET /api/application/applications/{id} → latestInvite） */
export interface LatestInviteSummary {
  id: number;
  status: InviteStatus;
  confirmDeadline: string | null;
  answerDeadline: string | null;
  questionsReady: boolean;
  reportReady: boolean;
  /** 摘要通常不含 note / focus；如后端附带则展示 */
  note?: string | null;
  focus?: string | null;
}

/** 面试邀约列表项（GET /api/application/interview-invites，HR 视角） */
export interface InterviewInviteListItem {
  id: number;
  applicationId: number;
  jobId?: number;
  jobTitle: string;
  seekerUserId?: number;
  seekerName: string | null;
  status: InviteStatus;
  confirmDeadline: string;
  answerDeadline: string;
  questionsReady: boolean;
  reportReady: boolean;
  createdAt: string;
}

/** 邀约对象（POST .../interview-invites 返回） */
export interface InterviewInvite {
  id: number;
  applicationId: number;
  jobId?: number;
  status: InviteStatus;
  note?: string | null;
  focus?: string | null;
  confirmDeadline: string;
  answerDeadline: string;
  questionsReady?: boolean;
  reportReady?: boolean;
  createdAt?: string;
  updatedAt?: string | null;
}

/** POST /api/application/applications/{id}/interview-invites 请求体（时间 ISO-8601；均可选，留空用后端默认） */
export interface CreateInterviewInvitePayload {
  note?: string | null;
  focus?: string | null;
  confirmDeadline?: string;
  answerDeadline?: string;
}

/** HR 视角邀约详情内会话进度（有作答会话时） */
export interface SessionProgress {
  answeredCount: number;
  total: number;
  completedAt?: string | null;
}

/** 报告维度评分 */
export interface ReportDimensionScore {
  dimension: string;
  score: number;
}

/** 逐题评分（score 为对象形态时） */
export interface ReportItemScoreDetail {
  dimension?: string | null;
  score?: number | null;
  comment?: string | null;
}

/** 逐题问答明细（report.items 或 detail.items，兼容平铺 score / comment 或嵌套 score 对象） */
export interface InterviewReportItem {
  index?: number | null;
  question?: string | null;
  dimension?: string | null;
  answer?: string | null;
  followupQuestion?: string | null;
  followupAnswer?: string | null;
  score?: number | ReportItemScoreDetail | null;
  comment?: string | null;
}

/** 逐题评分条目（Mongo interview_sessions.itemScores） */
export interface InterviewReportScoreItem {
  index?: number | null;
  dimension?: string | null;
  score?: number | null;
  comment?: string | null;
  coveredPoints?: string[] | null;
}

/** AI 面试评估报告（Mongo 会话文档 report 字段 + 兼容附带的逐题明细） */
export interface InterviewReport {
  overallScore?: number | null;
  dimensionScores?: ReportDimensionScore[] | null;
  strengths?: string[] | null;
  risks?: string[] | null;
  suggestion?: Suggestion | string | null;
  summary?: string | null;
  /** 部分实现会把逐题问答附在 report.items 中 */
  items?: InterviewReportItem[] | null;
  itemScores?: InterviewReportScoreItem[] | null;
}

/** 邀约详情（GET /api/application/interview-invites/{id}，HR 视角） */
export interface InterviewInviteDetail {
  id: number;
  applicationId: number;
  jobTitle: string;
  companyName?: string | null;
  status: InviteStatus;
  note: string | null;
  focus: string | null;
  confirmDeadline: string;
  answerDeadline: string;
  questionsReady: boolean;
  reportReady: boolean;
  createdAt: string;
  updatedAt?: string | null;
  /** HR 视角附带：候选人姓名（简历快照 basic.name） */
  seekerName?: string | null;
  /** HR 视角附带：作答进度（无会话时为 null） */
  sessionProgress?: SessionProgress | null;
  /** 仅 reportReady=true 时附报告，否则为 null */
  report?: InterviewReport | null;
  /** 兼容：部分实现把会话问答明细 / 逐题评分放在详情顶层 */
  items?: InterviewReportItem[] | null;
  itemScores?: InterviewReportScoreItem[] | null;
}

export interface InterviewInvitesQuery {
  status?: InviteStatus;
  page?: number;
  pageSize?: number;
}

/** 发起面试邀约（投递须为 TO_REVIEW/CHATTING，或 INVITED 且最新邀约为 DECLINED/EXPIRED/WITHDRAWN） */
export function createInterviewInvite(
  applicationId: number | string,
  payload: CreateInterviewInvitePayload,
): Promise<InterviewInvite> {
  return post<InterviewInvite>(
    `/application/applications/${applicationId}/interview-invites`,
    payload,
  );
}

/** 本企业面试邀约分页列表（可按状态筛选） */
export function fetchInterviewInvites(
  query: InterviewInvitesQuery = {},
): Promise<PageResult<InterviewInviteListItem>> {
  return get<PageResult<InterviewInviteListItem>>('/application/interview-invites', {
    status: query.status,
    page: query.page ?? 1,
    pageSize: query.pageSize ?? 10,
  });
}

/** 面试邀约详情（HR 视角：含 seekerName / sessionProgress，reportReady=true 时附 report） */
export function fetchInterviewInviteDetail(id: number | string): Promise<InterviewInviteDetail> {
  return get<InterviewInviteDetail>(`/application/interview-invites/${id}`);
}

/** 撤回面试邀约（HR 本企业；仅 PENDING/CONFIRMED 且投递未进入面试中；M6_CONTRACTS §1） */
export function withdrawInterviewInvite(id: number | string): Promise<InterviewInvite> {
  return post<InterviewInvite>(`/application/interview-invites/${id}/withdraw`);
}
