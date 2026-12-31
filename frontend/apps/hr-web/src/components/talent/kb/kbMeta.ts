import type { KbEntry } from '../../../api/talentKb';

export type KbTypeCode = 'COMPETENCY' | 'STAR_METHOD' | 'ANCHOR' | 'ATTRACTION' | 'DEV_MEASURE';

export type TagType = 'primary' | 'success' | 'info' | 'warning' | 'danger';

export interface KbTypeOption {
  value: KbTypeCode;
  label: string;
  shortLabel: string;
}

export const KB_TYPE_OPTIONS: KbTypeOption[] = [
  { value: 'COMPETENCY', label: '岗位胜任要求', shortLabel: '岗位胜任要求' },
  { value: 'STAR_METHOD', label: 'STAR 追问方法卡', shortLabel: 'STAR 方法' },
  { value: 'ANCHOR', label: '分档评价锚点', shortLabel: '评价锚点' },
  { value: 'ATTRACTION', label: '人才吸引沟通要点', shortLabel: '人才吸引' },
  { value: 'DEV_MEASURE', label: '发展措施库', shortLabel: '发展措施' },
];

const KB_TYPE_LABEL_MAP: Record<string, string> = Object.fromEntries(
  KB_TYPE_OPTIONS.map((item) => [item.value, item.label]),
);

export function kbTypeLabel(type?: string | null): string {
  if (!type) return '未分类';
  return KB_TYPE_LABEL_MAP[type] ?? type;
}

export const PACKAGE_STATUS_META: Record<string, { label: string; tagType: TagType }> = {
  DRAFT: { label: '草稿', tagType: 'warning' },
  PUBLISHED: { label: '已发布', tagType: 'success' },
  ARCHIVED: { label: '已归档', tagType: 'info' },
};

export function packageStatusLabel(status?: string | null): string {
  if (!status) return '-';
  return PACKAGE_STATUS_META[status]?.label ?? status;
}

export function packageStatusTag(status?: string | null): TagType {
  return (status && PACKAGE_STATUS_META[status]?.tagType) || 'info';
}

export const VECTOR_STATUS_META: Record<string, { label: string; tagType: TagType }> = {
  SYNCED: { label: '向量已同步', tagType: 'success' },
  PENDING: { label: '向量待同步', tagType: 'info' },
  FAILED: { label: '向量同步失败', tagType: 'danger' },
  SKIPPED: { label: '向量已跳过', tagType: 'warning' },
};

export function isKbTypeCode(value: string): value is KbTypeCode {
  return KB_TYPE_OPTIONS.some((item) => item.value === value);
}

/** 5 个识人反馈维度（TALENT_CONTRACTS §10 固定编码） */
export const COACH_DIMENSION_OPTIONS: Array<{ code: string; label: string }> = [
  { code: 'COVERAGE', label: '岗位考察覆盖与规划' },
  { code: 'STAR_PROBE', label: 'STAR 追问与证据深挖' },
  { code: 'QUESTION_QUALITY', label: '提问质量与节奏把控' },
  { code: 'ANCHOR_FEEDBACK', label: '基于锚点的归纳与校准意识' },
  { code: 'ATTRACTION_COMPLIANCE', label: '人才吸引沟通与职业合规' },
];

/** 附录 A 四大虚构岗位族胜任维度编码，供下拉搜索候选（允许自定义输入其它编码） */
export const JOB_COMPETENCY_DIMENSION_SUGGESTIONS: Array<{ code: string; label: string }> = [
  { code: 'IB_FIN', label: '财务与合规核查专业力' },
  { code: 'IB_STAR', label: '项目执行与推进落地' },
  { code: 'IB_COM', label: '合规底线与风险意识' },
  { code: 'RS_FRAME', label: '行业分析框架与逻辑' },
  { code: 'RS_MODEL', label: '财务模型与估值验证' },
  { code: 'RS_EVID', label: '信息溯源与研究合规' },
  { code: 'WM_KYC', label: '客户画像与适当性匹配' },
  { code: 'WM_ALLOC', label: '资产配置与组合解释' },
  { code: 'WM_TRUST', label: '客户信任与长期陪伴' },
  { code: 'FT_ARCH', label: '系统设计与稳定性' },
  { code: 'FT_BIZ', label: '金融业务理解与协同' },
  { code: 'FT_INCIDENT', label: '故障定位与复盘改进' },
];

const DIMENSION_LABEL_MAP: Record<string, string> = Object.fromEntries([
  ...COACH_DIMENSION_OPTIONS.map((d) => [d.code, d.label]),
  ...JOB_COMPETENCY_DIMENSION_SUGGESTIONS.map((d) => [d.code, d.label]),
  ['RC_RULE', '合规制度执行与审查'],
  ['RC_RISK', '风险识别与底线判断'],
  ['HR_ORG', '组织与人才政策理解'],
  ['HR_SERVICE', '员工沟通与保密合规'],
]);

export function dimensionName(code: string): string {
  if (code === '*') return '通用';
  return Object.hasOwn(DIMENSION_LABEL_MAP, code) ? DIMENSION_LABEL_MAP[code] : code;
}

// Expand the catalog list in generated measures only. Keep free text and saved evidence intact.
export function readableMeasure(text: string): string {
  return text.replace(/面向目标能力维度 ([A-Z0-9_]+(?:、[A-Z0-9_]+)*)(?=，建议周期)/g,
    (_, codes: string) => `重点提升${codes.split('、').map(dimensionName).join('、')}`);
}

export function dimensionLabel(code: string): string {
  if (code === '*') return '通用';
  const label = DIMENSION_LABEL_MAP[code];
  return label ? `${label}（${code}）` : code;
}

export const JOB_FAMILY_SUGGESTIONS: string[] = ['投行', '研究', '财富管理', '金融科技', '人力资源', '风控合规', '财富管理部', '*'];

export const ACTION_TYPE_OPTIONS: Array<{ value: string; label: string; tagType: TagType }> = [
  { value: 'TRAINING', label: '专题培训', tagType: 'primary' },
  { value: 'ROTATION', label: '轮岗交流', tagType: 'warning' },
  { value: 'PROJECT_STRETCH', label: '项目历练', tagType: 'success' },
  { value: 'MENTORING', label: '导师辅导', tagType: 'info' },
];

export function actionTypeLabel(value: unknown): string {
  const code = toText(value);
  return ACTION_TYPE_OPTIONS.find((item) => item.value === code)?.label ?? (code || '-');
}

export function actionTypeTag(value: unknown): TagType {
  const code = toText(value);
  return ACTION_TYPE_OPTIONS.find((item) => item.value === code)?.tagType ?? 'info';
}

export const STAR_STAGE_OPTIONS: Array<{ value: string; label: string }> = [
  { value: 'S', label: 'S · 情境（Situation）' },
  { value: 'T', label: 'T · 任务（Task）' },
  { value: 'A', label: 'A · 行动（Action）' },
  { value: 'R', label: 'R · 结果（Result）' },
  { value: 'MIXED', label: 'MIXED · 综合取舍与复盘' },
];

export function starStageLabel(stage: unknown): string {
  const code = toText(stage);
  const found = STAR_STAGE_OPTIONS.find((item) => item.value === code);
  return found ? found.label : code || '-';
}

export const RETRIEVAL_SOURCE_META: Record<string, { label: string; tagType: TagType }> = {
  VECTOR: { label: '向量召回 VECTOR', tagType: 'success' },
  MILVUS: { label: '向量库 MILVUS', tagType: 'success' },
  PG_DRAFT_LEXICAL: { label: '草稿词法匹配', tagType: 'warning' },
  DRAFT_LOCAL: { label: '草稿本地计算', tagType: 'warning' },
  DB_FALLBACK: { label: '数据库降级召回', tagType: 'info' },
};

export function retrievalSourceLabel(source: unknown): string {
  const code = toText(source);
  return RETRIEVAL_SOURCE_META[code]?.label ?? (code || '未知来源');
}

export function retrievalSourceTag(source: unknown): TagType {
  const code = toText(source);
  return RETRIEVAL_SOURCE_META[code]?.tagType ?? 'info';
}

export function retrievalModeLabel(mode: unknown): string {
  const code = toText(mode);
  if (!code) return '';
  return RETRIEVAL_SOURCE_META[code]?.label ?? code;
}

export function isPlainObject(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

export function asRecord(value: unknown): Record<string, unknown> {
  if (isPlainObject(value)) return value;
  if (typeof value === 'string' && value.trim()) {
    try {
      const parsed: unknown = JSON.parse(value);
      return isPlainObject(parsed) ? parsed : {};
    } catch {
      return {};
    }
  }
  return {};
}

export function toText(value: unknown, fallback = ''): string {
  if (typeof value === 'string') return value;
  if (typeof value === 'number' || typeof value === 'boolean') return String(value);
  return fallback;
}

export function toStrList(value: unknown): string[] {
  if (Array.isArray(value)) {
    return value.map((item) => toText(item).trim()).filter(Boolean);
  }
  if (typeof value === 'string' && value.trim()) {
    return value
      .split(/[,，\n]/)
      .map((s) => s.trim())
      .filter(Boolean);
  }
  return [];
}

export function cleanStringList(list: string[]): string[] {
  return list.map((s) => s.trim()).filter(Boolean);
}

export function parseStructured(item: Pick<KbEntry, 'structured'> | { structured?: unknown }): Record<string, unknown> {
  return { ...asRecord(item.structured) };
}

export function errMessage(err: unknown, fallback = '操作失败，请稍后重试'): string {
  if (err instanceof Error && err.message) return err.message;
  if (isPlainObject(err) && typeof err.message === 'string' && err.message) return err.message;
  return fallback;
}

export function deepClone<T>(value: T): T {
  return JSON.parse(JSON.stringify(value ?? null)) as T;
}

export function formatScore(score: unknown): string {
  const n = typeof score === 'number' ? score : Number(score);
  if (!Number.isFinite(n)) return '-';
  return n.toFixed(4);
}
