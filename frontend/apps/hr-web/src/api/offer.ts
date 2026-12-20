import { get, post } from '@zpy/shared';
import type { PageResult } from '@zpy/shared';

/**
 * Offer 接口（/api/application，见 docs/M2_CONTRACTS.md §1.4）：
 * - POST /api/application/applications/{id}/offer   发放 / 重新发放 Offer（HR）
 * - GET  /api/application/offers?page=&pageSize=    本企业 Offer 列表（HR）
 * - GET  /api/application/offers/{id}               Offer 详情
 */
export type OfferStatus = 'SENT' | 'ACCEPTED' | 'DECLINED' | 'EXPIRED';

/** 投递详情内嵌的 Offer 摘要（GET /api/application/applications/{id} → offer） */
export interface OfferSummary {
  id: number;
  position: string;
  status: OfferStatus;
  validUntil: string | null;
}

/** Offer 列表项（GET /api/application/offers，HR 视角） */
export interface OfferListItem {
  id: number;
  applicationId: number;
  jobId?: number;
  jobTitle: string;
  seekerName: string | null;
  position: string;
  status: OfferStatus;
  validUntil: string;
  sentAt: string;
  respondedAt: string | null;
}

/** Offer 对象（POST .../offer / GET .../offers/{id} 返回） */
export interface OfferDetail {
  id: number;
  applicationId: number;
  jobTitle: string;
  companyName?: string | null;
  seekerName?: string | null;
  position: string;
  salaryDetail: string;
  onboardDate: string | null;
  workLocation: string | null;
  validUntil: string;
  remark: string | null;
  status: OfferStatus;
  sentAt: string;
  respondedAt: string | null;
}

/** POST /api/application/applications/{id}/offer 请求体 */
export interface CreateOfferPayload {
  position: string;
  salaryDetail: string;
  /** 入职日期 YYYY-MM-DD（可选） */
  onboardDate?: string | null;
  workLocation?: string | null;
  /** Offer 有效期（ISO-8601，必填且需晚于当前时间） */
  validUntil: string;
  remark?: string | null;
}

export interface OffersQuery {
  page?: number;
  pageSize?: number;
}

/** 发放 / 重新发放 Offer（投递须为 INTERVIEW_DONE，或 OFFER_EXPIRED / DECLINED） */
export function createOffer(
  applicationId: number | string,
  payload: CreateOfferPayload,
): Promise<OfferDetail> {
  return post<OfferDetail>(`/application/applications/${applicationId}/offer`, payload);
}

/** 本企业 Offer 分页列表 */
export function fetchOffers(query: OffersQuery = {}): Promise<PageResult<OfferListItem>> {
  return get<PageResult<OfferListItem>>('/application/offers', {
    page: query.page ?? 1,
    pageSize: query.pageSize ?? 10,
  });
}

/** Offer 详情（HR 视角额外含 seekerName） */
export function fetchOfferDetail(id: number | string): Promise<OfferDetail> {
  return get<OfferDetail>(`/application/offers/${id}`);
}
