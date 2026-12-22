export const BOUNDARY_NOTICE =
  '能力边界声明：本对练系统的语音能力仅包含语音转文字（ASR）与文本转语音朗读（TTS）。AI 候选人通过文本语义与语音朗读模拟应答，不具备真人语气、情绪与非语言表达。本系统不采集摄像头视频，不进行表情、微表情、眼神、姿态、声纹或语调情绪识别，也不基于上述维度评分。所有反馈仅供面试官训练参考，不构成对任何人的正式人事评价。';

export const SESSION_BOUNDARY_BANNER =
  '本系统仅处理文字与语音转写（ASR），候选人语音为合成朗读（TTS）；不采集视频，不识别情绪、表情或非语言表达，相关维度不计分。';

export const AI_HR_DECISION_NOTICE =
  'AI 生成内容仅供训练与管理讨论参考，不构成录用、晋升、调岗、调薪或淘汰决定；所有人事决定由人作出。';

export const JOB_FAMILY_OPTIONS = ['投行', '研究', '财富管理', '金融科技'];

export const ROLE_LABELS: Record<string, string> = {
  HR_MANAGER: '人力资源管理人员',
  BIZ_MANAGER: '业务管理者',
  INTERVIEWER: '面试官 / 员工',
  REVIEWER: '盘点复核审批人',
};

export const ROLE_SCOPE_HINTS: Record<string, string> = {
  HR_MANAGER: '负责全公司或授权范围盘点、知识与规则维护、发展建议与对练复核',
  BIZ_MANAGER: '负责本部门及下级部门数据、盘点校准、发展沟通与团队对练查看',
  INTERVIEWER: '参与 AI 模拟对练与本人报告回放；绑定员工档案后可填报本人发展意愿',
  REVIEWER: '负责盘点批次审批与复核，按职责分离规则不得审批本人提交的批次',
};

export type TagType = 'primary' | 'success' | 'warning' | 'danger' | 'info';

export const SESSION_STATUS_META: Record<string, { label: string; type: TagType }> = {
  READY: { label: '待开始', type: 'info' },
  IN_PROGRESS: { label: '对练进行中', type: 'primary' },
  GENERATING_REPORT: { label: '报告生成中', type: 'warning' },
  COMPLETED: { label: '已完成', type: 'success' },
  REPORT_FAILED: { label: '报告生成失败', type: 'danger' },
  ABORTED: { label: '已放弃', type: 'info' },
};

export const REPORT_STATUS_META: Record<string, { label: string; type: TagType }> = {
  NONE: { label: '未生成报告', type: 'info' },
  PENDING: { label: '报告排队中', type: 'warning' },
  RUNNING: { label: '报告生成中', type: 'warning' },
  DONE: { label: '报告已完成', type: 'success' },
  FAILED: { label: '报告失败', type: 'danger' },
};

export const SCENARIO_TYPE_LABELS: Record<string, string> = {
  STAR_BEHAVIOR: '行为面试与 STAR 深挖',
  PROFESSIONAL_DEEP: '岗位专业案例深挖',
  ATTRACTION_MIXED: '专业面试与人才吸引',
  MIXED_FULL: '综合完整面试',
};

export const CANDIDATE_STYLE_LABELS: Record<string, string> = {
  CONCISE: '表达简洁保守',
  JUMPY: '陈述跳跃，需主动追问',
  STRUCTURED: '条理清晰，但可能缺量化',
};

export const DIMENSION_NAMES: Record<string, string> = {
  COVERAGE: '岗位考察覆盖与规划',
  STAR_PROBE: 'STAR 追问与证据深挖',
  QUESTION_QUALITY: '提问质量与节奏把控',
  ANCHOR_FEEDBACK: '基于锚点的归纳与校准意识',
  ATTRACTION_COMPLIANCE: '人才吸引沟通与职业合规',
};

export const COVERAGE_STATUS_META: Record<string, { label: string; type: TagType }> = {
  MISSING: { label: '完全未触及', type: 'danger' },
  MENTIONED: { label: '提及但未深挖', type: 'warning' },
  PROBED: { label: '已有效追问', type: 'primary' },
  EVIDENCED: { label: '证据较充分', type: 'success' },
};

export interface StarStageDef {
  code: string;
  name: string;
  triggerTag: string;
}

export const STAR_STAGES: StarStageDef[] = [
  { code: 'S', name: '情境背景', triggerTag: 'S_BACKGROUND' },
  { code: 'T', name: '任务目标', triggerTag: 'T_GOAL' },
  { code: 'A', name: '个人行动', triggerTag: 'A_PERSONAL_ACTION' },
  { code: 'R', name: '量化结果', triggerTag: 'R_QUANTIFIED_RESULT' },
];

export const TRIGGER_TAG_OPTIONS = [
  { value: 'S_BACKGROUND', label: 'S 情境背景（S_BACKGROUND）' },
  { value: 'T_GOAL', label: 'T 任务目标（T_GOAL）' },
  { value: 'A_PERSONAL_ACTION', label: 'A 个人行动（A_PERSONAL_ACTION）' },
  { value: 'R_QUANTIFIED_RESULT', label: 'R 量化结果（R_QUANTIFIED_RESULT）' },
  { value: 'TRADEOFF', label: '取舍与复盘（TRADEOFF）' },
];

const STAR_TAG_NAMES: Record<string, string> = {
  S_BACKGROUND: 'S · 情境背景',
  T_GOAL: 'T · 任务目标',
  A_PERSONAL_ACTION: 'A · 个人行动',
  R_QUANTIFIED_RESULT: 'R · 量化结果',
  TRADEOFF: '取舍与复盘',
  TRADEOFF_DECISION: '取舍与复盘',
  S: 'S · 情境背景',
  T: 'T · 任务目标',
  A: 'A · 个人行动',
  R: 'R · 量化结果',
};

export function asRecord(value: unknown): Record<string, unknown> | null {
  return value !== null && typeof value === 'object' && !Array.isArray(value)
    ? (value as Record<string, unknown>)
    : null;
}

export function asArray(value: unknown): unknown[] {
  return Array.isArray(value) ? value : [];
}

export function toStr(value: unknown, fallback = ''): string {
  if (typeof value === 'string') return value;
  if (typeof value === 'number' && Number.isFinite(value)) return String(value);
  return fallback;
}

export function toNum(value: unknown): number | null {
  if (typeof value === 'number' && Number.isFinite(value)) return value;
  if (typeof value === 'string' && value.trim() !== '') {
    const parsed = Number(value);
    return Number.isFinite(parsed) ? parsed : null;
  }
  return null;
}

export function errMessage(err: unknown, fallback = '请求失败，请稍后重试'): string {
  if (err instanceof Error && err.message) return err.message;
  const obj = asRecord(err);
  const message = obj && typeof obj.message === 'string' ? obj.message : '';
  return message || fallback;
}

export function apiErrorCode(err: unknown): number | null {
  if (err && typeof err === 'object' && 'code' in err) {
    return toNum((err as { code?: unknown }).code);
  }
  return null;
}

export function roleLabel(code: string): string {
  return ROLE_LABELS[code] ?? code;
}

export function sessionStatusLabel(status: string): string {
  return SESSION_STATUS_META[status]?.label ?? status;
}

export function sessionStatusTag(status: string): TagType {
  return SESSION_STATUS_META[status]?.type ?? 'info';
}

export function reportStatusLabel(status: string): string {
  return REPORT_STATUS_META[status]?.label ?? status;
}

export function reportStatusTag(status: string): TagType {
  return REPORT_STATUS_META[status]?.type ?? 'info';
}

export function modeLabel(mode: string): string {
  return mode === 'GUIDED' ? 'GUIDED · 规则引导' : mode === 'FREE' ? 'FREE · 自由对练' : mode || '—';
}

export function scenarioTypeLabel(type: string): string {
  return SCENARIO_TYPE_LABELS[type] ?? (type || '对练情境');
}

export function candidateStyleLabel(style: string): string {
  return CANDIDATE_STYLE_LABELS[style] ?? (style || '自然应答');
}

export function dimensionLabel(code: string): string {
  return DIMENSION_NAMES[code] ?? (code || '综合维度');
}

export function coverageMeta(status: string): { label: string; type: TagType } {
  return COVERAGE_STATUS_META[status] ?? { label: status || '未知', type: 'info' };
}

export function starTagLabel(tag: string): string {
  return STAR_TAG_NAMES[tag] ?? tag;
}

/** 从规则标签或 STAR 命中标签识别所属 S/T/A/R 阶段。 */
export function starStageCodeOfTag(tag: string): string | null {
  const upper = tag.trim().toUpperCase();
  if (upper === 'S' || upper.startsWith('S_') || upper === 'STAR_S') return 'S';
  if (upper === 'T' || upper.startsWith('T_') || upper === 'STAR_T') return 'T';
  if (upper === 'A' || upper.startsWith('A_') || upper === 'STAR_A') return 'A';
  if (upper === 'R' || upper.startsWith('R_') || upper === 'STAR_R') return 'R';
  return null;
}

export function formatDateTime(value: unknown): string {
  const raw = toStr(value).trim();
  if (!raw) return '—';
  const date = new Date(raw);
  if (Number.isNaN(date.getTime())) return raw;
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`;
}

export function formatScore(value: unknown, digits = 1): string {
  const n = toNum(value);
  return n === null ? '—' : n.toFixed(digits);
}

export interface CoachTurn {
  turnNo: number;
  clientTurnId: string;
  channel: string;
  text: string;
  rawAsrText: string | null;
  asrCorrected: boolean;
  audioKey: string | null;
  audioOrigin: string;
  candidateText: string;
  candidateQuestion: string | null;
  ttsAvailable: boolean;
  usedFactKeys: string[];
  ruleTags: string[];
  starStageHits: string[];
  complianceHits: string[];
  occurredAt: string;
  responseSource: string;
}

export function normalizeTurn(raw: unknown, fallbackIndex: number): CoachTurn {
  const obj = asRecord(raw) ?? {};
  const candidateObj = asRecord(obj.candidate);
  const ruleSignals = asRecord(obj.ruleSignals);
  const turnNo = toNum(obj.turnNo) ?? fallbackIndex + 1;
  const text = toStr(obj.text) || toStr(obj.interviewerText);
  const rawAsr = obj.rawAsrText === null || obj.rawAsrText === undefined ? null : toStr(obj.rawAsrText);
  const candidateText = toStr(obj.candidateText) || toStr(candidateObj?.text) || toStr(obj.answerText);
  const candidateQuestionRaw = obj.candidateQuestion ?? candidateObj?.question;
  const candidateQuestion = typeof candidateQuestionRaw === 'string' && candidateQuestionRaw.trim()
    ? candidateQuestionRaw
    : null;
  const starHits = asArray(obj.starStageHits).map((v) => toStr(v)).filter(Boolean);
  const ruleTags = asArray(obj.ruleTags ?? ruleSignals?.ruleTags).map((v) => toStr(v)).filter(Boolean);
  const complianceHits = asArray(obj.complianceHits ?? ruleSignals?.complianceHits)
    .map((v) => toStr(v))
    .filter(Boolean);
  const asrCorrected =
    typeof obj.asrCorrected === 'boolean'
      ? obj.asrCorrected
      : rawAsr !== null && rawAsr.trim() !== text.trim();

  return {
    turnNo,
    clientTurnId: toStr(obj.clientTurnId),
    channel: toStr(obj.channel, 'TEXT'),
    text,
    rawAsrText: rawAsr,
    asrCorrected,
    audioKey: obj.audioKey ? toStr(obj.audioKey) : null,
    audioOrigin: toStr(obj.audioOrigin),
    candidateText,
    candidateQuestion,
    ttsAvailable: obj.ttsAvailable !== false,
    usedFactKeys: asArray(obj.usedFactKeys).map((v) => toStr(v)).filter(Boolean),
    ruleTags,
    starStageHits: starHits.length ? starHits : ruleTags,
    complianceHits,
    occurredAt: toStr(obj.occurredAt),
    responseSource: toStr(obj.responseSource, 'LLM'),
  };
}

export function normalizeTurns(value: unknown): CoachTurn[] {
  return asArray(value)
    .map((item, index) => normalizeTurn(item, index))
    .sort((a, b) => a.turnNo - b.turnNo);
}

/* ------------------------- 公开简历安全渲染 ------------------------- */

const FORBIDDEN_RESUME_KEY =
  /hidden|layer|phone|mobile|tel|email|mail|idcard|id_card|gender|sex|age|birth|marital|ethnic|nation|native|household|photo|avatar|politic|religion|health|salary|basic/i;

const PUBLIC_KEY_LABELS: Array<{ keys: string[]; label: string; tags?: boolean }> = [
  { keys: ['targetPosition', 'positionTitle', 'positionName', 'targetPositionTitle'], label: '目标岗位' },
  { keys: ['education', 'educations', 'educationBackground', 'eduBackground'], label: '教育背景' },
  { keys: ['workSummary', 'workOverview'], label: '工作概述' },
  { keys: ['experiences', 'experience', 'workExperience', 'workExperiences', 'employmentHistory'], label: '工作经历' },
  { keys: ['projects', 'projectExperience', 'projectExperiences', 'projectHighlights'], label: '项目经历' },
  { keys: ['skills', 'skillTags', 'skillsText'], label: '技能标签', tags: true },
  { keys: ['summary', 'selfSummary', 'selfEvaluation', 'profileSummary'], label: '综合摘要' },
  { keys: ['certificates', 'certifications'], label: '证书与资质' },
  { keys: ['highlights', 'achievements', 'strengths'], label: '经历亮点' },
  { keys: ['intent', 'jobIntent'], label: '求职方向' },
];

export interface PublicResumeEntry {
  key: string;
  label: string;
  kind: 'text' | 'list' | 'tags';
  text: string;
  items: string[];
}

function safeScalarText(value: unknown, depth = 0): string {
  if (depth > 2 || value === null || value === undefined) return '';
  if (typeof value === 'string') return value.trim();
  if (typeof value === 'number' || typeof value === 'boolean') return String(value);
  if (Array.isArray(value)) {
    return value
      .map((item) => safeScalarText(item, depth + 1))
      .filter(Boolean)
      .join('；');
  }
  const obj = asRecord(value);
  if (!obj) return '';
  const parts: string[] = [];
  for (const [k, v] of Object.entries(obj)) {
    if (FORBIDDEN_RESUME_KEY.test(k)) continue;
    if (k === 'expectedSalary' || k === 'expectedCity' || k === 'workType') continue;
    const sv = safeScalarText(v, depth + 1);
    if (!sv) continue;
    const knownLabel = publicKeyLabelFor(k);
    parts.push(knownLabel ? `${knownLabel}：${sv}` : sv);
  }
  return parts.join('，');
}

function publicKeyLabelFor(key: string): string {
  for (const group of PUBLIC_KEY_LABELS) {
    if (group.keys.includes(key)) return group.label;
  }
  const subLabels: Record<string, string> = {
    school: '学校',
    major: '专业',
    degree: '学历',
    company: '单位',
    orgName: '部门',
    title: '职位',
    position: '岗位',
    role: '角色',
    name: '名称',
    startDate: '开始',
    endDate: '结束',
    period: '时间',
    description: '内容',
    detail: '说明',
    content: '内容',
    outcome: '成果',
    text: '说明',
    direction: '方向',
    expectedPosition: '意向岗位',
    expectedCategory: '意向方向',
  };
  return subLabels[key] ?? '';
}

export function isSafePublicResumeKey(key: string): boolean {
  if (FORBIDDEN_RESUME_KEY.test(key)) return false;
  if (key === 'hiddenLayers' || key === 'hidden_layers' || key === 'layerText') return false;
  return true;
}

export function sanitizePublicResume(input: unknown): Record<string, unknown> {
  const obj = asRecord(input);
  if (!obj) return {};
  const out: Record<string, unknown> = {};
  for (const [k, v] of Object.entries(obj)) {
    if (!isSafePublicResumeKey(k)) continue;
    if (v === null || v === undefined) continue;
    if (Array.isArray(v)) {
      const cleaned = v
        .map((item) => (asRecord(item) ? sanitizePublicResume(item) : item))
        .filter((item) => {
          if (typeof item === 'string') return item.trim() !== '';
          if (asRecord(item)) return Object.keys(item).length > 0;
          return item !== null && item !== undefined;
        });
      if (cleaned.length) out[k] = cleaned;
    } else if (asRecord(v)) {
      const nested = sanitizePublicResume(v);
      if (Object.keys(nested).length) out[k] = nested;
    } else {
      out[k] = v;
    }
  }
  return out;
}

function entryFromValue(key: string, label: string, value: unknown, tags = false): PublicResumeEntry | null {
  if (Array.isArray(value)) {
    const items = value.map((item) => safeScalarText(item)).filter(Boolean);
    if (!items.length) return null;
    return { key, label, kind: tags ? 'tags' : 'list', text: items.join('；'), items };
  }
  if (asRecord(value)) {
    const obj = value as Record<string, unknown>;
    if (key === 'intent' || key === 'jobIntent') {
      const direction = toStr(obj.direction) || toStr(obj.targetPosition) || toStr(obj.expectedPosition) || toStr(obj.expectedCategory);
      if (direction) return { key, label, kind: 'text', text: direction, items: [] };
    }
    const lines: string[] = [];
    for (const [k, v] of Object.entries(obj)) {
      if (!isSafePublicResumeKey(k)) continue;
      const sv = safeScalarText(v);
      if (!sv) continue;
      const subLabel = publicKeyLabelFor(k);
      lines.push(subLabel ? `${subLabel}：${sv}` : sv);
    }
    if (!lines.length) return null;
    return { key, label, kind: 'list', text: lines.join('；'), items: lines };
  }
  const text = toStr(value).trim();
  if (!text) return null;
  if (tags) {
    const items = text.split(/[,，、\n|]/).map((s) => s.trim()).filter(Boolean);
    return { key, label, kind: 'tags', text, items: items.length ? items : [text] };
  }
  return { key, label, kind: 'text', text, items: [] };
}

/** 只提取公开简历白名单字段；绝不读取或渲染隐藏层、联系方式与敏感人口学字段。 */
export function publicResumeEntries(resume: Record<string, unknown> | null | undefined): PublicResumeEntry[] {
  const obj = asRecord(resume);
  if (!obj) return [];
  const usedKeys = new Set<string>();
  const entries: PublicResumeEntry[] = [];

  for (const group of PUBLIC_KEY_LABELS) {
    let entry: PublicResumeEntry | null = null;
    for (const k of group.keys) {
      if (!(k in obj)) continue;
      usedKeys.add(k);
      if (!entry) entry = entryFromValue(k, group.label, obj[k], group.tags);
    }
    if (entry) entries.push(entry);
  }

  for (const [k, v] of Object.entries(obj)) {
    if (usedKeys.has(k) || !isSafePublicResumeKey(k)) continue;
    if (k === 'basic' || k === 'rawText' || k === 'rawResume') continue;
    const entry = entryFromValue(k, publicKeyLabelFor(k) || '补充公开信息', v, false);
    if (entry) entries.push(entry);
  }
  return entries;
}

/* ------------------------- 报告辅助解析 ------------------------- */

export interface EvidenceRef {
  turnNo: number | null;
  quote: string;
}

export function extractEvidence(value: unknown): EvidenceRef[] {
  const out: EvidenceRef[] = [];
  for (const item of asArray(value)) {
    const obj = asRecord(item);
    if (obj) {
      const quote = toStr(obj.quote) || toStr(obj.text);
      if (quote.trim()) out.push({ turnNo: toNum(obj.turnNo), quote });
    } else {
      const quote = toStr(item);
      if (quote.trim()) out.push({ turnNo: null, quote });
    }
  }
  return out;
}

/** 将字符串或常见对象数组统一转为可读文本列表。 */
export function textList(value: unknown): string[] {
  if (typeof value === 'string') {
    return value.trim() ? [value.trim()] : [];
  }
  const out: string[] = [];
  for (const item of asArray(value)) {
    if (typeof item === 'string') {
      if (item.trim()) out.push(item.trim());
      continue;
    }
    const obj = asRecord(item);
    if (!obj) continue;
    const title = toStr(obj.title) || toStr(obj.label) || toStr(obj.concernCode);
    const detail = toStr(obj.detail) || toStr(obj.reason) || toStr(obj.text) || toStr(obj.questionHint) || toStr(obj.question) || toStr(obj.description);
    const combined = title && detail && title !== detail ? `${title}：${detail}` : title || detail;
    if (combined) out.push(combined);
  }
  return out;
}

export function createUuid(): string {
  if (typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function') {
    return crypto.randomUUID();
  }
  return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, (ch) => {
    const r = Math.floor(Math.random() * 16);
    const v = ch === 'x' ? r : (r & 0x3) | 0x8;
    return v.toString(16);
  });
}

export async function copyTextToClipboard(text: string): Promise<boolean> {
  try {
    if (navigator.clipboard && window.isSecureContext) {
      await navigator.clipboard.writeText(text);
      return true;
    }
  } catch {
    // 降级到隐藏文本框复制
  }
  try {
    const ta = document.createElement('textarea');
    ta.value = text;
    ta.style.position = 'fixed';
    ta.style.opacity = '0';
    document.body.appendChild(ta);
    ta.select();
    const ok = document.execCommand('copy');
    document.body.removeChild(ta);
    return ok;
  } catch {
    return false;
  }
}
