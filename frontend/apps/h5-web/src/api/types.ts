/**
 * 应聘端业务类型定义（严格对齐 docs/M1_CONTRACTS.md §3–§6）。
 * 枚举值使用后端英文大写，中文文案由 `src/utils/constants.ts` 统一映射。
 */

/** 实体主键：后端 Long 既可能序列化为数字，也可能被路由/字符串化，统一兼容 */
export type EntityId = number | string;

/* ============================== 简历（§5） ============================== */

/** 工作类型：全职 / 兼职 / 实习 */
export type WorkType = 'FULL_TIME' | 'PART_TIME' | 'INTERN';

/** 简历诊断问题严重程度 */
export type DiagnosisSeverity = 'HIGH' | 'MEDIUM' | 'LOW';

export interface ResumeBasic {
  name?: string | null;
  phone?: string | null;
  email?: string | null;
  gender?: string | null;
  birthday?: string | null;
}

export interface ResumeIntent {
  expectedCity?: string | null;
  expectedCategory?: string | null;
  expectedSalaryMin?: number | null;
  expectedSalaryMax?: number | null;
  workType?: WorkType | string | null;
}

export interface ResumeEducation {
  school?: string | null;
  major?: string | null;
  degree?: string | null;
  startDate?: string | null;
  endDate?: string | null;
}

export interface ResumeExperience {
  company?: string | null;
  title?: string | null;
  startDate?: string | null;
  endDate?: string | null;
  description?: string | null;
}

export interface ResumeProject {
  name?: string | null;
  role?: string | null;
  startDate?: string | null;
  endDate?: string | null;
  description?: string | null;
}

export interface ResumeAttachment {
  fileKey: string;
  fileName: string;
}

export interface DiagnosisIssue {
  severity: DiagnosisSeverity | string;
  field: string;
  message: string;
}

export interface DiagnosisSuggestion {
  field: string;
  suggestion: string;
}

/** POST /api/resume/resumes/{id}/diagnose 返回结构（§5、AI-PRS-02） */
export interface ResumeDiagnosis {
  completenessScore: number;
  issues: DiagnosisIssue[];
  suggestions: DiagnosisSuggestion[];
  matchAdvice: string;
  summary: string;
}

/**
 * 简历文档（Mongo 集合 resumes）。
 * 后端返回的主键字段可能为 `id` 或 `_id`，读取时统一走 `getResumeId()`。
 */
export interface Resume {
  id?: string;
  _id?: string;
  userId?: number;
  isDefault?: boolean;
  basic?: ResumeBasic | null;
  intent?: ResumeIntent | null;
  educations?: ResumeEducation[] | null;
  experiences?: ResumeExperience[] | null;
  projects?: ResumeProject[] | null;
  skills?: string[] | null;
  selfEvaluation?: string | null;
  attachment?: ResumeAttachment | null;
  lastDiagnosis?: ResumeDiagnosis | null;
  diagnosedAt?: string | null;
  createdAt?: string | null;
  updatedAt?: string | null;
}

/** POST / PUT /api/resume/resumes 请求体：简历中除 `_id/userId/isDefault` 外的字段集合 */
export interface ResumePayload {
  basic: ResumeBasic;
  intent: ResumeIntent;
  educations: ResumeEducation[];
  experiences: ResumeExperience[];
  projects: ResumeProject[];
  skills: string[];
  selfEvaluation: string;
  attachment?: ResumeAttachment | null;
  lastDiagnosis?: ResumeDiagnosis | null;
  diagnosedAt?: string | null;
}

/** AI 解析出的简历字段（POST /api/resume/attachments 返回的 parsed，不落库） */
export interface ResumeParsed {
  basic?: ResumeBasic | null;
  intent?: ResumeIntent | null;
  educations?: ResumeEducation[] | null;
  experiences?: ResumeExperience[] | null;
  projects?: ResumeProject[] | null;
  skills?: string[] | null;
  selfEvaluation?: string | null;
}

/** POST /api/resume/attachments 返回结构 */
export interface ResumeAttachmentParseResult {
  fileKey: string;
  fileName: string;
  parsed: ResumeParsed;
}

/* ============================== 职位（§4） ============================== */

export type JobSort = 'latest' | 'relevance';

/** 职位卡片（ES 搜索结果 / 推荐结果项） */
export interface JobCard {
  id: EntityId;
  title: string;
  companyId?: EntityId | null;
  companyName?: string | null;
  city?: string | null;
  category?: string | null;
  workType?: string | null;
  salaryMin?: number | null;
  salaryMax?: number | null;
  salaryNegotiable?: boolean | null;
  experience?: string | null;
  education?: string | null;
  createdAt?: string | null;
}

/** 岗位画像维度（AI-JOB-01：weight 为 0-1 的权重） */
export interface JobProfileDimension {
  name: string;
  weight: number;
  requirement: string;
}

/** 岗位画像（AI-JOB-01） */
export interface JobProfile {
  skills?: string[] | null;
  dimensions?: JobProfileDimension[] | null;
  summary?: string | null;
}

/** 职位详情（GET /api/job/jobs/{id}） */
export interface JobDetail extends JobCard {
  headcount?: number | null;
  description?: string | null;
  profile?: JobProfile | null;
  status?: string | null;
  viewCount?: number | null;
  applyCount?: number | null;
}

export type RecommendStrategy = 'INTENT_MATCH' | 'LATEST';

/** 推荐职位响应（GET /api/job/jobs/recommend） */
export interface RecommendResult {
  items: JobCard[];
  strategy: RecommendStrategy | string;
}

/* ============================== 投递（§6） ============================== */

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

/** POST /api/application/applications 请求体 */
export interface ApplyPayload {
  jobId: EntityId;
  resumeId: string;
}

/** 本人投递列表项（GET /api/application/applications/mine；不返回评分字段） */
export interface ApplicationListItem {
  id: EntityId;
  jobId: EntityId;
  jobTitle: string;
  companyName?: string | null;
  status: ApplicationStatus | string;
  matchStatus?: MatchStatus | string | null;
  createdAt?: string | null;
  updatedAt?: string | null;
}

/** 投递状态时间线节点 */
export interface ApplicationTimelineNode {
  fromStatus?: ApplicationStatus | string | null;
  toStatus: ApplicationStatus | string;
  operatorType?: string | null;
  remark?: string | null;
  createdAt: string;
}

/** 投递详情（GET /api/application/applications/{id}，候选人视角不含匹配评分） */
export interface ApplicationDetail {
  id: EntityId;
  jobId: EntityId;
  jobTitle: string;
  companyName?: string | null;
  status: ApplicationStatus | string;
  matchStatus?: MatchStatus | string | null;
  resumeSnapshot?: unknown;
  timeline?: ApplicationTimelineNode[] | null;
  createdAt?: string | null;
  updatedAt?: string | null;
}

/* ============================== 站内信（§3） ============================== */

export interface NotificationItem {
  id: EntityId;
  type?: string | null;
  title: string;
  content?: string | null;
  channel?: string | null;
  isRead: boolean;
  createdAt?: string | null;
}

export interface UnreadCountResult {
  count: number;
}

/* ============================== 企业主页（§2） ============================== */

export interface CompanyPublic {
  id: EntityId;
  name: string;
  industry?: string | null;
  scale?: string | null;
  city?: string | null;
  address?: string | null;
  description?: string | null;
  logoUrl?: string | null;
}
