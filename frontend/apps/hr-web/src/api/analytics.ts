import { get, post } from '@zpy/shared';

/**
 * 数据服务 HR 接口（/api/analytics，见 docs/M3_CONTRACTS.md §2、docs/M8_CONTRACTS.md §4.2）：
 * - GET  /api/analytics/hr/dashboard  本企业招聘数据看板（只读统计）
 * - POST /api/analytics/hr/insight    AI 招聘分析（summary / highlights / suggestions）
 * - POST /api/analytics/hr/forecast   AI 招聘趋势预测（summary / demandTrend / recruitmentDifficulty / ...）
 * 全部按本企业 companyId 过滤；无企业时后端返回全 0 指标（不报错）。
 */

/** 职位统计 */
export interface HrJobStats {
  total: number;
  published: number;
  reviewing: number;
  paused: number;
  offline: number;
}

/** 投递统计（statusCounts 为「投递状态 → 数量」映射，未出现的状态视为 0） */
export interface HrApplicationStats {
  total: number;
  statusCounts: Record<string, number>;
  matchDone: number;
  /** 已完成匹配评估（match_status='DONE'）的平均分，无则 null */
  avgMatchScore: number | null;
}

/** 面试统计 */
export interface HrInterviewStats {
  total: number;
  completed: number;
  reportReady: number;
}

/** Offer 统计 */
export interface HrOfferStats {
  total: number;
  accepted: number;
  declined: number;
  expired: number;
  sent: number;
}

/** 近 7 天投递趋势点（含今天，缺失日补 0） */
export interface HrTrendPoint {
  /** 日期 YYYY-MM-DD */
  date: string;
  applications: number;
}

/** 转化率（百分数 0-100，保留 1 位小数） */
export interface HrConversionStats {
  applyToInterviewRate: number;
  interviewToOfferRate: number;
}

/** GET /api/analytics/hr/dashboard 返回 */
export interface HrDashboard {
  jobs: HrJobStats;
  applications: HrApplicationStats;
  interviews: HrInterviewStats;
  offers: HrOfferStats;
  trend: HrTrendPoint[];
  conversion: HrConversionStats;
}

/** POST /api/analytics/hr/insight 返回（AI-ANL-01） */
export interface HrInsightResult {
  summary: string;
  highlights: string[];
  suggestions: string[];
}

/** 需求趋势等级（AI-ANL-02） */
export type ForecastTrendLevel = 'RISING' | 'STABLE' | 'FALLING';

/** 招聘难度等级（AI-ANL-02） */
export type ForecastDifficultyLevel = 'LOW' | 'MEDIUM' | 'HIGH';

/** 需求趋势预测 */
export interface ForecastTrend {
  level: ForecastTrendLevel | string;
  score: number;
  reasons: string[];
}

/** 招聘难度预测 */
export interface ForecastDifficulty {
  level: ForecastDifficultyLevel | string;
  score: number;
  reasons: string[];
}

/** 预计到岗周期 */
export interface ForecastTimeToHire {
  estimatedDays: number;
  rangeMin: number;
  rangeMax: number;
  basis: string;
}

/** 供需缺口 */
export interface ForecastSupplyGap {
  ratio: number | null;
  conclusion: string;
}

/** POST /api/analytics/hr/forecast 返回（AI-ANL-02，原样返回 AI 响应） */
export interface ForecastResponse {
  summary: string;
  demandTrend: ForecastTrend;
  recruitmentDifficulty: ForecastDifficulty;
  timeToHire: ForecastTimeToHire;
  supplyGap: ForecastSupplyGap;
  risks: string[];
  actions: string[];
}

/** 本企业招聘数据看板 */
export function fetchHrDashboard(): Promise<HrDashboard> {
  return get<HrDashboard>('/analytics/hr/dashboard');
}

/** 生成 AI 招聘分析（失败按 50001 / 60003 抛出 ApiError） */
export function generateHrInsight(): Promise<HrInsightResult> {
  return post<HrInsightResult>('/analytics/hr/insight');
}

/** 生成 AI 招聘趋势预测（失败按 50001 / 60003 等抛出 ApiError） */
export function generateHrForecast(): Promise<ForecastResponse> {
  return post<ForecastResponse>('/analytics/hr/forecast');
}
