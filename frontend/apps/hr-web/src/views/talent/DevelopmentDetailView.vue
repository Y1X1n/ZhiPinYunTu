<script setup lang="ts">
import { useUnsavedChanges } from '../../components/talent/useUnsavedChanges';
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import {
  addDevEmployeeProject,
  addDevPlanCommunication,
  confirmDevPlan,
  createDevPlan,
  exportDevPlan,
  getDevEmployeeDetail,
  getDevPlan,
  getDevPlanRevisions,
  listDevEmployeeWishes,
  listDevPlans,
  restoreDevPlanRevision,
  saveDevPlanDraft,
} from '../../api/development';
import { getTalentPositions, type PositionItem } from '../../api/talentMember';
import { useTalentStore } from '../../stores/talent';
import DevActionReadonly from '../../components/talent/dev/DevActionReadonly.vue';
import ActionCardEditor from '../../components/talent/dev/ActionCardEditor.vue';
import AddActionDialog from '../../components/talent/dev/AddActionDialog.vue';
import {
  actionTypeLabel,
  actionTypeTag,
  asArray,
  asBool,
  asNum,
  asRecord,
  asStr,
  cloneDraft,
  countDraftActions,
  errText,
  evidenceFieldRows,
  evidenceLevelMeta,
  evidenceRefConfirmStatus,
  evidenceTypeLabel,
  feedbackSourceMeta,
  fieldLabelOf,
  formatDate,
  formatDateTime,
  isWishEffective,
  matchEvidenceRecord,
  parseCompetency,
  parseDiffSummary,
  parseDraft,
  parseEvidenceAssessment,
  parseOfficialEval,
  parsePlanDetail,
  planStatusMeta,
  parseProject,
  parseRevision,
  parseWish,
  potentialLabel,
  projectSourceLabel,
  readinessLabel,
  rotationLabel,
  serializeDraft,
  sortWishesDesc,
  wishSourceMeta,
  wishStatusMeta,
  type CommunicationItem,
  actionProgress,
  newCommunicationId,
  type CompetencyItem,
  type DevActionItem,
  type DevDraft,
  type DevEvidenceRef,
  type DevStageGroup,
  type EvidenceAssessment,
  type MissingItem,
  type OfficialEvalItem,
  type PlanModel,
  type ProjectItem,
  type RevisionItem,
  type WishItem,
} from '../../components/talent/dev/devUtils';

interface EmployeeBase {
  employeeId: number;
  employeeNo: string;
  displayName: string;
  orgId: number | null;
  orgName: string;
  positionId: number | null;
  positionName: string;
  jobFamily: string;
  jobLevel: string;
}

interface EmployeeDetailModel {
  employee: EmployeeBase;
  officialEvaluations: OfficialEvalItem[];
  projects: ProjectItem[];
  wishes: WishItem[];
  competencyRequirements: CompetencyItem[];
  targetPositionId: number | null;
  evidenceAssessment: EvidenceAssessment;
  raw: Record<string, unknown>;
}

interface PlanSummaryItem {
  id: number;
  planNo: string;
  versionNo: number | null;
  status: string;
  evidenceLevel: string;
  version: number;
  sharedWithEmployee: boolean;
  createdAt: string;
}

const POLL_INTERVAL_MS = 2500;
const POLL_MAX_TIMES = 50;
const POLL_MAX_CONSECUTIVE_ERRORS = 5;

const route = useRoute();
const router = useRouter();
const talentStore = useTalentStore();

const canDraft = computed(() => talentStore.hasPerm('dev:draft'));
const canConfirm = computed(() => talentStore.hasPerm('dev:confirm'));
const canExport = computed(() => talentStore.hasPerm('dev:export'));
const canViewWishList = computed(() => talentStore.hasPerm('dev:wish_view'));

const employeeId = computed(() => {
  const raw = Array.isArray(route.params.employeeId) ? route.params.employeeId[0] : route.params.employeeId;
  const n = Number(raw);
  return Number.isInteger(n) && n > 0 ? n : 0;
});

const detailLoading = ref(false);
const detailError = ref('');
const detail = ref<EmployeeDetailModel | null>(null);
const selectedTargetPositionId = ref<number | null>(null);
const detailTargetPositionId = ref<number | null>(null);

const targetPositionModel = computed<number | null>({
  get: () => selectedTargetPositionId.value,
  set: (v) => {
    selectedTargetPositionId.value = asNum(v);
  },
});

const positions = ref<PositionItem[]>([]);
const positionsLoading = ref(false);
const positionsError = ref('');

const officialEvaluations = computed(() => detail.value?.officialEvaluations ?? []);
const projects = computed(() => detail.value?.projects ?? []);
const competencyRequirements = computed(() => detail.value?.competencyRequirements ?? []);
const wishesSorted = computed(() => sortWishesDesc(detail.value?.wishes ?? []));
const latestWish = computed(() => wishesSorted.value[0] ?? null);
const latestEffectiveWish = computed(() => wishesSorted.value.find((w) => isWishEffective(w)) ?? null);
const evidenceAssessment = computed<EvidenceAssessment>(
  () => detail.value?.evidenceAssessment ?? { level: '', checks: [], missingItems: [] },
);

const selectedTargetPosition = computed(
  () => positions.value.find((p) => p.id === selectedTargetPositionId.value) ?? null,
);

const competencyTargetName = computed(() => {
  const id = detailTargetPositionId.value;
  const p = positions.value.find((item) => item.id === id);
  if (p) return p.positionName;
  if (id !== null) return `岗位编号 ${id}`;
  return detail.value?.employee.positionName || '当前岗位';
});

const evalTrajectory = computed(() => {
  if (officialEvaluations.value.length === 0) return '';
  return [...officialEvaluations.value]
    .reverse()
    .map((e) => `${e.periodLabel || '—'}: ${e.performanceRating || '—'}/${potentialLabel(e.potentialLevel)}`)
    .join(' → ');
});

const availableRefs = computed<DevEvidenceRef[]>(() => {
  const out: DevEvidenceRef[] = [];
  for (const ev of officialEvaluations.value) {
    if (!ev.refId) continue;
    out.push({
      type: 'EVAL',
      id: ev.refId,
      label: `正式评价 ${ev.periodLabel || '—'}（绩效 ${ev.performanceRating || '—'}）`,
    });
  }
  for (const p of projects.value) {
    if (!p.refId) continue;
    out.push({ type: 'PROJECT', id: p.refId, label: `项目 ${p.projectName || p.projectCode || p.refId}` });
  }
  for (const w of wishesSorted.value) {
    if (w.status !== 'SUBMITTED' || w.id === null) continue;
    out.push({
      type: 'WISH',
      id: `WISH:${w.id}`,
      label: `发展意愿 V${w.versionNo ?? '—'}（${w.targetDirection || '方向意愿'}）`,
    });
  }
  for (const c of competencyRequirements.value) {
    if (!c.refId) continue;
    out.push({ type: 'COMPETENCY', id: c.refId, label: `胜任标准 ${c.title || c.itemCode}` });
  }
  return out;
});

// 项目补录弹窗
const projectDialogVisible = ref(false);
const projectSaving = ref(false);
const projectFormError = ref('');
const projectForm = reactive({
  projectCode: '',
  projectName: '',
  projectType: '',
  roleInProject: '',
  startDate: '',
  endDate: '',
  outcomeSummary: '',
  skillTagsText: '',
});

// 意愿历史抽屉
const wishDrawerVisible = ref(false);
const wishDrawerLoading = ref(false);
const wishDrawerError = ref('');
const wishHistoryItems = ref<WishItem[]>([]);

// 计划与轮询状态
const planListLoading = ref(false);
const planListError = ref('');
const planSummaries = ref<PlanSummaryItem[]>([]);
const selectedPlanId = ref<number | null>(null);

const planLoading = ref(false);
const planError = ref('');
const plan = ref<PlanModel | null>(null);

const createLoading = ref(false);
const pollingActive = ref(false);
const pollAttempt = ref(0);
const pollTimedOut = ref(false);
const pollError = ref('');
let pollToken = 0;
let pollTimer: number | null = null;
let pollWake: (() => void) | null = null;

// 编辑与保存
const editableDraft = ref<DevDraft>(parseDraft(null, 'DRAFT'));
const savedDraftJson = ref('');
const editNote = ref('');
const savingDraft = ref(false);
const saveError = ref('');
const saveResult = ref<{
  revision: number | null;
  version: number;
  added: number;
  removed: number;
  modified: number;
  changes: Array<{ actionKey: string; action: string; fields: string[] }>;
  warnings: string[];
} | null>(null);

// 修订历史
const revisionDrawerVisible = ref(false);
const revisionLoading = ref(false);
const revisionError = ref('');
const revisionItems = ref<RevisionItem[]>([]);
const restoringRevision = ref<number | null>(null);

// 确认定稿
const confirmDialogVisible = ref(false);
const confirmLoading = ref(false);
const confirmError = ref('');
const confirmForm = reactive({
  shareWithEmployee: true,
  editNote: '',
  managerSummary: '',
});

// 沟通与导出
const followKey = ref('');
const followStatus = ref('IN_PROGRESS');
const followOwner = ref('EMPLOYEE');
const followResult = ref('');
let pendingFollow: { body: string; eventId: string } | undefined;
watch(() => plan.value?.id, () => {
  followKey.value = '';
  followResult.value = '';
  pendingFollow = undefined;
});
const commSummary = ref('');
const commNextReviewDate = ref('');
const commSaving = ref(false);
const commError = ref('');
const exportLoading = ref(false);
const exportError = ref('');
const bottomActiveTab = ref('communications');

// 添加措施与证据抽屉
const addActionDialogVisible = ref(false);
const addActionDefaultStage = ref('SHORT_TERM');
const evidenceDrawerVisible = ref(false);
const evidenceDrawerAction = ref<DevActionItem | null>(null);
const activeEvidenceKey = ref('');

const isPlanEditable = computed(() => plan.value?.status === 'DRAFT' && canDraft.value);
const showEditBar = computed(() => isPlanEditable.value);
const isDirty = computed(() => JSON.stringify(serializeDraft(editableDraft.value)) !== savedDraftJson.value);
const canDiscardPlan = useUnsavedChanges(
  () => (isPlanEditable.value && (isDirty.value || !!editNote.value.trim())) ||
    !!commSummary.value.trim() || !!commNextReviewDate.value,
  () => savingDraft.value || confirmLoading.value || commSaving.value || createLoading.value,
  '发展计划或沟通记录还有未保存的修改，继续操作将放弃这些修改。',
);
const aiStages = computed<DevStageGroup[]>(() => plan.value?.aiDraft?.stages ?? []);
const readonlyCurrentStages = computed<DevStageGroup[]>(
  () => (plan.value?.currentDraft ?? plan.value?.aiDraft)?.stages ?? [],
);
const progress = computed(() => {
  const p = plan.value;
  if (!p || !['CONFIRMED','COMMUNICATED'].includes(p.status)) return [];
  return actionProgress(readonlyCurrentStages.value,p.communications);
});
const planMissingItems = computed<MissingItem[]>(() => {
  if (!plan.value) return [];
  return plan.value.missingEvidence.length > 0
    ? plan.value.missingEvidence
    : plan.value.evidenceLevel === 'PARTIAL'
      ? evidenceAssessment.value.missingItems
      : [];
});

const sortedCommunications = computed<CommunicationItem[]>(() => {
  if (!plan.value) return [];
  return [...plan.value.communications].sort((a, b) => {
    const ta = new Date(a.createdAt).getTime();
    const tb = new Date(b.createdAt).getTime();
    if (!Number.isNaN(ta) && !Number.isNaN(tb)) return tb - ta;
    return (b.id ?? 0) - (a.id ?? 0);
  });
});

const generateStepText = computed(() => {
  const gs = plan.value?.generationStatus;
  if (gs === 'RUNNING') return '正在检索知识并生成发展建议草稿（含证据引用与反标签校验）';
  if (gs === 'PENDING' || plan.value?.status === 'GENERATING') {
    return '生成任务已受理，正在准备证据快照并等待任务调度';
  }
  return '正在提交生成任务';
});

const generateFailureText = computed(() => {
  if (!plan.value) return '生成任务未成功完成';
  return (
    asStr(plan.value.guardReport?.errorMessage) ||
    asStr(plan.value.raw.errorMessage) ||
    asStr(plan.value.raw.errorMsg) ||
    '后台生成任务返回失败状态，可重新发起一个新版本的生成（历史版本不受影响）。'
  );
});

const evidenceDrawerRefs = computed(() => evidenceDrawerAction.value?.evidenceRefs ?? []);

const activeEvidenceRef = computed<DevEvidenceRef | null>(() => {
  const refs = evidenceDrawerRefs.value;
  return refs.find((r) => refKey(r) === activeEvidenceKey.value) ?? refs[0] ?? null;
});

const activeEvidenceResolved = computed(() => {
  const refItem = activeEvidenceRef.value;
  if (!refItem) return null;
  const resolved = matchEvidenceRecord(
    refItem,
    plan.value?.evidenceSnapshot ?? {},
  );
  return {
    ...resolved,
    status: evidenceRefConfirmStatus(refItem.type, resolved.record),
    rows: resolved.record ? evidenceFieldRows(resolved.record) : [],
  };
});

const prettySnapshot = computed(() => prettyJson(plan.value?.evidenceSnapshot ?? {}));
const guardWarnings = computed<string[]>(() =>
  asArray(plan.value?.guardReport?.warnings).map((w) => asStr(w)).filter(Boolean),
);
const modelLabel = computed(() => {
  if (!plan.value) return '—';
  return (
    asStr(plan.value.guardReport?.model) ||
    asStr(asRecord(plan.value.raw.aiDraft)?.model) ||
    asStr(plan.value.raw.model) ||
    asStr(plan.value.evidenceSnapshot.model) ||
    '—'
  );
});
const isOfflineRulePlan = computed(() => modelLabel.value === 'OFFLINE_RULE_ENGINE');

function guardMetricText(key: string): string {
  if (!plan.value?.guardReport) return '—';
  const v = plan.value.guardReport[key];
  if (v === null || v === undefined || v === '') return '—';
  return asStr(v, '—');
}

function positionNameOfId(id: number | null): string {
  if (id === null) return '未指定目标岗位';
  const found = positions.value.find((p) => p.id === id);
  return found ? found.positionName : `岗位编号 ${id}`;
}

function preferredActionsLabels(list: string[]): string {
  if (!list || list.length === 0) return '—';
  return list.map((item) => actionTypeLabel(item)).join('、');
}

function refKey(r: DevEvidenceRef): string {
  return `${r.type}::${r.id}`;
}

function prettyJson(v: unknown): string {
  try {
    return JSON.stringify(v, null, 2);
  } catch {
    return String(v);
  }
}

function parseDetailModel(raw: unknown): EmployeeDetailModel {
  const rec = asRecord(raw) ?? {};
  const empRec = asRecord(rec.employee) ?? rec;
  return {
    employee: {
      employeeId: asNum(empRec.employeeId ?? empRec.id) ?? employeeId.value,
      employeeNo: asStr(empRec.employeeNo),
      displayName: asStr(empRec.displayName ?? empRec.name),
      orgId: asNum(empRec.orgId),
      orgName: asStr(empRec.orgName),
      positionId: asNum(empRec.positionId),
      positionName: asStr(empRec.positionName),
      jobFamily: asStr(empRec.jobFamily),
      jobLevel: asStr(empRec.jobLevel),
    },
    officialEvaluations: asArray(rec.officialEvaluations).map(parseOfficialEval),
    projects: asArray(rec.projects).map(parseProject),
    wishes: sortWishesDesc(asArray(rec.wishes).map(parseWish)),
    competencyRequirements: asArray(rec.competencyRequirements).map(parseCompetency),
    targetPositionId: asNum(rec.targetPositionId),
    evidenceAssessment: parseEvidenceAssessment(rec.evidenceAssessment),
    raw: rec,
  };
}

function parsePlanSummary(v: unknown): PlanSummaryItem {
  const rec = asRecord(v) ?? {};
  return {
    id: asNum(rec.id) ?? 0,
    planNo: asStr(rec.planNo),
    versionNo: asNum(rec.versionNo),
    status: asStr(rec.status),
    evidenceLevel: asStr(rec.evidenceLevel),
    version: asNum(rec.version) ?? 0,
    sharedWithEmployee: asBool(rec.sharedWithEmployee),
    createdAt: asStr(rec.createdAt),
  };
}

async function loadPositions(): Promise<void> {
  positionsLoading.value = true;
  positionsError.value = '';
  try {
    const list = await getTalentPositions();
    positions.value = Array.isArray(list) ? list : [];
  } catch (err) {
    positionsError.value = errText(err, '目标岗位列表加载失败');
  } finally {
    positionsLoading.value = false;
  }
}

async function loadDetail(resetTargetSelection = true): Promise<void> {
  if (!employeeId.value) {
    detailError.value = '路由中的员工编号无效';
    return;
  }
  detailLoading.value = true;
  detailError.value = '';
  try {
    const raw = await getDevEmployeeDetail(employeeId.value);
    detail.value = parseDetailModel(raw);
    detailTargetPositionId.value = detail.value.targetPositionId;
    if (resetTargetSelection || selectedTargetPositionId.value === null) {
      const wishTarget = latestEffectiveWish.value?.targetPositionId ?? latestWish.value?.targetPositionId ?? null;
      selectedTargetPositionId.value = detail.value.targetPositionId ?? wishTarget;
    }
  } catch (err) {
    detailError.value = errText(err, '加载员工发展证据详情失败');
  } finally {
    detailLoading.value = false;
  }
}

function openProjectDialog(): void {
  projectForm.projectCode = '';
  projectForm.projectName = '';
  projectForm.projectType = '';
  projectForm.roleInProject = '';
  projectForm.startDate = '';
  projectForm.endDate = '';
  projectForm.outcomeSummary = '';
  projectForm.skillTagsText = '';
  projectFormError.value = '';
  projectDialogVisible.value = true;
}

async function submitProject(): Promise<void> {
  projectFormError.value = '';
  if (!projectForm.projectCode.trim()) {
    projectFormError.value = '请填写项目编码（如内部项目编号）';
    return;
  }
  if (!projectForm.projectName.trim()) {
    projectFormError.value = '请填写项目名称';
    return;
  }
  if (!projectForm.roleInProject.trim()) {
    projectFormError.value = '请填写员工在项目中的角色';
    return;
  }
  if (!projectForm.outcomeSummary.trim()) {
    projectFormError.value = '请填写已核实的成果摘要';
    return;
  }
  if (projectForm.startDate && projectForm.endDate && projectForm.endDate < projectForm.startDate) {
    projectFormError.value = '结束日期不能早于开始日期';
    return;
  }
  const skillTags = projectForm.skillTagsText
    .split(/[,，]/)
    .map((s) => s.trim())
    .filter(Boolean);
  projectSaving.value = true;
  try {
    await addDevEmployeeProject(employeeId.value, {
      projectCode: projectForm.projectCode.trim(),
      projectName: projectForm.projectName.trim(),
      projectType: projectForm.projectType.trim() || null,
      roleInProject: projectForm.roleInProject.trim(),
      startDate: projectForm.startDate || null,
      endDate: projectForm.endDate || null,
      outcomeSummary: projectForm.outcomeSummary.trim(),
      skillTags,
    });
    ElMessage.success('已补充已核实项目经历，证据完备度已重新计算');
    projectDialogVisible.value = false;
    await loadDetail(false);
  } catch (err) {
    projectFormError.value = errText(err, '补充项目经历失败');
  } finally {
    projectSaving.value = false;
  }
}

async function openWishHistory(): Promise<void> {
  wishDrawerVisible.value = true;
  wishDrawerError.value = '';
  wishHistoryItems.value = wishesSorted.value;
  if (!canViewWishList.value || !employeeId.value) return;
  wishDrawerLoading.value = true;
  try {
    const raw = await listDevEmployeeWishes(employeeId.value);
    const list = (Array.isArray(raw) ? raw : []).map(parseWish);
    wishHistoryItems.value = sortWishesDesc(list);
  } catch (err) {
    wishDrawerError.value = errText(err, '完整意愿历史接口加载失败，当前展示详情内汇总的历史记录');
  } finally {
    wishDrawerLoading.value = false;
  }
}

function delayTick(ms: number): Promise<void> {
  return new Promise((resolve) => {
    pollWake = resolve;
    pollTimer = window.setTimeout(() => {
      pollTimer = null;
      pollWake = null;
      resolve();
    }, ms);
  });
}

function stopPolling(): void {
  pollToken += 1;
  if (pollTimer !== null) {
    window.clearTimeout(pollTimer);
    pollTimer = null;
  }
  if (pollWake) {
    const wake = pollWake;
    pollWake = null;
    wake();
  }
  pollingActive.value = false;
}

function applyPlanModel(raw: unknown): void {
  const model = parsePlanDetail(raw);
  editNote.value = '';
  commSummary.value = '';
  commNextReviewDate.value = '';
  plan.value = model;
  selectedPlanId.value = model.id || null;
  const baseDraft = model.currentDraft ?? model.aiDraft ?? parseDraft(null, 'DRAFT');
  editableDraft.value = cloneDraft(baseDraft);
  savedDraftJson.value = JSON.stringify(serializeDraft(editableDraft.value));
  saveError.value = '';
}

async function refreshPlanSilently(planId: number): Promise<void> {
  try {
    const raw = await getDevPlan(planId);
    const model = parsePlanDetail(raw);
    if (!plan.value || plan.value.id !== planId) return;
    const keepDraft = isPlanEditable.value && isDirty.value;
    Object.assign(plan.value, model);
    if (!keepDraft) {
      const baseDraft = model.currentDraft ?? model.aiDraft ?? parseDraft(null, 'DRAFT');
      editableDraft.value = cloneDraft(baseDraft);
      savedDraftJson.value = JSON.stringify(serializeDraft(editableDraft.value));
    }
  } catch (err) {
    commError.value = errText(err, '刷新计划状态失败');
  }
}

async function startPollingPlan(planId: number): Promise<void> {
  stopPolling();
  const token = ++pollToken;
  pollingActive.value = true;
  pollTimedOut.value = false;
  pollError.value = '';
  pollAttempt.value = 0;
  let consecutiveErrors = 0;
  let lastErrorMsg = '';

  try {
    for (let attempt = 1; attempt <= POLL_MAX_TIMES; attempt++) {
      if (attempt > 1) {
        await delayTick(POLL_INTERVAL_MS);
        if (token !== pollToken) return;
      }
      pollAttempt.value = attempt;
      try {
        const raw = await getDevPlan(planId);
        if (token !== pollToken) return;
        consecutiveErrors = 0;
        const status = asStr(asRecord(raw)?.status);
        if (status !== 'GENERATING') {
          applyPlanModel(raw);
          pollingActive.value = false;
          await loadPlanHistory(false);
          return;
        }
        plan.value = parsePlanDetail(raw);
        pollError.value = '';
      } catch (err) {
        if (token !== pollToken) return;
        consecutiveErrors += 1;
        lastErrorMsg = errText(err, '轮询生成状态失败');
        pollError.value = lastErrorMsg;
        if (consecutiveErrors >= POLL_MAX_CONSECUTIVE_ERRORS) {
          pollingActive.value = false;
          planError.value = lastErrorMsg;
          return;
        }
      }
    }
    if (token !== pollToken) return;
    pollingActive.value = false;
    pollTimedOut.value = true;
  } catch (err) {
    if (token !== pollToken) return;
    pollingActive.value = false;
    planError.value = errText(err, '轮询生成状态异常');
  }
}

function resumePolling(): void {
  const id = plan.value?.id ?? selectedPlanId.value;
  if (id) void startPollingPlan(id);
}

let selectPlanSeq = 0;

async function selectPlanById(id: number): Promise<void> {
  stopPolling();
  const seq = ++selectPlanSeq;
  selectedPlanId.value = id;
  planLoading.value = true;
  planError.value = '';
  pollTimedOut.value = false;
  pollError.value = '';
  saveResult.value = null;
  saveError.value = '';
  try {
    const raw = await getDevPlan(id);
    if (seq !== selectPlanSeq) return;
    applyPlanModel(raw);
    if (plan.value?.status === 'GENERATING') {
      void startPollingPlan(id);
    }
  } catch (err) {
    if (seq !== selectPlanSeq) return;
    if (plan.value) selectedPlanId.value = plan.value.id;
    planError.value = errText(err, '加载发展建议详情失败');
  } finally {
    if (seq === selectPlanSeq) planLoading.value = false;
  }
}

async function loadPlanHistory(selectLatest: boolean): Promise<void> {
  if (!employeeId.value) return;
  planListLoading.value = true;
  planListError.value = '';
  try {
    const res = await listDevPlans({ employeeId: employeeId.value, page: 1, pageSize: 50 });
    const list = (Array.isArray(res.items) ? res.items : [])
      .map(parsePlanSummary)
      .filter((p) => p.id > 0)
      .sort((a, b) => (b.versionNo ?? 0) - (a.versionNo ?? 0) || b.id - a.id);
    planSummaries.value = list;
    if (selectLatest) {
      if (list.length > 0) {
        await selectPlanById(list[0].id);
      } else {
        stopPolling();
        plan.value = null;
        selectedPlanId.value = null;
        editableDraft.value = parseDraft(null, 'DRAFT');
        savedDraftJson.value = JSON.stringify(serializeDraft(editableDraft.value));
      }
    }
  } catch (err) {
    planListError.value = errText(err, '历史计划版本列表加载失败');
  } finally {
    planListLoading.value = false;
  }
}

async function onPlanSelectChange(val: unknown): Promise<void> {
  const id = asNum(val);
  if (id !== null && id !== selectedPlanId.value && await canDiscardPlan()) await selectPlanById(id);
}

async function retryPlanArea(): Promise<void> {
  if (!await canDiscardPlan()) return;
  if (plan.value?.id) {
    void selectPlanById(plan.value.id);
  } else if (selectedPlanId.value) {
    void selectPlanById(selectedPlanId.value);
  } else {
    void loadPlanHistory(true);
  }
}

async function onGeneratePlan(): Promise<void> {
  if (!employeeId.value || createLoading.value || pollingActive.value) return;
  if (!await canDiscardPlan()) return;
  const existingDraft =
    (plan.value?.status === 'DRAFT' ? planSummaries.value.find((s) => s.id === plan.value?.id) : null) ??
    planSummaries.value.find((s) => s.status === 'DRAFT') ??
    (plan.value?.status === 'DRAFT'
      ? {
          versionNo: plan.value.versionNo,
        }
      : null);
  if (existingDraft) {
    try {
      await ElMessageBox.confirm(
        `已存在草稿版本 V${existingDraft.versionNo ?? '—'}，本次将生成新版本，原草稿保留可回看。确认继续生成吗？`,
        '生成新版本提示',
        {
          type: 'info',
          confirmButtonText: '继续生成新版本',
          cancelButtonText: '取消',
        },
      );
    } catch {
      return;
    }
  }
  createLoading.value = true;
  planError.value = '';
  planListError.value = '';
  pollError.value = '';
  pollTimedOut.value = false;
  try {
    const res = await createDevPlan({
      employeeId: employeeId.value,
      targetPositionId: selectedTargetPositionId.value,
      wishId: latestEffectiveWish.value?.id ?? null,
    });
    const id = asNum(asRecord(res)?.id);
    if (!id) throw new Error('创建发展建议接口未返回有效的计划 ID');
    selectedPlanId.value = id;
    saveResult.value = null;
    let terminalImmediately = false;
    try {
      const firstRaw = await getDevPlan(id);
      const st = asStr(asRecord(firstRaw)?.status);
      if (st && st !== 'GENERATING') {
        applyPlanModel(firstRaw);
        terminalImmediately = true;
      } else if (firstRaw) {
        plan.value = parsePlanDetail(firstRaw);
      }
    } catch {
      plan.value = parsePlanDetail({ id, status: 'GENERATING', generationStatus: 'PENDING' });
    }
    await loadPlanHistory(false);
    if (!terminalImmediately) {
      void startPollingPlan(id);
    } else {
      ElMessage.success('发展建议草稿已生成');
    }
  } catch (err) {
    planError.value = errText(err, '创建发展建议生成任务失败');
    ElMessage.error(planError.value);
  } finally {
    createLoading.value = false;
  }
}

function patchAction(stageCode: string, actionKey: string, patch: Partial<DevActionItem>): void {
  const group = editableDraft.value.stages.find((s) => s.stage === stageCode);
  if (!group) return;
  const idx = group.actions.findIndex((a) => a.actionKey === actionKey);
  if (idx < 0) return;
  group.actions[idx] = { ...group.actions[idx], ...patch };
}

function removeAction(stageCode: string, actionKey: string): void {
  const group = editableDraft.value.stages.find((s) => s.stage === stageCode);
  if (!group) return;
  group.actions = group.actions.filter((a) => a.actionKey !== actionKey);
}

function moveAction(stageCode: string, actionKey: string, delta: number): void {
  const group = editableDraft.value.stages.find((s) => s.stage === stageCode);
  if (!group) return;
  const idx = group.actions.findIndex((a) => a.actionKey === actionKey);
  const target = idx + delta;
  if (idx < 0 || target < 0 || target >= group.actions.length) return;
  const next = [...group.actions];
  const [moved] = next.splice(idx, 1);
  next.splice(target, 0, moved);
  group.actions = next;
}

function openAddDialog(stage = 'SHORT_TERM'): void {
  addActionDefaultStage.value = stage;
  addActionDialogVisible.value = true;
}

function onAddActionConfirm(payload: { stage: string; action: DevActionItem }): void {
  let group = editableDraft.value.stages.find((s) => s.stage === payload.stage);
  if (!group) {
    group = { stage: payload.stage, stageLabel: payload.stage, actions: [] };
    editableDraft.value.stages.push(group);
  }
  group.actions.push({ ...payload.action, stage: payload.stage });
  ElMessage.success('已添加到管理者修改稿，请点击「保存修改」使其生效');
}

async function onSaveDraft(): Promise<void> {
  const current = plan.value;
  if (!current || current.status !== 'DRAFT') return;
  for (const stage of editableDraft.value.stages) {
    for (const action of stage.actions) {
      if (action.isCustom && (!action.title.trim() || !action.actionDetail.trim())) {
        ElMessage.warning('自定义措施须同时填写标题与具体做法后才能保存');
        return;
      }
    }
  }
  savingDraft.value = true;
  saveError.value = '';
  saveResult.value = null;
  const payload = serializeDraft(editableDraft.value);
  try {
    const raw = await saveDevPlanDraft(current.id, {
      currentDraft: payload,
      editNote: editNote.value.trim() || undefined,
      expectedVersion: current.version,
    });
    const rec = asRecord(raw) ?? {};
    const newVersion = asNum(rec.version);
    const parsedDraft = parseDraft(payload);
    current.version = newVersion ?? current.version + 1;
    current.currentDraft = parsedDraft;
    editableDraft.value = cloneDraft(parsedDraft);
    savedDraftJson.value = JSON.stringify(serializeDraft(editableDraft.value));
    const diff = parseDiffSummary(rec.diffSummary);
    const rev = asNum(rec.revision);
    saveResult.value = {
      revision: rev,
      version: current.version,
      added: diff.added,
      removed: diff.removed,
      modified: diff.modified,
      changes: diff.changes,
      warnings: asArray(rec.warnings).map((w) => asStr(w)).filter(Boolean),
    };
    ElMessage.success(
      `已保存为第 ${rev ?? '—'} 版：新增 ${diff.added} / 删除 ${diff.removed} / 修改 ${diff.modified} 项`,
    );
    editNote.value = '';
  } catch (err) {
    saveError.value = errText(err, '保存管理者修改稿失败');
  } finally {
    savingDraft.value = false;
  }
}

async function reloadAfterConflict(): Promise<void> {
  if (!plan.value) return;
  if (isDirty.value) {
    try {
      await ElMessageBox.confirm(
        '重新加载将丢弃当前未保存的本地编辑，并以服务端最新草稿覆盖。确认继续吗？',
        '重新加载确认',
        { type: 'warning', confirmButtonText: '确认重新加载', cancelButtonText: '取消' },
      );
    } catch {
      return;
    }
  }
  await selectPlanById(plan.value.id);
}

async function openRevisions(): Promise<void> {
  revisionDrawerVisible.value = true;
  await loadRevisions();
}

function pickRevisionArray(raw: unknown): unknown[] {
  if (Array.isArray(raw)) return raw;
  const rec = asRecord(raw);
  if (!rec) return [];
  for (const key of ['items', 'revisions', 'records', 'list', 'rows']) {
    const arr = asArray(rec[key]);
    if (arr.length > 0) return arr;
  }
  const data = asRecord(rec.data);
  if (data) {
    for (const key of ['items', 'revisions', 'records', 'list']) {
      const arr = asArray(data[key]);
      if (arr.length > 0) return arr;
    }
  }
  return [];
}

async function loadRevisions(): Promise<void> {
  if (!plan.value) return;
  revisionLoading.value = true;
  revisionError.value = '';
  try {
    const raw = await getDevPlanRevisions(plan.value.id, { page: 1, pageSize: 100 });
    const items = pickRevisionArray(raw).map(parseRevision);
    revisionItems.value = items.sort((a, b) => (b.revision ?? 0) - (a.revision ?? 0));
  } catch (err) {
    revisionError.value = errText(err, '修订历史接口加载失败');
    revisionItems.value = [...plan.value.revisions].sort((a, b) => (b.revision ?? 0) - (a.revision ?? 0));
  } finally {
    revisionLoading.value = false;
  }
}

function diffText(diffSummary: Record<string, unknown>): string {
  const d = parseDiffSummary(diffSummary);
  return `新增 ${d.added} / 删除 ${d.removed} / 修改 ${d.modified} 项`;
}

function changeActionLabel(action: string): string {
  if (action === 'ADD') return '新增';
  if (action === 'REMOVE') return '删除';
  if (action === 'MODIFY') return '修改';
  return action || '变更';
}

async function restoreRevision(item: RevisionItem): Promise<void> {
  if (!plan.value || item.revision === null || restoringRevision.value !== null) return;
  const planId = plan.value.id;
  const revNo = item.revision;
  try {
    await ElMessageBox.confirm(
      `恢复会将第 ${revNo} 版复制为新的当前草稿版本（只追加新记录，不删除任何历史）。确认恢复吗？`,
      '恢复历史版本',
      { type: 'warning', confirmButtonText: '确认恢复', cancelButtonText: '取消' },
    );
  } catch {
    return;
  }
  restoringRevision.value = revNo;
  revisionError.value = '';
  try {
    await restoreDevPlanRevision(planId, revNo, plan.value?.id === planId ? plan.value.version : 0);
    ElMessage.success(`已恢复第 ${revNo} 版为新草稿`);
    await selectPlanById(planId);
    await loadRevisions();
  } catch (err) {
    revisionError.value = errText(err, '恢复历史版本失败');
  } finally {
    restoringRevision.value = null;
  }
}

function openConfirmDialog(): void {
  confirmForm.shareWithEmployee = true;
  confirmForm.editNote = editNote.value.trim();
  confirmForm.managerSummary = plan.value?.managerSummary ?? '';
  confirmError.value = '';
  confirmDialogVisible.value = true;
}

async function onConfirmPlan(): Promise<void> {
  const current = plan.value;
  if (!current) return;
  const planId = current.id;
  const actionTotal = isPlanEditable.value
    ? countDraftActions(editableDraft.value)
    : countDraftActions(current.currentDraft ?? current.aiDraft);
  if (actionTotal === 0 && !confirmForm.managerSummary.trim()) {
    confirmError.value = '定稿需至少保留 1 条发展措施，或填写讨论纪要摘要';
    return;
  }
  confirmLoading.value = true;
  confirmError.value = '';
  try {
    if (isPlanEditable.value && isDirty.value) {
      const saveRaw = await saveDevPlanDraft(planId, {
        currentDraft: serializeDraft(editableDraft.value),
        editNote: confirmForm.editNote.trim() || undefined,
        expectedVersion: current.version,
      });
      const saveRec = asRecord(saveRaw) ?? {};
      const nextVer = asNum(saveRec.version);
      current.version = nextVer ?? current.version + 1;
      savedDraftJson.value = JSON.stringify(serializeDraft(editableDraft.value));
    }
    const body: Record<string, unknown> = {
      shareWithEmployee: confirmForm.shareWithEmployee,
      sharedWithEmployee: confirmForm.shareWithEmployee,
      editNote: confirmForm.editNote.trim() || undefined,
      expectedVersion: current.version,
    };
    if (confirmForm.managerSummary.trim()) {
      body.managerSummary = confirmForm.managerSummary.trim();
    }
    await confirmDevPlan(planId, body);
    confirmDialogVisible.value = false;
    ElMessage.success(
      confirmForm.shareWithEmployee ? '已确认定稿并共享给员工本人用于发展沟通' : '已确认定稿（未共享给员工本人）',
    );
    await selectPlanById(planId);
    await loadPlanHistory(false);
  } catch (err) {
    confirmError.value = errText(err, '确认定稿失败');
    ElMessage.error(confirmError.value);
  } finally {
    confirmLoading.value = false;
  }
}

async function onSubmitCommunication(): Promise<void> {
  if (!plan.value || commSaving.value) return;
  const summary = commSummary.value.trim();
  if (!summary) {
    commError.value = '请填写沟通纪要内容后再保存';
    return;
  }
  const planId = plan.value.id;
  commSaving.value = true;
  commError.value = '';
  try {
    const body: Record<string, unknown> = { managerSummary: summary };
    if (commNextReviewDate.value) body.nextReviewDate = commNextReviewDate.value;
    if (followKey.value) {
      const item = progress.value.find((i) => i.key === followKey.value);
      if (!item) throw new Error('请重新选择已确认的措施');
      if (followStatus.value === 'DONE') {
        if (!followResult.value.trim()) throw new Error('请填写已核实的成果');
        delete body.nextReviewDate;
      } else if (!body.nextReviewDate) throw new Error('请指定下次复盘日期');
      Object.assign(body,{ actionKey: item.key, previousManagerEventId: item.previousId,
        confirmedRevision: Math.max(0,...plan.value.revisions.map(r => r.revision ?? 0)),
        ownerRole: followOwner.value, actionStatus: followStatus.value, reviewResult: followResult.value.trim() || null });
      const signature = JSON.stringify(body);
      if (pendingFollow?.body !== signature) pendingFollow = { body: signature, eventId: newCommunicationId() };
      body.clientEventId = pendingFollow.eventId;
    }
    await addDevPlanCommunication(planId, body);
    pendingFollow = undefined;
    followKey.value = '';
    followResult.value = '';
    commSummary.value = '';
    commNextReviewDate.value = '';
    ElMessage.success('沟通纪要已保存并追加到沟通流水');
    await refreshPlanSilently(planId);
  } catch (err) {
    commError.value = errText(err, '保存沟通纪要失败');
  } finally {
    commSaving.value = false;
  }
}

async function onExportPlan(): Promise<void> {
  if (!plan.value || exportLoading.value) return;
  exportLoading.value = true;
  exportError.value = '';
  try {
    await exportDevPlan(plan.value.id);
    ElMessage.success('发展沟通纪要已开始下载');
  } catch (err) {
    exportError.value = errText(err, '导出发展沟通纪要失败');
    ElMessage.error(exportError.value);
  } finally {
    exportLoading.value = false;
  }
}

function openEvidenceDrawer(action: DevActionItem, refItem?: DevEvidenceRef): void {
  evidenceDrawerAction.value = action;
  const first = refItem ?? action.evidenceRefs[0];
  activeEvidenceKey.value = first ? refKey(first) : '';
  evidenceDrawerVisible.value = true;
}

function goMissingRoute(item: MissingItem): void {
  const target = item.actionRoute.trim();
  const isProjectGap = item.code.includes('PROJECT') || item.label.includes('项目');
  if (isProjectGap && (!target || target.startsWith('/talent/development'))) {
    openProjectDialog();
    return;
  }
  if (target && target.startsWith('/')) {
    if (target === route.fullPath) {
      if (isProjectGap) openProjectDialog();
      else ElMessage.info('您已在该页面上方查看对应信息');
    } else {
      void router.push(target);
    }
    return;
  }
  if (isProjectGap) openProjectDialog();
  else ElMessage.info(item.actionHint || item.reason || '请按提示补充对应材料');
}

function changeFieldsText(fields: string[]): string {
  return fields.map((f) => fieldLabelOf(f)).join('、');
}

async function refreshAll(): Promise<void> {
  if (!await canDiscardPlan()) return;
  if (!talentStore.context && !talentStore.loaded) await talentStore.load();
  await Promise.all([loadPositions(), loadDetail(false)]);
  if (!plan.value) await loadPlanHistory(true);
  else await selectPlanById(plan.value.id);
}

async function initPage(): Promise<void> {
  stopPolling();
  selectPlanSeq += 1;
  if (!talentStore.context && !talentStore.loaded) {
    await talentStore.load();
  }
  selectedPlanId.value = null;
  plan.value = null;
  detail.value = null;
  if (!employeeId.value) {
    detailError.value = '无效的员工编号参数';
    return;
  }
  void loadPositions();
  await Promise.all([loadDetail(true), loadPlanHistory(true)]);
}

watch(
  () => route.params.employeeId,
  (next, prev) => {
    if (next !== prev) {
      stopPolling();
      void initPage();
    }
  },
);

onMounted(() => {
  void initPage();
});

onBeforeUnmount(() => {
  stopPolling();
});
</script>

<template>
  <div class="dev-detail-page" data-testid="development-detail-page">
    <div class="page-head">
      <div class="page-head-main">
        <div class="breadcrumb-row">
          <el-button link type="primary" class="back-link" @click="router.push('/talent/development')">
            返回员工发展总览
          </el-button>
          <span class="breadcrumb-sep">/</span>
          <span class="zpy-eyebrow">员工发展讨论工作台</span>
        </div>
        <div class="title-row">
          <h2 class="page-head-title zpy-display">
            {{ detail?.employee.displayName || '员工发展建议详情' }}
          </h2>
          <template v-if="detail">
            <el-tag type="info" effect="plain" class="zpy-num">{{ detail.employee.employeeNo || '—' }}</el-tag>
            <el-tag effect="plain">{{ detail.employee.orgName || '—' }}</el-tag>
            <el-tag effect="plain" type="info">
              {{ detail.employee.positionName || '—' }} · {{ detail.employee.jobLevel || '—' }}
            </el-tag>
          </template>
          <el-tag v-if="isOfflineRulePlan" type="warning" effect="dark" data-testid="offline-plan-source-tag">
            离线规则引擎生成（非大模型）
          </el-tag>
        </div>
        <p class="page-head-desc">
          仅基于已审批正式评价、已核实项目与有效发展意愿生成建议；所有 AI 内容均为草稿，需管理者修订确认后方可共享沟通。
        </p>
      </div>
      <div class="page-head-actions">
        <el-button :loading="detailLoading || planLoading" @click="refreshAll">刷新</el-button>
        <el-button v-if="plan && canExport" :loading="exportLoading" @click="onExportPlan">
          导出发展沟通纪要
        </el-button>
      </div>
    </div>

    <el-alert
      v-if="detailError"
      type="error"
      show-icon
      :closable="false"
      :title="detailError"
      class="section-alert"
      data-testid="detail-error-alert"
    >
      <template #default>
        <div class="alert-actions-row">
          <span>{{ detail ? '页面暂展示上次加载的数据，可点击重试获取最新证据。' : '员工证据包加载失败，请检查网络、数据范围或权限。' }}</span>
          <div class="alert-btn-group">
            <el-button size="small" type="danger" plain data-testid="retry-detail-btn" @click="loadDetail(true)">重试</el-button>
            <el-button size="small" @click="router.push('/talent/my-development')">前往「我的发展」</el-button>
          </div>
        </div>
      </template>
    </el-alert>

    <section v-loading="detailLoading && !detail" class="evidence-section">
      <div class="section-head-row">
        <div>
          <h3 class="section-title zpy-display">证据输入与完备度</h3>
          <p class="section-subtitle">请核对正式评价、已核实项目和本人意愿。补录项目后会自动重新检查。</p>
        </div>
        <el-tag v-if="detail" :type="evidenceLevelMeta(evidenceAssessment.level).type" effect="dark" size="large">
          {{ evidenceLevelMeta(evidenceAssessment.level).label }}
        </el-tag>
      </div>

      <div class="evidence-layout">
        <div class="evidence-cards-grid">
          <!-- 卡 1：正式评价 -->
          <div class="zpy-card evidence-card" data-testid="evidence-card-eval">
            <div class="card-header">
              <div class="card-title-wrap">
                <span class="num-badge zpy-num">01</span>
                <span class="card-title">已审批正式评价</span>
              </div>
              <el-tag size="small" type="success" effect="plain">仅展示已生效评价</el-tag>
            </div>

            <div v-if="officialEvaluations.length > 0" class="card-body-inner">
              <div v-if="evalTrajectory" class="trajectory-box">
                <span class="mini-label">近几期评价变化轨迹</span>
                <p class="trajectory-text">{{ evalTrajectory }}</p>
              </div>
              <div class="scroll-list eval-list">
                <div v-for="(ev, idx) in officialEvaluations" :key="ev.id ?? idx" class="eval-item">
                  <div class="eval-item-top">
                    <strong>{{ ev.periodLabel || '—' }}</strong>
                    <div class="eval-tags">
                      <el-tag size="small" type="primary">绩效 {{ ev.performanceRating || '—' }}</el-tag>
                      <el-tag size="small" effect="plain">潜力 {{ potentialLabel(ev.potentialLevel) }}</el-tag>
                      <el-tag v-if="ev.successorReadiness" size="small" type="info" effect="plain">
                        {{ readinessLabel(ev.successorReadiness) }}
                      </el-tag>
                    </div>
                  </div>
                  <div class="item-meta-line">
                    <span>批准时间：<span class="zpy-num">{{ formatDateTime(ev.approvedAt) }}</span></span>
                    <span v-if="ev.batchId !== null">来源批次：<span class="zpy-num">#{{ ev.batchId }}</span></span>
                    <el-button
                      v-if="ev.batchId !== null"
                      link
                      type="primary"
                      size="small"
                      @click="router.push(`/talent/inventory/${ev.batchId}/analysis`)"
                    >
                      查看批次
                    </el-button>
                  </div>
                </div>
              </div>
            </div>
            <div v-else class="card-empty-box">
              <el-empty description="缺少已审批正式评价（未读取任何未审批草稿）" :image-size="70">
                <el-button type="primary" plain size="small" data-testid="go-inventory-btn" @click="router.push('/talent/inventory')">
                  去人才盘点
                </el-button>
              </el-empty>
            </div>
          </div>

          <!-- 卡 2：项目经历 -->
          <div class="zpy-card evidence-card" data-testid="evidence-card-project">
            <div class="card-header">
              <div class="card-title-wrap">
                <span class="num-badge zpy-num">02</span>
                <span class="card-title">项目经历与关键历练</span>
              </div>
              <el-button
                v-if="canDraft"
                size="small"
                type="primary"
                plain
                class="add-project-btn"
                data-testid="add-project-btn"
                @click="openProjectDialog"
              >
                补充已核实项目经历
              </el-button>
            </div>

            <div v-if="projects.length > 0" class="card-body-inner">
              <div class="scroll-list project-list">
                <div v-for="(p, idx) in projects" :key="p.id ?? idx" class="project-item">
                  <div class="project-item-top">
                    <strong>{{ p.projectName || p.projectCode || '未命名项目' }}</strong>
                    <div class="project-tags">
                      <el-tag size="small" :type="p.verificationStatus === 'VERIFIED' ? 'success' : 'info'" effect="light">
                        {{ p.verificationStatus === 'VERIFIED' ? '已核实' : p.verificationStatus || '未标注核实' }}
                      </el-tag>
                      <el-tag size="small" type="info" effect="plain">{{ projectSourceLabel(p.sourceType) }}</el-tag>
                    </div>
                  </div>
                  <div class="project-sub">
                    <span>角色：{{ p.roleInProject || '—' }}</span>
                    <span class="zpy-num">{{ p.startDate || '—' }} ~ {{ p.endDate || '至今' }}</span>
                  </div>
                  <p class="project-outcome">{{ p.outcomeSummary || '—' }}</p>
                </div>
              </div>
            </div>
            <div v-else class="card-empty-box">
              <el-empty description="暂无项目经历记录，可补充已核实的项目或关键职责成果" :image-size="70" />
            </div>
          </div>

          <!-- 卡 3：本人意愿 -->
          <div class="zpy-card evidence-card" data-testid="evidence-card-wish">
            <div class="card-header">
              <div class="card-title-wrap">
                <span class="num-badge zpy-num">03</span>
                <span class="card-title">本人发展意愿摘要</span>
              </div>
              <div class="header-btn-wrap">
                <el-button size="small" link type="primary" class="wish-history-btn" data-testid="wish-history-btn" @click="openWishHistory">
                  历史抽屉（{{ wishesSorted.length }}）
                </el-button>
              </div>
            </div>

            <div v-if="latestWish" class="card-body-inner">
              <div class="wish-tag-line">
                <el-tag size="small" :type="wishStatusMeta(latestWish.status).type">
                  {{ wishStatusMeta(latestWish.status).label }}
                </el-tag>
                <el-tag v-if="isWishEffective(latestWish)" size="small" type="success" effect="plain">当前有效</el-tag>
                <el-tag v-else-if="latestWish.status === 'SUBMITTED'" size="small" type="warning" effect="plain">已过期</el-tag>
                <el-tag size="small" :type="wishSourceMeta(latestWish.sourceType).type" effect="light">
                  {{ wishSourceMeta(latestWish.sourceType).label }}
                </el-tag>
              </div>
              <div class="wish-summary-fields">
                <div class="kv-row">
                  <span class="k">版本 / 方向</span>
                  <span class="v">
                    V<span class="zpy-num">{{ latestWish.versionNo ?? '—' }}</span> ·
                    {{ latestWish.targetDirection || positionNameOfId(latestWish.targetPositionId) }}
                  </span>
                </div>
                <div class="kv-row">
                  <span class="k">轮岗接受度</span>
                  <span class="v">{{ rotationLabel(latestWish.rotationScope) }}</span>
                </div>
                <div class="kv-row">
                  <span class="k">方式偏好</span>
                  <span class="v">{{ preferredActionsLabels(latestWish.preferredActions) }}</span>
                </div>
                <div class="kv-row">
                  <span class="k">有效期 / 提交时间</span>
                  <span class="v zpy-num">{{ latestWish.validUntil || '—' }} / {{ formatDateTime(latestWish.createdAt) }}</span>
                </div>
                <div v-if="latestWish.careerInterestText" class="wish-note-box">
                  <span class="k">兴趣优势自述</span>
                  <p>{{ latestWish.careerInterestText }}</p>
                </div>
                <div v-if="latestWish.concernsText" class="wish-note-box">
                  <span class="k">顾虑与限制</span>
                  <p>{{ latestWish.concernsText }}</p>
                </div>
              </div>
              <p v-if="latestWish.sourceType === 'MANAGER_RECORDED'" class="wish-warning-note">
                该意愿为管理者代录，建议在访谈中先与本人核实确认。
              </p>
            </div>
            <div v-else class="card-empty-box">
              <el-empty description="员工尚未提交发展意愿，缺少本人发展方向输入" :image-size="70">
                <span class="empty-hint-text">可提醒员工登录本人账号，在「我的发展意愿」中填报</span>
              </el-empty>
            </div>
          </div>

          <!-- 卡 4：目标岗位与胜任要求 -->
          <div class="zpy-card evidence-card" data-testid="evidence-card-competency">
            <div class="card-header">
              <div class="card-title-wrap">
                <span class="num-badge zpy-num">04</span>
                <span class="card-title">目标岗位与胜任要求</span>
              </div>
              <span class="card-extra">共 {{ competencyRequirements.length }} 项标准</span>
            </div>

            <div class="card-body-inner">
              <div class="target-select-row">
                <el-select
                  v-model="targetPositionModel"
                  clearable
                  filterable
                  :loading="positionsLoading"
                  placeholder="选择目标发展岗位"
                  class="full-width target-position-select"
                  data-testid="target-position-select"
                >
                  <el-option
                    v-for="p in positions"
                    :key="p.id"
                    :label="`${p.positionName}${p.jobFamily ? `（${p.jobFamily}）` : ''}`"
                    :value="p.id"
                  />
                </el-select>
                <div v-if="selectedTargetPosition" class="selected-pos-tags">
                  <span class="zpy-num code-text">{{ selectedTargetPosition.positionCode }}</span>
                  <el-tag v-if="selectedTargetPosition.isKeyPosition" size="small" type="warning" effect="light">关键岗位</el-tag>
                  <el-tag size="small" type="info" effect="plain">{{ selectedTargetPosition.jobFamily }}</el-tag>
                </div>
              </div>

              <el-alert
                v-if="positionsError"
                type="warning"
                show-icon
                :closable="false"
                :title="positionsError"
                class="compact-alert"
              >
                <template #default>
                  <el-button size="small" @click="loadPositions">重试</el-button>
                </template>
              </el-alert>

              <p v-if="selectedTargetPositionId !== detailTargetPositionId" class="switch-pos-note">
                下方列出原目标岗位（{{ competencyTargetName }}）的已发布胜任要求；切换后的目标岗位将在生成发展建议时参与差距匹配。
              </p>
              <p v-else class="comp-caption">已发布知识包中的岗位胜任要求（当前对应：{{ competencyTargetName }}）</p>

              <div v-if="competencyRequirements.length > 0" class="scroll-list comp-list">
                <div v-for="(c, idx) in competencyRequirements" :key="c.itemCode || idx" class="comp-item">
                  <div class="comp-item-head">
                    <el-tag size="small" type="primary" effect="plain" class="zpy-num">要求 {{ idx + 1 }}</el-tag>
                    <strong>{{ c.title || c.itemCode }}</strong>
                  </div>
                  <p>{{ c.content || '—' }}</p>
                </div>
              </div>
              <el-empty
                v-else
                description="当前目标岗位还没有发布胜任标准，请联系知识库管理员。"
                :image-size="65"
              />
            </div>
          </div>
        </div>

        <!-- 右侧：证据门禁结论卡 -->
        <aside class="zpy-card gate-card" data-testid="evidence-gate-card">
          <div class="gate-head">
            <h4>证据完备度结论</h4>
          </div>
          <div class="gate-level-box" :class="`level-${evidenceAssessment.level || 'NONE'}`">
            <span class="gate-level-label">当前证据评级</span>
            <strong>{{ evidenceLevelMeta(evidenceAssessment.level).label }}</strong>
          </div>

          <div class="gate-checks">
            <h5 class="gate-sub-title">逐项核对证据</h5>
            <div v-if="evidenceAssessment.checks.length > 0" class="check-list">
              <div v-for="chk in evidenceAssessment.checks" :key="chk.key" class="check-row">
                <div class="check-label-wrap">
                  <span>{{ chk.label }}</span>
                  <span v-if="chk.soft" class="soft-flag">软条件</span>
                </div>
                <el-tag size="small" :type="chk.passed ? 'success' : 'danger'" effect="light">
                  {{ chk.passed ? '满足' : '未满足' }}
                </el-tag>
              </div>
            </div>
            <p v-else class="muted-text">暂无结构化检查明细</p>
          </div>

          <div class="gate-missing">
            <h5 class="gate-sub-title">缺失材料与补充指引</h5>
            <template v-if="evidenceAssessment.missingItems.length > 0">
              <el-alert
                type="warning"
                show-icon
                :closable="false"
                :title="`存在 ${evidenceAssessment.missingItems.length} 项证据缺口`"
                class="compact-alert"
              />
              <div class="missing-list">
                <div v-for="(item, idx) in evidenceAssessment.missingItems" :key="item.code || idx" class="missing-card">
                  <strong class="missing-title">{{ item.label }}</strong>
                  <p v-if="item.reason" class="missing-reason">原因：{{ item.reason }}</p>
                  <p v-if="item.actionHint" class="missing-hint">{{ item.actionHint }}</p>
                  <el-button
                    size="small"
                    type="warning"
                    plain
                    class="missing-go-btn"
                    :data-action-route="item.actionRoute"
                    @click="goMissingRoute(item)"
                  >
                    去补充
                  </el-button>
                </div>
              </div>
            </template>
            <div v-else class="gate-ok-box">
              <p class="gate-ok-text">核心证据已齐全，可以生成分阶段的发展建议草稿。</p>
            </div>
          </div>

          <div class="gate-boundary">
            只使用审批生效的正式评价，不读取未审批校准草稿、AI 线索或面试分数；不生成固定人才标签。
          </div>
        </aside>
      </div>
    </section>

    <!-- 计划生成与展示 -->
    <section class="plan-section zpy-card">
      <div class="plan-toolbar">
        <div class="plan-toolbar-left">
          <div class="history-select-block">
            <span class="control-label">历史计划版本</span>
            <el-select
              :model-value="selectedPlanId"
              filterable
              :loading="planListLoading"
              placeholder="选择计划版本查看"
              class="history-plan-select"
              data-testid="plan-history-select"
              @update:model-value="onPlanSelectChange"
            >
              <el-option
                v-for="s in planSummaries"
                :key="s.id"
                :label="`V${s.versionNo ?? '—'} · ${planStatusMeta(s.status).label}${s.planNo ? ' · ' + s.planNo : ''} · ${formatDateTime(s.createdAt)}`"
                :value="s.id"
              />
            </el-select>
          </div>
          <span class="gen-context">
            生成目标：<b>{{ selectedTargetPosition?.positionName || '未指定，将按现有信息匹配' }}</b> · 关联意愿：
            <b>{{ latestEffectiveWish ? `V${latestEffectiveWish.versionNo ?? '—'}` : '无有效意愿' }}</b>
          </span>
        </div>
        <div class="plan-toolbar-right">
          <el-button
            v-if="canDraft"
            type="primary"
            class="generate-plan-btn"
            data-testid="generate-plan-btn"
            :loading="createLoading || pollingActive"
            @click="onGeneratePlan"
          >
            {{ pollingActive ? 'AI 建议生成中…' : '生成 AI 发展建议草稿' }}
          </el-button>
        </div>
      </div>

      <el-alert
        v-if="planListError"
        type="error"
        show-icon
        :closable="false"
        :title="planListError"
        class="section-alert"
      >
        <template #default>
          <el-button size="small" @click="loadPlanHistory(!plan)">重试历史列表</el-button>
        </template>
      </el-alert>

      <el-alert
        v-if="pollingActive || plan?.status === 'GENERATING'"
        type="info"
        show-icon
        :closable="false"
        class="generating-alert"
        data-testid="generating-banner"
      >
        <template #title>
          <span>{{ generateStepText }}</span>
          <span class="poll-counter zpy-num">（第 {{ pollAttempt }} / {{ POLL_MAX_TIMES }} 次轮询）</span>
        </template>
        <template #default>
          <p class="process-flow-text">流程：准备证据快照 → 知识检索 → 生成建议草稿 → 规则引用校验（每 2.5 秒查询一次服务端真实状态）</p>
        </template>
      </el-alert>

      <el-alert
        v-if="pollingActive && pollError"
        type="warning"
        show-icon
        :closable="false"
        :title="`轮询状态暂时失败：${pollError}`"
        description="将在下个周期自动重试，不会中断后台任务。"
        class="section-alert"
      />

      <el-alert
        v-if="pollTimedOut"
        type="warning"
        show-icon
        :closable="false"
        title="生成超时：已轮询 50 次仍未结束，任务可能仍在后台执行"
        class="section-alert"
        data-testid="poll-timeout-alert"
      >
        <template #default>
          <div class="alert-actions-row">
            <span>可手动继续查询最新状态，或稍后从历史计划版本下拉中切换查看，系统不会假报成功。</span>
            <el-button size="small" type="warning" plain @click="resumePolling">继续查询状态</el-button>
          </div>
        </template>
      </el-alert>

      <el-alert
        v-if="planError"
        type="error"
        show-icon
        :closable="false"
        :title="planError"
        class="section-alert"
        data-testid="plan-error-alert"
      >
        <template #default>
          <div class="alert-actions-row">
            <span>若因后台任务或网络原因失败，可直接重试加载或重新发起生成。</span>
            <el-button size="small" type="danger" plain data-testid="retry-plan-btn" @click="retryPlanArea">重试加载</el-button>
          </div>
        </template>
      </el-alert>

      <div v-loading="planLoading || savingDraft || createLoading" class="plan-body" :class="{ 'is-min-h': planLoading }">
        <el-empty
          v-if="!plan && !planLoading && !planError && !pollingActive"
          description="尚未生成发展建议，可确认目标岗位与证据材料后点击「生成 AI 发展建议草稿」"
          :image-size="100"
          data-testid="plan-empty"
        />

        <template v-if="plan">
          <!-- 计划元信息条 -->
          <div class="plan-meta-bar">
            <div class="plan-meta-left">
              <strong class="plan-no">{{ plan.planNo || `计划 #${plan.id}` }}</strong>
              <span class="version-pill zpy-num">V{{ plan.versionNo ?? '—' }}</span>
              <el-tag size="small" :type="planStatusMeta(plan.status).type">{{ planStatusMeta(plan.status).label }}</el-tag>
              <el-tag size="small" :type="evidenceLevelMeta(plan.evidenceLevel).type" effect="plain">
                {{ evidenceLevelMeta(plan.evidenceLevel).label }}
              </el-tag>
              <el-tag v-if="plan.sharedWithEmployee" size="small" type="success" effect="plain">已共享给员工</el-tag>
              <el-tag v-else size="small" type="info" effect="plain">未共享给员工</el-tag>
              <span v-if="plan.confirmedAt" class="meta-muted">确认于 <span class="zpy-num">{{ formatDateTime(plan.confirmedAt) }}</span></span>
            </div>
            <div class="plan-meta-right">
              <el-button
                v-if="!showEditBar"
                size="small"
                class="revisions-btn"
                data-testid="revisions-btn"
                @click="openRevisions"
              >
                修订历史
              </el-button>
            </div>
          </div>

          <!-- 生成失败 -->
          <div v-if="plan.status === 'GENERATE_FAILED'" class="failed-box" data-testid="generate-failed-box">
            <el-alert
              type="error"
              show-icon
              :closable="false"
              title="AI 发展建议生成失败"
              :description="generateFailureText"
            />
            <el-button
              v-if="canDraft"
              type="primary"
              class="retry-generate-btn"
              :disabled="pollingActive"
              @click="onGeneratePlan"
            >
              重新生成 AI 建议草稿
            </el-button>
          </div>

          <!-- 证据不足：只展示缺失清单、访谈提纲、沟通纪要 -->
          <div v-else-if="plan.status === 'NEED_MORE_EVIDENCE'" class="need-more-box" data-testid="need-more-evidence-panel">
            <el-alert
              type="warning"
              show-icon
              :closable="false"
              title="证据不足，暂不生成具体措施建议"
              description="缺少核心发展证据时，系统不会硬编培训、轮岗或项目处方。请先按缺失清单补充材料，或先参考访谈提纲与员工进行开放式沟通并保存纪要。"
            />

            <div class="need-more-grid">
              <div class="sub-panel">
                <h4 class="sub-title">缺失证据清单（{{ planMissingItems.length }}）</h4>
                <el-empty
                  v-if="planMissingItems.length === 0"
                  description="暂未获取缺项明细，请查看上方的证据检查结果。"
                  :image-size="60"
                />
                <div v-else class="missing-list">
                  <div v-for="(item, idx) in planMissingItems" :key="item.code || idx" class="missing-card">
                    <strong class="missing-title">{{ item.label }}</strong>
                    <p v-if="item.reason" class="missing-reason">原因：{{ item.reason }}</p>
                    <p v-if="item.actionHint" class="missing-hint">{{ item.actionHint }}</p>
                    <el-button
                      v-if="item.actionRoute"
                      size="small"
                      type="warning"
                      plain
                      class="missing-go-btn"
                      @click="goMissingRoute(item)"
                    >
                      前往补充材料
                    </el-button>
                  </div>
                </div>
              </div>

              <div class="sub-panel" data-testid="discussion-guide-panel">
                <h4 class="sub-title">发展沟通访谈提纲（{{ plan.discussionGuide.length }}）</h4>
                <el-empty
                  v-if="plan.discussionGuide.length === 0"
                  description="暂无访谈提纲"
                  :image-size="60"
                />
                <ol v-else class="guide-list">
                  <li v-for="(g, idx) in plan.discussionGuide" :key="idx" class="guide-item">
                    <p class="guide-q"><span class="guide-no zpy-num">Q{{ idx + 1 }}</span>{{ g.question }}</p>
                    <p v-if="g.purpose" class="guide-p">沟通目的：{{ g.purpose }}</p>
                  </li>
                </ol>
              </div>
            </div>

            <div class="comm-editor-panel" data-testid="need-more-comm-editor">
              <h4 class="sub-title">沟通纪要保存</h4>
              <p class="sub-tip">保存后写入发展沟通流水（只追加），不会将本建议转为正式定稿结论。</p>
              <template v-if="canDraft">
                <el-input
                  v-model="commSummary"
                  type="textarea"
                  :rows="3"
                  maxlength="2000"
                  show-word-limit
                  placeholder="记录本次与员工沟通的要点、员工对补充材料的说明或下一步约定"
                  data-testid="comm-summary-input"
                />
                <div class="comm-form-row">
                  <div class="next-date-wrap">
                    <span class="row-label">下次复盘日期（可选）</span>
                    <el-date-picker
                      v-model="commNextReviewDate"
                      type="date"
                      value-format="YYYY-MM-DD"
                      placeholder="选择日期"
                      style="width: 180px"
                    />
                  </div>
                  <el-button
                    type="primary"
                    class="save-comm-btn"
                    data-testid="save-comm-btn"
                    :loading="commSaving"
                    @click="onSubmitCommunication"
                  >
                    保存沟通纪要
                  </el-button>
                </div>
                <el-alert
                  v-if="commError"
                  type="error"
                  show-icon
                  :closable="false"
                  :title="commError"
                  class="compact-alert"
                />
              </template>
              <p v-else class="muted-text">当前账号无「dev:draft」权限，仅可查看访谈提纲与沟通流水。</p>
            </div>
          </div>

          <!-- DRAFT / CONFIRMED / COMMUNICATED 等草稿与定稿视图 -->
          <div v-else class="draft-workspace" data-testid="draft-workspace">
            <el-alert
              v-if="plan.evidenceLevel === 'PARTIAL'"
              type="warning"
              show-icon
              :closable="false"
              title="部分证据不足，以下建议存在待核实假设"
              description="建议仅供讨论。单条证据强度最高为中，请在沟通时逐项核实缺失的依据。"
              class="compact-alert"
            />

            <div v-if="planMissingItems.length > 0" class="plan-missing-banner" data-testid="plan-missing-banner">
              <div class="banner-title">证据缺口待补充（{{ planMissingItems.length }} 项）</div>
              <div class="plan-missing-list">
                <div v-for="(m, idx) in planMissingItems" :key="m.code || idx" class="plan-missing-item">
                  <div class="pm-text">
                    <strong>{{ m.label }}</strong>
                    <span v-if="m.reason">{{ m.reason }}</span>
                    <span v-if="m.actionHint" class="pm-hint">{{ m.actionHint }}</span>
                  </div>
                  <el-button
                    v-if="m.actionRoute"
                    size="small"
                    link
                    type="warning"
                    class="pm-go-btn"
                    @click="goMissingRoute(m)"
                  >
                    去补充
                  </el-button>
                </div>
              </div>
            </div>

            <!-- 编辑操作栏 -->
            <div v-if="showEditBar" class="edit-action-bar" data-testid="edit-action-bar">
              <div class="edit-note-wrap">
                <el-input
                  v-model="editNote"
                  maxlength="500"
                  placeholder="本次修改说明（选填，将保留在修订历史中）"
                  class="edit-note-input"
                  data-testid="edit-note-input"
                />
                <el-tag v-if="isDirty" size="small" type="warning">有未保存修改</el-tag>
                <el-tag v-else size="small" type="info" effect="plain">已与当前草稿同步</el-tag>
              </div>
              <div class="edit-bar-buttons">
                <el-button
                  type="primary"
                  class="save-draft-btn"
                  data-testid="save-draft-btn"
                  :loading="savingDraft"
                  @click="onSaveDraft"
                >
                  保存修改
                </el-button>
                <el-button class="revisions-btn" data-testid="revisions-btn" @click="openRevisions">修订历史</el-button>
                <el-button
                  v-if="canConfirm"
                  type="success"
                  class="confirm-plan-btn"
                  data-testid="confirm-plan-btn"
                  @click="openConfirmDialog"
                >
                  确认定稿并用于沟通
                </el-button>
              </div>
            </div>

            <el-alert
              v-else-if="plan.status !== 'DRAFT'"
              type="info"
              show-icon
              :closable="false"
              :title="`当前计划为「${planStatusMeta(plan.status).label}」状态，以下为只读对照视图（左：AI 原稿，右：当前定稿/沟通稿）`"
              class="compact-alert"
            />
            <el-alert
              v-else
              type="info"
              show-icon
              :closable="false"
              title="您暂无草稿编辑权限（dev:draft），以下为只读视图"
              class="compact-alert"
            />

            <el-alert
              v-if="saveError"
              type="error"
              show-icon
              :closable="false"
              :title="saveError"
              class="section-alert"
              data-testid="save-error-alert"
            >
              <template #default>
                <div class="alert-btn-group">
                  <el-button size="small" type="danger" plain @click="onSaveDraft">重试保存</el-button>
                  <el-button size="small" @click="reloadAfterConflict">重新加载最新版</el-button>
                </div>
              </template>
            </el-alert>

            <template v-if="saveResult">
              <el-alert
                type="success"
                show-icon
                :closable="true"
                class="save-success-alert"
                data-testid="save-success-alert"
                :title="`已保存为第 ${saveResult.revision ?? '—'} 版：新增 ${saveResult.added} / 删除 ${saveResult.removed} / 修改 ${saveResult.modified} 项`"
              >
                <template #default>
                  <ul v-if="saveResult.changes.length > 0" class="diff-change-list">
                    <li v-for="(c, idx) in saveResult.changes.slice(0, 8)" :key="idx">
                      {{ changeActionLabel(c.action) }} · <span class="zpy-num">{{ c.actionKey }}</span>
                      <span v-if="c.fields.length">（字段：{{ changeFieldsText(c.fields) }}）</span>
                    </li>
                  </ul>
                </template>
              </el-alert>
              <el-alert
                v-if="saveResult.warnings.length > 0"
                type="warning"
                show-icon
                :closable="true"
                title="已保存。请核对以下内容提示。"
                class="section-alert"
                data-testid="save-warnings-alert"
              >
                <template #default>
                  <ul class="warn-list">
                    <li v-for="(w, idx) in saveResult.warnings" :key="idx">{{ w }}</li>
                  </ul>
                </template>
              </el-alert>
            </template>

            <div class="dual-editor-grid">
              <!-- 左栏 AI 原稿 -->
              <div class="draft-column">
                <div class="column-head">
                  <div>
                    <h4 class="column-title">AI 原始建议稿（只读）</h4>
                    <p class="column-sub">AI 初始生成留档，人工修改不会改变此稿</p>
                  </div>
                  <el-tag size="small" type="info" effect="plain" class="zpy-num">{{ countDraftActions(plan.aiDraft) }} 条</el-tag>
                </div>

                <div v-if="plan.aiDraft" class="stage-list">
                  <section v-for="stage in aiStages" :key="`ai-${stage.stage}`" class="stage-group">
                    <div class="stage-group-head">
                      <h5>{{ stage.stageLabel }}</h5>
                      <span class="zpy-num stage-count">{{ stage.actions.length }} 项</span>
                    </div>
                    <div v-if="stage.actions.length > 0" class="action-stack">
                      <DevActionReadonly
                        v-for="action in stage.actions"
                        :key="`ai-${action.actionKey}`"
                        :action="action"
                        @inspect-refs="openEvidenceDrawer"
                      />
                    </div>
                    <p v-else class="stage-empty">本阶段暂无建议措施（不硬凑）</p>
                  </section>
                </div>
                <el-empty v-else description="AI 原始草稿为空或未返回措施明细" :image-size="80" />
              </div>

              <!-- 右栏 管理者修改稿 -->
              <div class="draft-column editable-column" :class="{ 'is-readonly': !showEditBar }">
                <div class="column-head">
                  <div>
                    <h4 class="column-title">{{ showEditBar ? '管理者修改稿（可编辑）' : '当前修改稿 / 定稿稿（只读）' }}</h4>
                    <p class="column-sub">保存只更新当前稿，AI 原始建议稿保持不变</p>
                  </div>
                  <div class="column-head-actions">
                    <el-tag size="small" type="primary" effect="plain" class="zpy-num">
                      {{ countDraftActions(editableDraft) }} 条
                    </el-tag>
                    <el-button
                      v-if="showEditBar"
                      size="small"
                      type="primary"
                      plain
                      class="add-action-btn"
                      data-testid="add-action-btn"
                      @click="openAddDialog('SHORT_TERM')"
                    >
                      添加措施
                    </el-button>
                  </div>
                </div>

                <div v-if="showEditBar" class="stage-list">
                  <section v-for="stage in editableDraft.stages" :key="`edit-${stage.stage}`" class="stage-group">
                    <div class="stage-group-head">
                      <h5>{{ stage.stageLabel }}</h5>
                      <div class="stage-head-right">
                        <span class="zpy-num stage-count">{{ stage.actions.length }} 项</span>
                        <el-button
                          link
                          type="primary"
                          size="small"
                          class="stage-add-btn"
                          @click="openAddDialog(stage.stage)"
                        >
                          + 本阶段添加
                        </el-button>
                      </div>
                    </div>
                    <div v-if="stage.actions.length > 0" class="action-stack">
                      <ActionCardEditor
                        v-for="(action, idx) in stage.actions"
                        :key="action.actionKey"
                        :action="action"
                        :index="idx"
                        :can-move-up="idx > 0"
                        :can-move-down="idx < stage.actions.length - 1"
                        :available-refs="availableRefs"
                        @patch="patchAction(stage.stage, action.actionKey, $event)"
                        @remove="removeAction(stage.stage, action.actionKey)"
                        @move-up="moveAction(stage.stage, action.actionKey, -1)"
                        @move-down="moveAction(stage.stage, action.actionKey, 1)"
                        @inspect-refs="openEvidenceDrawer"
                      />
                    </div>
                    <p v-else class="stage-empty">本阶段暂无措施，可点击右上角「本阶段添加」补充</p>
                  </section>
                </div>

                <div v-else class="stage-list">
                  <section v-for="stage in readonlyCurrentStages" :key="`ro-${stage.stage}`" class="stage-group">
                    <div class="stage-group-head">
                      <h5>{{ stage.stageLabel }}</h5>
                      <span class="zpy-num stage-count">{{ stage.actions.length }} 项</span>
                    </div>
                    <div v-if="stage.actions.length > 0" class="action-stack">
                      <DevActionReadonly
                        v-for="action in stage.actions"
                        :key="action.actionKey"
                        :action="action"
                        @inspect-refs="openEvidenceDrawer"
                      />
                    </div>
                    <p v-else class="stage-empty">本阶段暂无建议措施</p>
                  </section>
                </div>
              </div>
            </div>
          </div>

          <!-- 底部 Tab：沟通流水 + 导出 + 冻结快照 -->
          <div v-if="plan.status !== 'GENERATING'" class="bottom-tabs-block" data-testid="bottom-comm-tabs">
            <el-tabs v-model="bottomActiveTab" class="bottom-tabs">
              <el-tab-pane label="面谈沟通与员工反馈" name="communications">
                <div class="comm-tab-header">
                  <span class="comm-count-text">
                    沟通流水共 <span class="zpy-num">{{ plan.communications.length }}</span> 条
                    <span v-if="plan.managerSummary" class="latest-summary">
                      · 最新纪要摘要：{{ plan.managerSummary }}
                    </span>
                  </span>
                  <el-button
                    v-if="canExport"
                    type="primary"
                    plain
                    size="small"
                    class="export-plan-btn"
                    data-testid="export-plan-btn"
                    :loading="exportLoading"
                    @click="onExportPlan"
                  >
                    导出发展沟通纪要
                  </el-button>
                </div>

                <el-alert
                  v-if="exportError"
                  type="error"
                  show-icon
                  :closable="false"
                  :title="exportError"
                  class="section-alert"
                />

                <section v-if="progress.length" class="action-progress" data-testid="action-progress">
                  <h5 class="sub-title">措施复盘 · 按下次日期排序</h5>
                  <div v-for="item in progress" :key="item.key" class="progress-item">
                    <b>{{ item.title }}</b>
                    <el-tag :type="item.overdue ? 'danger' : item.status === 'DONE' ? 'success' : 'info'">
                      {{ item.statusText }}{{ item.overdue ? ' · 已逾期' : '' }}
                    </el-tag>
                    <span>责任人 {{ item.owner }}</span>
                    <span v-if="item.deadline">复盘日 {{ item.deadline }}</span>
                    <p v-if="item.result">{{ item.result }}</p>
                  </div>
                </section>
                <el-timeline v-if="sortedCommunications.length > 0" class="comm-timeline">
                  <el-timeline-item
                    v-for="(comm, idx) in sortedCommunications"
                    :key="comm.id ?? idx"
                    :timestamp="formatDateTime(comm.createdAt)"
                    placement="top"
                  >
                    <div class="comm-card">
                      <div class="comm-card-head">
                        <el-tag size="small" :type="feedbackSourceMeta(comm.feedbackSource).type" effect="light">
                          {{ feedbackSourceMeta(comm.feedbackSource).label }}
                        </el-tag>
                        <span v-if="comm.authorUserId !== null" class="author-text">填写人 uid：<span class="zpy-num">{{ comm.authorUserId }}</span></span>
                      </div>
                      <p v-if="comm.actionKey" class="comm-line">关联措施 {{ progress.find(i => i.key === comm.actionKey)?.title || '历史措施' }}</p>
                      <p v-if="comm.reviewResult" class="comm-line">复查结果 {{ comm.reviewResult }}</p>
                      <p v-if="comm.managerSummary" class="comm-line"><b>沟通纪要：</b>{{ comm.managerSummary }}</p>
                      <p v-if="comm.employeeFeedback" class="comm-line feedback"><b>员工反馈：</b>{{ comm.employeeFeedback }}</p>
                      <p v-if="comm.nextReviewDate" class="comm-next-line">
                        下次复盘日期：<span class="zpy-num">{{ comm.nextReviewDate }}</span>
                      </p>
                    </div>
                  </el-timeline-item>
                </el-timeline>
                <el-empty v-else description="暂无沟通纪要或员工反馈记录" :image-size="75" />

                <div v-if="canDraft && plan.status !== 'NEED_MORE_EVIDENCE'" class="manager-comm-form">
                  <h5 class="sub-title">填写管理者沟通纪要</h5>
                  <div v-if="progress.length" class="follow-fields">
                    <el-select v-model="followKey" placeholder="整份计划沟通（可选具体措施）" clearable data-testid="follow-key">
                      <el-option v-for="item in progress" :key="item.key" :value="item.key" :label="item.title" />
                    </el-select>
                    <template v-if="followKey">
                      <el-radio-group v-model="followOwner" aria-label="责任人">
                        <el-radio-button value="EMPLOYEE">员工负责</el-radio-button>
                        <el-radio-button value="MANAGER">经理负责</el-radio-button>
                      </el-radio-group>
                      <el-radio-group v-model="followStatus" aria-label="进展">
                        <el-radio-button value="IN_PROGRESS">进行中</el-radio-button>
                        <el-radio-button value="BLOCKED">受阻</el-radio-button>
                        <el-radio-button value="DONE">已完成</el-radio-button>
                      </el-radio-group>
                      <el-input v-model="followResult" maxlength="1000" type="textarea" :rows="2"
                        placeholder="复查成果、方法和结论（完成时必填）。重新打开请在下方纪要说明理由。" />
                    </template>
                  </div>
                  <el-input
                    v-model="commSummary"
                    type="textarea"
                    :rows="3"
                    maxlength="2000"
                    show-word-limit
                    placeholder="记录面谈要点、双方达成的共识与下一步行动（保存后追加新流水，不改写历史记录）"
                    data-testid="comm-summary-input"
                  />
                  <div class="comm-form-row">
                    <div v-if="!followKey || followStatus !== 'DONE'" class="next-date-wrap">
                      <span class="row-label">下次复盘日期</span>
                      <el-date-picker
                        v-model="commNextReviewDate"
                        type="date"
                        value-format="YYYY-MM-DD"
                        placeholder="选择日期"
                        style="width: 180px"
                      />
                    </div>
                    <el-button
                      type="primary"
                      class="save-comm-btn"
                      data-testid="save-comm-btn"
                      :loading="commSaving"
                      @click="onSubmitCommunication"
                    >
                      保存沟通纪要
                    </el-button>
                  </div>
                  <el-alert
                    v-if="commError"
                    type="error"
                    show-icon
                    :closable="false"
                    :title="commError"
                    class="compact-alert"
                  />
                </div>
                <p v-else-if="plan.status !== 'NEED_MORE_EVIDENCE'" class="muted-text">
                  员工本人线上提交的反馈会以「员工本人线上反馈」标签展示；管理者纪要维护需「dev:draft」权限。
                </p>
              </el-tab-pane>

              <el-tab-pane label="生成依据与检查结果" name="snapshot">
                <div class="snapshot-facts">
                  <div class="snapshot-fact">
                    <span class="k">目标岗位</span>
                    <span class="v">{{ plan.targetPositionName || selectedTargetPosition?.positionName || '—' }}</span>
                  </div>
                  <div class="snapshot-fact">
                    <span class="k">锁定知识包 ID</span>
                    <span class="v zpy-num">{{ plan.kbPackageId ?? '—' }}</span>
                  </div>
                  <div class="snapshot-fact">
                    <span class="k">关联意愿 ID</span>
                    <span class="v zpy-num">{{ plan.wishId ?? '—' }}</span>
                  </div>
                  <div class="snapshot-fact">
                    <span class="k">AI 模型标识</span>
                    <span class="v zpy-num">{{ modelLabel }}</span>
                  </div>
                </div>

                <div v-if="plan.guardReport" class="guard-box soft-panel">
                  <h5 class="sub-title">AI 引用和不当标签检查（仅管理者可见）</h5>
                  <div class="guard-metrics">
                    <span>总检查条目：<b class="zpy-num">{{ guardMetricText('totalItems') }}</b></span>
                    <span>剔除违规条目：<b class="zpy-num">{{ guardMetricText('droppedItems') }}</b></span>
                    <span>重试次数：<b class="zpy-num">{{ guardMetricText('retryCount') }}</b></span>
                  </div>
                  <ul v-if="guardWarnings.length > 0" class="warn-list">
                    <li v-for="(w, idx) in guardWarnings" :key="idx">{{ w }}</li>
                  </ul>
                </div>

                <div class="boundary-note soft-panel">
                  本发展建议为 AI 辅助生成并经管理者修订确认的沟通参考，不构成对员工能力的固定标签，也不会自动触发岗位、职级或薪酬变更；系统不会自动作出人事决定。
                </div>

                <el-collapse class="snapshot-collapse">
                  <el-collapse-item title="查看生成时的证据原文（技术明细）" name="raw-snapshot">
                    <pre class="json-pre">{{ prettySnapshot }}</pre>
                  </el-collapse-item>
                </el-collapse>
              </el-tab-pane>
            </el-tabs>
          </div>
        </template>
      </div>
    </section>

    <!-- 补充已核实项目经历弹窗 -->
    <el-dialog
      v-model="projectDialogVisible"
      title="补充已核实项目经历"
      width="min(680px, 94vw)"
      :close-on-click-modal="false"
      class="project-dialog"
    >
      <p class="dialog-desc">
        保存后将写入员工项目主档并标记为「已核实」、来源为「管理者补录」，系统将重新检查证据。请勿编造未经核实的数据。
      </p>
      <el-form label-position="top" @submit.prevent>
        <div class="form-2col">
          <el-form-item label="项目编码（必填）">
            <el-input v-model="projectForm.projectCode" maxlength="64" placeholder="如：PRJ-2026-XXX" data-testid="project-code-input" />
          </el-form-item>
          <el-form-item label="项目名称（必填）">
            <el-input v-model="projectForm.projectName" maxlength="120" placeholder="项目名称" data-testid="project-name-input" />
          </el-form-item>
        </div>
        <div class="form-2col">
          <el-form-item label="项目类型（可选）">
            <el-input v-model="projectForm.projectType" maxlength="32" placeholder="如：IPO 项目 / 职责与关键成果说明" />
          </el-form-item>
          <el-form-item label="担任角色（必填）">
            <el-input v-model="projectForm.roleInProject" maxlength="80" placeholder="如：财务核查小组负责人" data-testid="project-role-input" />
          </el-form-item>
        </div>
        <div class="form-2col">
          <el-form-item label="开始日期">
            <el-date-picker v-model="projectForm.startDate" type="date" value-format="YYYY-MM-DD" class="full-width" />
          </el-form-item>
          <el-form-item label="结束日期（进行中可留空）">
            <el-date-picker v-model="projectForm.endDate" type="date" value-format="YYYY-MM-DD" class="full-width" />
          </el-form-item>
        </div>
        <el-form-item label="成果摘要（必填）">
          <el-input
            v-model="projectForm.outcomeSummary"
            type="textarea"
            :rows="4"
            placeholder="描述已核实的业务背景、个人关键行动与可验证成果"
            data-testid="project-outcome-input"
          />
        </el-form-item>
        <el-form-item label="技能标签（可选，逗号分隔）">
          <el-input v-model="projectForm.skillTagsText" placeholder="如：财务建模, 尽职调查, 跨部门协作" />
        </el-form-item>
      </el-form>
      <el-alert v-if="projectFormError" type="error" show-icon :closable="false" :title="projectFormError" class="compact-alert" />
      <template #footer>
        <el-button @click="projectDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="projectSaving" data-testid="submit-project-btn" @click="submitProject">
          保存为已核实经历
        </el-button>
      </template>
    </el-dialog>

    <!-- 意愿历史抽屉 -->
    <el-drawer v-model="wishDrawerVisible" title="员工发展意愿历史版本" size="min(620px, 100vw)" data-testid="wish-history-drawer">
      <p class="drawer-desc">意愿版本只插新行、不删历史；撤回操作也会生成一条「已撤回」版本记录。</p>
      <el-alert
        v-if="wishDrawerError"
        type="warning"
        show-icon
        :closable="false"
        :title="wishDrawerError"
        class="section-alert"
      >
        <template #default>
          <el-button size="small" @click="openWishHistory">重试拉取完整列表</el-button>
        </template>
      </el-alert>
      <div v-loading="wishDrawerLoading">
        <el-empty v-if="wishHistoryItems.length === 0" description="该员工暂无意愿版本记录" :image-size="80" />
        <div v-else class="wish-history-list">
          <div v-for="w in wishHistoryItems" :key="`${w.id}-${w.versionNo}`" class="wish-history-card">
            <div class="wh-head">
              <div class="wh-tags">
                <span class="version-pill zpy-num">V{{ w.versionNo ?? '—' }}</span>
                <el-tag size="small" :type="wishStatusMeta(w.status).type">{{ wishStatusMeta(w.status).label }}</el-tag>
                <el-tag size="small" :type="wishSourceMeta(w.sourceType).type" effect="plain">
                  {{ wishSourceMeta(w.sourceType).label }}
                </el-tag>
              </div>
              <span class="zpy-num wh-time">{{ formatDateTime(w.createdAt) }}</span>
            </div>
            <div class="wh-grid">
              <span>目标岗位：{{ positionNameOfId(w.targetPositionId) }}</span>
              <span>意向方向：{{ w.targetDirection || '—' }}</span>
              <span>轮岗范围：{{ rotationLabel(w.rotationScope) }}</span>
              <span>有效期至：<span class="zpy-num">{{ formatDate(w.validUntil) }}</span></span>
              <span class="wide">方式偏好：{{ preferredActionsLabels(w.preferredActions) }}</span>
              <span v-if="w.careerInterestText" class="wide">兴趣优势：{{ w.careerInterestText }}</span>
              <span v-if="w.concernsText" class="wide">顾虑限制：{{ w.concernsText }}</span>
            </div>
          </div>
        </div>
      </div>
    </el-drawer>

    <!-- 证据引用抽屉 -->
    <el-drawer
      v-model="evidenceDrawerVisible"
      title="建议依据与证据原文"
      size="min(600px, 100vw)"
      data-testid="evidence-drawer"
      class="evidence-drawer"
    >
      <template v-if="evidenceDrawerAction">
        <div class="ev-action-summary soft-panel">
          <div class="ev-action-head">
            <el-tag size="small" :type="actionTypeTag(evidenceDrawerAction.actionType)">
              {{ actionTypeLabel(evidenceDrawerAction.actionType) }}
            </el-tag>
            <strong>{{ evidenceDrawerAction.title || '—' }}</strong>
          </div>
          <p v-if="evidenceDrawerAction.rationale" class="ev-rationale">建议理由：{{ evidenceDrawerAction.rationale }}</p>
        </div>

        <div v-if="evidenceDrawerRefs.length > 0" class="ev-switcher">
          <button
            v-for="r in evidenceDrawerRefs"
            :key="refKey(r)"
            type="button"
            class="ev-switch-pill"
            :class="{ 'is-active': activeEvidenceRef && refKey(activeEvidenceRef) === refKey(r) }"
            @click="activeEvidenceKey = refKey(r)"
          >
            {{ r.label || r.id }}
          </button>
        </div>

        <template v-if="activeEvidenceRef && activeEvidenceResolved">
          <div class="ev-detail-card" data-testid="evidence-detail-card">
            <div class="ev-detail-head">
              <el-tag size="small" effect="light">{{ evidenceTypeLabel(activeEvidenceRef.type) }}</el-tag>
              <el-tag size="small" :type="activeEvidenceResolved.status.type">
                {{ activeEvidenceResolved.status.label }}
              </el-tag>
              <el-tag
                v-if="activeEvidenceResolved.inWhitelist !== null"
                size="small"
                :type="activeEvidenceResolved.inWhitelist ? 'success' : 'danger'"
                effect="plain"
              >
                {{ activeEvidenceResolved.inWhitelist ? '来源已核对' : '来源待核对' }}
              </el-tag>
            </div>

            <div class="ev-ref-meta">
              <p><span class="k">引用名称</span><b>{{ activeEvidenceRef.label || '—' }}</b></p>
              <p><span class="k">引用编号</span><b class="zpy-num">{{ activeEvidenceRef.id }}</b></p>
            </div>

            <template v-if="activeEvidenceResolved.record">
              <div class="ev-field-list">
                <div v-for="row in activeEvidenceResolved.rows" :key="row.label" class="ev-field-item">
                  <span class="ev-k">{{ row.label }}</span>
                  <span class="ev-v">{{ row.value }}</span>
                </div>
              </div>
              <el-collapse class="ev-json-collapse">
                <el-collapse-item title="查看完整记录（技术明细）" name="raw">
                  <pre class="json-pre">{{ prettyJson(activeEvidenceResolved.record) }}</pre>
                </el-collapse-item>
              </el-collapse>
            </template>

            <el-alert
              v-else
              type="info"
              show-icon
              :closable="false"
              title="未在冻结证据快照索引中匹配到该编号对应的记录原文"
              description="请在工作稿中移除该引用，并从本次冻结证据中重新选择。保存草稿后再确认。"
              class="compact-alert"
            />
          </div>
        </template>
      </template>
      <el-empty v-else description="该建议未附带 evidenceRefs 证据引用" :image-size="80" />
    </el-drawer>

    <!-- 修订历史抽屉 -->
    <el-drawer
      v-model="revisionDrawerVisible"
      title="修订历史与版本恢复"
      size="min(660px, 100vw)"
      data-testid="revisions-drawer"
      class="revisions-drawer"
    >
      <div class="drawer-head-row">
        <p class="drawer-desc">修订记录只追加不覆盖；恢复操作会把历史快照复制为一个新的修订版本。</p>
        <el-button size="small" :loading="revisionLoading" @click="loadRevisions">刷新</el-button>
      </div>
      <el-alert
        v-if="revisionError"
        type="error"
        show-icon
        :closable="false"
        :title="revisionError"
        class="section-alert"
        data-testid="revision-error-alert"
      >
        <template #default>
          <el-button size="small" type="danger" plain @click="loadRevisions">重试</el-button>
        </template>
      </el-alert>

      <div v-loading="revisionLoading" class="revision-list">
        <el-empty
          v-if="!revisionLoading && revisionItems.length === 0 && !revisionError"
          description="暂无修订历史记录"
          :image-size="80"
        />
        <article v-for="(item, idx) in revisionItems" :key="item.revision ?? idx" class="revision-item">
          <div class="rev-item-head">
            <div class="rev-tags">
              <span class="revision-badge zpy-num">#{{ item.revision ?? '—' }}</span>
              <el-tag size="small" :type="item.editorId === null ? 'primary' : 'warning'" effect="light">
                {{ item.editorId === null ? 'AI 初始稿' : `人工修订 · uid ${item.editorId}` }}
              </el-tag>
            </div>
            <span class="zpy-num rev-time">{{ formatDateTime(item.createdAt) }}</span>
          </div>
          <p class="rev-note">修改说明：{{ item.editNote || '—' }}</p>
          <p class="rev-diff">{{ diffText(item.diffSummary) }}</p>
          <div class="rev-item-foot">
            <span v-if="plan && plan.status !== 'DRAFT'" class="muted-text">当前计划非草稿状态，不可直接恢复</span>
            <span v-else-if="!canDraft" class="muted-text">需 dev:draft 权限</span>
            <span v-else class="muted-text">恢复后仍保留全部历史版本</span>
            <el-button
              v-if="plan && plan.status === 'DRAFT' && canDraft"
              size="small"
              type="primary"
              plain
              class="restore-revision-btn"
              :loading="restoringRevision === item.revision"
              @click="restoreRevision(item)"
            >
              恢复此版本
            </el-button>
          </div>
        </article>
      </div>
    </el-drawer>

    <!-- 确认定稿弹窗 -->
    <el-dialog
      v-model="confirmDialogVisible"
      title="确认定稿并用于沟通"
      width="min(580px, 94vw)"
      :close-on-click-modal="false"
      data-testid="confirm-plan-dialog"
    >
      <p class="dialog-desc">
        确认后计划状态将变为「已确认定稿（CONFIRMED）」。定稿不会自动变更员工岗位、职级或薪酬；只有勾选共享时员工本人才能在「我的发展」查看并反馈。
      </p>
      <el-alert
        v-if="isDirty && isPlanEditable"
        type="warning"
        show-icon
        :closable="false"
        title="当前存在未保存的本地修改"
        description="确认后，系统会先保存当前修改，再核对版本并定稿。"
        class="section-alert"
      />
      <el-form label-position="top" @submit.prevent>
        <el-form-item>
          <el-checkbox v-model="confirmForm.shareWithEmployee" data-testid="confirm-share-checkbox" class="share-checkbox">
            共享给员工本人查看与反馈（默认勾选）
          </el-checkbox>
          <p v-if="confirmForm.shareWithEmployee">员工可见措施正文、依据类别和沟通纪要。请在确认前移除正文中的内部评价、分数与私人信息。</p>
          <p v-else>员工暂时无法查看这份建议。</p>
        </el-form-item>
        <el-form-item label="修改 / 定稿说明（选填）">
          <el-input v-model="confirmForm.editNote" maxlength="500" placeholder="说明本次定稿的主要调整或沟通重点" />
        </el-form-item>
        <el-form-item label="讨论纪要摘要（可选；无措施条目时需填写）">
          <el-input v-model="confirmForm.managerSummary" type="textarea" :rows="3" maxlength="2000" />
        </el-form-item>
      </el-form>
      <el-alert v-if="confirmError" type="error" show-icon :closable="false" :title="confirmError" class="compact-alert" />
      <template #footer>
        <el-button @click="confirmDialogVisible = false">取消</el-button>
        <el-button type="primary" class="do-confirm-btn" data-testid="do-confirm-btn" :loading="confirmLoading" @click="onConfirmPlan">
          确认定稿
        </el-button>
      </template>
    </el-dialog>

    <AddActionDialog
      v-model="addActionDialogVisible"
      :default-stage="addActionDefaultStage"
      :evidence-level="plan?.evidenceLevel === 'SUFFICIENT' ? 'HIGH' : 'MEDIUM'"
      @confirm="onAddActionConfirm"
    />
  </div>
</template>

<style scoped>
.section-alert {
  margin-bottom: 14px;
}

.compact-alert {
  margin: 10px 0;
}

.muted-text {
  margin: 6px 0;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.breadcrumb-row {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 6px;
}

.breadcrumb-sep {
  color: var(--zpy-ink-3);
}

.title-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}

.alert-actions-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-top: 4px;
}

.alert-btn-group {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.alert-btn-group .el-button + .el-button {
  margin-left: 0;
}

.section-title {
  margin: 0;
  font-size: 19px;
  color: var(--zpy-ink);
}

.section-subtitle {
  margin: 4px 0 0;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.evidence-section {
  margin-bottom: 24px;
  min-height: 180px;
}

.section-head-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 14px;
}

.evidence-layout {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 320px;
  gap: 16px;
  align-items: start;
}

.evidence-cards-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 14px;
}

.evidence-card {
  display: flex;
  flex-direction: column;
  padding: 18px 20px;
  min-height: 320px;
}

.evidence-card .card-header {
  margin-bottom: 12px;
}

.card-title-wrap {
  display: flex;
  align-items: center;
  gap: 8px;
}

.num-badge {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 26px;
  height: 24px;
  font-size: 12px;
  color: var(--zpy-accent);
  background: var(--zpy-accent-soft);
  border-radius: var(--zpy-radius-sm);
}

.card-body-inner {
  flex: 1;
  min-width: 0;
}

.card-empty-box {
  display: flex;
  align-items: center;
  justify-content: center;
  flex: 1;
}

.empty-hint-text {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.scroll-list {
  max-height: 290px;
  overflow-y: auto;
  padding-right: 2px;
}

.trajectory-box {
  padding: 10px 12px;
  margin-bottom: 10px;
  background: var(--zpy-surface-2);
  border-left: 3px solid var(--zpy-accent);
  border-radius: var(--zpy-radius-sm);
}

.mini-label {
  display: block;
  font-size: 11px;
  color: var(--zpy-ink-3);
  margin-bottom: 4px;
}

.trajectory-text {
  margin: 0;
  font-size: 13px;
  font-weight: 500;
  color: var(--zpy-ink);
}

.eval-list,
.project-list,
.comp-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.eval-item,
.project-item,
.comp-item {
  padding: 10px 12px;
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius-sm);
  background: var(--zpy-surface-2);
}

.eval-item-top,
.project-item-top {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}

.eval-tags,
.project-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}

.item-meta-line {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  margin-top: 6px;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.project-sub {
  display: flex;
  flex-wrap: wrap;
  justify-content: space-between;
  gap: 6px;
  margin-top: 4px;
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.project-outcome {
  margin: 6px 0 0;
  font-size: 12px;
  line-height: 1.6;
  color: var(--zpy-ink-2);
  display: -webkit-box;
  -webkit-line-clamp: 3;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.wish-tag-line {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  margin-bottom: 10px;
}

.source-code {
  font-size: 11px;
  color: var(--zpy-ink-3);
}

.wish-summary-fields {
  display: flex;
  flex-direction: column;
  gap: 7px;
}

.kv-row {
  display: flex;
  align-items: baseline;
  gap: 10px;
  font-size: 13px;
}

.kv-row .k {
  flex: none;
  width: 96px;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.kv-row .v {
  color: var(--zpy-ink);
  word-break: break-word;
}

.wish-note-box {
  margin-top: 4px;
  padding: 8px 10px;
  background: var(--zpy-surface-2);
  border-radius: var(--zpy-radius-sm);
}

.wish-note-box .k {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.wish-note-box p {
  margin: 3px 0 0;
  font-size: 12px;
  line-height: 1.6;
  color: var(--zpy-ink-2);
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.wish-warning-note {
  margin: 10px 0 0;
  font-size: 12px;
  color: var(--zpy-warning);
}

.full-width {
  width: 100%;
}

.target-select-row {
  margin-bottom: 10px;
}

.selected-pos-tags {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  margin-top: 8px;
}

.code-text {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.switch-pos-note {
  margin: 6px 0 10px;
  padding: 6px 8px;
  font-size: 12px;
  line-height: 1.55;
  color: var(--zpy-warning);
  background: var(--zpy-warning-soft);
  border-radius: var(--zpy-radius-sm);
}

.comp-caption {
  margin: 6px 0 10px;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.comp-item-head {
  display: flex;
  align-items: center;
  gap: 8px;
}

.comp-item-head strong {
  font-size: 13px;
  color: var(--zpy-ink);
}

.comp-item p {
  margin: 6px 0 0;
  font-size: 12px;
  line-height: 1.6;
  color: var(--zpy-ink-2);
  display: -webkit-box;
  -webkit-line-clamp: 3;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.gate-card {
  padding: 20px;
  position: sticky;
  top: 0;
}

.gate-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  margin-bottom: 14px;
}

.gate-head h4 {
  margin: 0;
  font-size: 16px;
  color: var(--zpy-ink);
}

.gate-level-box {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 14px 16px;
  border-radius: var(--zpy-radius);
  background: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  margin-bottom: 14px;
}

.gate-level-box.level-SUFFICIENT {
  background: var(--zpy-success-soft);
  border-color: rgba(46, 125, 91, 0.25);
  color: var(--zpy-success);
}

.gate-level-box.level-PARTIAL {
  background: var(--zpy-warning-soft);
  border-color: rgba(181, 118, 27, 0.28);
  color: var(--zpy-warning);
}

.gate-level-box.level-INSUFFICIENT {
  background: var(--zpy-danger-soft);
  border-color: rgba(180, 60, 54, 0.25);
  color: var(--zpy-danger);
}

.gate-level-label {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.gate-level-box strong {
  font-size: 20px;
  color: inherit;
}

.gate-code {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.gate-sub-title {
  margin: 0 0 8px;
  font-size: 13px;
  color: var(--zpy-ink);
}

.check-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.check-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 13px;
  color: var(--zpy-ink-2);
}

.check-label-wrap {
  display: flex;
  align-items: center;
  gap: 6px;
}

.soft-flag {
  font-size: 11px;
  color: var(--zpy-ink-3);
}

.gate-missing {
  margin-top: 16px;
}

.missing-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.missing-card {
  padding: 10px 12px;
  background: var(--zpy-warning-soft);
  border: 1px solid rgba(181, 118, 27, 0.2);
  border-radius: var(--zpy-radius-sm);
}

.missing-title {
  display: block;
  font-size: 13px;
  color: var(--zpy-ink);
}

.missing-reason,
.missing-hint {
  margin: 4px 0;
  font-size: 12px;
  line-height: 1.55;
  color: var(--zpy-ink-2);
}

.missing-hint {
  color: var(--zpy-ink-3);
}

.gate-ok-text {
  margin: 0;
  padding: 10px 12px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--zpy-success);
  background: var(--zpy-success-soft);
  border-radius: var(--zpy-radius-sm);
}

.gate-boundary {
  margin-top: 16px;
  padding-top: 12px;
  font-size: 11px;
  line-height: 1.65;
  color: var(--zpy-ink-3);
  border-top: 1px dashed var(--zpy-line-strong);
}

.plan-section {
  padding: 22px 24px;
  margin-bottom: 24px;
}

.plan-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
  margin-bottom: 18px;
}

.plan-toolbar-left,
.plan-toolbar-right {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 14px;
}

.history-select-block {
  display: flex;
  align-items: center;
  gap: 8px;
}

.control-label {
  font-size: 13px;
  color: var(--zpy-ink-2);
  flex: none;
}

.history-plan-select {
  width: 330px;
  max-width: 100%;
}
.plan-toolbar-left, .history-select-block { min-width: 0; max-width: 100%; }
@media (max-width: 680px) {
  .history-select-block { flex-wrap: wrap; width: 100%; }
  .history-plan-select { width: 100%; }
}

.gen-context {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.gen-context b {
  font-weight: 500;
  color: var(--zpy-ink-2);
}

.poll-counter {
  margin-left: 8px;
  font-size: 12px;
}

.generating-alert {
  margin-bottom: 14px;
}

.process-flow-text {
  margin: 4px 0 0;
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.plan-body.is-min-h {
  min-height: 240px;
}

.plan-meta-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 12px 14px;
  margin-bottom: 16px;
  background: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.plan-meta-left,
.plan-meta-right {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.plan-no {
  font-size: 14px;
  color: var(--zpy-ink);
}

.version-pill {
  padding: 1px 8px;
  font-size: 12px;
  color: var(--zpy-accent);
  background: var(--zpy-accent-soft);
  border-radius: 999px;
}

.meta-muted {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.failed-box {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 12px;
}

.failed-box .el-alert {
  width: 100%;
}

.need-more-box {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.need-more-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 16px;
}

.sub-panel {
  padding: 16px 18px;
  background: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.sub-title {
  margin: 0 0 10px;
  font-size: 14px;
  color: var(--zpy-ink);
}

.sub-tip {
  margin: 0 0 10px;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.guide-list {
  margin: 0;
  padding: 0;
  list-style: none;
  display: flex;
  flex-direction: column;
  gap: 10px;
  counter-reset: none;
}

.guide-item {
  padding: 10px 12px;
  background: var(--zpy-surface);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius-sm);
}

.guide-q {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  margin: 0;
  font-size: 13px;
  font-weight: 500;
  line-height: 1.6;
  color: var(--zpy-ink);
}

.guide-no {
  flex: none;
  font-size: 12px;
  color: var(--zpy-accent);
}

.guide-p {
  margin: 6px 0 0 28px;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.comm-editor-panel {
  padding: 16px 18px;
  background: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.comm-form-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-top: 12px;
}

.next-date-wrap {
  display: flex;
  align-items: center;
  gap: 8px;
}

.row-label {
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.plan-missing-banner {
  padding: 12px 16px;
  margin-bottom: 14px;
  background: var(--zpy-warning-soft);
  border: 1px solid rgba(181, 118, 27, 0.25);
  border-radius: var(--zpy-radius);
}

.banner-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--zpy-warning);
  margin-bottom: 8px;
}

.plan-missing-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.plan-missing-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  font-size: 12px;
}

.pm-text {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  color: var(--zpy-ink-2);
}

.pm-text strong {
  color: var(--zpy-ink);
}

.pm-hint {
  color: var(--zpy-ink-3);
}

.edit-action-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 12px 14px;
  margin-bottom: 14px;
  background: var(--zpy-accent-soft);
  border: 1px solid var(--zpy-accent-line);
  border-radius: var(--zpy-radius);
}

.edit-note-wrap {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  flex: 1;
  min-width: 240px;
}

.edit-note-input {
  max-width: 380px;
  flex: 1;
  min-width: 200px;
}

.edit-bar-buttons {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.edit-bar-buttons .el-button + .el-button {
  margin-left: 0;
}

.save-success-alert {
  margin-bottom: 10px;
}

.diff-change-list,
.warn-list {
  margin: 6px 0 0;
  padding-left: 18px;
  font-size: 12px;
  line-height: 1.7;
}

.dual-editor-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 18px;
  align-items: start;
}

.draft-column {
  min-width: 0;
}

.draft-column.editable-column {
  padding: 14px;
  background: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.column-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 14px;
}

.column-title {
  margin: 0;
  font-size: 16px;
  color: var(--zpy-ink);
}

.column-sub {
  margin: 3px 0 0;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.column-head-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.stage-list {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.stage-group {
  padding: 12px;
  border: 1px dashed var(--zpy-line-strong);
  border-radius: var(--zpy-radius);
}

.draft-column:not(.editable-column) .stage-group {
  border-style: solid;
  background: var(--zpy-surface-2);
}

.stage-group-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
}

.stage-group-head h5 {
  margin: 0;
  font-size: 14px;
  color: var(--zpy-ink);
}

.stage-head-right {
  display: flex;
  align-items: center;
  gap: 10px;
}

.stage-count {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.action-stack {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.stage-empty {
  margin: 0;
  padding: 12px;
  text-align: center;
  font-size: 12px;
  color: var(--zpy-ink-3);
  background: var(--zpy-surface);
  border-radius: var(--zpy-radius-sm);
}

.bottom-tabs-block {
  margin-top: 22px;
  padding-top: 8px;
  border-top: 1px solid var(--zpy-line);
}

.comm-tab-header {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 14px;
}

.comm-count-text {
  font-size: 13px;
  color: var(--zpy-ink-2);
}

.latest-summary {
  display: inline-block;
  max-width: 520px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  vertical-align: bottom;
  color: var(--zpy-ink-3);
}

.comm-timeline {
  padding-left: 4px;
}

.comm-card {
  padding: 12px 14px;
  background: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.comm-card-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.author-text {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.comm-line {
  margin: 8px 0 0;
  font-size: 13px;
  line-height: 1.65;
  color: var(--zpy-ink-2);
  white-space: pre-wrap;
}

.comm-line.feedback {
  color: var(--zpy-ink);
}

.comm-next-line {
  margin: 6px 0 0;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.manager-comm-form {
  margin-top: 18px;
  padding: 16px;
  background: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.snapshot-facts {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 14px;
}

.snapshot-fact {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 10px 12px;
  background: var(--zpy-surface-2);
  border-radius: var(--zpy-radius-sm);
}

.snapshot-fact .k {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.snapshot-fact .v {
  font-size: 13px;
  color: var(--zpy-ink);
  word-break: break-word;
}

.guard-box,
.boundary-note {
  margin-bottom: 12px;
}

.guard-metrics {
  display: flex;
  flex-wrap: wrap;
  gap: 20px;
  font-size: 13px;
  color: var(--zpy-ink-2);
}

.snapshot-collapse {
  margin-top: 8px;
}

.json-pre {
  margin: 0;
  padding: 12px;
  max-height: 420px;
  overflow: auto;
  font-family: var(--zpy-font-mono);
  font-size: 12px;
  line-height: 1.6;
  color: var(--zpy-ink-2);
  background: var(--zpy-surface-2);
  border-radius: var(--zpy-radius-sm);
  white-space: pre-wrap;
  word-break: break-all;
}

.dialog-desc,
.drawer-desc {
  margin: 0 0 14px;
  font-size: 12px;
  line-height: 1.65;
  color: var(--zpy-ink-3);
}

.form-2col {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.wish-history-list,
.revision-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.wish-history-card,
.revision-item {
  padding: 14px 16px;
  background: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.wh-head,
.wh-tags,
.rev-item-head,
.rev-tags {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.wh-head,
.rev-item-head {
  justify-content: space-between;
  margin-bottom: 10px;
}

.wh-time,
.rev-time {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.wh-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 6px 16px;
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.wh-grid .wide {
  grid-column: 1 / -1;
}

.ev-action-summary {
  margin-bottom: 14px;
}

.ev-action-head {
  display: flex;
  align-items: center;
  gap: 8px;
}

.ev-rationale {
  margin: 8px 0 0;
  font-size: 12px;
  line-height: 1.6;
  color: var(--zpy-ink-2);
}

.ev-switcher {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-bottom: 14px;
}

.ev-switch-pill {
  padding: 4px 12px;
  font-family: var(--zpy-font);
  font-size: 12px;
  color: var(--zpy-ink-2);
  background: var(--zpy-surface);
  border: 1px solid var(--zpy-line-strong);
  border-radius: 999px;
  cursor: pointer;
}

.ev-switch-pill.is-active {
  color: var(--zpy-accent);
  background: var(--zpy-accent-soft);
  border-color: var(--zpy-accent);
}

.ev-detail-card {
  padding: 16px;
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.ev-detail-head {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-bottom: 12px;
}

.ev-ref-meta {
  padding: 10px 12px;
  margin-bottom: 12px;
  background: var(--zpy-surface-2);
  border-radius: var(--zpy-radius-sm);
}

.ev-ref-meta p {
  display: flex;
  align-items: baseline;
  gap: 10px;
  margin: 4px 0;
  font-size: 12px;
}

.ev-ref-meta .k {
  width: 120px;
  flex: none;
  color: var(--zpy-ink-3);
}

.ev-field-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.ev-field-item {
  display: grid;
  grid-template-columns: 110px minmax(0, 1fr);
  gap: 12px;
  font-size: 13px;
  padding-bottom: 8px;
  border-bottom: 1px dashed var(--zpy-line);
}

.ev-k {
  color: var(--zpy-ink-3);
  font-size: 12px;
}

.ev-v {
  color: var(--zpy-ink);
  line-height: 1.6;
  white-space: pre-wrap;
  word-break: break-word;
}

.ev-json-collapse {
  margin-top: 12px;
}

.drawer-head-row {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
}

.revision-badge {
  font-size: 14px;
  font-weight: 600;
  color: var(--zpy-accent);
}

.rev-note {
  margin: 0 0 6px;
  font-size: 13px;
  color: var(--zpy-ink);
}

.rev-diff {
  margin: 0 0 10px;
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.rev-item-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.share-checkbox {
  font-weight: 500;
}

@media (max-width: 1280px) {
  .evidence-layout {
    grid-template-columns: 1fr;
  }

  .gate-card {
    position: static;
  }

  .snapshot-facts {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 1024px) {
  .dual-editor-grid,
  .evidence-cards-grid,
  .need-more-grid {
    grid-template-columns: 1fr;
  }
}
.action-progress { margin: 14px 0; }
.progress-item { display:flex; gap:10px; flex-wrap:wrap; align-items:center; padding:12px 0; border-bottom:1px solid var(--zpy-line); }
.progress-item p { width:100%; margin:0; overflow-wrap:anywhere; }
.follow-fields { display:grid; gap:12px; margin-bottom:12px; }
</style>
