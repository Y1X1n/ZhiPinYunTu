import { ApiError } from '@zpy/shared';
import { WORK_TYPE_LABELS } from './constants';

/** 任意值转去除首尾空白的字符串（null / undefined → ''） */
export function toText(value: unknown): string {
  if (value === null || value === undefined) {
    return '';
  }
  return String(value).trim();
}

/** ISO-8601 时间 → `YYYY-MM-DD HH:mm`（本地时区）；非法或空缺返回 '-' / 原值 */
export function formatDateTime(value?: string | null): string {
  if (!value) {
    return '-';
  }
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) {
    return value;
  }
  const pad = (num: number): string => String(num).padStart(2, '0');
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`;
}

/** 日期文案（YYYY-MM-DD，如 Offer 入职日期）；非法或空缺返回 '-' */
export function formatDate(value?: string | null): string {
  if (!value) {
    return '-';
  }
  const text = String(value).trim();
  const matched = /^(\d{4}-\d{2}-\d{2})/.exec(text);
  if (matched && matched[1]) {
    return matched[1];
  }
  const date = new Date(text);
  if (Number.isNaN(date.getTime())) {
    return text;
  }
  const pad = (num: number): string => String(num).padStart(2, '0');
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`;
}

/** 薪资数值（元）→ K 单位文案（15000 → 15；15500 → 15.5；小于 1000 视为已是 K 单位直接展示） */
function formatSalaryNumber(value: number): string {
  const k = value >= 1000 ? value / 1000 : value;
  const rounded = Math.round(k * 10) / 10;
  return Number.isInteger(rounded) ? String(rounded) : rounded.toFixed(1);
}

/**
 * 薪资区间文案：negotiable 或缺失 → 「面议」；同时有上下限 → 「15-25K」；
 * 仅下限 → 「15K起」；仅上限 → 「25K以下」。
 */
export function formatSalary(
  min?: number | null,
  max?: number | null,
  negotiable?: boolean | null,
): string {
  if (negotiable) {
    return '面议';
  }
  const minValue = typeof min === 'number' && Number.isFinite(min) && min > 0 ? min : null;
  const maxValue = typeof max === 'number' && Number.isFinite(max) && max > 0 ? max : null;
  if (minValue !== null && maxValue !== null) {
    return `${formatSalaryNumber(minValue)}-${formatSalaryNumber(maxValue)}K`;
  }
  if (minValue !== null) {
    return `${formatSalaryNumber(minValue)}K起`;
  }
  if (maxValue !== null) {
    return `${formatSalaryNumber(maxValue)}K以下`;
  }
  return '面议';
}

/** 工作类型中文（FULL_TIME 全职 / PART_TIME 兼职 / INTERN 实习；未知值原样展示） */
export function formatWorkType(value?: string | null): string {
  const key = toText(value);
  if (!key) {
    return '';
  }
  return WORK_TYPE_LABELS[key] ?? key;
}

/** 岗位画像维度权重文案（weight 为 0-1 权重，兼容 0-100 的百分比数值） */
export function formatWeight(weight?: number | null): string {
  if (typeof weight !== 'number' || !Number.isFinite(weight) || weight < 0) {
    return '';
  }
  const percent = weight <= 1 ? weight * 100 : weight;
  return `${Math.round(percent)}%`;
}

/** 统一提取可展示的错误文案：优先 ApiError.message（后端 message），否则兜底文案 */
export function getErrorMessage(err: unknown, fallback = '操作失败，请稍后重试'): string {
  if (err instanceof ApiError && err.message) {
    return err.message;
  }
  return fallback;
}
