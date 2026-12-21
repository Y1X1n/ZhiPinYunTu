/**
 * 应聘端业务类型定义（严格对齐 docs/M1_CONTRACTS.md §3–§6、docs/M2_CONTRACTS.md §0–§1
 * 与 docs/M3_CONTRACTS.md §1/§3/§5）。
 * 枚举值使用后端英文大写，中文文案由 `src/utils/constants.ts` 统一映射。
 */

/** 实体主键：后端 Long 既可能序列化为数字，也可能被路由/字符串化，统一兼容 */
export type EntityId = number | string;

/* ============================== 简历（§5） ============================== */

/** 工作类型：全职 / 兼职 / 实习 */
export type WorkType = 'FULL_TIME' | 'PART_TIME' | 'INTERN';

/** 简历诊断问题严重程度 */
export type DiagnosisSeverity = 'HIGH' | 'MEDIUM' | 'LOW';

/**
 * 简历可见性（M4_CONTRACTS §2）：
 * APPLICATIONS_ONLY 仅投递时可见（默认，缺省视同）；OPEN_TO_RECOMMEND 允许 HR 在人才搜索中发现。
 */
export type ResumeVisibility = 'APPLICATIONS_ONLY' | 'OPEN_TO_RECOMMEND';

/** PUT /api/resume/resumes/{id}/visibility 返回结构 */
export interface ResumeVisibilityResult {
  id: string;
  visibility: ResumeVisibility;
}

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
  /** M4 新增：可见性（缺省视同 APPLICATIONS_ONLY；不随 PUT 更新，走专门的可见性接口） */
  visibility?: ResumeVisibility | null;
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

export type RecommendStrategy = 'INTENT_MATCH' | 'LATEST' | 'VECTOR_MATCH';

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
  /** M2 新增：该投递对应的沟通会话 id（HR 尚未发起沟通时为空） */
  conversationId?: EntityId | null;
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

/* ============================== 通知偏好（M8 §3.2） ============================== */

/** 通知分类（固定 5 类，顺序固定） */
export type NotificationCategory = 'APPLICATION' | 'OFFER' | 'MESSAGE' | 'COMPANY' | 'SYSTEM';

/** GET / PUT /api/notify/preferences 返回项 */
export interface NotificationPreference {
  category: NotificationCategory | string;
  name: string;
  description?: string | null;
  enabled: boolean;
}

/** PUT /api/notify/preferences 单项更新 */
export interface NotificationPreferenceItem {
  category: NotificationCategory | string;
  enabled: boolean;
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

/* ============================== 面试邀约（M2 §1.2） ============================== */

export type InterviewInviteStatus =
  | 'PENDING'
  | 'CONFIRMED'
  | 'DECLINED'
  | 'COMPLETED'
  | 'EXPIRED'
  | 'WITHDRAWN';

/** GET /api/application/interview-invites/mine 列表项（不含报告/评分） */
export interface InterviewInviteItem {
  id: EntityId;
  applicationId: EntityId;
  jobTitle: string;
  companyName?: string | null;
  status: InterviewInviteStatus | string;
  note?: string | null;
  focus?: string | null;
  confirmDeadline?: string | null;
  answerDeadline?: string | null;
  questionsReady?: boolean;
  reportReady?: boolean;
  createdAt?: string | null;
}

/* ============================== AI 面试（M2 §1.3） ============================== */

/** 当前待作答题目 */
export interface InterviewQuestion {
  index: number;
  text: string;
  dimension: string;
  /** 仅当前题已答主问题且待答追问时出现 */
  followupQuestion?: string | null;
}

/** POST /api/application/interviews/{inviteId}/start 与 GET .../session 返回的会话视图 */
export interface InterviewSessionView {
  inviteId: EntityId;
  status: 'IN_PROGRESS' | 'COMPLETED' | 'EXPIRED' | string;
  total: number;
  currentIndex?: number;
  answeredCount?: number;
  currentQuestion?: InterviewQuestion | null;
  completedAt?: string | null;
}

/** POST /api/application/interviews/{inviteId}/answers 请求体 */
export interface InterviewAnswerPayload {
  questionIndex: number;
  text: string;
  isFollowup?: boolean;
}

/** POST /api/application/interviews/{inviteId}/answers 响应（FOLLOW_UP / NEXT / 完成） */
export interface InterviewAnswerResult {
  action: 'FOLLOW_UP' | 'NEXT' | string;
  followupQuestion?: string | null;
  completed?: boolean;
  currentIndex?: number;
  total?: number;
  answeredCount?: number;
  currentQuestion?: InterviewQuestion | null;
}

/** POST /api/application/interviews/{inviteId}/transcribe 响应 */
export interface InterviewTranscribeResult {
  text: string;
  audioKey?: string | null;
}

/* ============================== Offer（M2 §1.4） ============================== */

export type OfferStatus = 'SENT' | 'ACCEPTED' | 'DECLINED' | 'EXPIRED';

/** GET /api/application/offers/{id} 返回的 Offer 详情 */
export interface OfferDetail {
  id: EntityId;
  applicationId?: EntityId;
  jobTitle?: string | null;
  companyName?: string | null;
  position?: string | null;
  salaryDetail?: string | null;
  onboardDate?: string | null;
  workLocation?: string | null;
  validUntil?: string | null;
  remark?: string | null;
  status: OfferStatus | string;
  sentAt?: string | null;
  respondedAt?: string | null;
}

/* ============================== 沟通会话（M2 §1.1） ============================== */

/** GET /api/application/conversations/mine 列表项 */
export interface ConversationItem {
  id: EntityId;
  applicationId?: EntityId;
  jobTitle?: string | null;
  companyName?: string | null;
  peerName?: string | null;
  lastMessagePreview?: string | null;
  lastMessageAt?: string | null;
  unreadCount?: number | null;
}

/** 会话中的单条消息 */
export interface ChatMessage {
  id: EntityId;
  conversationId?: EntityId;
  senderId: EntityId;
  senderRole?: string | null;
  content: string;
  isRead?: boolean;
  createdAt?: string | null;
}

/** GET /api/application/conversations/{id}/messages 响应 */
export interface ChatMessagesResult {
  items: ChatMessage[];
  latestId?: EntityId | null;
}

/* ============================== 求职助手 AI 问答（M3 §5） ============================== */

/** 问答消息角色（与后端 AI-QA 接口约束一致） */
export type QaRole = 'user' | 'assistant';

/** POST /api/ai/qa/chat 单条历史消息 */
export interface QaChatMessage {
  role: QaRole;
  content: string;
}

/** POST /api/ai/qa/chat 可选上下文（如当前页面 / 简历 / 职位摘要） */
export interface QaChatContext {
  page?: string;
  resume?: Record<string, unknown>;
  job?: Record<string, unknown>;
}

/** POST /api/ai/qa/chat 请求体（messages 非空、最后一条 role=user、≤20 条、单条 ≤2000 字） */
export interface QaChatRequest {
  messages: QaChatMessage[];
  context?: QaChatContext;
}

/** POST /api/ai/qa/chat 响应 */
export interface QaChatResult {
  reply: string;
  suggestions?: string[];
}

/* ============================== 招聘会（M3 §1） ============================== */

/** 招聘会类型：CAMPUS 校园招聘会 / SOCIAL 社会招聘会 */
export type FairType = 'CAMPUS' | 'SOCIAL';

/** 公开招聘会列表项（GET /api/fair/fairs，仅 PUBLISHED） */
export interface FairListItem {
  id: EntityId;
  title: string;
  type: FairType | string;
  startAt: string;
  endAt: string;
  location?: string | null;
  onlineUrl?: string | null;
  description?: string | null;
  coverUrl?: string | null;
  /** APPROVED 参展企业数 */
  companyCount?: number | null;
}

/** 招聘会参展企业（GET /api/fair/fairs/{id} 的 companies 项） */
export interface FairCompany {
  companyId: EntityId;
  companyName?: string | null;
}

/**
 * 招聘会关联职位：契约字段与 `JobCard` 完全对齐
 * （id/title/companyName/city/category/workType/salaryMin/salaryMax/salaryNegotiable/experience/education），
 * 可直接复用 `components/JobCard.vue`。
 */
export type FairJob = JobCard;

/** 公开招聘会详情（GET /api/fair/fairs/{id}；仅 PUBLISHED，否则 42001） */
export interface FairDetail {
  id: EntityId;
  title: string;
  type: FairType | string;
  startAt: string;
  endAt: string;
  location?: string | null;
  onlineUrl?: string | null;
  description?: string | null;
  coverUrl?: string | null;
  companies: FairCompany[];
  jobs: FairJob[];
}

/* ============================== 职位举报（M3 §3） ============================== */

/** POST /api/job/jobs/{id}/report 请求体（reason 1–100 字；detail 选填） */
export interface ReportJobPayload {
  reason: string;
  detail?: string;
}

/** POST /api/job/jobs/{id}/report 响应（同用户同职位已有 PENDING 举报时幂等返回已有记录） */
export interface ReportJobResult {
  id: EntityId;
  jobId: EntityId;
  status: string;
}

/* ============================== 收藏职位（M4 §1） ============================== */

/** POST / DELETE /api/job/jobs/{jobId}/favorite 响应 */
export interface FavoriteToggleResult {
  jobId: EntityId;
  favorited: boolean;
}

/**
 * GET /api/job/favorites/mine 列表项（按收藏时间倒序，含已下线职位）。
 * 注意：`id` 字段即职位 id（jobId）；`status` 原样返回（PUBLISHED / PAUSED / OFFLINE 等）。
 */
export interface FavoriteJobItem {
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
  status?: string | null;
  favoritedAt?: string | null;
}

/* ============================== 平台公告（M7 §2.3） ============================== */

/** 公告类型：NOTICE 公告 / BANNER 横幅 */
export type AnnouncementType = 'NOTICE' | 'BANNER';

/** 生效公告（GET /api/user/announcements/active 返回项） */
export interface ActiveAnnouncement {
  id: EntityId;
  title: string;
  content: string;
  type: AnnouncementType;
  /** 站内链接以 `/` 开头，站外链接以 `http://` / `https://` 开头 */
  linkUrl?: string | null;
  startAt?: string | null;
  endAt?: string | null;
}
