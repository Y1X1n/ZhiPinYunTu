import { get, post } from '@zpy/shared';
import type { PageResult } from '@zpy/shared';

/**
 * 管理端业务接口（M1_CONTRACTS §2、§4、§9.3）：
 * - 企业认证审核：/api/company/admin/audits...
 * - 职位内容风控：/api/job/admin/reviews...、/api/job/admin/jobs...
 * 请求统一经 `@zpy/shared` 的 request 封装（baseURL `/api`、自动带 token、失败抛 ApiError）。
 */

type UnknownRecord = Record<string, unknown>;

function isRecord(value: unknown): value is UnknownRecord {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function asString(value: unknown): string | null {
  if (typeof value === 'string') {
    return value;
  }
  if (typeof value === 'number' && Number.isFinite(value)) {
    return String(value);
  }
  return null;
}

function asNumber(value: unknown): number | null {
  if (typeof value === 'number' && Number.isFinite(value)) {
    return value;
  }
  if (typeof value === 'string' && value.trim() !== '' && Number.isFinite(Number(value))) {
    return Number(value);
  }
  return null;
}

function asBoolean(value: unknown): boolean | null {
  if (typeof value === 'boolean') {
    return value;
  }
  return null;
}

/* ========================================================================== */
/* 企业认证审核（company-service §2 / §9.3）                                     */
/* ========================================================================== */

/** 企业认证状态（§2 certStatus） */
export type CertStatus = 'DRAFT' | 'REVIEWING' | 'APPROVED' | 'REJECTED';

/** 认证审核列表 Tab 可选状态（§9.3：待审核 / 已通过 / 已驳回） */
export type AuditTabStatus = 'REVIEWING' | 'APPROVED' | 'REJECTED';

/** GET /api/company/admin/audits 列表项（M6 新增 frozen：企业是否已冻结） */
export interface CompanyAuditListItem {
  id: number;
  name: string;
  creditCode: string | null;
  industry: string | null;
  scale: string | null;
  city: string | null;
  certStatus: CertStatus | string;
  submittedAt: string | null;
  rejectReason: string | null;
  frozen: boolean;
}

/** 公司资质文件（存储 key + 原始文件名） */
export interface CompanyQualFile {
  fileKey: string;
  fileName: string;
}

/** 公司对象（§2 前端/管理端共用；M6 新增冻结字段 frozen / frozenReason / frozenAt） */
export interface CompanyInfo {
  id: number;
  ownerUserId: number;
  name: string;
  creditCode: string | null;
  industry: string | null;
  scale: string | null;
  city: string | null;
  address: string | null;
  description: string | null;
  logoUrl: string | null;
  qualFiles: CompanyQualFile[] | null;
  certStatus: CertStatus | string;
  rejectReason: string | null;
  submittedAt: string | null;
  reviewedAt: string | null;
  createdAt: string | null;
  updatedAt: string | null;
  frozen: boolean;
  frozenReason: string | null;
  frozenAt: string | null;
}

/** 资质文件 + 预签名访问 URL（S3 presignedGetUrl 600s） */
export interface CompanyQualFileUrl {
  fileKey: string;
  fileName: string;
  url: string;
}

/** 审核动作（§2 company_audits.action） */
export type CompanyAuditAction = 'SUBMIT' | 'APPROVE' | 'REJECT';

/** 审核记录（§2 audits 列表项） */
export interface CompanyAuditRecord {
  id: number;
  action: CompanyAuditAction | string;
  reason: string | null;
  auditorId: number | null;
  createdAt: string | null;
}

/** GET /api/company/admin/audits/{companyId} 返回 */
export interface CompanyAuditDetail {
  company: CompanyInfo;
  qualFileUrls: CompanyQualFileUrl[];
  audits: CompanyAuditRecord[];
}

export interface CompanyAuditListParams {
  status: AuditTabStatus | string;
  keyword?: string;
  page: number;
  pageSize: number;
}

/** 企业认证审核列表（§2：GET /api/company/admin/audits，keyword 按企业名称模糊） */
export function fetchCompanyAudits(
  params: CompanyAuditListParams,
): Promise<PageResult<CompanyAuditListItem>> {
  const keyword = params.keyword?.trim();
  return get<PageResult<CompanyAuditListItem>>('/company/admin/audits', {
    status: params.status,
    keyword: keyword ? keyword : undefined,
    page: params.page,
    pageSize: params.pageSize,
  });
}

/** 企业认证审核详情（§2：GET /api/company/admin/audits/{companyId}） */
export function fetchCompanyAuditDetail(
  companyId: number | string,
): Promise<CompanyAuditDetail> {
  return get<CompanyAuditDetail>(
    `/company/admin/audits/${encodeURIComponent(String(companyId))}`,
  );
}

/** 审核通过（§2：POST /api/company/admin/audits/{companyId}/approve，仅 REVIEWING） */
export function approveCompanyAudit(companyId: number | string): Promise<unknown> {
  return post<unknown>(
    `/company/admin/audits/${encodeURIComponent(String(companyId))}/approve`,
  );
}

/** 审核驳回（§2：POST /api/company/admin/audits/{companyId}/reject，body { reason } 必填） */
export function rejectCompanyAudit(
  companyId: number | string,
  reason: string,
): Promise<unknown> {
  return post<unknown>(
    `/company/admin/audits/${encodeURIComponent(String(companyId))}/reject`,
    { reason },
  );
}

/** 冻结企业（M6_CONTRACTS §3：POST /api/company/admin/companies/{id}/freeze，body { reason? } 选填） */
export function freezeCompany(companyId: number | string, reason?: string): Promise<unknown> {
  const trimmed = reason?.trim();
  return post<unknown>(
    `/company/admin/companies/${encodeURIComponent(String(companyId))}/freeze`,
    trimmed ? { reason: trimmed } : {},
  );
}

/** 解冻企业（M6_CONTRACTS §3：POST /api/company/admin/companies/{id}/unfreeze） */
export function unfreezeCompany(companyId: number | string): Promise<unknown> {
  return post<unknown>(
    `/company/admin/companies/${encodeURIComponent(String(companyId))}/unfreeze`,
  );
}

/* ========================================================================== */
/* 职位内容风控（job-service §4 / §9.3）                                         */
/* ========================================================================== */

/** AI 机审风险等级（§8 AI-CRC-01：LOW / MEDIUM / HIGH） */
export type RiskLevel = 'HIGH' | 'MEDIUM' | 'LOW';

/** AI 机审命中项（§8：{ category, keyword, reason }） */
export interface JobReviewHitItem {
  category: string;
  keyword: string;
  reason: string;
}

/** GET /api/job/admin/reviews 审核队列列表项（§4） */
export interface JobReviewListItem {
  jobId: number;
  title: string;
  companyName: string | null;
  city: string | null;
  category: string | null;
  salaryMin: number | null;
  salaryMax: number | null;
  submittedAt: string | null;
  riskLevel: RiskLevel | string | null;
  hitItems: JobReviewHitItem[] | null;
}

export interface JobReviewListParams {
  status: string;
  keyword?: string;
  page: number;
  pageSize: number;
}

/** 岗位画像维度（§8 AI-JOB-01：{ name, weight(0-1), requirement }） */
export interface JobProfileDimension {
  name: string;
  weight: number | null;
  requirement: string | null;
}

/** 岗位画像（§8 AI-JOB-01） */
export interface JobProfile {
  skills: string[];
  dimensions: JobProfileDimension[];
  summary: string | null;
}

/** 职位最新审核信息（§4：{ riskLevel, hitItems, summary, decision, reason }） */
export interface JobReviewRecord {
  id: number | null;
  riskLevel: RiskLevel | string | null;
  hitItems: JobReviewHitItem[];
  summary: string | null;
  decision: string | null;
  reason: string | null;
  reviewerId: number | null;
  createdAt: string | null;
  updatedAt: string | null;
}

/** GET /api/job/admin/jobs/{id} 中的完整职位（§4 职位对象） */
export interface AdminJobDetail {
  id: number;
  title: string;
  companyId: number | null;
  companyName: string | null;
  city: string | null;
  category: string | null;
  workType: string | null;
  salaryMin: number | null;
  salaryMax: number | null;
  salaryNegotiable: boolean | null;
  experience: string | null;
  education: string | null;
  headcount: number | null;
  description: string | null;
  profile: JobProfile | null;
  status: string | null;
  rejectReason: string | null;
  hrUserId: number | null;
  viewCount: number | null;
  applyCount: number | null;
  createdAt: string | null;
  updatedAt: string | null;
}

/** GET /api/job/admin/jobs/{id} 归一化结果：完整职位 + 最新 review */
export interface AdminJobDetailResult {
  job: AdminJobDetail;
  review: JobReviewRecord | null;
}

function normalizeHitItems(value: unknown): JobReviewHitItem[] {
  if (!Array.isArray(value)) {
    return [];
  }
  return value.filter(isRecord).map((item) => ({
    category: asString(item.category) ?? '',
    keyword: asString(item.keyword) ?? '',
    reason: asString(item.reason) ?? '',
  }));
}

function normalizeJobReview(source: UnknownRecord | null): JobReviewRecord | null {
  if (!source) {
    return null;
  }
  return {
    id: asNumber(source.id),
    riskLevel: asString(source.riskLevel),
    hitItems: normalizeHitItems(source.hitItems),
    summary: asString(source.summary),
    decision: asString(source.decision),
    reason: asString(source.reason),
    reviewerId: asNumber(source.reviewerId),
    createdAt: asString(source.createdAt),
    updatedAt: asString(source.updatedAt),
  };
}

function normalizeJobProfile(source: UnknownRecord | null): JobProfile | null {
  if (!source) {
    return null;
  }
  const skills = Array.isArray(source.skills)
    ? source.skills
        .map((skill) => asString(skill))
        .filter((skill): skill is string => skill !== null && skill.trim() !== '')
    : [];
  const dimensions = Array.isArray(source.dimensions)
    ? source.dimensions.filter(isRecord).map((dimension) => ({
        name: asString(dimension.name) ?? '',
        weight: asNumber(dimension.weight),
        requirement: asString(dimension.requirement) ?? '',
      }))
    : [];
  return {
    skills,
    dimensions,
    summary: asString(source.summary),
  };
}

/**
 * 归一化职位详情响应：兼容 `{ ...job, review }`、`{ job, review }`、`{ job, latestReview }`
 * 等结构（契约 §4 仅描述为「完整职位 + 最新 review」，未限定外层包装）。
 */
export function normalizeAdminJobDetail(
  raw: unknown,
  fallbackJobId: number | string = 0,
): AdminJobDetailResult {
  const root: UnknownRecord = isRecord(raw) ? raw : {};
  const jobSource: UnknownRecord = isRecord(root.job) ? root.job : root;
  const reviewSource: UnknownRecord | null = isRecord(root.review)
    ? root.review
    : isRecord(root.latestReview)
      ? root.latestReview
      : isRecord(jobSource.review)
        ? jobSource.review
        : asString(jobSource.riskLevel) !== null || Array.isArray(jobSource.hitItems)
          ? jobSource
          : null;

  const job: AdminJobDetail = {
    id: asNumber(jobSource.id) ?? asNumber(jobSource.jobId) ?? asNumber(fallbackJobId) ?? 0,
    title: asString(jobSource.title) ?? '',
    companyId: asNumber(jobSource.companyId),
    companyName: asString(jobSource.companyName),
    city: asString(jobSource.city),
    category: asString(jobSource.category),
    workType: asString(jobSource.workType),
    salaryMin: asNumber(jobSource.salaryMin),
    salaryMax: asNumber(jobSource.salaryMax),
    salaryNegotiable: asBoolean(jobSource.salaryNegotiable),
    experience: asString(jobSource.experience),
    education: asString(jobSource.education),
    headcount: asNumber(jobSource.headcount),
    description: asString(jobSource.description),
    profile: normalizeJobProfile(isRecord(jobSource.profile) ? jobSource.profile : null),
    status: asString(jobSource.status),
    rejectReason: asString(jobSource.rejectReason),
    hrUserId: asNumber(jobSource.hrUserId),
    viewCount: asNumber(jobSource.viewCount),
    applyCount: asNumber(jobSource.applyCount),
    createdAt: asString(jobSource.createdAt),
    updatedAt: asString(jobSource.updatedAt),
  };

  return { job, review: normalizeJobReview(reviewSource) };
}

/** 职位内容风控审核队列（§4：GET /api/job/admin/reviews?status=REVIEWING&keyword=&page=&pageSize=） */
export function fetchJobReviews(
  params: JobReviewListParams,
): Promise<PageResult<JobReviewListItem>> {
  const keyword = params.keyword?.trim();
  return get<PageResult<JobReviewListItem>>('/job/admin/reviews', {
    status: params.status,
    keyword: keyword ? keyword : undefined,
    page: params.page,
    pageSize: params.pageSize,
  });
}

/** 管理端职位详情（§4：GET /api/job/admin/jobs/{id}，完整职位 + 最新 review） */
export async function fetchAdminJobDetail(
  jobId: number | string,
): Promise<AdminJobDetailResult> {
  const data = await get<unknown>(`/job/admin/jobs/${encodeURIComponent(String(jobId))}`);
  return normalizeAdminJobDetail(data, jobId);
}

/** 职位审核通过（§4：POST /api/job/admin/reviews/{jobId}/approve，仅 REVIEWING） */
export function approveJobReview(jobId: number | string): Promise<unknown> {
  return post<unknown>(`/job/admin/reviews/${encodeURIComponent(String(jobId))}/approve`);
}

/** 职位审核驳回（§4：POST /api/job/admin/reviews/{jobId}/reject，body { reason } 必填） */
export function rejectJobReview(
  jobId: number | string,
  reason: string,
): Promise<unknown> {
  return post<unknown>(
    `/job/admin/reviews/${encodeURIComponent(String(jobId))}/reject`,
    { reason },
  );
}

/** 强制下架职位（§4：POST /api/job/admin/jobs/{jobId}/offline，body { reason? } 选填） */
export function offlineJob(jobId: number | string, reason?: string): Promise<unknown> {
  const trimmed = reason?.trim();
  return post<unknown>(
    `/job/admin/jobs/${encodeURIComponent(String(jobId))}/offline`,
    trimmed ? { reason: trimmed } : {},
  );
}
