import { ApiError } from '@zpy/shared';

function pad2(value: number): string {
  return String(value).padStart(2, '0');
}

/** 格式化日期时间（ISO-8601 → 本地 `YYYY-MM-DD HH:mm`）；空值返回 `-` */
export function formatDateTime(value?: string | null): string {
  if (!value) {
    return '-';
  }
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) {
    return value;
  }
  return `${date.getFullYear()}-${pad2(date.getMonth() + 1)}-${pad2(date.getDate())} ${pad2(date.getHours())}:${pad2(date.getMinutes())}`;
}

/** 紧凑时间展示：同年 `MM-DD HH:mm`，跨年 `YYYY-MM-DD HH:mm`；空值返回 `-` */
export function formatCompactDateTime(value?: string | null): string {
  if (!value) {
    return '-';
  }
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) {
    return value;
  }
  const monthDay = `${pad2(date.getMonth() + 1)}-${pad2(date.getDate())} ${pad2(date.getHours())}:${pad2(date.getMinutes())}`;
  return date.getFullYear() === new Date().getFullYear()
    ? monthDay
    : `${date.getFullYear()}-${monthDay}`;
}

/** 将本地日期时间输入（`YYYY-MM-DD HH:mm:ss` 或 ISO-8601）转为带时区的 ISO-8601 字符串；空值 / 非法返回 null */
export function localDateTimeToIso(value?: string | null): string | null {
  if (!value) {
    return null;
  }
  const normalized = value.includes('T') ? value : value.replace(' ', 'T');
  const date = new Date(normalized);
  if (Number.isNaN(date.getTime())) {
    return null;
  }
  return date.toISOString();
}

/** 将日期 / ISO 字符串规整为 `YYYY-MM-DD`（用于 date 选择器回填）；无法解析返回 null */
export function toDateInputValue(value?: string | null): string | null {
  if (!value) {
    return null;
  }
  const matched = /^(\d{4}-\d{2}-\d{2})/.exec(value);
  if (matched) {
    return matched[1];
  }
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) {
    return null;
  }
  return `${date.getFullYear()}-${pad2(date.getMonth() + 1)}-${pad2(date.getDate())}`;
}

/** 去除首尾空白；空串 / 非字符串转为 null（可选字段提交用） */
export function trimOrNull(value: string | null | undefined): string | null {
  if (typeof value !== 'string') {
    return null;
  }
  const trimmed = value.trim();
  return trimmed ? trimmed : null;
}

export interface SalaryLike {
  salaryMin?: number | null;
  salaryMax?: number | null;
  salaryNegotiable?: boolean | null;
}

/** 薪资展示：面议 / `15000-25000 元/月` / 单边区间 / 未填写 */
export function formatSalary(salary: SalaryLike): string {
  if (salary.salaryNegotiable) {
    return '面议';
  }
  const min = typeof salary.salaryMin === 'number' ? salary.salaryMin : null;
  const max = typeof salary.salaryMax === 'number' ? salary.salaryMax : null;
  if (min !== null && max !== null) {
    return `${min}-${max} 元/月`;
  }
  if (min !== null) {
    return `${min} 元/月起`;
  }
  if (max !== null) {
    return `${max} 元/月以下`;
  }
  return '未填写';
}

/** 岗位画像维度权重展示（0-1 转为百分比，其余原样保留两位以内小数） */
export function formatWeight(weight: number | null | undefined): string {
  if (typeof weight !== 'number' || Number.isNaN(weight)) {
    return '-';
  }
  if (weight >= 0 && weight <= 1) {
    return `${Math.round(weight * 100)}%`;
  }
  return `${Math.round(weight * 100) / 100}`;
}

/** 统一错误提示：优先展示后端 ApiError.message，非 ApiError 返回兜底文案 */
export function getErrorMessage(error: unknown, fallback = '操作失败，请稍后重试'): string {
  if (error instanceof ApiError) {
    return error.message || fallback;
  }
  return fallback;
}
