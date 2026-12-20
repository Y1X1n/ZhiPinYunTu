import { get, post } from '@zpy/shared';

/**
 * 管理端数据看板与 AI 运营分析接口（M3_CONTRACTS §2 analytics-service）：
 * - GET  /api/analytics/admin/dashboard：核心指标 + 状态分布 + 近 7 天趋势；
 * - POST /api/analytics/admin/insight：AI 运营分析（summary / highlights / suggestions）。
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
