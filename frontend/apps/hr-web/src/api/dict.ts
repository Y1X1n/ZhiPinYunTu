import { get } from '@zpy/shared';

/**
 * 公共数据字典（GET /api/user/dicts，@PublicApi 无需登录，见 docs/M7_CONTRACTS.md §2.2）：
 * 仅返回启用项，类型顺序固定，类内按 sortOrder ASC 排序；无启用项的类型返回 []。
 */
export interface PublicDicts {
  job_category: string[];
  industry: string[];
  city: string[];
  education: string[];
  experience: string[];
}

/** 获取公共数据字典（仅启用项） */
export function fetchDicts(): Promise<PublicDicts> {
  return get<PublicDicts>('/user/dicts');
}
