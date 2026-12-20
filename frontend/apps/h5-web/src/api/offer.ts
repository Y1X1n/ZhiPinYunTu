import { get, post } from '@zpy/shared';
import type { PageResult } from '@zpy/shared';
import type { EntityId, OfferDetail } from './types';

/** GET /api/application/offers/mine：本人 Offer 分页列表（懒过期后状态） */
export function getMyOffers(params: {
  page?: number;
  pageSize?: number;
}): Promise<PageResult<OfferDetail>> {
  return get<PageResult<OfferDetail>>('/application/offers/mine', {
    page: params.page ?? 1,
    pageSize: params.pageSize ?? 10,
  });
}

/** GET /api/application/offers/{id}：Offer 详情（仅本人 / 本企业 HR） */
export function getOfferDetail(id: EntityId): Promise<OfferDetail> {
  return get<OfferDetail>(`/application/offers/${encodeURIComponent(String(id))}`);
}

/** POST /api/application/offers/{id}/accept：接受 Offer（仅 SENT，入职结案） */
export function acceptOffer(id: EntityId): Promise<OfferDetail> {
  return post<OfferDetail>(`/application/offers/${encodeURIComponent(String(id))}/accept`);
}

/** POST /api/application/offers/{id}/decline：拒绝 Offer（仅 SENT） */
export function declineOffer(id: EntityId): Promise<OfferDetail> {
  return post<OfferDetail>(`/application/offers/${encodeURIComponent(String(id))}/decline`);
}
