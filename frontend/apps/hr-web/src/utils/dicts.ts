import { fetchDicts } from '../api';
import type { PublicDicts } from '../api';

/** 字典类型键（与 GET /api/user/dicts 返回结构一致） */
export type DictKey = 'job_category' | 'industry' | 'city' | 'education' | 'experience';

/** 空字典（各类型均为空数组）：加载失败时的静默降级结果 / 组件初始值 */
export function createEmptyDicts(): PublicDicts {
  return {
    job_category: [],
    industry: [],
    city: [],
    education: [],
    experience: [],
  };
}

const DICT_KEYS: DictKey[] = ['job_category', 'industry', 'city', 'education', 'experience'];

/** 规整接口返回：仅保留字符串项，缺失 / 非法字段回退为空数组 */
function normalizeDicts(raw: Partial<PublicDicts> | null | undefined): PublicDicts {
  const result = createEmptyDicts();
  if (!raw || typeof raw !== 'object') {
    return result;
  }
  for (const key of DICT_KEYS) {
    const value = raw[key];
    if (Array.isArray(value)) {
      result[key] = value.filter(
        (item): item is string => typeof item === 'string' && item.trim() !== '',
      );
    }
  }
  return result;
}

/** 模块级缓存（成功后长期复用；失败不缓存，下次调用可重试） */
let cachedDicts: PublicDicts | null = null;
/** 进行中的请求（并发去重） */
let inflight: Promise<PublicDicts> | null = null;

/**
 * 加载公共数据字典：模块级缓存 + 并发去重。
 * 失败时静默降级返回空数组对象（不弹错、不阻塞表单；el-select allow-create 仍可自由输入）。
 */
export function loadDictOptions(): Promise<PublicDicts> {
  if (cachedDicts) {
    return Promise.resolve(cachedDicts);
  }
  if (inflight) {
    return inflight;
  }
  const request = fetchDicts()
    .then((raw) => {
      cachedDicts = normalizeDicts(raw);
      return cachedDicts;
    })
    .catch(() => createEmptyDicts())
    .finally(() => {
      if (inflight === request) {
        inflight = null;
      }
    });
  inflight = request;
  return request;
}
