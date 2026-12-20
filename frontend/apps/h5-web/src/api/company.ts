import { get } from '@zpy/shared';
import type { CompanyPublic, EntityId } from './types';

/**
 * GET /api/company/companies/{id}：企业主页（公开接口，仅 APPROVED 可见，否则 30003）
 */
export function getCompanyPublic(id: EntityId): Promise<CompanyPublic> {
  return get<CompanyPublic>(`/company/companies/${encodeURIComponent(String(id))}`);
}
