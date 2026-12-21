import { get, post, request } from '@zpy/shared';

/**
 * 企业服务接口（/api/company，见 docs/M1_CONTRACTS.md §2、docs/M8_CONTRACTS.md §2）：
 * - GET  /api/company/companies/mine              我的企业资料（无则 data: null）
 * - PUT  /api/company/companies/mine              新建 / 更新企业资料（仅 DRAFT / REJECTED 可改）
 * - POST /api/company/companies/mine/submit       提交企业认证（→ REVIEWING）
 * - PUT  /api/company/companies/mine/homepage     更新企业主页展示信息（仅 APPROVED 且未冻结、owner）
 * - POST /api/company/files                       上传资质文件（multipart 字段名 file）
 * - POST /api/company/files/logo                  上传企业 Logo（multipart 字段名 file，≤2MB）
 */
export type CertStatus = 'DRAFT' | 'REVIEWING' | 'APPROVED' | 'REJECTED';

/** 资质文件引用（上传接口返回 / 公司对象内 qualFiles 元素） */
export interface QualFile {
  fileKey: string;
  fileName: string;
}

/** 公司对象（HR 视角） */
export interface Company {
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
  qualFiles: QualFile[] | null;
  certStatus: CertStatus;
  rejectReason: string | null;
  submittedAt: string | null;
  reviewedAt: string | null;
  createdAt: string;
  updatedAt: string;
  /** 我的角色（仅「我的公司」语义下返回）：OWNER 主账号 / MEMBER 成员 */
  myRole?: 'OWNER' | 'MEMBER' | null;
  /** 是否被平台冻结（M6 新增） */
  frozen?: boolean;
  frozenReason?: string | null;
  frozenAt?: string | null;
}

/** PUT /api/company/companies/mine 请求体 */
export interface CompanyUpsertPayload {
  name: string;
  creditCode: string;
  industry: string | null;
  scale: string | null;
  city: string;
  address: string | null;
  description: string | null;
  logoUrl: string | null;
  qualFiles: QualFile[];
}

/** 我的企业资料（无则 null） */
export function fetchMyCompany(): Promise<Company | null> {
  return get<Company | null>('/company/companies/mine');
}

/** 新建 / 更新我的企业资料 */
export function saveMyCompany(payload: CompanyUpsertPayload): Promise<Company> {
  return request<Company>('/company/companies/mine', { method: 'PUT', body: payload });
}

/** 提交企业认证（后端校验必填项与资质文件，置为审核中） */
export function submitCompanyCert(): Promise<Company> {
  return post<Company>('/company/companies/mine/submit');
}

/** PUT /api/company/companies/mine/homepage 请求体（仅这 6 个字段；传值即覆盖） */
export interface CompanyHomepagePayload {
  description: string;
  logoUrl: string;
  address: string;
  scale: string;
  industry: string;
  city: string;
}

/** POST /api/company/files/logo 返回 */
export interface CompanyLogoUploadResult {
  logoUrl: string;
}

/** 上传资质文件（jpg/jpeg/png/pdf，≤10MB），返回 { fileKey, fileName } */
export function uploadQualFile(file: File): Promise<QualFile> {
  const form = new FormData();
  form.append('file', file);
  return request<QualFile>('/company/files', { method: 'POST', body: form });
}

/** 更新企业主页展示信息（仅 APPROVED 且未冻结的 owner 可改） */
export function updateCompanyHomepage(payload: CompanyHomepagePayload): Promise<Company> {
  return request<Company>('/company/companies/mine/homepage', { method: 'PUT', body: payload });
}

/** 上传企业 Logo（jpg/jpeg/png/webp，≤2MB），返回 { logoUrl } */
export function uploadCompanyLogo(file: File): Promise<CompanyLogoUploadResult> {
  const form = new FormData();
  form.append('file', file);
  return request<CompanyLogoUploadResult>('/company/files/logo', { method: 'POST', body: form });
}
