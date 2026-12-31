import type { InventoryBatch } from '../../../api/inventory';
import type { OrgTreeNode } from '../../../api/talentMember';

export type TagType = 'primary' | 'success' | 'warning' | 'danger' | 'info';
export type InventoryMode = 'RAW' | 'DEDUP_PREVIEW' | 'CALIBRATION_DRAFT' | 'OFFICIAL';

export const BATCH_STATUS_OPTIONS: Array<{ value: string; label: string }> = [
  { value: 'DRAFT_IMPORT', label: '待导入材料' },
  { value: 'DATA_CHECKED', label: '已规则校验' },
  { value: 'CALIBRATING', label: '校准中' },
  { value: 'PENDING_APPROVAL', label: '待审批' },
  { value: 'APPROVED', label: '已审批生效' },
  { value: 'REJECTED', label: '已驳回' },
  { value: 'ARCHIVED', label: '已归档' },
];

const STATUS_META_MAP: Record<string, { label: string; tagType: TagType }> = {
  DRAFT_IMPORT: { label: '待导入材料', tagType: 'info' },
  DATA_CHECKED: { label: '已规则校验', tagType: 'primary' },
  CALIBRATING: { label: '校准中', tagType: 'warning' },
  PENDING_APPROVAL: { label: '待审批', tagType: 'warning' },
  APPROVED: { label: '已审批生效', tagType: 'success' },
  REJECTED: { label: '已驳回', tagType: 'danger' },
  ARCHIVED: { label: '已归档', tagType: 'info' },
};

export function batchStatusLabel(status?: string | null): string {
  if (!status) return '-';
  return STATUS_META_MAP[status]?.label ?? status;
}

export function batchStatusTag(status?: string | null): TagType {
  if (!status) return 'info';
  return STATUS_META_MAP[status]?.tagType ?? 'info';
}

export const LOCKED_BATCH_STATUSES = new Set(['PENDING_APPROVAL', 'APPROVED', 'ARCHIVED']);

export function isBatchLocked(status?: string | null): boolean {
  return !!status && LOCKED_BATCH_STATUSES.has(status);
}

export const SEVERITY_META: Record<string, { label: string; tagType: TagType }> = {
  BLOCKER: { label: '阻断', tagType: 'danger' },
  WARNING: { label: '提示', tagType: 'warning' },
  INFO: { label: '线索', tagType: 'info' },
};

export function severityLabel(severity?: string | null): string {
  if (!severity) return '-';
  return SEVERITY_META[severity]?.label ?? severity;
}

export function severityTag(severity?: string | null): TagType {
  if (!severity) return 'info';
  return SEVERITY_META[severity]?.tagType ?? 'info';
}

export const CATEGORY_OPTIONS: Array<{ value: string; label: string }> = [
  { value: 'MISSING', label: '数据缺失' },
  { value: 'HEADCOUNT', label: '人数不一致' },
  { value: 'RATIO', label: '比例异常' },
  { value: 'SUCCESSOR', label: '后备缺口' },
  { value: 'PIPELINE', label: '梯队结构' },
  { value: 'REFERENCE', label: '引用异常' },
  { value: 'LOGIC', label: '逻辑冲突' },
  { value: 'FORMAT', label: '格式问题' },
  { value: 'SCOPE', label: '范围越界' },
];

export function categoryLabel(category?: string | null): string {
  if (!category) return '-';
  return CATEGORY_OPTIONS.find((item) => item.value === category)?.label ?? category;
}

export const RULE_OPTIONS: Array<{ code: string; name: string }> = [
  { code: 'R01_REQUIRED_MISSING', name: '必填字段/必需表缺失' },
  { code: 'R02_DUPLICATE_KEY', name: '主键重复（工号/组合键）' },
  { code: 'R03_TYPE_OR_ENUM_INVALID', name: '数值/枚举/日期非法' },
  { code: 'R04_ORPHAN_REFERENCE', name: '跨表引用不存在或不匹配' },
  { code: 'R05_REPORTED_HEADCOUNT_MISMATCH', name: '上报在岗与底表人数不一致' },
  { code: 'R06_TOTAL_HEADCOUNT_MISMATCH', name: '总人数与汇总口径不一致' },
  { code: 'R07_RATIO_OUT_OF_RANGE', name: '单项分布比例越界' },
  { code: 'R08_RATIO_SUM_OR_SELF_REPORT_MISMATCH', name: '比例加总或自报不符' },
  { code: 'R09_KEY_POSITION_SUCCESSOR_GAP', name: '关键岗位后备缺口' },
  { code: 'R10_PIPELINE_STRUCTURE_GAP', name: '梯队职级断层或倒挂' },
  { code: 'R11_LOGIC_CONFLICT', name: '业务逻辑冲突线索' },
  { code: 'R12_SCOPE_VIOLATION', name: '数据范围越界行' },
];

export function ruleNameLabel(ruleCode?: string | null): string {
  if (!ruleCode) return '';
  return RULE_OPTIONS.find((item) => item.code === ruleCode)?.name ?? '';
}

export const ENTITY_OPTIONS: Array<{ value: string; label: string }> = [
  { value: 'EMPLOYEE', label: '员工底表' },
  { value: 'ESTABLISHMENT', label: '岗位编制与人数上报表' },
  { value: 'SUCCESSOR', label: '关键岗位后备推荐表' },
  { value: 'PROJECT', label: '项目经历与历练表' },
  { value: 'CONTROL_SUM', label: '汇总控制表' },
];

export function entityLabel(entityType?: string | null): string {
  if (!entityType) return '-';
  return ENTITY_OPTIONS.find((item) => item.value === entityType)?.label ?? entityType;
}

export const REASON_CODE_OPTIONS: Array<{ value: string; label: string }> = [
  { value: 'EVIDENCE_SUPPLEMENT', label: '补充事实依据' },
  { value: 'PROJECT_PERFORMANCE', label: '结合项目表现' },
  { value: 'CROSS_TEAM_CALIBRATION', label: '跨团队校准讨论' },
  { value: 'DATA_CORRECTION', label: '原始填报勘误说明' },
  { value: 'OTHER', label: '其他' },
];

export function reasonCodeLabel(code?: string | null): string {
  if (!code) return '-';
  return REASON_CODE_OPTIONS.find((item) => item.value === code)?.label ?? code;
}

export const PERF_OPTIONS = ['S', 'A', 'B', 'C', 'D'].map((value) => ({ value, label: value }));

export const POTENTIAL_OPTIONS: Array<{ value: string; label: string }> = [
  { value: 'HIGH', label: '高' },
  { value: 'MEDIUM', label: '中' },
  { value: 'LOW', label: '低' },
];

export const READINESS_OPTIONS: Array<{ value: string; label: string }> = [
  { value: 'READY_NOW', label: '即战' },
  { value: 'READY_1Y', label: '1 年内' },
  { value: 'READY_2Y', label: '2 年内' },
  { value: 'NOT_READY', label: '暂不推荐' },
];

export function potentialLabel(value?: string | null): string {
  if (!value) return '-';
  if (value === 'HIGH') return '高';
  if (value === 'MEDIUM') return '中';
  if (value === 'LOW') return '低';
  return value;
}

export function readinessLabel(value?: string | null): string {
  if (!value) return '未填写';
  return READINESS_OPTIONS.find((item) => item.value === value)?.label ?? value;
}

export const APPROVAL_ACTION_META: Record<string, { label: string; tagType: TagType }> = {
  SUBMIT: { label: '提交审批', tagType: 'primary' },
  WITHDRAW: { label: '撤回申请', tagType: 'warning' },
  APPROVE: { label: '批准通过', tagType: 'success' },
  REJECT: { label: '审批驳回', tagType: 'danger' },
};

export function issueStatusLabel(status?: string | null): string {
  if (!status) return '-';
  if (status === 'OPEN') return '待处理';
  if (status === 'ACKNOWLEDGED') return '已说明';
  return status;
}

export function pendingStatusMeta(status?: string | null): { label: string; tagType: TagType } {
  switch (status) {
    case 'OPEN':
      return { label: '未核实', tagType: 'warning' };
    case 'ACKNOWLEDGED':
      return { label: '已有说明', tagType: 'success' };
    case 'RESOLVED':
    case 'FIXED':
    case 'CLOSED':
      return { label: '已修正', tagType: 'success' };
    default:
      return { label: status || '待核实', tagType: 'info' };
  }
}

export function gapStatusMeta(status?: unknown): { label: string; tagType: TagType } {
  const raw = status === null || status === undefined ? '' : String(status);
  const key = raw.toUpperCase();
  if (!raw) return { label: '-', tagType: 'info' };
  if (key === 'OK') return { label: '后备充足', tagType: 'success' };
  if (key === 'NO_SUCCESSOR') return { label: '暂无后备', tagType: 'danger' };
  if (key === 'BELOW_MIN') return { label: '后备人数不足', tagType: 'warning' };
  if (key === 'NO_READY_NOW') return { label: '暂无可立即上岗人选', tagType: 'warning' };
  if (['OK', 'ENOUGH', 'SUFFICIENT', 'COVERED', 'FULL', 'NORMAL', 'PASS'].some((k) => key.includes(k))) {
    return { label: raw, tagType: 'success' };
  }
  if (['NO_SUCCESSOR', 'NONE', 'MISSING', 'ZERO', '无后备'].some((k) => key.includes(k.toUpperCase()))) {
    return { label: raw, tagType: 'danger' };
  }
  if (['GAP', 'SHORT', 'LOW', 'BELOW', 'LACK', '不足', '缺口'].some((k) => key.includes(k.toUpperCase()))) {
    return { label: raw, tagType: 'warning' };
  }
  return { label: raw, tagType: 'info' };
}

export function asRecord(value: unknown): Record<string, unknown> {
  if (value && typeof value === 'object' && !Array.isArray(value)) {
    return value as Record<string, unknown>;
  }
  return {};
}

export function asArray<T = unknown>(value: unknown): T[] {
  return Array.isArray(value) ? (value as T[]) : [];
}

export function asText(value: unknown, fallback = ''): string {
  if (value === null || value === undefined) return fallback;
  if (typeof value === 'string') return value;
  if (typeof value === 'number' || typeof value === 'boolean') return String(value);
  return fallback;
}

export function numOrNull(value: unknown): number | null {
  if (value === null || value === undefined || value === '') return null;
  const n = typeof value === 'number' ? value : Number(value);
  return Number.isFinite(n) ? n : null;
}

export function numOrZero(value: unknown): number {
  return numOrNull(value) ?? 0;
}

export function pickFirst(obj: Record<string, unknown>, keys: string[]): unknown {
  for (const key of keys) {
    if (obj[key] !== undefined && obj[key] !== null) return obj[key];
  }
  return undefined;
}

export function errText(err: unknown, fallback = '操作失败，请稍后重试'): string {
  if (err instanceof Error && err.message) return err.message;
  const rec = asRecord(err);
  if (typeof rec.message === 'string' && rec.message) return rec.message;
  return fallback;
}

export function errCode(err: unknown): number | null {
  const rec = asRecord(err);
  return typeof rec.code === 'number' ? rec.code : null;
}

export function fmtDateTime(value: unknown): string {
  const text = asText(value).trim();
  if (!text) return '-';
  const date = new Date(text);
  if (Number.isNaN(date.getTime())) return text;
  const pad = (n: number): string => String(n).padStart(2, '0');
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`;
}

export function fmtPct(pct: unknown): string {
  const n = numOrNull(pct);
  return n === null ? 'N/A' : `${n.toFixed(1)}%`;
}

export function shortHash(value: unknown, length = 12): string {
  const text = asText(value);
  return text ? text.slice(0, length) : '';
}

export function normalizePerf(value: unknown): string | null {
  const text = asText(value).trim().toUpperCase();
  return ['S', 'A', 'B', 'C', 'D'].includes(text) ? text : null;
}

export function normalizePotential(value: unknown): string | null {
  const raw = asText(value).trim();
  const mapped = raw === '高' ? 'HIGH' : raw === '中' ? 'MEDIUM' : raw === '低' ? 'LOW' : raw.toUpperCase();
  return ['HIGH', 'MEDIUM', 'LOW'].includes(mapped) ? mapped : null;
}

export function normalizeReadiness(value: unknown): string | null {
  const raw = asText(value).trim();
  const dict: Record<string, string> = {
    即战: 'READY_NOW',
    一年内: 'READY_1Y',
    '1年内': 'READY_1Y',
    两年内: 'READY_2Y',
    '2年内': 'READY_2Y',
    暂不推荐: 'NOT_READY',
  };
  const mapped = dict[raw] ?? raw.toUpperCase();
  return ['READY_NOW', 'READY_1Y', 'READY_2Y', 'NOT_READY'].includes(mapped) ? mapped : null;
}

export function perfBandOf(perf: string | null): 'HIGH' | 'MID' | 'LOW' | null {
  if (perf === 'S' || perf === 'A') return 'HIGH';
  if (perf === 'B') return 'MID';
  if (perf === 'C' || perf === 'D') return 'LOW';
  return null;
}

export function perfBandLabel(band?: string | null): string {
  if (band === 'HIGH') return '高绩效';
  if (band === 'MID' || band === 'MEDIUM') return '中绩效';
  if (band === 'LOW') return '低绩效';
  return band || '-';
}

export function potentialBandLabel(band?: string | null): string {
  if (band === 'HIGH') return '高潜力';
  if (band === 'MEDIUM' || band === 'MID') return '中潜力';
  if (band === 'LOW') return '低潜力';
  return band || '-';
}

export function rowEmployeeNo(row: Record<string, unknown>): string {
  const raw = asRecord(row.rawJson);
  const parsed = asRecord(row.parsedJson);
  const value =
    pickFirst(parsed, ['employee_no', 'employeeNo']) ??
    pickFirst(raw, ['工号', '员工工号', '员工编号', '人员编号', 'employee_no']) ??
    row.bizKey;
  return asText(value).trim();
}

export function rowDisplayName(row: Record<string, unknown>): string {
  const raw = asRecord(row.rawJson);
  const parsed = asRecord(row.parsedJson);
  const value =
    row.displayName ??
    pickFirst(parsed, ['display_name', 'displayName']) ??
    pickFirst(raw, ['姓名/代号', '姓名或代号', '姓名', 'display_name']);
  return asText(value).trim();
}

export function rowField(row: Record<string, unknown>, parsedKeys: string[], rawKeys: string[]): unknown {
  const raw = asRecord(row.rawJson);
  const parsed = asRecord(row.parsedJson);
  return pickFirst(parsed, parsedKeys) ?? pickFirst(raw, rawKeys);
}

export interface FlatOrgOption {
  id: number;
  orgCode: string;
  orgName: string;
  label: string;
  parentId: number | null;
}

export function flattenOrgTree(nodes: OrgTreeNode[]): FlatOrgOption[] {
  const result: FlatOrgOption[] = [];
  const walk = (list: OrgTreeNode[], depth: number): void => {
    for (const node of list || []) {
      const indent = depth > 0 ? `${'　'.repeat(depth)}└ ` : '';
      result.push({
        id: node.id,
        orgCode: node.orgCode,
        orgName: node.orgName,
        label: `${indent}${node.orgName}（${node.orgCode}）`,
        parentId: node.parentId ?? null,
      });
      if (Array.isArray(node.children) && node.children.length > 0) {
        walk(node.children, depth + 1);
      }
    }
  };
  walk(nodes || [], 0);
  return result;
}

export function normalizeBatch(rawInput: Record<string, unknown>): InventoryBatch {
  const nested = asRecord(rawInput.batch);
  const merged: Record<string, unknown> =
    nested && numOrNull(nested.id) !== null ? { ...nested, ...rawInput } : { ...rawInput };
  const ruleSummary = {
    ...asRecord(merged.ruleSummaryJson),
    ...asRecord(merged.ruleSummary),
  };
  const pickCount = (key: string): number | undefined =>
    numOrNull(merged[key]) ?? numOrNull(ruleSummary[key]) ?? undefined;

  const batch: InventoryBatch = {
    ...merged,
    id: numOrZero(merged.id),
    batchNo: asText(merged.batchNo),
    title: asText(merged.title),
    scopeOrgId: numOrNull(merged.scopeOrgId),
    periodLabel: asText(merged.periodLabel),
    status: asText(merged.status, 'DRAFT_IMPORT'),
    currentRevision: numOrZero(merged.currentRevision),
    version: numOrZero(merged.version),
  };
  const employeeRowCount = pickCount('employeeRowCount');
  const blockerCount = pickCount('blockerCount');
  const warningCount = pickCount('warningCount');
  const openWarningCount = pickCount('openWarningCount');
  if (employeeRowCount !== undefined) batch.employeeRowCount = employeeRowCount;
  if (blockerCount !== undefined) batch.blockerCount = blockerCount;
  if (warningCount !== undefined) batch.warningCount = warningCount;
  if (openWarningCount !== undefined) batch.openWarningCount = openWarningCount;
  return batch;
}

export interface ReconcileSummary {
  rosterRows: number | null;
  distinctEmployees: number | null;
  reportedTotal: number | null;
  authorizedTotal: number | null;
}

export interface ReconcileRow {
  orgCode: string;
  orgName: string;
  positionCode: string;
  positionName: string;
  rosterRowCount: number;
  distinctEmployeeCount: number;
  reportedHeadcount: number;
  authorizedHeadcount: number;
  diff: number;
  mismatch: boolean;
}

export interface DistItem {
  key: string;
  label: string;
  count: number;
  numerator: number | null;
  denominator: number | null;
  pct: number | null;
}

export interface NineBoxCell {
  perfBand: string;
  potentialBand: string;
  perfLabel: string;
  potentialLabel: string;
  count: number;
  pct: number | null;
  numerator: number | null;
  denominator: number | null;
  employeeNos: string[];
  [key: string]: unknown;
}

export interface PyramidLevel {
  levelCode: string;
  levelName: string;
  levelRank: number;
  count: number;
  pct: number | null;
}

export interface PyramidGroup {
  jobFamily: string;
  levels: PyramidLevel[];
}

export interface SuccessionSummary {
  keyPositionCount: number;
  coveredCount: number;
  coveragePct: number | null;
  noSuccessorCount: number;
  readyNowGapCount: number;
}

export interface NomineeItem {
  employeeNo: string;
  displayName: string;
  jobLevel: string;
  readiness: string;
  levelTenureMonths: number | null;
  currentPositionName: string;
  [key: string]: unknown;
}

export interface SuccessionRow {
  positionCode: string;
  positionName: string;
  orgName: string;
  authorizedHeadcount: number | null;
  incumbentCount: number | null;
  nomineeCount: number | null;
  readyNowCount: number | null;
  ready1YCount: number | null;
  ready2YCount: number | null;
  minSuccessors: number | null;
  gapStatus: string;
  nominees: NomineeItem[];
  [key: string]: unknown;
}

export interface InventoryStatsData {
  mode: string;
  headcount: number;
  distinctEmployeeCount: number | null;
  validPerfDenominator: number | null;
  rawRowCount: number | null;
  duplicateRowCount: number | null;
  missingEmployeeNoCount: number | null;
  nineBoxDenominator: number | null;
  nineBoxExcludedCount: number | null;
  perfDist: DistItem[];
  potentialDist: DistItem[];
  nineBoxCells: NineBoxCell[];
  levelPyramid: PyramidGroup[];
  successionSummary: SuccessionSummary | null;
  successionRows: SuccessionRow[];
  movedCount: number | null;
  ruleVersion: string;
  dataHash: string;
  scopeDescription: string;
  raw: Record<string, unknown>;
}

function parseDistItem(item: Record<string, unknown>): DistItem {
  return {
    key: asText(item.key),
    label: asText(item.label) || asText(item.key),
    count: numOrZero(item.count),
    numerator: numOrNull(item.numerator),
    denominator: numOrNull(item.denominator),
    pct: numOrNull(item.pct),
  };
}

export function parseInventoryStats(data: Record<string, unknown>): InventoryStatsData {
  const nineBox = asRecord(data.nineBox);
  const succession = asRecord(data.succession);
  const summaryRaw = asRecord(succession.summary);
  const hasSummary = Object.keys(summaryRaw).length > 0;

  const perfDist = asArray<Record<string, unknown>>(data.perfDist).map(parseDistItem);
  const potentialDist = asArray<Record<string, unknown>>(data.potentialDist).map(parseDistItem);

  const nineBoxCells = asArray<Record<string, unknown>>(nineBox.cells).map((cell) => ({
    ...cell,
    perfBand: asText(cell.perfBand),
    potentialBand: asText(cell.potentialBand),
    perfLabel: asText(cell.perfLabel),
    potentialLabel: asText(cell.potentialLabel),
    count: numOrZero(cell.count),
    pct: numOrNull(cell.pct),
    numerator: numOrNull(cell.numerator),
    denominator: numOrNull(cell.denominator),
    employeeNos: asArray(cell.employeeNos).map((v) => asText(v)).filter(Boolean),
  }));

  const levelPyramid = asArray<Record<string, unknown>>(data.levelPyramid).map((group) => ({
    jobFamily: asText(group.jobFamily, '未标注序列'),
    levels: asArray<Record<string, unknown>>(group.levels).map((lv) => ({
      levelCode: asText(lv.levelCode),
      levelName: asText(lv.levelName) || asText(lv.levelCode),
      levelRank: numOrZero(lv.levelRank),
      count: numOrZero(lv.count),
      pct: numOrNull(lv.pct),
    })),
  }));

  const successionSummary: SuccessionSummary | null = hasSummary
    ? {
        keyPositionCount: numOrZero(summaryRaw.keyPositionCount),
        coveredCount: numOrZero(summaryRaw.coveredCount),
        coveragePct: numOrNull(summaryRaw.coveragePct),
        noSuccessorCount: numOrZero(summaryRaw.noSuccessorCount),
        readyNowGapCount: numOrZero(summaryRaw.readyNowGapCount),
      }
    : null;

  const successionRows = asArray<Record<string, unknown>>(succession.rows).map((row) => ({
    ...row,
    positionCode: asText(row.positionCode),
    positionName: asText(row.positionName) || asText(row.positionCode),
    orgName: asText(row.orgName, '-'),
    authorizedHeadcount: numOrNull(row.authorizedHeadcount),
    incumbentCount: numOrNull(row.incumbentCount),
    nomineeCount: numOrNull(row.nomineeCount),
    readyNowCount: numOrNull(row.readyNowCount),
    ready1YCount: numOrNull(row.ready1YCount),
    ready2YCount: numOrNull(row.ready2YCount),
    minSuccessors: numOrNull(row.minSuccessors),
    gapStatus: asText(row.gapStatus),
    nominees: asArray<Record<string, unknown>>(row.nominees).map((n) => ({
      ...n,
      employeeNo: asText(n.employeeNo),
      displayName: asText(n.displayName, '-'),
      jobLevel: asText(n.jobLevel, '-'),
      readiness: asText(n.readiness),
      levelTenureMonths: numOrNull(n.levelTenureMonths),
      currentPositionName: asText(n.currentPositionName, '-'),
    })),
  }));

  return {
    mode: asText(data.mode),
    headcount: numOrZero(data.headcount),
    distinctEmployeeCount: numOrNull(data.distinctEmployeeCount),
    rawRowCount: numOrNull(data.rawRowCount),
    duplicateRowCount: numOrNull(data.duplicateRowCount),
    missingEmployeeNoCount: numOrNull(data.missingEmployeeNoCount),
    nineBoxDenominator: numOrNull(data.nineBoxDenominator),
    nineBoxExcludedCount: numOrNull(data.nineBoxExcludedCount),
    validPerfDenominator: numOrNull(data.validPerfDenominator) ?? numOrNull(data.validDenom),
    perfDist,
    potentialDist,
    nineBoxCells,
    levelPyramid,
    successionSummary,
    successionRows,
    movedCount: numOrNull(data.movedCount),
    ruleVersion: asText(data.ruleVersion),
    dataHash: asText(data.dataHash),
    scopeDescription: asText(data.scopeDescription),
    raw: data,
  };
}

export interface CalibrationItem {
  raw: Record<string, unknown>;
  employeeNo: string;
  basePerf: string | null;
  basePotential: string | null;
  baseReadiness: string | null;
  proposedPerf: string | null;
  proposedPotential: string | null;
  proposedReadiness: string | null;
  reasonCode: string;
  reasonDetail: string;
  evidenceNote: string;
  attachmentKeys: string[];
  version: number;
  displayName: string;
  orgName: string;
  updatedAt: string;
}

export function normalizeCalibration(item: Record<string, unknown>): CalibrationItem {
  return {
    raw: item,
    employeeNo: asText(pickFirst(item, ['employeeRowKey', 'employee_row_key', 'employeeNo'])).trim(),
    basePerf: normalizePerf(item.basePerf),
    basePotential: normalizePotential(item.basePotential),
    baseReadiness: normalizeReadiness(item.baseReadiness),
    proposedPerf: normalizePerf(item.proposedPerf),
    proposedPotential: normalizePotential(item.proposedPotential),
    proposedReadiness: normalizeReadiness(item.proposedReadiness),
    reasonCode: asText(item.reasonCode),
    reasonDetail: asText(item.reasonDetail),
    evidenceNote: asText(item.evidenceNote),
    attachmentKeys: asArray(item.attachmentKeys).map((v) => asText(v)).filter(Boolean),
    version: numOrZero(item.version),
    displayName: asText(item.displayName, ''),
    orgName: asText(item.orgName, ''),
    updatedAt: asText(item.updatedAt) || asText(item.createdAt),
  };
}
