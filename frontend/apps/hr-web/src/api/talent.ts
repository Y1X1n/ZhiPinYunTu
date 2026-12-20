import { get } from '@zpy/shared';
import type { PageResult } from '@zpy/shared';
import type { WorkType } from './job';

/**
 * 人才搜索接口（HR-CAND-06，见 docs/M4_CONTRACTS.md §2）：
 * - GET /api/resume/talent/search?keyword=&city=&category=&page=&pageSize=10（仅 HR，非 HR 20003）
 *   仅检索 visibility=OPEN_TO_RECOMMEND 的公开简历，按 updatedAt DESC；
 *   只返回脱敏摘要（姓名保留首字如「张*」），不返回手机号 / 邮箱 / 完整经历。
 */
export interface TalentLatestExperience {
  company?: string | null;
  title?: string | null;
  /** 开始时间（如 YYYY-MM） */
  startDate?: string | null;
  /** 结束时间（为空表示至今） */
  endDate?: string | null;
}

/** 人才搜索结果项（GET /api/resume/talent/search 列表项，仅脱敏摘要） */
export interface TalentSearchItem {
  /** 简历 id（Mongo 主键） */
  resumeId: string;
  /** 脱敏姓名（保留首字，如「张*」） */
  name?: string | null;
  expectedCity?: string | null;
  expectedCategory?: string | null;
  expectedSalaryMin?: number | null;
  expectedSalaryMax?: number | null;
  /** 工作类型：FULL_TIME / PART_TIME / INTERN */
  workType?: WorkType | string | null;
  skills?: string[] | null;
  /** 最近一段工作经历（无经历为 null） */
  latestExperience?: TalentLatestExperience | null;
  updatedAt?: string | null;
}

export interface TalentSearchQuery {
  /** 关键词：匹配技能 / 经历 / 自我评价 / 姓名（忽略大小写） */
  keyword?: string;
  /** 期望城市（精确匹配） */
  city?: string;
  /** 期望职位类别（包含匹配） */
  category?: string;
  page?: number;
  pageSize?: number;
}

/** 人才搜索分页查询（关键字 / 城市 / 职位类别均为空时仍按契约带上空参数） */
export function searchTalent(
  params: TalentSearchQuery = {},
): Promise<PageResult<TalentSearchItem>> {
  return get<PageResult<TalentSearchItem>>('/resume/talent/search', {
    keyword: params.keyword ?? '',
    city: params.city ?? '',
    category: params.category ?? '',
    page: params.page ?? 1,
    pageSize: params.pageSize ?? 10,
  });
}

/**
 * 按职位推荐候选人（HR-CAND-07 规则版，见 docs/M5_CONTRACTS.md §2）：
 * - GET /api/resume/talent/recommend?jobId=&limit=10（仅 HR，否则 20003）；
 * - 仅 PUBLISHED 职位可推荐（否则 40002）；职位不存在 / 不可用 → 40010；
 * - 从 visibility=OPEN_TO_RECOMMEND 的公开简历中按命中关键词数推荐，仅 matchCount > 0 入选，
 *   按 matchCount DESC, updatedAt DESC；仍只返回脱敏摘要。
 */

/** 按职位推荐结果项：在人才摘要基础上附带命中项（matchedSkills 保留原大小写、去重、最多 10 个） */
export interface TalentRecommendItem extends TalentSearchItem {
  /** 命中的技能 / 岗位关键词（与 skills 区分展示） */
  matchedSkills?: string[] | null;
  /** 命中关键词个数（仅 > 0 入选） */
  matchCount?: number | null;
}

/** GET /api/resume/talent/recommend 返回 */
export interface TalentRecommendResult {
  jobId: number;
  jobTitle?: string | null;
  /** 从职位标题 / 类别 / 岗位画像技能提取的岗位关键词 */
  keywords?: string[] | null;
  items?: TalentRecommendItem[] | null;
}

export interface TalentRecommendQuery {
  jobId: number;
  /** 返回条数（默认 10，最大 30） */
  limit?: number;
}

/** 按在招职位推荐公开简历（规则版匹配，默认 10 条） */
export function recommendTalent(params: TalentRecommendQuery): Promise<TalentRecommendResult> {
  return get<TalentRecommendResult>('/resume/talent/recommend', {
    jobId: params.jobId,
    limit: params.limit ?? 10,
  });
}
