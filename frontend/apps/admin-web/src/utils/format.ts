/**
 * 管理端展示格式化工具：时间、空值、薪资、命中项摘要等。
 * 不写死假数据：所有内容均来自后端响应，空值统一展示占位符。
 */

/** 空值占位符 */
export const EMPTY_TEXT = '-';

/** 文本展示：null / undefined / 空白字符串显示 `-` */
export function displayText(value: string | number | null | undefined): string {
  if (value === null || value === undefined) {
    return EMPTY_TEXT;
  }
  const text = String(value);
  return text.trim() === '' ? EMPTY_TEXT : text;
}

/** ISO-8601 时间 → 本地时间 `YYYY-MM-DD HH:mm`；空值或非法值回退 */
export function formatDateTime(value: string | null | undefined): string {
  if (!value) {
    return EMPTY_TEXT;
  }
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) {
    return value;
  }
  const pad = (input: number): string => String(input).padStart(2, '0');
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(
    date.getHours(),
  )}:${pad(date.getMinutes())}`;
}

/** 薪资区间（§DEV_STANDARDS：整数 元/月）：`15000-25000` / `15000 起` / `最高 25000` / `面议` */
export function formatSalary(
  salaryMin: number | null | undefined,
  salaryMax: number | null | undefined,
): string {
  const hasMin = typeof salaryMin === 'number' && Number.isFinite(salaryMin);
  const hasMax = typeof salaryMax === 'number' && Number.isFinite(salaryMax);
  if (hasMin && hasMax) {
    return `${salaryMin}-${salaryMax}`;
  }
  if (hasMin) {
    return `${salaryMin} 起`;
  }
  if (hasMax) {
    return `最高 ${salaryMax}`;
  }
  return '面议';
}

/** 画像维度权重（0-1）→ 百分比展示 */
export function formatWeight(weight: number | null | undefined): string {
  if (typeof weight !== 'number' || !Number.isFinite(weight)) {
    return EMPTY_TEXT;
  }
  if (weight >= 0 && weight <= 1) {
    const percent = Math.round(weight * 1000) / 10;
    return `${percent}%`;
  }
  return String(weight);
}

/** 数值千分位展示（统计指标）；空值/非法值显示 `-` */
export function formatNumber(value: number | null | undefined): string {
  if (typeof value !== 'number' || !Number.isFinite(value)) {
    return EMPTY_TEXT;
  }
  return value.toLocaleString('zh-CN');
}

/** 百分比展示（入参为 0-100 的百分数，保留最多 1 位小数）；空值/非法值显示 `-` */
export function formatPercent(value: number | null | undefined): string {
  if (typeof value !== 'number' || !Number.isFinite(value)) {
    return EMPTY_TEXT;
  }
  const rounded = Math.round(value * 10) / 10;
  return `${Number.isInteger(rounded) ? rounded : rounded.toFixed(1)}%`;
}

