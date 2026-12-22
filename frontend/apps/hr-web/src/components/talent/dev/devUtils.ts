import type { OrgTreeNode } from '../../../api/talentMember';

export type TagType = 'primary' | 'success' | 'info' | 'warning' | 'danger';

export interface DevEvidenceRef {
  type: string;
  id: string;
  label: string;
}

export interface DevActionItem {
  actionKey: string;
  stage: string;
  actionType: string;
  measureId: string | null;
  isCustom: boolean;
  title: string;
  rationale: string;
  evidenceRefs: DevEvidenceRef[];
  actionDetail: string;
  expectedOutcome: string;
  prerequisites: string[];
  durationHint: string;
  reviewMilestone: string;
  evidenceLevel: string;
  riskNote: string;
}

export interface DevStageGroup {
  stage: string;
  stageLabel: string;
  actions: DevActionItem[];
}

export interface DevDraft {
  outcomeType: string;
  stages: DevStageGroup[];
}

export interface MissingItem {
  code: string;
  label: string;
  reason: string;
  actionHint: string;
  actionRoute: string;
}

export interface GuideItem {
  question: string;
  purpose: string;
}

export interface CommunicationItem {
  id: number | null;
  feedbackSource: string;
  authorUserId: number | null;
  managerSummary: string;
  employeeFeedback: string;
  nextReviewDate: string;
  createdAt: string;
}

export interface WishItem {
  id: number | null;
  versionNo: number | null;
  status: string;
  targetPositionId: number | null;
  targetDirection: string;
  rotationScope: string;
  preferredActions: string[];
  careerInterestText: string;
  concernsText: string;
  validUntil: string;
  sourceType: string;
  recordedBy: number | null;
  createdAt: string;
  raw: Record<string, unknown>;
}

export interface OfficialEvalItem {
  id: number | null;
  refId: string;
  periodLabel: string;
  performanceRating: string;
  potentialLevel: string;
  successorReadiness: string;
  approvedAt: string;
  approvedBy: string;
  batchId: number | null;
  raw: Record<string, unknown>;
}

export interface ProjectItem {
  id: number | null;
  refId: string;
  projectCode: string;
  projectName: string;
  projectType: string;
  roleInProject: string;
  startDate: string;
  endDate: string;
  outcomeSummary: string;
  verificationStatus: string;
  sourceType: string;
  raw: Record<string, unknown>;
}

export interface CompetencyItem {
  itemCode: string;
  refId: string;
  title: string;
  dimensionCode: string;
  content: string;
  raw: Record<string, unknown>;
}

export interface EvidenceCheckItem {
  key: string;
  label: string;
  passed: boolean;
  soft?: boolean;
}

export interface EvidenceAssessment {
  level: string;
  checks: EvidenceCheckItem[];
  missingItems: MissingItem[];
}

export interface PlanModel {
  id: number;
  raw: Record<string, unknown>;
  planNo: string;
  versionNo: number | null;
  status: string;
  generationStatus: string;
  evidenceLevel: string;
  targetPositionId: number | null;
  targetPositionName: string;
  wishId: number | null;
  kbPackageId: number | null;
  version: number;
  aiDraft: DevDraft | null;
  currentDraft: DevDraft | null;
  hasAiDraft: boolean;
  missingEvidence: MissingItem[];
  discussionGuide: GuideItem[];
  guardReport: Record<string, unknown> | null;
  managerSummary: string;
  confirmedBy: number | null;
  confirmedAt: string;
  sharedWithEmployee: boolean;
  createdAt: string;
  evidenceSnapshot: Record<string, unknown>;
  revisions: RevisionItem[];
  communications: CommunicationItem[];
}

export interface RevisionItem {
  revision: number | null;
  editorId: number | null;
  editNote: string;
  diffSummary: Record<string, unknown>;
  createdAt: string;
  draftSnapshot: DevDraft | null;
  raw: Record<string, unknown>;
}

export const ACTION_TYPE_OPTIONS: Array<{ value: string; label: string }> = [
  { value: 'TRAINING', label: '培训' },
  { value: 'ROTATION', label: '轮岗' },
  { value: 'PROJECT_STRETCH', label: '项目历练' },
  { value: 'MENTORING', label: '导师辅导' },
];

export const STAGE_OPTIONS: Array<{ value: string; label: string }> = [
  { value: 'SHORT_TERM', label: '短期（0–3个月）' },
  { value: 'MID_TERM', label: '中期（3–12个月）' },
  { value: 'LONG_TERM', label: '中长期（1–3年）' },
];

export const ROTATION_OPTIONS: Array<{ value: string; label: string; desc: string }> = [
  { value: 'NO_ROTATION', label: '暂不考虑轮岗', desc: '优先在当前岗位及团队内发展' },
  { value: 'LOCAL_ONLY', label: '仅本市/本部门内轮岗', desc: '接受本地或本部门内部岗位交流' },
  { value: 'REGIONAL', label: '区域内轮岗', desc: '可讨论所在区域内分支机构轮岗' },
  { value: 'NATIONWIDE', label: '全国范围均可讨论', desc: '对全国范围岗位交流保持开放' },
];

export const PREFERRED_ACTION_OPTIONS: Array<{ value: string; label: string; desc: string }> = [
  { value: 'TRAINING', label: '培训学习', desc: '专题课程、工作坊与认证学习' },
  { value: 'ROTATION', label: '轮岗历练', desc: '跨团队/跨条线岗位交流' },
  { value: 'PROJECT_STRETCH', label: '项目历练', desc: '挑战型项目与关键模块负责' },
  { value: 'MENTORING', label: '导师辅导', desc: '资深专家带教与案例复盘' },
];

export const EVIDENCE_CHECK_LABELS: Record<string, string> = {
  hasOfficialEval: '已审批正式评价',
  hasProjectEvidence: '已核实项目经历',
  hasValidWish: '有效本人意愿',
  hasCompetencyStandard: '岗位胜任标准',
};

const POTENTIAL_LABELS: Record<string, string> = { HIGH: '高', MEDIUM: '中', LOW: '低', 高: '高', 中: '中', 低: '低' };
const READINESS_LABELS: Record<string, string> = {
  READY_NOW: '即战可用',
  READY_1Y: '1 年内可上岗',
  READY_2Y: '2 年内可上岗',
  NOT_READY: '暂不推荐',
};

export function isRecord(v: unknown): v is Record<string, unknown> {
  return typeof v === 'object' && v !== null && !Array.isArray(v);
}

export function asRecord(v: unknown): Record<string, unknown> | null {
  if (isRecord(v)) return v;
  if (typeof v === 'string' && v.trim().startsWith('{')) {
    try {
      const parsed: unknown = JSON.parse(v);
      return isRecord(parsed) ? parsed : null;
    } catch {
      return null;
    }
  }
  return null;
}

export function asArray(v: unknown): unknown[] {
  if (Array.isArray(v)) return v;
  if (typeof v === 'string' && v.trim().startsWith('[')) {
    try {
      const parsed: unknown = JSON.parse(v);
      return Array.isArray(parsed) ? parsed : [];
    } catch {
      return [];
    }
  }
  return [];
}

export function asStr(v: unknown, fallback = ''): string {
  if (typeof v === 'string') return v;
  if (typeof v === 'number' && Number.isFinite(v)) return String(v);
  if (typeof v === 'boolean') return v ? '是' : '否';
  return fallback;
}

export function asNum(v: unknown): number | null {
  if (typeof v === 'number' && Number.isFinite(v)) return v;
  if (typeof v === 'string' && v.trim() !== '' && Number.isFinite(Number(v))) return Number(v);
  return null;
}

export function asBool(v: unknown): boolean {
  return v === true || v === 'true' || v === 1;
}

export function textOrDash(v: unknown): string {
  const s = asStr(v).trim();
  return s ? s : '—';
}

export function errText(err: unknown, fallback = '操作失败，请稍后重试'): string {
  if (err instanceof Error && err.message) return err.message;
  if (typeof err === 'string' && err.trim()) return err;
  return fallback;
}

function pad2(n: number): string {
  return String(n).padStart(2, '0');
}

export function formatLocalDate(d: Date): string {
  return `${d.getFullYear()}-${pad2(d.getMonth() + 1)}-${pad2(d.getDate())}`;
}

export function todayPlusDate(days: number): Date {
  const now = new Date();
  return new Date(now.getFullYear(), now.getMonth(), now.getDate() + days);
}

export function todayPlusStr(days: number): string {
  return formatLocalDate(todayPlusDate(days));
}

function daySerial(dateStr: string): number | null {
  const m = /^(\d{4})-(\d{2})-(\d{2})/.exec(dateStr.trim());
  if (!m) return null;
  return Date.UTC(Number(m[1]), Number(m[2]) - 1, Number(m[3])) / 86400000;
}

export function isValidWishDate(dateStr: string): boolean {
  const target = daySerial(dateStr);
  const today = daySerial(todayPlusStr(0));
  if (target === null || today === null) return false;
  const diff = target - today;
  return diff >= 7 && diff <= 730;
}

export function formatDateTime(v: unknown): string {
  const s = asStr(v).trim();
  if (!s) return '—';
  const d = new Date(s);
  if (Number.isNaN(d.getTime())) return s;
  return `${d.getFullYear()}-${pad2(d.getMonth() + 1)}-${pad2(d.getDate())} ${pad2(d.getHours())}:${pad2(d.getMinutes())}`;
}

export function formatDate(v: unknown): string {
  const s = asStr(v).trim();
  if (!s) return '—';
  const m = /^(\d{4}-\d{2}-\d{2})/.exec(s);
  if (m) return m[1];
  return formatDateTime(s).slice(0, 10);
}

export function actionTypeLabel(v: string): string {
  return ACTION_TYPE_OPTIONS.find((o) => o.value === v)?.label ?? (v || '—');
}

export function actionTypeTag(v: string): TagType {
  if (v === 'TRAINING') return 'primary';
  if (v === 'ROTATION') return 'warning';
  if (v === 'PROJECT_STRETCH') return 'success';
  if (v === 'MENTORING') return 'info';
  return 'info';
}

export function rotationLabel(v: string): string {
  return ROTATION_OPTIONS.find((o) => o.value === v)?.label ?? (v || '—');
}

export function potentialLabel(v: string): string {
  if (!v) return '—';
  return POTENTIAL_LABELS[v.toUpperCase()] ?? POTENTIAL_LABELS[v] ?? v;
}

export function readinessLabel(v: string): string {
  if (!v) return '';
  return READINESS_LABELS[v.toUpperCase()] ?? v;
}

export function stageLabelOf(stage: string, fallback = ''): string {
  return STAGE_OPTIONS.find((s) => s.value === stage)?.label ?? (fallback || stage || '其他阶段');
}

export function evidenceLevelMeta(level: string): { label: string; type: TagType } {
  if (level === 'SUFFICIENT') return { label: '证据完备', type: 'success' };
  if (level === 'PARTIAL') return { label: '部分缺项', type: 'warning' };
  if (level === 'INSUFFICIENT') return { label: '核心证据不足', type: 'danger' };
  return { label: level ? `证据状态 ${level}` : '暂无证据评级', type: 'info' };
}

export function planStatusMeta(status: string): { label: string; type: TagType } {
  switch (status) {
    case 'GENERATING':
      return { label: '生成中', type: 'warning' };
    case 'DRAFT':
      return { label: '草稿', type: 'primary' };
    case 'NEED_MORE_EVIDENCE':
      return { label: '证据不足待补充', type: 'warning' };
    case 'CONFIRMED':
      return { label: '已确认定稿', type: 'success' };
    case 'COMMUNICATED':
      return { label: '已沟通', type: 'success' };
    case 'GENERATE_FAILED':
      return { label: '生成失败', type: 'danger' };
    case 'ARCHIVED':
      return { label: '已归档', type: 'info' };
    default:
      return { label: status ? status : '尚未生成', type: 'info' };
  }
}

export function wishStatusMeta(status: string): { label: string; type: TagType } {
  if (status === 'SUBMITTED') return { label: '已提交', type: 'success' };
  if (status === 'WITHDRAWN') return { label: '已撤回', type: 'info' };
  return { label: status || '—', type: 'info' };
}

export function wishSourceMeta(sourceType: string): { label: string; type: TagType } {
  if (sourceType === 'EMPLOYEE_SELF') return { label: '本人提交', type: 'primary' };
  if (sourceType === 'MANAGER_RECORDED') return { label: '代录待本人确认', type: 'warning' };
  return { label: sourceType || '来源未知', type: 'info' };
}

export function feedbackSourceMeta(sourceType: string): { label: string; type: TagType } {
  if (sourceType === 'EMPLOYEE_SELF') return { label: '员工本人线上反馈', type: 'primary' };
  if (sourceType === 'MANAGER_RECORDED') return { label: '管理者沟通记录', type: 'warning' };
  return { label: sourceType || '沟通记录', type: 'info' };
}

export function projectSourceLabel(sourceType: string): string {
  if (sourceType === 'IMPORT') return '盘点审批导入';
  if (sourceType === 'MANAGER') return '管理者补录';
  if (sourceType === 'SELF') return '本人填报';
  return sourceType || '来源未标注';
}

export function evidenceTypeLabel(type: string): string {
  if (type === 'EVAL') return '正式评价';
  if (type === 'PROJECT') return '项目经历';
  if (type === 'WISH') return '发展意愿';
  if (type === 'COMPETENCY') return '胜任标准';
  return type || '证据引用';
}

export function evidenceRefConfirmStatus(refType: string, rec?: Record<string, unknown> | null): { label: string; type: TagType } {
  if (refType === 'EVAL') return { label: '已审批正式快照', type: 'success' };
  if (refType === 'PROJECT') {
    const vs = rec ? asStr(rec.verificationStatus) : '';
    if (vs === 'UNVERIFIED') return { label: '未核实记录', type: 'warning' };
    return { label: '已核实项目记录', type: 'success' };
  }
  if (refType === 'WISH') {
    if (rec && asStr(rec.status) === 'WITHDRAWN') return { label: '已撤回的意愿快照', type: 'info' };
    if (rec && asStr(rec.sourceType) === 'MANAGER_RECORDED') return { label: '管理者代录意愿快照', type: 'warning' };
    return { label: '意愿提交快照', type: 'primary' };
  }
  if (refType === 'COMPETENCY') return { label: '已发布知识标准', type: 'primary' };
  return { label: '证据快照引用', type: 'info' };
}

function inferRefTypeFromId(id: string): string {
  const prefix = id.split(':')[0]?.toUpperCase();
  if (prefix === 'EVAL' || prefix === 'PROJECT' || prefix === 'WISH' || prefix === 'COMPETENCY') return prefix;
  return '';
}

export function makeActionKey(prefix = 'act'): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return `${prefix}-${crypto.randomUUID()}`;
  }
  return `${prefix}-${Date.now()}-${Math.random().toString(36).slice(2, 9)}`;
}

export function parseEvidenceRef(v: unknown): DevEvidenceRef | null {
  if (typeof v === 'string') {
    const id = v.trim();
    return id ? { type: inferRefTypeFromId(id), id, label: id } : null;
  }
  const rec = asRecord(v);
  if (!rec) return null;
  const id = asStr(rec.id ?? rec.refId ?? rec.ref).trim();
  if (!id) return null;
  const type = asStr(rec.type ?? rec.refType).trim() || inferRefTypeFromId(id);
  const label = asStr(rec.label ?? rec.title).trim() || id;
  return { type, id, label };
}

function normalizePrerequisites(v: unknown): string[] {
  if (Array.isArray(v)) {
    return v.map((item) => asStr(item).trim()).filter(Boolean);
  }
  if (typeof v === 'string' && v.trim()) {
    return v
      .split(/\r?\n|；/)
      .map((s) => s.trim())
      .filter(Boolean);
  }
  return [];
}

export function parseAction(v: unknown, fallbackStage: string, indexHint = 0): DevActionItem {
  const rec = asRecord(v) ?? {};
  const measureIdRaw = rec.measureId;
  const measureId = measureIdRaw === null || measureIdRaw === undefined || measureIdRaw === ''
    ? null
    : asStr(measureIdRaw) || null;
  const refs: DevEvidenceRef[] = [];
  for (const item of asArray(rec.evidenceRefs)) {
    const ref = parseEvidenceRef(item);
    if (ref) refs.push(ref);
  }
  return {
    actionKey: asStr(rec.actionKey).trim() || `legacy-${fallbackStage}-${indexHint}-${asStr(rec.title).length}`,
    stage: asStr(rec.stage).trim() || fallbackStage,
    actionType: asStr(rec.actionType).trim() || 'TRAINING',
    measureId,
    isCustom: asBool(rec.isCustom),
    title: asStr(rec.title),
    rationale: asStr(rec.rationale),
    evidenceRefs: refs,
    actionDetail: asStr(rec.actionDetail),
    expectedOutcome: asStr(rec.expectedOutcome),
    prerequisites: normalizePrerequisites(rec.prerequisites),
    durationHint: asStr(rec.durationHint),
    reviewMilestone: asStr(rec.reviewMilestone),
    evidenceLevel: asStr(rec.evidenceLevel),
    riskNote: asStr(rec.riskNote),
  };
}

function inferStageCode(rec: Record<string, unknown>): string {
  const direct = asStr(rec.stage).trim();
  if (direct) return direct;
  const label = asStr(rec.stageLabel);
  if (label.includes('短期')) return 'SHORT_TERM';
  if (label.includes('中长期') || label.includes('长期')) return 'LONG_TERM';
  if (label.includes('中期')) return 'MID_TERM';
  return 'SHORT_TERM';
}

export function parseDraft(raw: unknown, fallbackOutcomeType = 'DRAFT'): DevDraft {
  const rec = asRecord(raw);
  const outcomeType = asStr(rec?.outcomeType).trim() || fallbackOutcomeType;
  const canonicalMap = new Map<string, DevStageGroup>();
  for (const s of STAGE_OPTIONS) {
    canonicalMap.set(s.value, { stage: s.value, stageLabel: s.label, actions: [] });
  }
  const extras: DevStageGroup[] = [];
  const extraMap = new Map<string, DevStageGroup>();
  const rawStages = rec ? asArray(rec.stages) : [];
  rawStages.forEach((s, sIdx) => {
    const sr = asRecord(s) ?? {};
    const code = inferStageCode(sr);
    let group = canonicalMap.get(code) ?? extraMap.get(code);
    if (!group) {
      group = { stage: code, stageLabel: stageLabelOf(code, asStr(sr.stageLabel)), actions: [] };
      extras.push(group);
      extraMap.set(code, group);
    }
    const label = asStr(sr.stageLabel).trim();
    if (label) group.stageLabel = label;
    asArray(sr.actions).forEach((a, aIdx) => {
      const action = parseAction(a, code, sIdx * 100 + aIdx);
      action.stage = code;
      group!.actions.push(action);
    });
  });
  return { outcomeType, stages: [...Array.from(canonicalMap.values()), ...extras] };
}

export function cloneDraft(draft: DevDraft): DevDraft {
  return JSON.parse(JSON.stringify(draft)) as DevDraft;
}

export function serializeDraft(draft: DevDraft): Record<string, unknown> {
  return {
    outcomeType: draft.outcomeType || 'DRAFT',
    stages: draft.stages.map((s) => ({
      stage: s.stage,
      stageLabel: s.stageLabel || stageLabelOf(s.stage),
      actions: s.actions.map((a) => ({
        actionKey: a.actionKey,
        stage: s.stage,
        actionType: a.actionType,
        measureId: a.measureId,
        isCustom: a.isCustom,
        title: a.title,
        rationale: a.rationale,
        evidenceRefs: a.evidenceRefs.map((r) => ({ type: r.type, id: r.id, label: r.label })),
        actionDetail: a.actionDetail,
        expectedOutcome: a.expectedOutcome,
        prerequisites: a.prerequisites.map((p) => p.trim()).filter(Boolean),
        durationHint: a.durationHint,
        reviewMilestone: a.reviewMilestone,
        evidenceLevel: a.evidenceLevel,
        riskNote: a.riskNote,
      })),
    })),
  };
}

export function countDraftActions(draft: DevDraft | null | undefined): number {
  if (!draft) return 0;
  return draft.stages.reduce((sum, s) => sum + s.actions.length, 0);
}

export function parseWish(v: unknown): WishItem {
  const rec = asRecord(v) ?? {};
  return {
    id: asNum(rec.id),
    versionNo: asNum(rec.versionNo),
    status: asStr(rec.status),
    targetPositionId: asNum(rec.targetPositionId),
    targetDirection: asStr(rec.targetDirection),
    rotationScope: asStr(rec.rotationScope),
    preferredActions: asArray(rec.preferredActions).map((x) => asStr(x).trim()).filter(Boolean),
    careerInterestText: asStr(rec.careerInterestText),
    concernsText: asStr(rec.concernsText),
    validUntil: formatDate(rec.validUntil) === '—' ? asStr(rec.validUntil) : formatDate(rec.validUntil),
    sourceType: asStr(rec.sourceType),
    recordedBy: asNum(rec.recordedBy),
    createdAt: asStr(rec.createdAt),
    raw: rec,
  };
}

export function isWishEffective(w: WishItem | null | undefined): boolean {
  if (!w || w.status !== 'SUBMITTED') return false;
  const vu = (w.validUntil || '').slice(0, 10);
  if (!vu) return true;
  return vu >= todayPlusStr(0);
}

export function sortWishesDesc(list: WishItem[]): WishItem[] {
  return [...list].sort((a, b) => (b.versionNo ?? 0) - (a.versionNo ?? 0) || (b.id ?? 0) - (a.id ?? 0));
}

export function parseOfficialEval(v: unknown): OfficialEvalItem {
  const rec = asRecord(v) ?? {};
  const id = asNum(rec.evalId ?? rec.id);
  return {
    id,
    refId: asStr(rec.refId).trim() || (id !== null ? `EVAL:${id}` : ''),
    periodLabel: asStr(rec.periodLabel ?? rec.period),
    performanceRating: asStr(rec.performanceRating ?? rec.performance),
    potentialLevel: asStr(rec.potentialLevel ?? rec.potential),
    successorReadiness: asStr(rec.successorReadiness ?? rec.readiness),
    approvedAt: asStr(rec.approvedAt),
    approvedBy: asStr(rec.approvedBy ?? rec.approvedByName),
    batchId: asNum(rec.batchId),
    raw: rec,
  };
}

export function parseProject(v: unknown): ProjectItem {
  const rec = asRecord(v) ?? {};
  const id = asNum(rec.projectId ?? rec.id);
  return {
    id,
    refId: asStr(rec.refId).trim() || (id !== null ? `PROJECT:${id}` : ''),
    projectCode: asStr(rec.projectCode),
    projectName: asStr(rec.projectName),
    projectType: asStr(rec.projectType),
    roleInProject: asStr(rec.roleInProject),
    startDate: formatDate(rec.startDate) === '—' ? '' : formatDate(rec.startDate),
    endDate: formatDate(rec.endDate) === '—' ? '' : formatDate(rec.endDate),
    outcomeSummary: asStr(rec.outcomeSummary),
    verificationStatus: asStr(rec.verificationStatus),
    sourceType: asStr(rec.sourceType),
    raw: rec,
  };
}

export function parseCompetency(v: unknown): CompetencyItem {
  const rec = asRecord(v) ?? {};
  const itemCode = asStr(rec.itemCode ?? rec.code);
  return {
    itemCode,
    refId: asStr(rec.refId).trim() || (itemCode ? `COMPETENCY:${itemCode}` : ''),
    title: asStr(rec.title ?? rec.name),
    dimensionCode: asStr(rec.dimensionCode),
    content: asStr(rec.content ?? rec.requirement ?? rec.description),
    raw: rec,
  };
}

export function parseMissingItems(v: unknown): MissingItem[] {
  const out: MissingItem[] = [];
  for (const item of asArray(v)) {
    if (typeof item === 'string') {
      if (item.trim()) out.push({ code: '', label: item.trim(), reason: '', actionHint: '', actionRoute: '' });
      continue;
    }
    const rec = asRecord(item);
    if (!rec) continue;
    out.push({
      code: asStr(rec.code),
      label: asStr(rec.label) || asStr(rec.title) || asStr(rec.code) || '待补充材料',
      reason: asStr(rec.reason ?? rec.detail),
      actionHint: asStr(rec.actionHint ?? rec.hint),
      actionRoute: asStr(rec.actionRoute ?? rec.route),
    });
  }
  return out;
}

export function parseEvidenceAssessment(v: unknown): EvidenceAssessment {
  const rec = asRecord(v) ?? {};
  const checksObj = asRecord(rec.checks) ?? asRecord(rec.evidenceChecks) ?? {};
  const knownKeys = ['hasOfficialEval', 'hasProjectEvidence', 'hasValidWish', 'hasCompetencyStandard'];
  const extraKeys = Object.keys(checksObj).filter((k) => !knownKeys.includes(k) && typeof checksObj[k] === 'boolean');
  const keys = [...knownKeys.filter((k) => k in checksObj), ...extraKeys];
  const checks = keys.map((k) => ({
    key: k,
    label: EVIDENCE_CHECK_LABELS[k] ?? k,
    passed: checksObj[k] === true,
    soft: k === 'hasCompetencyStandard',
  }));
  return {
    level: asStr(rec.level),
    checks,
    missingItems: parseMissingItems(rec.missingItems),
  };
}

export function parseGuide(v: unknown): GuideItem[] {
  const rec = asRecord(v);
  const list = rec && Array.isArray(rec.items) ? rec.items : asArray(v);
  const out: GuideItem[] = [];
  for (const item of list) {
    if (typeof item === 'string') {
      if (item.trim()) out.push({ question: item.trim(), purpose: '' });
      continue;
    }
    const r = asRecord(item);
    if (!r) continue;
    const question = asStr(r.question ?? r.title).trim();
    const purpose = asStr(r.purpose ?? r.goal ?? r.reason).trim();
    if (question || purpose) out.push({ question: question || '—', purpose });
  }
  return out;
}

export function parseCommunication(v: unknown): CommunicationItem {
  const rec = asRecord(v) ?? {};
  return {
    id: asNum(rec.id),
    feedbackSource: asStr(rec.feedbackSource ?? rec.sourceType),
    authorUserId: asNum(rec.authorUserId),
    managerSummary: asStr(rec.managerSummary),
    employeeFeedback: asStr(rec.employeeFeedback),
    nextReviewDate: formatDate(rec.nextReviewDate) === '—' ? '' : formatDate(rec.nextReviewDate),
    createdAt: asStr(rec.createdAt),
  };
}

export function parseRevision(v: unknown): RevisionItem {
  const rec = asRecord(v) ?? {};
  const snapRaw = rec.draftSnapshot ?? rec.snapshot ?? rec.currentDraft ?? null;
  return {
    revision: asNum(rec.revision ?? rec.revisionNo),
    editorId: asNum(rec.editorId),
    editNote: asStr(rec.editNote ?? rec.note),
    diffSummary: asRecord(rec.diffSummary) ?? {},
    createdAt: asStr(rec.createdAt),
    draftSnapshot: snapRaw ? parseDraft(snapRaw) : null,
    raw: rec,
  };
}

export function parsePlanDetail(v: unknown): PlanModel {
  const rec = asRecord(v) ?? {};
  const aiRaw = rec.aiDraft;
  const curRaw = rec.currentDraft;
  const hasAi = asRecord(aiRaw) !== null;
  const hasCur = asRecord(curRaw) !== null;
  return {
    id: asNum(rec.id) ?? 0,
    raw: rec,
    planNo: asStr(rec.planNo),
    versionNo: asNum(rec.versionNo),
    status: asStr(rec.status),
    generationStatus: asStr(rec.generationStatus),
    evidenceLevel: asStr(rec.evidenceLevel),
    targetPositionId: asNum(rec.targetPositionId),
    targetPositionName: asStr(rec.targetPositionName),
    wishId: asNum(rec.wishId),
    kbPackageId: asNum(rec.kbPackageId),
    version: asNum(rec.version) ?? 0,
    aiDraft: hasAi ? parseDraft(aiRaw, 'DRAFT') : null,
    currentDraft: hasCur ? parseDraft(curRaw, 'DRAFT') : null,
    hasAiDraft: hasAi,
    missingEvidence: parseMissingItems(rec.missingEvidence),
    discussionGuide: parseGuide(rec.discussionGuide),
    guardReport: asRecord(rec.guardReport),
    managerSummary: asStr(rec.managerSummary),
    confirmedBy: asNum(rec.confirmedBy),
    confirmedAt: asStr(rec.confirmedAt),
    sharedWithEmployee: asBool(rec.sharedWithEmployee),
    createdAt: asStr(rec.createdAt),
    evidenceSnapshot: asRecord(rec.evidenceSnapshot) ?? {},
    revisions: asArray(rec.revisions).map(parseRevision),
    communications: asArray(rec.communications).map(parseCommunication),
  };
}

export interface DiffCounts {
  added: number;
  removed: number;
  modified: number;
  changes: Array<{ actionKey: string; action: string; fields: string[] }>;
}

export function parseDiffSummary(v: unknown): DiffCounts {
  const rec = asRecord(v) ?? {};
  const changes: DiffCounts['changes'] = [];
  for (const c of asArray(rec.changes)) {
    const cr = asRecord(c);
    if (!cr) continue;
    changes.push({
      actionKey: asStr(cr.actionKey),
      action: asStr(cr.action),
      fields: asArray(cr.fields).map((f) => asStr(f)).filter(Boolean),
    });
  }
  return {
    added: asNum(rec.addedCount) ?? 0,
    removed: asNum(rec.removedCount) ?? 0,
    modified: asNum(rec.modifiedCount) ?? 0,
    changes,
  };
}

const FIELD_LABELS: Record<string, string> = {
  title: '标题',
  actionType: '措施类型',
  actionDetail: '具体做法',
  rationale: '推荐理由',
  expectedOutcome: '预期产出',
  prerequisites: '前置条件',
  durationHint: '建议周期',
  reviewMilestone: '复盘节点',
  evidenceRefs: '证据引用',
  evidenceLevel: '证据强度',
  riskNote: '风险备注',
  stage: '所属阶段',
  measureId: '措施库编号',
  isCustom: '自定义标记',
};

export function fieldLabelOf(f: string): string {
  return FIELD_LABELS[f] ?? f;
}

export function flattenOrgTree(nodes: OrgTreeNode[], depth = 0): Array<{ id: number; label: string; orgName: string }> {
  const out: Array<{ id: number; label: string; orgName: string }> = [];
  for (const node of nodes || []) {
    if (!node || typeof node.id !== 'number') continue;
    const prefix = depth > 0 ? `${'　'.repeat(depth)}└ ` : '';
    out.push({ id: node.id, label: `${prefix}${node.orgName || node.orgCode || node.id}`, orgName: node.orgName });
    if (Array.isArray(node.children) && node.children.length > 0) {
      out.push(...flattenOrgTree(node.children, depth + 1));
    }
  }
  return out;
}

const EVIDENCE_FIELD_LABELS: Record<string, string> = {
  refId: '引用编号',
  periodLabel: '评价周期',
  performanceRating: '绩效等级',
  potentialLevel: '潜力等级',
  successorReadiness: '继任准备度',
  approvedAt: '审批通过时间',
  approvedBy: '审批人',
  batchId: '来源批次 ID',
  batchRevision: '批次修订号',
  sourceType: '来源类型',
  projectCode: '项目编码',
  projectName: '项目名称',
  projectType: '项目类型',
  roleInProject: '项目角色',
  startDate: '开始日期',
  endDate: '结束日期',
  outcomeSummary: '成果摘要',
  verificationStatus: '核实状态',
  skillTags: '技能标签',
  targetPositionId: '目标岗位 ID',
  targetDirection: '意向发展方向',
  rotationScope: '轮岗接受范围',
  preferredActions: '偏好发展方式',
  careerInterestText: '兴趣与优势自述',
  concernsText: '顾虑与限制条件',
  validUntil: '有效期至',
  versionNo: '版本号',
  status: '状态',
  itemCode: '条目编码',
  title: '标题',
  dimensionCode: '能力维度编码',
  content: '标准/内容说明',
  id: '记录 ID',
  createdAt: '创建时间',
};

const SKIP_EVIDENCE_KEYS = new Set([
  'companyId',
  'employeeId',
  'activeTaskToken',
  'version',
  'updatedAt',
  'createdBy',
  'recordedBy',
  'calibrationId',
  'supersedesId',
  'originalSnapshot',
  'parsedJson',
]);

export function evidenceFieldRows(rec: Record<string, unknown>): Array<{ label: string; value: string }> {
  const rows: Array<{ label: string; value: string }> = [];
  for (const [k, v] of Object.entries(rec)) {
    if (SKIP_EVIDENCE_KEYS.has(k) || v === null || v === undefined || v === '') continue;
    const label = EVIDENCE_FIELD_LABELS[k] ?? k;
    let value: string;
    if (Array.isArray(v)) {
      value = v.every((x) => typeof x !== 'object') ? v.map((x) => asStr(x)).join('、') : JSON.stringify(v, null, 2);
    } else if (typeof v === 'object') {
      value = JSON.stringify(v, null, 2);
    } else if (typeof v === 'boolean') {
      value = v ? '是' : '否';
    } else {
      value = asStr(v);
    }
    if (k === 'rotationScope') value = rotationLabel(asStr(v));
    if (k === 'preferredActions') value = asArray(v).map((x) => actionTypeLabel(asStr(x))).join('、');
    if (k === 'potentialLevel') value = potentialLabel(asStr(v));
    if (k === 'successorReadiness') value = readinessLabel(asStr(v)) || asStr(v);
    rows.push({ label, value });
  }
  return rows;
}

export function matchEvidenceRecord(
  ref: DevEvidenceRef,
  snapshot: Record<string, unknown>,
  fallbackDetail: Record<string, unknown> | null,
): { record: Record<string, unknown> | null; inWhitelist: boolean | null } {
  const refId = ref.id;
  const rawId = refId.includes(':') ? refId.slice(refId.indexOf(':') + 1) : refId;

  const whitelistArr = snapshot.allowedRefIds ?? snapshot.allowedRefIdsList ?? asRecord(snapshot.meta)?.allowedRefIds;
  let inWhitelist: boolean | null = null;
  if (Array.isArray(whitelistArr)) {
    inWhitelist = whitelistArr.some((x) => asStr(x) === refId || asStr(x) === rawId);
  }

  const matchInList = (list: unknown[], kind: string): Record<string, unknown> | null => {
    for (const item of list) {
      const rec = asRecord(item);
      if (!rec) continue;
      const itemRefId = asStr(rec.refId);
      if (itemRefId && (itemRefId === refId || itemRefId === `${ref.type}:${rawId}`)) return rec;
      if (kind === 'COMPETENCY') {
        if (itemCodeMatches(asStr(rec.itemCode ?? rec.code), rawId, refId)) return rec;
      } else {
        const idVal = asStr(rec.id ?? rec.evalId ?? rec.projectId ?? rec.wishId);
        if (idVal && (idVal === rawId || idVal === refId)) {
          if (!ref.type || kind === ref.type || itemRefId.startsWith(`${ref.type}:`)) return rec;
        }
      }
    }
    return null;
  };

  const containers: Record<string, unknown>[] = [snapshot];
  for (const key of ['inputs', 'evidence', 'snapshot', 'data', 'evidenceInputs']) {
    const sub = asRecord(snapshot[key]);
    if (sub) containers.push(sub);
  }

  for (const c of containers) {
    for (const mapKey of ['refMap', 'refs', 'evidenceMap', 'byRefId']) {
      const m = asRecord(c[mapKey]);
      if (m) {
        const direct = asRecord(m[refId]) ?? asRecord(m[rawId]);
        if (direct) return { record: direct, inWhitelist };
      }
    }
    const groups: Array<[string[], unknown, string]> = [
      [['officialEvaluations', 'evaluations'], c.officialEvaluations ?? c.evaluations, 'EVAL'],
      [['projects'], c.projects, 'PROJECT'],
      [['wishes'], c.wishes, 'WISH'],
      [['wish'], c.wish, 'WISH'],
      [['competencyRequirements', 'competencies'], c.competencyRequirements ?? c.competencies, 'COMPETENCY'],
    ];
    for (const [, val, kind] of groups) {
      const list = Array.isArray(val) ? val : asRecord(val) ? [val] : [];
      const found = matchInList(list, kind);
      if (found) return { record: found, inWhitelist };
    }
    for (const val of Object.values(c)) {
      if (Array.isArray(val) && val.length > 0 && isRecord(val[0]) && 'refId' in val[0]) {
        const found = matchInList(val, ref.type);
        if (found) return { record: found, inWhitelist };
      }
    }
  }

  if (fallbackDetail) {
    const fbGroups: Array<[unknown, string]> = [
      [fallbackDetail.officialEvaluations, 'EVAL'],
      [fallbackDetail.projects, 'PROJECT'],
      [fallbackDetail.wishes, 'WISH'],
      [fallbackDetail.competencyRequirements, 'COMPETENCY'],
    ];
    for (const [list, kind] of fbGroups) {
      if (Array.isArray(list)) {
        const found = matchInList(list, kind);
        if (found) return { record: found, inWhitelist };
      }
    }
  }

  return { record: null, inWhitelist };
}

function itemCodeMatches(itemCode: string, rawId: string, refId: string): boolean {
  if (!itemCode) return false;
  return itemCode === rawId || itemCode === refId;
}
