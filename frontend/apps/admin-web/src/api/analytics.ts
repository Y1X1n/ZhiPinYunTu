import {
  API_BASE_URL,
  ApiError,
  UNAUTHENTICATED_CODE,
  clearAuth,
  get,
  getToken,
  post,
} from '@zpy/shared';

/**
 * 管理端数据看板、AI 运营分析、AI 趋势预测与报表导出接口
 * （M3_CONTRACTS §2 analytics-service / M8_CONTRACTS §4）：
 * - GET  /api/analytics/admin/dashboard：核心指标 + 状态分布 + 近 7 天趋势；
 * - POST /api/analytics/admin/insight：AI 运营分析（summary / highlights / suggestions）；
 * - POST /api/analytics/admin/forecast：AI 平台趋势预测（M8 §4.2）；
 * - GET  /api/analytics/admin/export?type=overview|audit-logs：CSV 报表导出（M8 §4.3，带 token fetch blob）。
 * 响应统一做防御性归一化：缺失字段按 0 / 空数组 / 空对象兜底，避免局部字段缺失导致页面崩溃。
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

function numOrZero(value: unknown): number {
  return asNumber(value) ?? 0;
}

function recordOrEmpty(value: unknown): UnknownRecord {
  return isRecord(value) ? value : {};
}

/** GET /api/analytics/admin/dashboard 响应（§2） */
export interface AdminDashboardStats {
  users: {
    seekers: number;
    hrs: number;
    admins: number;
  };
  companies: {
    total: number;
    approved: number;
    reviewing: number;
    rejected: number;
  };
  jobs: {
    total: number;
    published: number;
    reviewing: number;
    paused: number;
    offline: number;
  };
  applications: {
    total: number;
    /** 投递状态 → 数量（§6：applications.status） */
    statusCounts: Record<string, number>;
  };
  interviews: {
    total: number;
    completed: number;
  };
  offers: {
    total: number;
    accepted: number;
    declined: number;
    expired: number;
    sent: number;
  };
  hub: {
    done: number;
    failed: number;
    running: number;
    pending: number;
    /** 失败率（百分数，0-100） */
    failRate: number;
  };
  /** 近 7 天趋势（含今天，缺失日补 0） */
  trend: Array<{ date: string; applications: number; jobs: number }>;
}

/** POST /api/analytics/admin/insight 响应（§2 / §5 AI-ANL-01） */
export interface AnalyticsInsight {
  summary: string;
  highlights: string[];
  suggestions: string[];
}

function normalizeStatusCounts(value: unknown): Record<string, number> {
  const counts: Record<string, number> = {};
  if (!isRecord(value)) {
    return counts;
  }
  for (const [key, raw] of Object.entries(value)) {
    const count = asNumber(raw);
    if (key && count !== null) {
      counts[key] = count;
    }
  }
  return counts;
}

function normalizeTrend(value: unknown): Array<{ date: string; applications: number; jobs: number }> {
  if (!Array.isArray(value)) {
    return [];
  }
  return value.filter(isRecord).map((item) => ({
    date: asString(item.date) ?? '',
    applications: numOrZero(item.applications),
    jobs: numOrZero(item.jobs),
  }));
}

/** 归一化管理端数据总览响应（§2 GET /api/analytics/admin/dashboard） */
export function normalizeAdminDashboard(raw: unknown): AdminDashboardStats {
  const root = recordOrEmpty(raw);
  const users = recordOrEmpty(root.users);
  const companies = recordOrEmpty(root.companies);
  const jobs = recordOrEmpty(root.jobs);
  const applications = recordOrEmpty(root.applications);
  const interviews = recordOrEmpty(root.interviews);
  const offers = recordOrEmpty(root.offers);
  const hub = recordOrEmpty(root.hub);
  return {
    users: {
      seekers: numOrZero(users.seekers),
      hrs: numOrZero(users.hrs),
      admins: numOrZero(users.admins),
    },
    companies: {
      total: numOrZero(companies.total),
      approved: numOrZero(companies.approved),
      reviewing: numOrZero(companies.reviewing),
      rejected: numOrZero(companies.rejected),
    },
    jobs: {
      total: numOrZero(jobs.total),
      published: numOrZero(jobs.published),
      reviewing: numOrZero(jobs.reviewing),
      paused: numOrZero(jobs.paused),
      offline: numOrZero(jobs.offline),
    },
    applications: {
      total: numOrZero(applications.total),
      statusCounts: normalizeStatusCounts(applications.statusCounts),
    },
    interviews: {
      total: numOrZero(interviews.total),
      completed: numOrZero(interviews.completed),
    },
    offers: {
      total: numOrZero(offers.total),
      accepted: numOrZero(offers.accepted),
      declined: numOrZero(offers.declined),
      expired: numOrZero(offers.expired),
      sent: numOrZero(offers.sent),
    },
    hub: {
      done: numOrZero(hub.done),
      failed: numOrZero(hub.failed),
      running: numOrZero(hub.running),
      pending: numOrZero(hub.pending),
      failRate: numOrZero(hub.failRate),
    },
    trend: normalizeTrend(root.trend),
  };
}

function toTextArray(value: unknown): string[] {
  if (!Array.isArray(value)) {
    return [];
  }
  return value
    .map((item) => asString(item))
    .map((item) => (item === null ? '' : item.trim()))
    .filter((item) => item !== '');
}

/** 归一化 AI 运营分析响应（§2 POST /api/analytics/admin/insight） */
export function normalizeAnalyticsInsight(raw: unknown): AnalyticsInsight {
  const root = recordOrEmpty(raw);
  return {
    summary: (asString(root.summary) ?? '').trim(),
    highlights: toTextArray(root.highlights),
    suggestions: toTextArray(root.suggestions),
  };
}

/* ========================================================================== */
/* AI 平台趋势预测（M8_CONTRACTS §4.2 POST /api/analytics/admin/forecast）        */
/* ========================================================================== */

/** 需求趋势等级：RISING 上升 / STABLE 平稳 / FALLING 下降 */
export type ForecastDemandLevel = 'RISING' | 'STABLE' | 'FALLING';

/** 招聘难度等级：LOW 低 / MEDIUM 中 / HIGH 高 */
export type ForecastDifficultyLevel = 'LOW' | 'MEDIUM' | 'HIGH';

export interface ForecastTrendDimension<TLevel extends string = string> {
  level: TLevel;
  /** 0-100 的评分（后端已钳制取整） */
  score: number;
  reasons: string[];
}

/** POST /api/analytics/admin/forecast 响应（AI 响应体原样返回，归一化后字段齐全） */
export interface ForecastResponse {
  summary: string;
  demandTrend: ForecastTrendDimension<ForecastDemandLevel>;
  recruitmentDifficulty: ForecastTrendDimension<ForecastDifficultyLevel>;
  timeToHire: {
    estimatedDays: number;
    rangeMin: number;
    rangeMax: number;
    basis: string;
  };
  supplyGap: {
    /** 供需比；后端可为 null（数据不足） */
    ratio: number | null;
    conclusion: string;
  };
  risks: string[];
  actions: string[];
}

const DEMAND_LEVELS: readonly ForecastDemandLevel[] = ['RISING', 'STABLE', 'FALLING'];
const DIFFICULTY_LEVELS: readonly ForecastDifficultyLevel[] = ['LOW', 'MEDIUM', 'HIGH'];

function normalizeForecastDimension<TLevel extends string>(
  value: unknown,
  allowed: readonly TLevel[],
  fallback: TLevel,
): ForecastTrendDimension<TLevel> {
  const record = recordOrEmpty(value);
  const rawLevel = (asString(record.level) ?? '').trim().toUpperCase();
  const matched = allowed.find((item) => item === rawLevel);
  return {
    level: matched ?? fallback,
    score: numOrZero(record.score),
    reasons: toTextArray(record.reasons),
  };
}

/** 归一化 AI 平台趋势预测响应（§4.2 POST /api/analytics/admin/forecast） */
export function normalizeAdminForecast(raw: unknown): ForecastResponse {
  const root = recordOrEmpty(raw);
  const timeToHire = recordOrEmpty(root.timeToHire);
  const supplyGap = recordOrEmpty(root.supplyGap);
  return {
    summary: (asString(root.summary) ?? '').trim(),
    demandTrend: normalizeForecastDimension(root.demandTrend, DEMAND_LEVELS, 'STABLE'),
    recruitmentDifficulty: normalizeForecastDimension(
      root.recruitmentDifficulty,
      DIFFICULTY_LEVELS,
      'MEDIUM',
    ),
    timeToHire: {
      estimatedDays: numOrZero(timeToHire.estimatedDays),
      rangeMin: numOrZero(timeToHire.rangeMin),
      rangeMax: numOrZero(timeToHire.rangeMax),
      basis: (asString(timeToHire.basis) ?? '').trim(),
    },
    supplyGap: {
      ratio: asNumber(supplyGap.ratio),
      conclusion: (asString(supplyGap.conclusion) ?? '').trim(),
    },
    risks: toTextArray(root.risks),
    actions: toTextArray(root.actions),
  };
}

/* ========================================================================== */
/* 报表导出（M8_CONTRACTS §4.3 GET /api/analytics/admin/export）                 */
/* ========================================================================== */

/** 导出文件名时间戳：`yyyyMMdd-HHmmss`（与后端 Content-Disposition 命名规则对齐） */
function exportTimestamp(date = new Date()): string {
  const pad2 = (input: number): string => String(input).padStart(2, '0');
  return (
    `${date.getFullYear()}${pad2(date.getMonth() + 1)}${pad2(date.getDate())}` +
    `-${pad2(date.getHours())}${pad2(date.getMinutes())}${pad2(date.getSeconds())}`
  );
}

/** 以 `<a download>` 触发本地保存，随后释放 ObjectURL */
function triggerBlobDownload(blob: Blob, filename: string): void {
  const objectUrl = URL.createObjectURL(blob);
  const link = document.createElement('a');
  link.href = objectUrl;
  link.download = filename;
  link.style.display = 'none';
  document.body.appendChild(link);
  link.click();
  link.remove();
  window.setTimeout(() => URL.revokeObjectURL(objectUrl), 1000);
}

/**
 * 带 Authorization 的 fetch 导出 CSV：
 * - 成功响应为二进制 CSV（UTF-8 BOM），直接转 Blob 并触发下载；
 * - 业务异常以 HTTP 200 + JSON 信封返回（如 20003 无权限 / 10002 非法参数），
 *   按 Content-Type 或非 2xx 识别并解析出后端 message 抛 ApiError，由调用方 toast。
 */
async function downloadCsvExport(
  path: string,
  params: Record<string, string | undefined>,
  filenamePrefix: string,
): Promise<void> {
  const search = new URLSearchParams();
  for (const [key, value] of Object.entries(params)) {
    if (value !== undefined && value !== null && value !== '') {
      search.append(key, value);
    }
  }
  const query = search.toString();
  const url = `${API_BASE_URL}${path}${query ? `?${query}` : ''}`;

  const headers: Record<string, string> = { Accept: 'text/csv, application/json' };
  const token = getToken();
  if (token) {
    headers.Authorization = `Bearer ${token}`;
  }

  let response: Response;
  try {
    response = await fetch(url, { method: 'GET', headers });
  } catch {
    throw new ApiError('网络异常，请检查网络连接后重试', -1, 0);
  }

  const contentType = (response.headers.get('Content-Type') ?? '').toLowerCase();
  const isJson = contentType.includes('application/json') || contentType.includes('+json');

  if (!response.ok || isJson) {
    let message = '';
    let code = -1;
    try {
      const body = (await response.json()) as { code?: unknown; message?: unknown } | null;
      if (body && typeof body.code === 'number') {
        code = body.code;
      }
      if (body && typeof body.message === 'string') {
        message = body.message.trim();
      }
    } catch {
      // 非 JSON 错误体：使用默认提示
    }
    if (response.status === 401 || code === UNAUTHENTICATED_CODE) {
      clearAuth();
    }
    const fallback = response.ok
      ? '导出响应格式异常，请稍后重试'
      : `导出失败（HTTP ${response.status}）`;
    throw new ApiError(message || fallback, code, response.status);
  }

  let blob: Blob;
  try {
    blob = await response.blob();
  } catch {
    throw new ApiError('导出文件读取失败，请稍后重试', -1, response.status);
  }
  if (blob.size <= 0) {
    throw new ApiError('导出内容为空，请稍后重试', -1, response.status);
  }
  triggerBlobDownload(blob, `${filenamePrefix}-${exportTimestamp()}.csv`);
}

/** 管理端数据总览（§2：GET /api/analytics/admin/dashboard） */
export async function fetchAdminDashboard(): Promise<AdminDashboardStats> {
  const raw = await get<unknown>('/analytics/admin/dashboard');
  return normalizeAdminDashboard(raw);
}

/** AI 运营分析（§2：POST /api/analytics/admin/insight，失败返回 50001/60003 等错误） */
export async function fetchAdminInsight(): Promise<AnalyticsInsight> {
  const raw = await post<unknown>('/analytics/admin/insight');
  return normalizeAnalyticsInsight(raw);
}

/** AI 平台趋势预测（§4.2：POST /api/analytics/admin/forecast，失败返回 50001/60003 等错误） */
export async function fetchAdminForecast(): Promise<ForecastResponse> {
  const raw = await post<unknown>('/analytics/admin/forecast');
  return normalizeAdminForecast(raw);
}

/** 导出汇总报表（§4.3：GET /api/analytics/admin/export?type=overview → 下载 zpy-overview-<时间>.csv） */
export async function exportAdminOverview(): Promise<void> {
  await downloadCsvExport('/analytics/admin/export', { type: 'overview' }, 'zpy-overview');
}

/**
 * 导出操作日志明细（§4.3：GET /api/analytics/admin/export?type=audit-logs&logType= → 下载 zpy-audit-logs-<时间>.csv）
 * logType 为空表示不过滤类型（导出全部操作日志）。
 */
export async function exportAdminAuditLogs(logType?: string): Promise<void> {
  const normalized = typeof logType === 'string' ? logType.trim() : '';
  await downloadCsvExport(
    '/analytics/admin/export',
    { type: 'audit-logs', logType: normalized || undefined },
    'zpy-audit-logs',
  );
}
