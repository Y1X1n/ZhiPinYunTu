<script setup lang="ts">
import { useUnsavedChanges } from '../../components/talent/useUnsavedChanges';
import { computed, onMounted, ref, watch } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import {
  createRuleConfig,
  listRuleConfigs,
  publishRuleConfig,
  trialRunRuleConfig,
  updateRuleConfig,
} from '../../api/talentKb';
import { listInventoryBatches } from '../../api/inventory';
import type { InventoryBatch } from '../../api/inventory';
import { useTalentStore } from '../../stores/talent';
import {
  COACH_DIMENSION_OPTIONS,
  asRecord,
  deepClone,
  errMessage,
  isPlainObject,
  packageStatusLabel,
  packageStatusTag,
  toText,
} from '../../components/talent/kb/kbMeta';
import { evidenceLevelMeta } from '../../components/talent/dev/devUtils';
import { fieldLabel } from '../../components/talent/inventory/inventoryFields';
import { entityLabel, potentialLabel, readinessLabel, severityLabel, ruleNameLabel } from '../../components/talent/inventory/inventoryMeta';
import RuleParamValue from '../../components/talent/kb/RuleParamValue.vue';

type RuleSetCode = 'INVENTORY' | 'COACH_SCORE' | 'DEV_GATE';

interface RuleSetOption {
  value: RuleSetCode;
  label: string;
  desc: string;
}

const RULE_SET_OPTIONS: RuleSetOption[] = [
  { value: 'INVENTORY', label: '盘点校验规则', desc: '共 12 项检查。可在草稿中设置是否启用、严重级别和阈值。' },
  { value: 'COACH_SCORE', label: '对练反馈权重', desc: '识人反馈 5 维权重、1–5 级锚点映射分与合规扣分参数' },
  { value: 'DEV_GATE', label: '发展证据要求', desc: 'AI 发展建议生成前的正式评价期数与已核实项目经历最低要求' },
];

interface InventoryRuleMeta {
  code: string;
  name: string;
  defaultSeverity: 'BLOCKER' | 'WARNING' | 'INFO';
  desc: string;
  lockBlocker?: boolean;
  allowInfo: boolean;
  paramLabels: Record<string, string>;
}

const INVENTORY_RULES: InventoryRuleMeta[] = [
  {
    code: 'R01_REQUIRED_MISSING',
    name: '必填内容或工作表缺失',
    defaultSeverity: 'BLOCKER',
    desc: '检查文件和工作表是否齐全，标出必填内容缺失的工作表和行号。',
    allowInfo: false,
    paramLabels: { requiredRosterFields: '必填项目' },
  },
  {
    code: 'R02_DUPLICATE_KEY',
    name: '工号、部门岗位组合或项目编号重复',
    defaultSeverity: 'BLOCKER',
    desc: '检查同一版材料中是否有重复记录，可按来源行逐一核对。',
    allowInfo: false,
    paramLabels: {},
  },
  {
    code: 'R03_TYPE_OR_ENUM_INVALID',
    name: '数值、等级或日期有误',
    defaultSeverity: 'BLOCKER',
    desc: '检查人数是否为非负整数、等级是否在可选范围内、日期格式是否正确。',
    allowInfo: false,
    paramLabels: { allowedPerfGrades: '允许绩效等级集合', allowedPotentialGrades: '允许潜力等级集合' },
  },
  {
    code: 'R04_ORPHAN_REFERENCE',
    name: '跨表引用不存在或部门岗位不匹配',
    defaultSeverity: 'BLOCKER',
    desc: '校验底表部门/岗位编码存在性、后备表候选人与岗位引用、项目表工号引用完整性。',
    allowInfo: false,
    paramLabels: {},
  },
  {
    code: 'R05_REPORTED_HEADCOUNT_MISMATCH',
    name: '上报在岗人数与底表实际人数不一致',
    defaultSeverity: 'BLOCKER',
    desc: '按部门 + 岗位对比底表去重工号人数与编制表上报在岗人数，统计口径分开不混淆。',
    allowInfo: true,
    paramLabels: { allowDowngradeToWarning: '允许降为提示（统计仍分开口径）' },
  },
  {
    code: 'R06_TOTAL_HEADCOUNT_MISMATCH',
    name: '部门/总盘点人数与汇总口径不一致',
    defaultSeverity: 'WARNING',
    desc: '校验部门底表人数之和与批次声明总人数或部门控制数的一致性。',
    allowInfo: true,
    paramLabels: { allowToleranceCount: '允许人数容差' },
  },
  {
    code: 'R07_RATIO_OUT_OF_RANGE',
    name: '单项分布比例越界/异常',
    defaultSeverity: 'WARNING',
    desc: '按全批次和部门分别计算高潜占比、绩效 S+A 占比、低绩效占比与职级占比是否超出配置阈值；分母为 0 显示 N/A。',
    allowInfo: true,
    paramLabels: {
      highPotentialMaxPct: '高潜占比上限（%）',
      highPotentialMinPct: '高潜占比下限（%）',
      perfAboveAMaxPct: '绩效 S+A 占比上限（%）',
      perfAboveAMinPct: '绩效 S+A 占比下限（%）',
      lowPerfMaxPct: '低绩效 C+D 占比上限（%）',
      levelMaxPct: '任一职级占比上限（%）',
    },
  },
  {
    code: 'R08_RATIO_SUM_OR_SELF_REPORT_MISMATCH',
    name: '比例加总不为 100% 或自报占比与实算不符',
    defaultSeverity: 'WARNING',
    desc: '校验结构占比列或自报占比与底表实算分布的差异是否超过容差（百分点）。',
    allowInfo: true,
    paramLabels: {
      sumTolerancePct: '合计容差（百分点）',
      expectedSumPct: '结构占比合计目标（%）',
      ratioTolerancePct: '高潜占比差值容差（百分点）',
      tolerancePct: '比例差值容差（百分点）',
    },
  },
  {
    code: 'R09_KEY_POSITION_SUCCESSOR_GAP',
    name: '关键岗位后备缺口',
    defaultSeverity: 'WARNING',
    desc: '检查每个关键岗位的后备总人数和可立即上岗的人数是否达到最低要求。',
    allowInfo: true,
    paramLabels: {
      minSuccessorsPerKeyPosition: '关键岗位最少后备人数',
      minReadyNowPerKeyPosition: '最少即战后备人数（0 不强制）',
    },
  },
  {
    code: 'R10_PIPELINE_STRUCTURE_GAP',
    name: '梯队职级断层/结构倒挂',
    defaultSeverity: 'WARNING',
    desc: '按序列和职级检查高职级人数与低一级人数比值倒挂，或相邻职级断层。',
    allowInfo: true,
    paramLabels: { inversionMaxRatio: '职级倒挂人数比阈值', minAdjacentLevelRatio: '相邻职级最低人数比' },
  },
  {
    code: 'R11_LOGIC_CONFLICT',
    name: '业务逻辑冲突线索',
    defaultSeverity: 'WARNING',
    desc: '识别后备为岗位现任者本人、即战任职月数不足、后备过度集中、项目日期倒置等线索。',
    allowInfo: true,
    paramLabels: { minReadyNowTenureMonths: '即战后备最低任职月数', maxConcurrentNominations: '同一人最多被提名岗位数' },
  },
  {
    code: 'R12_SCOPE_VIOLATION',
    name: '数据范围越界行',
    defaultSeverity: 'BLOCKER',
    desc: '材料中只要有一行超出您的管辖部门，整批材料都无法导入。',
    lockBlocker: true,
    allowInfo: false,
    paramLabels: {},
  },
];

interface RuleConfigRow {
  id: number;
  ruleSet: string;
  versionNo: number;
  configJson: unknown;
  status: string;
  isActive: boolean;
  version: number;
  publishedAt?: string | null;
  [key: string]: unknown;
}

const router = useRouter();
const talentStore = useTalentStore();
const canManage = computed(() => talentStore.hasPerm('kb:manage'));
const canPublishPerm = computed(() => talentStore.hasPerm('kb:publish'));

const activeRuleSet = ref<RuleSetCode>('INVENTORY');
const activeRuleSetMeta = computed(
  () => RULE_SET_OPTIONS.find((opt) => opt.value === activeRuleSet.value) ?? RULE_SET_OPTIONS[0],
);

const rulesLoading = ref(true);
const rulesError = ref('');
const ruleList = ref<RuleConfigRow[]>([]);
const selectedRuleId = ref<number | undefined>(undefined);
const draftConfig = ref<Record<string, unknown>>({});
const savedConfigSnapshot = ref('');

const actionMessageError = ref('');
const saveError = ref('');
const publishError = ref('');
const saving = ref(false);
const publishing = ref(false);
const copying = ref(false);

const selectedRule = computed<RuleConfigRow | null>(
  () => ruleList.value.find((row) => row.id === selectedRuleId.value) ?? null,
);
const isDraft = computed(() => selectedRule.value?.status === 'DRAFT');
const isEditable = computed(() => canManage.value && isDraft.value);
const invalidParams = ref(new Set<string>());
const busy = computed(() => saving.value || publishing.value || copying.value || trialLoading.value);
function checkParam(key: string, invalid: boolean) {
  if (invalid) invalidParams.value.add(key);
  else invalidParams.value.delete(key);
}
const dirty = computed(
  () => invalidParams.value.size > 0 ||
    (Boolean(selectedRule.value) && JSON.stringify(draftConfig.value) !== savedConfigSnapshot.value),
);

const canDiscard = useUnsavedChanges(
  () => dirty.value, () => busy.value,
  '当前规则草稿尚未保存。继续操作将放弃本次修改，已保存的版本不受影响。',
);

function normalizeRuleRow(raw: Record<string, unknown>): RuleConfigRow {
  return {
    ...raw,
    id: Number(raw.id),
    ruleSet: toText(raw.ruleSet, activeRuleSet.value),
    versionNo: Number(raw.versionNo ?? 0),
    configJson: raw.configJson ?? {},
    status: toText(raw.status, 'DRAFT'),
    isActive: Boolean(raw.isActive),
    version: Number(raw.version ?? 0),
    publishedAt: (raw.publishedAt as string | null | undefined) ?? null,
  };
}

/* ------------------------------ configJson 解析与位置兼容 ------------------------------ */

function resolveInventoryContainer(root: Record<string, unknown>, code: string): Record<string, unknown> {
  const inv = isPlainObject(root.inventory) ? root.inventory : null;
  if (inv && isPlainObject(inv[code])) return inv;
  if (isPlainObject(root[code])) return root;
  if (inv) return inv;
  return root;
}

function normalizeInventoryConfig(raw: unknown): Record<string, unknown> {
  const root = { ...asRecord(raw) };
  if (isPlainObject(raw)) {
    for (const [k, v] of Object.entries(raw)) root[k] = v;
  }
  for (const meta of INVENTORY_RULES) {
    const container = resolveInventoryContainer(root, meta.code);
    const existing = container[meta.code];
    if (!isPlainObject(existing)) {
      container[meta.code] = { enabled: true, severity: meta.defaultSeverity, params: {} };
    } else {
      if (typeof existing.enabled !== 'boolean') existing.enabled = existing.enabled !== false;
      if (typeof existing.severity !== 'string' || !existing.severity) existing.severity = meta.defaultSeverity;
      if (!isPlainObject(existing.params)) existing.params = {};
    }
  }
  return root;
}

function canonicalDimKey(obj: Record<string, unknown>, code: string): string | undefined {
  if (Object.prototype.hasOwnProperty.call(obj, code)) return code;
  const norm = (s: string) => s.replace(/_/g, '').toLowerCase();
  return Object.keys(obj).find((k) => norm(k) === norm(code));
}

function normalizeCoachScoreConfig(raw: unknown): Record<string, unknown> {
  const root = deepClone(asRecord(raw));
  const coachSub = isPlainObject(root.coachScore) ? root.coachScore : null;
  const srcWeights = isPlainObject(root.weights)
    ? root.weights
    : coachSub && isPlainObject(coachSub.weights)
      ? coachSub.weights
      : {};
  const weights: Record<string, unknown> = { ...srcWeights };
  for (const dim of COACH_DIMENSION_OPTIONS) {
    const matched = canonicalDimKey(srcWeights, dim.code);
    const rawVal = matched ? srcWeights[matched] : undefined;
    const num = typeof rawVal === 'number' ? rawVal : Number(rawVal ?? 0) || 0;
    for (const key of Object.keys(weights)) {
      if (key !== dim.code && key.replace(/_/g, '').toLowerCase() === dim.code.toLowerCase()) {
        delete weights[key];
      }
    }
    weights[dim.code] = num;
  }
  root.weights = weights;

  const srcScores = isPlainObject(root.anchorLevelScores)
    ? root.anchorLevelScores
    : coachSub && isPlainObject(coachSub.anchorLevelScores)
      ? coachSub.anchorLevelScores
      : {};
  const scores: Record<string, unknown> = { ...srcScores };
  const defaultScores: Record<string, number> = { '1': 20, '2': 40, '3': 60, '4': 80, '5': 100 };
  for (let lv = 1; lv <= 5; lv++) {
    const k = String(lv);
    scores[k] = typeof scores[k] === 'number' ? (scores[k] as number) : Number(scores[k] ?? defaultScores[k]) || defaultScores[k];
  }
  root.anchorLevelScores = scores;
  return root;
}

function prepareDraftConfig(ruleSet: RuleSetCode, rawConfigJson: unknown): Record<string, unknown> {
  let parsed: unknown = rawConfigJson;
  if (typeof rawConfigJson === 'string' && rawConfigJson.trim()) {
    try {
      parsed = JSON.parse(rawConfigJson);
    } catch {
      parsed = {};
    }
  } else {
    parsed = deepClone(rawConfigJson ?? {});
  }
  if (ruleSet === 'INVENTORY') return normalizeInventoryConfig(parsed);
  if (ruleSet === 'COACH_SCORE') return normalizeCoachScoreConfig(parsed);
  return deepClone(isPlainObject(parsed) ? parsed : {});
}

function applySelectedToEditor(): void {
  invalidParams.value.clear();
  const row = selectedRule.value;
  if (!row) {
    draftConfig.value = {};
    savedConfigSnapshot.value = '';
    return;
  }
  const prepared = prepareDraftConfig(activeRuleSet.value, row.configJson);
  draftConfig.value = prepared;
  savedConfigSnapshot.value = JSON.stringify(prepared);
}

let ruleRequest = 0;
async function loadRules(preferId?: number): Promise<void> {
  const request = ++ruleRequest;
  rulesLoading.value = true;
  rulesError.value = '';
  saveError.value = '';
  publishError.value = '';
  actionMessageError.value = '';
  try {
    const rawList = await listRuleConfigs(activeRuleSet.value);
    if (request !== ruleRequest) return;
    const list = (Array.isArray(rawList) ? rawList : [])
      .filter((r): r is Record<string, unknown> => isPlainObject(r))
      .map(normalizeRuleRow)
      .sort((a, b) => b.versionNo - a.versionNo);
    ruleList.value = list;

    let nextId: number | undefined;
    if (preferId !== undefined && list.some((r) => r.id === preferId)) {
      nextId = preferId;
    } else if (selectedRuleId.value !== undefined && list.some((r) => r.id === selectedRuleId.value)) {
      nextId = selectedRuleId.value;
    } else {
      nextId = (list.find((r) => r.isActive) ?? list[0])?.id;
    }
    selectedRuleId.value = nextId;
    applySelectedToEditor();
  } catch (err) {
    if (request !== ruleRequest) return;
    ruleList.value = [];
    selectedRuleId.value = undefined;
    draftConfig.value = {};
    savedConfigSnapshot.value = '';
    rulesError.value = errMessage(err, '规则配置加载失败');
  } finally {
    if (request === ruleRequest) rulesLoading.value = false;
  }
}

watch(activeRuleSet, () => {
  ruleList.value = [];
  invalidParams.value.clear();
  selectedRuleId.value = undefined;
  draftConfig.value = {};
  savedConfigSnapshot.value = '';
  void loadRules();
});

async function onVersionSelectChange(nextId: number | undefined): Promise<void> {
  if (nextId === selectedRuleId.value || !await canDiscard()) return;
  selectedRuleId.value = nextId;
  saveError.value = '';
  publishError.value = '';
  applySelectedToEditor();
}

/* ------------------------------ INVENTORY 规则读写 ------------------------------ */

function locateRule(code: string): { container: Record<string, unknown>; key: string; entry: Record<string, unknown> } | null {
  const root = draftConfig.value;
  const inv = isPlainObject(root.inventory) ? root.inventory : null;
  if (inv && isPlainObject(inv[code])) return { container: inv, key: code, entry: inv[code] };
  if (isPlainObject(root[code])) return { container: root, key: code, entry: root[code] };
  const container = resolveInventoryContainer(root, code);
  return { container, key: code, entry: isPlainObject(container[code]) ? container[code] : {} };
}

function getRuleEntry(code: string): Record<string, unknown> {
  return locateRule(code)?.entry ?? { enabled: true, severity: 'INFO', params: {} };
}

function getRuleParams(code: string): Record<string, unknown> {
  const p = getRuleEntry(code).params;
  return isPlainObject(p) ? p : {};
}

const paramNames: Record<string, string> = {
  entityKeyFields: '判重依据', performanceRatings: '绩效等级', potentialLevels: '潜力等级',
  readinessValues: '上岗准备度', checkSuccessorReference: '核对后备人选',
  checkDepartmentPositionMatch: '核对部门与岗位', checkProjectEmployeeReference: '核对项目参与人',
  toleranceRows: '允许相差行数', minLevelTenureMonthsForReadyNow: '立即上岗所需最少任职月数',
  checkOrgScope: '核对管辖范围',
};

function readableParameter(value: unknown): string {
  if (Array.isArray(value)) return value.map(readableParameter).join('、') || '未设置';
  if (value && typeof value === 'object') {
    return Object.entries(value).map(([key, item]) => `${entityLabel(key)} ${readableParameter(item)}`).join('，');
  }
  if (typeof value === 'boolean') return value ? '启用' : '停用';
  if (typeof value === 'string') return fieldLabel(readinessLabel(potentialLabel(value)));
  return String(value ?? '未设置');
}

function paramEntries(code: string): Array<{ key: string; value: unknown }> {
  return Object.entries(getRuleParams(code)).map(([key, value]) => ({ key, value }));
}

function updateRuleEntry(code: string, patch: Record<string, unknown>): void {
  if (!isEditable.value) return;
  const loc = locateRule(code);
  if (!loc) return;
  loc.container[loc.key] = { ...loc.entry, ...patch };
}

function onRuleEnabled(code: string, val: boolean | string | number): void {
  updateRuleEntry(code, { enabled: Boolean(val) });
}

function onRuleSeverity(code: string, val: string): void {
  updateRuleEntry(code, { severity: val });
}

function onParamUpdate(code: string, paramKey: string, val: unknown): void {
  if (!isEditable.value) return;
  const loc = locateRule(code);
  if (!loc) return;
  const params = isPlainObject(loc.entry.params) ? { ...loc.entry.params } : {};
  params[paramKey] = val;
  loc.container[loc.key] = { ...loc.entry, params };
}

function severityOptions(meta: InventoryRuleMeta): Array<{ value: string; label: string }> {
  if (meta.lockBlocker) return [{ value: 'BLOCKER', label: '阻断（锁定）' }];
  const opts = [
    { value: 'BLOCKER', label: '阻断' },
    { value: 'WARNING', label: '提示' },
  ];
  if (meta.allowInfo) opts.push({ value: 'INFO', label: '线索' });
  return opts;
}

function severityTagType(sev: unknown): 'danger' | 'warning' | 'info' {
  if (sev === 'BLOCKER') return 'danger';
  if (sev === 'WARNING') return 'warning';
  return 'info';
}

function ruleJsonPreview(code: string): string {
  return JSON.stringify(getRuleEntry(code), null, 2);
}

const fullConfigPreview = computed(() => JSON.stringify(draftConfig.value, null, 2));

/* ------------------------------ COACH_SCORE / DEV_GATE 读写 ------------------------------ */

function weightsObj(): Record<string, unknown> {
  return isPlainObject(draftConfig.value.weights) ? draftConfig.value.weights : {};
}

function weightOf(code: string): number {
  const w = weightsObj();
  const v = w[code];
  return typeof v === 'number' && Number.isFinite(v) ? v : 0;
}

function onWeightChange(code: string, val: number | undefined): void {
  if (!isEditable.value) return;
  const next = { ...weightsObj(), [code]: typeof val === 'number' && Number.isFinite(val) ? val : 0 };
  draftConfig.value.weights = next;
}

const weightSum = computed(() => {
  const sum = COACH_DIMENSION_OPTIONS.reduce((acc, dim) => acc + weightOf(dim.code), 0);
  return Number(sum.toFixed(2));
});

const hasNegativeWeight = computed(() => COACH_DIMENSION_OPTIONS.some((dim) => weightOf(dim.code) < 0));
const weightValid = computed(() => weightSum.value === 100 && !hasNegativeWeight.value);

function anchorScoreOf(level: number): number {
  const scores = isPlainObject(draftConfig.value.anchorLevelScores) ? draftConfig.value.anchorLevelScores : {};
  const v = scores[String(level)];
  return typeof v === 'number' && Number.isFinite(v) ? v : Number(v ?? 0) || 0;
}

function onAnchorScoreChange(level: number, val: number | undefined): void {
  if (!isEditable.value) return;
  const scores = isPlainObject(draftConfig.value.anchorLevelScores) ? { ...draftConfig.value.anchorLevelScores } : {};
  scores[String(level)] = typeof val === 'number' && Number.isFinite(val) ? val : 0;
  draftConfig.value.anchorLevelScores = scores;
}

const deductionEntries = computed<Array<{ key: string; value: number }>>(() => {
  const d = draftConfig.value.dimensionDeductions;
  if (!isPlainObject(d)) return [];
  return Object.entries(d).map(([key, value]) => ({
    key,
    value: typeof value === 'number' ? value : Number(value) || 0,
  }));
});

function onDeductionChange(key: string, val: number | undefined): void {
  if (!isEditable.value || !isPlainObject(draftConfig.value.dimensionDeductions)) return;
  draftConfig.value.dimensionDeductions = {
    ...draftConfig.value.dimensionDeductions,
    [key]: typeof val === 'number' && Number.isFinite(val) ? val : 0,
  };
}

const forbiddenPhrases = computed<string[]>(() => {
  const raw = draftConfig.value.forbiddenLabelPhrases;
  return Array.isArray(raw) ? raw.map((v) => toText(v)).filter(Boolean) : [];
});

function devGateNumber(key: 'minOfficialEvals' | 'minProjects', fallback: number): number {
  const v = draftConfig.value[key];
  return typeof v === 'number' && Number.isFinite(v) ? v : fallback;
}

function onDevGateChange(key: 'minOfficialEvals' | 'minProjects', val: number | undefined): void {
  if (!isEditable.value) return;
  draftConfig.value[key] = typeof val === 'number' && Number.isFinite(val) ? val : 0;
}

/* ------------------------------ 草稿复制 / 保存 / 发布 ------------------------------ */

async function onCopyDraft(): Promise<void> {
  if (!canManage.value || rulesLoading.value || !await canDiscard()) return;
  copying.value = true;
  actionMessageError.value = '';
  try {
    const body: Record<string, unknown> = { ruleSet: activeRuleSet.value };
    if (selectedRule.value) body.fromConfigId = selectedRule.value.id;
    const created = await createRuleConfig(body);
    const newId = typeof created.id === 'number' ? created.id : Number(created.id);
    ElMessage.success('已基于所选配置复制生成新草稿');
    await loadRules(Number.isFinite(newId) ? newId : undefined);
  } catch (err) {
    actionMessageError.value = errMessage(err, '复制规则草稿失败');
    ElMessage.error(actionMessageError.value);
  } finally {
    copying.value = false;
  }
}

async function saveDraft(opts: { silent?: boolean } = {}): Promise<boolean> {
  const row = selectedRule.value;
  if (!row || !isDraft.value || !canManage.value || invalidParams.value.size || saving.value) return false;
  if (activeRuleSet.value === 'COACH_SCORE' && hasNegativeWeight.value) {
    ElMessage.warning('权重不能为负数，请修正后再保存');
    return false;
  }
  saving.value = true;
  saveError.value = '';
  try {
    const configJson = JSON.parse(JSON.stringify(draftConfig.value)) as Record<string, unknown>;
    await updateRuleConfig(row.id, { configJson, version: row.version });
    if (!opts.silent) ElMessage.success('规则草稿已保存');
    await loadRules(row.id);
    return true;
  } catch (err) {
    saveError.value = errMessage(err, '保存规则草稿失败');
    if (!opts.silent) ElMessage.error(saveError.value);
    return false;
  } finally {
    saving.value = false;
  }
}

const publishDisabled = computed(
  () =>
    !canPublishPerm.value ||
    !isDraft.value ||
    busy.value || rulesLoading.value || invalidParams.value.size > 0 ||
    (activeRuleSet.value === 'COACH_SCORE' && !weightValid.value),
);

async function onPublishRule(): Promise<void> {
  const row = selectedRule.value;
  if (!row || publishDisabled.value) return;
  if (activeRuleSet.value === 'COACH_SCORE' && !weightValid.value) {
    ElMessage.warning('5 维权重合计必须等于 100% 才能发布');
    return;
  }
  try {
    await ElMessageBox.confirm(
      dirty.value
        ? '当前存在未保存的修改，将先自动保存草稿再发布。发布后该版本设为生效配置，旧生效版本保留为历史已发布版本。确认继续？'
        : '发布后该版本将设为生效配置，旧生效版本保留为历史已发布版本且不影响已锁定快照。确认发布？',
      '发布规则配置',
      { type: 'warning', confirmButtonText: '确认发布生效', cancelButtonText: '取消', closeOnClickModal: false },
    );
  } catch {
    return;
  }

  publishing.value = true;
  publishError.value = '';
  try {
    if (dirty.value) {
      const saved = await saveDraft({ silent: true });
      if (!saved) {
        publishError.value = saveError.value || '发布前自动保存草稿失败';
        return;
      }
    }
    const latest = ruleList.value.find((r) => r.id === row.id) ?? row;
    await publishRuleConfig(latest.id, true);
    ElMessage.success('规则版本已发布并设为生效配置');
    await loadRules(latest.id);
  } catch (err) {
    publishError.value = errMessage(err, '发布规则配置失败');
    ElMessage.error(publishError.value);
  } finally {
    publishing.value = false;
  }
}

/* ------------------------------ 试跑 ------------------------------ */

const trialDialogVisible = ref(false);
const trialBatchLoading = ref(false);
const trialBatchError = ref('');
const trialBatches = ref<InventoryBatch[]>([]);
const selectedBatchId = ref<number | undefined>(undefined);
const manualBatchId = ref<number | undefined>(undefined);

const trialDrawerVisible = ref(false);
const trialLoading = ref(false);
const trialError = ref('');
const trialResult = ref<Record<string, unknown> | null>(null);
const trialContextText = ref('');
const lastTrialBatchId = ref<number | undefined>(undefined);
const autoSavedBeforeTrial = ref(false);

async function loadTrialBatches(): Promise<void> {
  trialBatchLoading.value = true;
  trialBatchError.value = '';
  try {
    const res = await listInventoryBatches({ page: 1, pageSize: 100 });
    trialBatches.value = Array.isArray(res?.items) ? res.items : [];
    if (selectedBatchId.value === undefined && trialBatches.value.length) {
      selectedBatchId.value = trialBatches.value[0].id;
    }
  } catch (err) {
    trialBatches.value = [];
    trialBatchError.value = errMessage(err, '盘点批次列表加载失败');
  } finally {
    trialBatchLoading.value = false;
  }
}

function onClickTrial(): void {
  if (!selectedRule.value) {
    ElMessage.warning('请先选择要试跑的规则版本');
    return;
  }
  if (activeRuleSet.value === 'INVENTORY') {
    selectedBatchId.value = undefined;
    manualBatchId.value = undefined;
    trialDialogVisible.value = true;
    void loadTrialBatches();
  } else {
    void startTrialRun(undefined);
  }
}

async function startTrialRun(batchId?: number): Promise<void> {
  const row = selectedRule.value;
  if (!row || busy.value || invalidParams.value.size) return;
  let bid = batchId;
  if (activeRuleSet.value === 'INVENTORY') {
    bid = manualBatchId.value ?? selectedBatchId.value ?? batchId;
    if (!bid) {
      ElMessage.warning('请先选择要试跑的盘点批次');
      return;
    }
  }
  trialDialogVisible.value = false;
  trialDrawerVisible.value = true;
  trialLoading.value = true;
  trialError.value = '';
  trialResult.value = null;
  lastTrialBatchId.value = bid;
  trialContextText.value = bid ? `试跑批次编号 ${bid}` : '参数试算（无需盘点批次）';
  autoSavedBeforeTrial.value = false;

  try {
    // 后端试跑读取服务端草稿 config_json：若本地有未保存改动先静默保存，保证试跑口径与页面一致
    if (isDraft.value && dirty.value) {
      const ok = await saveDraft({ silent: true });
      if (!ok) {
        trialError.value = `试跑前自动保存草稿失败：${saveError.value}`;
        return;
      }
      autoSavedBeforeTrial.value = true;
    }
    const res = await trialRunRuleConfig(row.id, bid);
    trialResult.value = isPlainObject(res) ? res : { result: res };
  } catch (err) {
    trialError.value = errMessage(err, '规则试跑失败');
  } finally {
    trialLoading.value = false;
  }
}

function retryTrial(): void {
  void startTrialRun(lastTrialBatchId.value);
}

// Adapters mirror the three rule runners. Keep unrecognised keys inside technical details.
const trialSummaryEntries = computed(() => {
  const res = trialResult.value ?? {};
  const labels: Record<string, string> = {
    revision: '导入版本', totalIssues: '发现问题', overallScore: '综合得分',
    weightSum: '权重合计（%）', sampleCheckpointCount: '样例检查点',
    minOfficialEvals: '最低正式评价期数', minProjects: '最少核实项目数',
    officialEvalCount: '样例评价期数', projectCount: '样例项目数', evidenceLevel: '样例证据情况',
  };
  return Object.entries(labels).filter(([key]) => res[key] != null).map(([key, label]) => ({
    key: label,
    text: key === 'evidenceLevel' ? evidenceLevelMeta(toText(res[key])).label : toText(res[key], '—'),
  }));
});

function trialRows(key: string) {
  const rows = trialResult.value?.[key];
  return Array.isArray(rows) ? rows.filter(isPlainObject) : [];
}

const trialIssues = computed(() => trialRows('issues').map(item => ({
  title: INVENTORY_RULES.find(rule => rule.code === item.ruleCode)?.name || ruleNameLabel(toText(item.ruleCode)) || '请核对导入内容',
  level: severityLabel(toText(item.severity)),
  location: [item.sheetName ? entityLabel(toText(item.sheetName)) : '', item.rowIndex == null ? '' : `第 ${item.rowIndex} 行`,
    fieldLabel(toText(item.fieldName)), toText(item.bizKey)].filter(Boolean).join(' · '),
  detail: toText(item.detail),
})));

const trialDimensions = computed(() => trialRows('dimensionScores').map(item => ({
  name: COACH_DIMENSION_OPTIONS.find(d => d.code === item.dimensionCode)?.label
    ?? toText(item.dimensionName, '评分维度'),
  weight: toText(item.weight, '—'), score: toText(item.adjustedScore, '—'), raw: toText(item.rawScore, '—'),
})));

const trialScenarios = computed(() => trialRows('scenarios').map(item => ({
  name: toText(item.scenario),
  label: evidenceLevelMeta(toText(item.evidenceLevel)).label,
})));

const trialJsonText = computed(() => (trialResult.value ? JSON.stringify(trialResult.value, null, 2) : ''));

function batchStatusText(status: string): string {
  const map: Record<string, string> = {
    DRAFT: '草稿',
    IMPORTING: '导入中',
    VALIDATING: '校验中',
    CHECKED: '已检查',
    PENDING_APPROVAL: '待审批',
    APPROVED: '已审批',
    REJECTED: '已驳回',
    ARCHIVED: '已归档',
  };
  return map[status] ?? status;
}

function goKnowledge(): void {
  void router.push('/talent/knowledge');
}

onMounted(async () => {
  if (!talentStore.loaded) {
    await talentStore.load();
  }
  await loadRules();
});
</script>

<template>
  <section class="rules-config-view talent-view-root page-stage">
    <div class="page-head">
      <div class="page-head-main">
        <div class="zpy-eyebrow rules-eyebrow">统一知识与规则底座 · 确定性规则参数</div>
        <h1 class="page-head-title zpy-display">规则参数配置</h1>
        <p class="page-head-desc">
          复制当前版本后可调整规则和评分权重。试跑不会改动业务数据，发布后版本将锁定。
        </p>
      </div>
      <div class="page-head-side">
        <el-button class="go-kb-btn" @click="goKnowledge">返回知识与锚点库</el-button>
      </div>
    </div>

    <el-tabs v-model="activeRuleSet" :before-leave="canDiscard" class="rule-set-tabs" data-testid="rule-set-tabs">
      <el-tab-pane v-for="opt in RULE_SET_OPTIONS" :key="opt.value" :label="opt.label" :name="opt.value" />
    </el-tabs>

    <el-card shadow="never" class="rule-version-panel section-card">
      <div class="rule-version-bar">
        <div class="version-left">
          <span class="zpy-eyebrow">配置版本（当前规则集：<span class="zpy-num">{{ activeRuleSetMeta.label }}</span>）</span>
          <div class="version-controls">
            <el-select
              :model-value="selectedRuleId"
              placeholder="请选择规则配置版本"
              class="rule-version-select"
              :loading="rulesLoading" :disabled="busy || rulesLoading"
              data-testid="rule-version-select"
              @update:model-value="onVersionSelectChange($event as number | undefined)"
            >
              <el-option
                v-for="row in ruleList"
                :key="row.id"
                :label="`v${row.versionNo}（${packageStatusLabel(row.status)}${row.isActive ? '，生效中' : ''}）`"
                :value="row.id"
              >
                <div class="version-option">
                  <span class="zpy-num version-no">v{{ row.versionNo }}</span>
                  <el-tag v-if="row.isActive" size="small" type="success" effect="dark">生效中</el-tag>
                  <el-tag size="small" :type="packageStatusTag(row.status)" effect="plain">
                    {{ packageStatusLabel(row.status) }}
                  </el-tag>
                  <span class="version-id-hint zpy-num">编号 {{ row.id }}</span>
                </div>
              </el-option>
            </el-select>

            <template v-if="selectedRule">
              <el-tag :type="packageStatusTag(selectedRule.status)" effect="light">
                {{ packageStatusLabel(selectedRule.status) }}
              </el-tag>
              <el-tag v-if="selectedRule.isActive" type="success" effect="dark">当前生效</el-tag>
              <el-tag v-else type="info" effect="plain">非当前生效</el-tag>
              <el-tag v-if="dirty" size="small" type="warning" effect="plain" data-testid="rule-dirty-tag">有未保存修改</el-tag>
            </template>
          </div>
        </div>

        <div class="version-actions">
          <el-button
            v-if="canManage"
            :loading="copying" :disabled="busy || rulesLoading || !!rulesError"
            data-testid="rule-copy-draft-btn"
            class="rule-copy-draft-btn"
            @click="onCopyDraft"
          >
            基于当前复制草稿
          </el-button>
          <el-button
            v-if="canManage"
            :disabled="!selectedRule || busy || rulesLoading || invalidParams.size > 0"
            data-testid="rule-trial-btn"
            class="rule-trial-btn"
            @click="onClickTrial"
          >
            试跑预览
          </el-button>
          <el-button
            v-if="canManage"
            type="primary"
            plain
            :disabled="!isEditable || busy || rulesLoading || invalidParams.size > 0"
            :loading="saving"
            data-testid="rule-save-btn"
            class="rule-save-btn"
            @click="saveDraft()"
          >
            保存草稿
          </el-button>
          <el-button
            v-if="canPublishPerm"
            type="primary"
            :disabled="publishDisabled"
            :loading="publishing"
            data-testid="rule-publish-btn"
            class="rule-publish-btn"
            @click="onPublishRule"
          >
            发布生效版本
          </el-button>
        </div>
      </div>

      <el-alert v-if="invalidParams.size" type="error" :closable="false"
        title="参数格式有误。请先修正标红的内容，再保存、试跑或发布。" />
      <p class="rule-set-desc">{{ activeRuleSetMeta.desc }}</p>

      <el-alert
        v-if="!isEditable && selectedRule"
        type="info"
        :closable="false"
        show-icon
        class="state-tip-alert"
        :title="
          !canManage
            ? '当前账号仅具备规则查看权限（无 kb:manage），参数为只读模式'
            : '当前选中版本不是草稿（仅草稿可编辑保存）；如需调整请点击「基于当前复制草稿」生成新版本'
        "
      />
      <el-alert
        v-if="activeRuleSet === 'COACH_SCORE' && selectedRule && !weightValid"
        type="warning"
        :closable="false"
        show-icon
        class="state-tip-alert weight-warn-banner"
        :title="`5 维权重合计当前为 ${weightSum}%，不等于 100%，已禁用发布按钮`"
      />
      <el-alert v-if="actionMessageError" type="error" :title="actionMessageError" show-icon closable class="state-tip-alert" @close="actionMessageError = ''" />
      <el-alert v-if="saveError" type="error" :title="saveError" show-icon closable class="state-tip-alert" data-testid="rule-save-error" @close="saveError = ''" />
      <el-alert v-if="publishError" type="error" :title="publishError" show-icon closable class="state-tip-alert" data-testid="rule-publish-error" @close="publishError = ''" />

      <div v-if="rulesError" class="rules-error-block">
        <el-alert type="error" :title="rulesError" show-icon :closable="false" data-testid="rule-list-error">
          <template #default>
            <div class="alert-retry-bar">
              <span>可重新拉取当前规则集版本列表</span>
              <el-button size="small" :loading="rulesLoading" data-testid="rule-list-retry-btn" @click="loadRules()">重试</el-button>
            </div>
          </template>
        </el-alert>
      </div>

      <el-empty
        v-else-if="!rulesLoading && !ruleList.length"
        :description="canManage ? `当前规则集（${activeRuleSetMeta.label}）暂无配置版本，可点击右上角「基于当前复制草稿」初始化` : '当前规则集暂无可查看的已发布配置版本'"
        :image-size="100"
      />
    </el-card>

    <div v-if="selectedRule && !rulesError" v-loading="rulesLoading" class="rule-editor-stage">
      <!-- INVENTORY -->
      <template v-if="activeRuleSet === 'INVENTORY'">
        <div class="inventory-grid">
          <el-card v-for="rule in INVENTORY_RULES" :key="rule.code" shadow="never" class="rule-card" :data-rule-code="rule.code">
            <template #header>
              <div class="rule-card-head">
                <div class="rule-head-main">
                  <div class="rule-name-row">
                    <span class="rule-code-tag zpy-num">{{ rule.code.slice(0, 3) }}</span>
                    <span class="rule-name">{{ rule.name }}</span>
                  </div>
                  <p class="rule-desc">{{ rule.desc }}</p>
                </div>
                <div class="rule-head-ctrl">
                  <el-switch
                    :model-value="Boolean(getRuleEntry(rule.code).enabled)"
                    :disabled="busy || !isEditable"
                    active-text="启用"
                    inactive-text="停用"
                    :data-testid="`rule-enabled-${rule.code}`"
                    @update:model-value="onRuleEnabled(rule.code, $event)"
                  />
                </div>
              </div>
            </template>

            <div class="rule-severity-row">
              <span class="field-label">严重级别</span>
              <el-select
                v-if="isEditable && !rule.lockBlocker"
                :model-value="toText(getRuleEntry(rule.code).severity, rule.defaultSeverity)"
                :disabled="busy || !isEditable || rule.lockBlocker"
                class="severity-select"
                :data-testid="`rule-severity-${rule.code}`"
                @update:model-value="onRuleSeverity(rule.code, String($event))"
              >
                <el-option v-for="opt in severityOptions(rule)" :key="opt.value" :label="opt.label" :value="opt.value" />
              </el-select>
              <el-tag v-else size="small" :type="severityTagType(getRuleEntry(rule.code).severity)" effect="plain">
                {{ severityLabel(toText(getRuleEntry(rule.code).severity, rule.defaultSeverity)) }}
              </el-tag>
            </div>
            <p v-if="rule.lockBlocker" class="lock-note">超出管辖范围的材料必须阻断，不能降低级别。</p>

            <div class="rule-params-block">
              <div class="params-caption zpy-eyebrow">参数</div>
              <div v-if="paramEntries(rule.code).length" class="params-list">
                <div v-for="entry in paramEntries(rule.code)" :key="entry.key" class="param-row">
                  <div class="param-label-col">
                    <div class="param-title">{{ rule.paramLabels[entry.key] ?? paramNames[entry.key] ?? entry.key }}</div>
                  </div>
                  <div class="param-value-col">
                    <span v-if="!isEditable">{{ readableParameter(entry.value) }}</span>
                    <RuleParamValue
                      v-else
                      :key="selectedRuleId"
                      @invalid="checkParam(rule.code + '.' + entry.key, $event)"
                      :value="entry.value"
                      :disabled="busy || !isEditable"
                      @update:value="onParamUpdate(rule.code, entry.key, $event)"
                    />
                  </div>
                </div>
              </div>
              <p v-else class="params-empty-hint">当前使用默认设置。</p>
            </div>

            <el-collapse class="json-collapse">
              <el-collapse-item title="查看技术参数" name="json">
                <pre class="json-pre">{{ ruleJsonPreview(rule.code) }}</pre>
              </el-collapse-item>
            </el-collapse>
          </el-card>
        </div>
      </template>

      <!-- COACH_SCORE -->
      <template v-else-if="activeRuleSet === 'COACH_SCORE'">
        <div class="coach-layout">
          <el-card shadow="never" class="coach-card">
            <template #header>
              <div class="card-header">
                <span class="card-title">5 维评分权重（合计须严格等于 100）</span>
                <span class="card-extra">对应权重参与报告加权分计算</span>
              </div>
            </template>

            <div class="weights-list">
              <div v-for="dim in COACH_DIMENSION_OPTIONS" :key="dim.code" class="weight-row">
                <div class="weight-label">
                  <div class="weight-cn">{{ dim.label }}</div>
                </div>
                <div class="weight-input-wrap">
                  <el-input-number
                    :model-value="weightOf(dim.code)"
                    :min="0"
                    :max="100"
                    :step="5"
                    :precision="2"
                    controls-position="right"
                    :disabled="busy || !isEditable"
                    :data-testid="`weight-input-${dim.code}`"
                    class="weight-input"
                    @update:model-value="onWeightChange(dim.code, $event)"
                  />
                  <span class="weight-unit">%</span>
                </div>
              </div>
            </div>

            <div class="weight-sum-panel" :class="weightValid ? 'is-valid' : 'is-invalid'" data-testid="weight-sum-panel">
              <span class="weight-sum-label">实时权重合计</span>
              <strong class="weight-sum-value zpy-num">{{ weightSum }}%</strong>
              <span v-if="weightValid" class="weight-sum-hint ok">合计 = 100%，满足发布权重条件</span>
              <span v-else class="weight-sum-hint err" data-testid="weight-sum-error">
                合计 ≠ 100（当前 {{ weightSum }}%，差额 {{ Number((100 - weightSum).toFixed(2)) }}%），禁止发布！
              </span>
            </div>
          </el-card>

          <div class="coach-right-col">
            <el-card shadow="never" class="coach-card">
              <template #header>
                <div class="card-header">
                  <span class="card-title">各锚点等级对应分数</span>
                  <span class="card-extra">分数由锚点等级决定</span>
                </div>
              </template>
              <div class="anchor-score-grid">
                <div v-for="lv in [1, 2, 3, 4, 5]" :key="lv" class="anchor-score-item">
                  <span class="anchor-score-lv"><span class="zpy-num">{{ lv }}</span> 级映射分</span>
                  <el-input-number
                    :model-value="anchorScoreOf(lv)"
                    :min="0"
                    :max="100"
                    :step="5"
                    controls-position="right"
                    :disabled="busy || !isEditable"
                    :data-testid="`anchor-score-${lv}`"
                    class="full-width"
                    @update:model-value="onAnchorScoreChange(lv, $event)"
                  />
                </div>
              </div>
            </el-card>

            <el-card v-if="deductionEntries.length || forbiddenPhrases.length" shadow="never" class="coach-card">
              <template #header>
                <div class="card-header">
                  <span class="card-title">其它已配置合规参数（随草稿一并保留保存）</span>
                </div>
              </template>
              <div v-if="deductionEntries.length" class="deduction-list">
                <div v-for="item in deductionEntries" :key="item.key" class="deduction-row">
                  <span class="zpy-num deduction-key">{{ item.key }}</span>
                  <el-input-number
                    :model-value="item.value"
                    :min="0"
                    :max="100"
                    controls-position="right"
                    :disabled="busy || !isEditable"
                    @update:model-value="onDeductionChange(item.key, $event)"
                  />
                </div>
              </div>
              <div v-if="forbiddenPhrases.length" class="phrase-block">
                <div class="phrase-label">禁用标签和承诺短语（只读展示）</div>
                <div class="phrase-chips">
                  <el-tag v-for="p in forbiddenPhrases" :key="p" size="small" type="danger" effect="plain">{{ p }}</el-tag>
                </div>
              </div>
            </el-card>
          </div>
        </div>
      </template>

      <!-- DEV_GATE -->
      <template v-else>
        <el-card shadow="never" class="dev-gate-card">
          <template #header>
            <div class="card-header">
              <span class="card-title">生成发展建议所需的证据</span>
            </div>
          </template>
          <div class="dev-gate-grid">
            <div class="dev-gate-item">
              <div class="gate-item-title">最少已审批正式评价期数 minOfficialEvals</div>
              <p class="gate-item-desc">员工在发展规划生成前必须具备的已审批正式评价快照期数下限。</p>
              <el-input-number
                :model-value="devGateNumber('minOfficialEvals', 1)"
                :min="0"
                :max="100"
                controls-position="right"
                :disabled="busy || !isEditable"
                data-testid="dev-gate-minOfficialEvals"
                class="gate-number-input"
                @update:model-value="onDevGateChange('minOfficialEvals', $event)"
              />
            </div>
            <div class="dev-gate-item">
              <div class="gate-item-title">最少已核实项目经历条数 minProjects</div>
              <p class="gate-item-desc">员工已导入或补录并核实的项目/关键经历主档条数下限。</p>
              <el-input-number
                :model-value="devGateNumber('minProjects', 1)"
                :min="0"
                :max="100"
                controls-position="right"
                :disabled="busy || !isEditable"
                data-testid="dev-gate-minProjects"
                class="gate-number-input"
                @update:model-value="onDevGateChange('minProjects', $event)"
              />
            </div>
          </div>
          <el-alert
            type="info"
            :closable="false"
            show-icon
            title="证据不足时不会生成发展建议草稿。"
          />
        </el-card>
      </template>

      <el-card shadow="never" class="full-json-card section-card">
        <el-collapse>
          <el-collapse-item title="查看完整技术配置（只读）" name="full-json">
            <pre class="json-pre" data-testid="rule-full-json-pre">{{ fullConfigPreview }}</pre>
          </el-collapse-item>
        </el-collapse>
      </el-card>
    </div>

    <!-- INVENTORY 试跑批次选择弹窗 -->
    <el-dialog
      v-model="trialDialogVisible" append-to-body
      title="盘点规则试跑 · 选择盘点批次"
      width="min(560px, 95vw)"
      class="trial-batch-dialog"
      data-testid="trial-batch-dialog"
    >
      <p class="trial-dialog-desc">
        试跑在服务端以只读方式评估所选批次的暂存数据，<strong>不会改动导入数据和问题记录</strong>。若当前草稿有未保存修改，将先自动保存再试跑。
      </p>

      <el-alert v-if="trialBatchError" type="error" :title="trialBatchError" show-icon :closable="false" class="trial-batch-alert">
        <template #default>
          <div class="alert-retry-bar">
            <span>可重新加载盘点批次列表</span>
            <el-button size="small" :loading="trialBatchLoading" @click="loadTrialBatches">重试</el-button>
          </div>
        </template>
      </el-alert>

      <div v-loading="trialBatchLoading">
        <el-form label-position="top" @submit.prevent="startTrialRun()">
          <el-form-item label="选择已有盘点批次">
            <el-select
              v-model="selectedBatchId"
              filterable
              placeholder="请选择盘点批次"
              class="full-width"
              data-testid="trial-batch-select"
            >
              <el-option
                v-for="batch in trialBatches"
                :key="batch.id"
                :label="`#${batch.id} · ${batch.batchNo} · ${batch.title}（${batchStatusText(batch.status)}）`"
                :value="batch.id"
              />
            </el-select>
          </el-form-item>
          <el-form-item label="或直接输入批次编号（优先于上方下拉）">
            <el-input-number v-model="manualBatchId" :min="1" controls-position="right" class="full-width" placeholder="选填" />
          </el-form-item>
        </el-form>
        <el-empty
          v-if="!trialBatchLoading && !trialBatches.length && !trialBatchError && !manualBatchId"
          description="暂无盘点批次，可手动输入批次编号 或先在盘点批次页创建"
          :image-size="80"
        />
      </div>

      <template #footer>
        <el-button @click="trialDialogVisible = false">取消</el-button>
        <el-button type="primary" data-testid="trial-batch-confirm-btn" @click="startTrialRun()">
          开始只读试跑
        </el-button>
      </template>
    </el-dialog>

    <!-- 试跑结果抽屉 -->
    <el-drawer v-model="trialDrawerVisible" append-to-body title="规则试跑结果（只读预览）" size="min(680px, 100vw)" data-testid="trial-result-drawer">
      <div class="trial-result-body">
        <div class="trial-context-bar">
          <span>{{ trialContextText }}</span>
          <el-tag size="small" type="info" effect="plain">规则集 {{ activeRuleSetMeta.label }}</el-tag>
        </div>
        <p class="trial-context-sub">规则版本：v{{ selectedRule?.versionNo }}</p>
        <el-alert
          v-if="autoSavedBeforeTrial"
          type="success"
          :closable="false"
          title="检测到本地未保存修改，已在试跑前自动保存到当前草稿"
          class="trial-hint-alert"
        />

        <div v-loading="trialLoading" class="trial-result-stage">
          <el-alert v-if="trialError" type="error" :title="trialError" show-icon :closable="false" data-testid="trial-error-alert">
            <template #default>
              <div class="alert-retry-bar">
                <span>可修正参数或批次后重试试跑</span>
                <el-button size="small" :loading="trialLoading" data-testid="trial-retry-btn" @click="retryTrial">重试</el-button>
              </div>
            </template>
          </el-alert>

          <template v-else-if="trialResult">
            <div v-if="trialResult.ruleSet === 'INVENTORY'" class="trial-issue-cards">
              <div class="issue-stat is-blocker">
                <span class="issue-label">阻断</span>
                <strong class="issue-num zpy-num">{{ trialResult.blockerCount ?? '—' }}</strong>
              </div>
              <div class="issue-stat is-warning">
                <span class="issue-label">提示</span>
                <strong class="issue-num zpy-num">{{ trialResult.warningCount ?? '—' }}</strong>
              </div>
              <div class="issue-stat is-info">
                <span class="issue-label">线索</span>
                <strong class="issue-num zpy-num">{{ trialResult.infoCount ?? '—' }}</strong>
              </div>
            </div>

            <div v-if="trialSummaryEntries.length" class="trial-kv-panel">
              <div v-for="item in trialSummaryEntries" :key="item.key" class="trial-kv-row">
                <span class="trial-kv-key zpy-num">{{ item.key }}</span>
                <span class="trial-kv-val">{{ item.text }}</span>
              </div>
            </div>

            <section v-if="trialIssues.length">
              <h4 class="samples-title">问题定位（显示 {{ trialIssues.length }} 条，最多 100 条）</h4>
              <article v-for="(item, i) in trialIssues" :key="i" class="sample-card">
                <strong>{{ item.level }} · {{ item.title }}</strong>
                <div>{{ item.location }}</div>
                <div v-if="item.detail">{{ item.detail }}</div>
              </article>
            </section>
            <section v-if="trialDimensions.length">
              <h4 class="samples-title">各维度得分</h4>
              <div v-for="dim in trialDimensions" :key="dim.name" class="sample-card">
                <strong>{{ dim.name }} · {{ dim.score }} 分</strong>
                <div>权重 {{ dim.weight }}% · 扣分前 {{ dim.raw }} 分</div>
              </div>
            </section>
            <section v-if="trialScenarios.length">
              <h4 class="samples-title">不同证据条件下的判断</h4>
              <div v-for="item in trialScenarios" :key="item.name" class="trial-kv-row">
                <span>{{ item.name }}</span><strong>{{ item.label }}</strong>
              </div>
            </section>
            <el-alert v-if="!trialSummaryEntries.length && !trialIssues.length && !trialDimensions.length && !trialScenarios.length"
              type="warning" :closable="false" title="本次没有可用的试算结果，请重新试跑。" />

            <el-collapse class="trial-json-collapse">
              <el-collapse-item title="查看技术详情" name="trial-json">
                <pre class="json-pre">{{ trialJsonText }}</pre>
              </el-collapse-item>
            </el-collapse>
          </template>

          <el-empty v-else-if="!trialLoading" description="尚未执行试跑" :image-size="90" />
        </div>
      </div>

      <template #footer>
        <el-button :loading="trialLoading" @click="retryTrial">重新试跑</el-button>
        <el-button type="primary" plain @click="trialDrawerVisible = false">关闭</el-button>
      </template>
    </el-drawer>
  </section>
</template>

<style scoped>
.rules-eyebrow {
  margin-bottom: 4px;
}

.rule-set-tabs {
  margin-bottom: 4px;
}

.rule-version-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-start;
  justify-content: space-between;
  gap: 14px;
}

.version-left {
  display: flex;
  flex-direction: column;
  gap: 8px;
  min-width: 0;
}

.version-controls {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.rule-version-select {
  width: 290px;
  max-width: 100%;
}

.version-option {
  display: flex;
  align-items: center;
  gap: 8px;
}

.version-no {
  font-weight: 600;
  color: var(--zpy-accent);
}

.version-id-hint {
  margin-left: auto;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.meta-version-text {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.version-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.version-actions .el-button + .el-button {
  margin-left: 0;
}

.rule-set-desc {
  margin: 12px 0 0;
  font-size: 12.5px;
  color: var(--zpy-ink-3);
}

.state-tip-alert {
  margin-top: 12px;
}

.weight-warn-banner {
  --el-alert-bg-color: var(--zpy-danger-soft);
}

.rules-error-block {
  margin-top: 14px;
}

.alert-retry-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
  gap: 12px;
}

.rule-editor-stage {
  min-height: 200px;
}

.inventory-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(min(100%, 500px), 1fr));
  gap: 16px;
}

.rule-card-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.rule-head-main {
  min-width: 0;
}

.rule-name-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.rule-code-tag {
  font-size: 11.5px;
  color: var(--zpy-accent);
  background: var(--zpy-accent-soft);
  padding: 2px 7px;
  border-radius: 4px;
}

.rule-name {
  font-weight: 600;
  font-size: 14.5px;
  color: var(--zpy-ink);
}

.rule-desc {
  margin: 6px 0 0;
  font-size: 12px;
  line-height: 1.55;
  color: var(--zpy-ink-3);
}

.rule-head-ctrl {
  flex: none;
}

.rule-severity-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  margin-bottom: 12px;
}

.field-label {
  font-size: 12.5px;
  color: var(--zpy-ink-2);
}

.severity-select {
  width: 210px;
}

.lock-note {
  margin: -4px 0 10px;
  font-size: 12px;
  color: var(--zpy-danger);
}

.rule-params-block {
  padding: 10px 12px;
  background: var(--zpy-surface-2);
  border-radius: var(--zpy-radius-sm);
  border: 1px solid var(--zpy-line);
}

.params-caption {
  margin-bottom: 8px;
}

.params-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.param-row {
  display: grid;
  grid-template-columns: minmax(130px, 180px) minmax(0, 1fr);
  gap: 10px;
  align-items: center;
}

.param-title {
  font-size: 12.5px;
  color: var(--zpy-ink);
  line-height: 1.4;
}

.param-key-mono {
  font-size: 11px;
  color: var(--zpy-ink-3);
  word-break: break-all;
  margin-top: 2px;
}

.param-value-col {
  min-width: 0;
}

.params-empty-hint {
  margin: 0;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.json-collapse {
  margin-top: 10px;
  --el-collapse-header-height: 36px;
  border-bottom: none;
}

.json-collapse :deep(.el-collapse-item__header) {
  font-size: 12px;
  color: var(--zpy-ink-2);
  border-bottom: none;
}

.json-collapse :deep(.el-collapse-item__wrap) {
  border-bottom: none;
}

.json-pre {
  margin: 4px 0 0;
  padding: 10px 12px;
  background: var(--zpy-surface-3);
  border-radius: var(--zpy-radius-sm);
  font-family: var(--zpy-font-mono);
  font-size: 11.5px;
  line-height: 1.55;
  color: var(--zpy-ink);
  max-height: 320px;
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-all;
}

.json-pre.compact {
  margin: 0;
  max-height: 200px;
  background: transparent;
  padding: 4px 0;
}

.coach-layout {
  display: grid;
  grid-template-columns: minmax(0, 1.1fr) minmax(0, 1fr);
  gap: 16px;
}

.coach-right-col {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.weights-list {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.weight-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
}

.weight-cn {
  font-size: 14px;
  font-weight: 500;
  color: var(--zpy-ink);
}

.weight-code {
  font-size: 12px;
  color: var(--zpy-ink-3);
  margin-top: 2px;
}

.weight-input-wrap {
  display: flex;
  align-items: center;
  gap: 8px;
}

.weight-input {
  width: 150px;
}

.weight-unit {
  font-size: 13px;
  color: var(--zpy-ink-2);
}

.weight-sum-panel {
  margin-top: 20px;
  padding: 18px 20px;
  border-radius: var(--zpy-radius);
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 4px;
  border: 1px solid var(--zpy-line);
}

.weight-sum-panel.is-valid {
  background: var(--zpy-success-soft);
  border-color: rgba(46, 125, 91, 0.25);
}

.weight-sum-panel.is-invalid {
  background: var(--zpy-danger-soft);
  border-color: rgba(180, 60, 54, 0.3);
}

.weight-sum-label {
  font-size: 13px;
  color: var(--zpy-ink-2);
}

.weight-sum-value {
  font-size: 38px;
  line-height: 1.2;
  color: var(--zpy-success);
}

.weight-sum-panel.is-invalid .weight-sum-value {
  color: var(--zpy-danger);
}

.weight-sum-hint {
  font-size: 13px;
  font-weight: 600;
  margin-top: 4px;
}

.weight-sum-hint.ok {
  color: var(--zpy-success);
}

.weight-sum-hint.err {
  color: var(--zpy-danger);
}

.full-width {
  width: 100%;
}

.anchor-score-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 14px;
}

.anchor-score-item {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.anchor-score-lv {
  font-size: 12.5px;
  color: var(--zpy-ink-2);
}

.deduction-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.deduction-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.deduction-key {
  font-size: 12px;
  color: var(--zpy-ink);
  word-break: break-all;
}

.phrase-block {
  margin-top: 12px;
}

.phrase-label {
  font-size: 12px;
  color: var(--zpy-ink-3);
  margin-bottom: 6px;
}

.phrase-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.dev-gate-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(280px, 1fr));
  gap: 20px;
  margin-bottom: 18px;
}

.dev-gate-item {
  padding: 18px;
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
  background: var(--zpy-surface-2);
}

.gate-item-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--zpy-ink);
}

.gate-item-desc {
  margin: 6px 0 14px;
  font-size: 12.5px;
  color: var(--zpy-ink-3);
  line-height: 1.6;
}

.gate-number-input {
  width: 180px;
}

.full-json-card {
  margin-top: 16px;
}

.trial-dialog-desc {
  margin: 0 0 14px;
  font-size: 13px;
  color: var(--zpy-ink-2);
  line-height: 1.6;
}

.trial-batch-alert {
  margin-bottom: 12px;
}

.trial-context-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  font-size: 14px;
  font-weight: 600;
  color: var(--zpy-ink);
}

.trial-context-sub {
  margin: 4px 0 12px;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.trial-hint-alert {
  margin-bottom: 12px;
}

.trial-result-stage {
  min-height: 220px;
}

.trial-issue-cards {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
  margin-bottom: 14px;
}

.issue-stat {
  padding: 12px;
  border-radius: var(--zpy-radius);
  display: flex;
  flex-direction: column;
  gap: 4px;
  border: 1px solid var(--zpy-line);
}

.issue-stat.is-blocker {
  background: var(--zpy-danger-soft);
}

.issue-stat.is-warning {
  background: var(--zpy-warning-soft);
}

.issue-stat.is-info {
  background: var(--zpy-surface-3);
}

.issue-label {
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.issue-num {
  font-size: 26px;
  color: var(--zpy-ink);
}

.trial-kv-panel {
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius-sm);
  overflow: hidden;
  margin-bottom: 14px;
}

.trial-kv-row {
  display: grid;
  grid-template-columns: minmax(0, 40%) minmax(0, 1fr);
  gap: 10px;
  padding: 7px 12px;
  border-bottom: 1px solid var(--zpy-line);
  font-size: 12.5px;
}

.trial-kv-row:last-child {
  border-bottom: none;
}

.trial-kv-key {
  color: var(--zpy-ink-2);
  word-break: break-all;
}

.trial-kv-val {
  color: var(--zpy-ink);
  word-break: break-word;
}

.samples-title {
  margin: 0 0 8px;
  font-size: 13.5px;
  color: var(--zpy-ink);
}

.sample-card {
  overflow-wrap: anywhere;
  line-height: 1.8;
  padding: 8px 10px;
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius-sm);
  margin-bottom: 8px;
  background: var(--zpy-surface-2);
}

.sample-index {
  font-size: 11px;
  color: var(--zpy-ink-3);
  margin-bottom: 4px;
}

.trial-json-collapse {
  margin-top: 10px;
}

@media (max-width: 1080px) {
  .coach-layout {
    grid-template-columns: 1fr;
  }

  .param-row {
    grid-template-columns: 1fr;
  }
}
</style>
