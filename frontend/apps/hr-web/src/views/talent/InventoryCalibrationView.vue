<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue';
import { onBeforeRouteLeave, onBeforeRouteUpdate, useRoute, useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import type { InventoryBatch, InventoryIssue } from '../../api/inventory';
import {
  approveInventoryBatch,
  getInventoryApprovals,
  getInventoryBatch,
  getInventoryCalibrations,
  getInventoryReconcile,
  getInventoryIssues,
  getInventoryStagingRows,
  rejectInventoryBatch,
  saveInventoryCalibration,
  submitInventoryBatch,
  withdrawInventoryBatch,
} from '../../api/inventory';
import { useTalentStore } from '../../stores/talent';
import InventoryRowFacts from '../../components/talent/inventory/InventoryRowFacts.vue';
import { buildDirectory, displayValue, jobNames } from '../../components/talent/inventory/inventoryFields';
import InventoryBatchHeader from '../../components/talent/inventory/InventoryBatchHeader.vue';
import {
  APPROVAL_ACTION_META,
  PERF_OPTIONS,
  POTENTIAL_OPTIONS,
  REASON_CODE_OPTIONS,
  READINESS_OPTIONS,
  asArray,
  asRecord,
  asText,
  batchStatusLabel,
  errCode,
  errText,
  fmtDateTime,
  isBatchLocked,
  normalizeBatch,
  normalizeCalibration,
  normalizePerf,
  normalizePotential,
  normalizeReadiness,
  numOrNull,
  numOrZero,
  perfBandLabel,
  perfBandOf,
  pickFirst,
  potentialBandLabel,
  potentialLabel,
  readinessLabel,
  reasonCodeLabel,
  rowDisplayName,
  rowEmployeeNo,
  rowField,
  ruleNameLabel,
  severityLabel,
  severityTag,
} from '../../components/talent/inventory/inventoryMeta';
import type { CalibrationItem, TagType } from '../../components/talent/inventory/inventoryMeta';

const route = useRoute();
const router = useRouter();
const talentStore = useTalentStore();

const batchId = computed(() => Number(route.params.id));
const batch = ref<InventoryBatch | null>(null);
const batchLoading = ref(false);
const batchError = ref('');
const initializing = ref(false);
const rosterSize = ref<number | null>(null);
const directory = ref(new Map<string, string>());

async function loadDirectory() {
  directory.value = new Map();
  try {
    const data = await getInventoryReconcile(batchId.value);
    directory.value = buildDirectory(asArray<Record<string, unknown>>(data.rows).map(row => ({
      orgCode: asText(row.orgCode), orgName: asText(row.orgName),
      positionCode: asText(row.positionCode), positionName: asText(row.positionName),
    })));
    rosterSize.value = numOrNull(asRecord(data.summary).rosterRows) ?? rosterSize.value;
  } catch {
    // Reconciliation can be unavailable for this role. Keep the source codes.
  }
}

const canCalibrate = computed(() => talentStore.hasPerm('inv:calibrate'));
const canSubmitPerm = computed(() => talentStore.hasPerm('inv:submit'));
const canApprovePerm = computed(() => talentStore.hasPerm('inv:approve'));
const canViewDev = computed(() => talentStore.hasPerm('dev:view'));
const currentUserId = computed(() => talentStore.context?.userId ?? null);
const userRoles = computed(() => talentStore.context?.roles ?? []);

const isLocked = computed(() => isBatchLocked(batch.value?.status));
const isSelfSubmitter = computed(() => {
  const b = batch.value;
  if (!b || b.submittedBy === null || b.submittedBy === undefined || currentUserId.value === null) return false;
  return Number(b.submittedBy) === Number(currentUserId.value);
});

async function refreshBatch(): Promise<InventoryBatch | null> {
  if (!Number.isFinite(batchId.value) || batchId.value <= 0) {
    batchError.value = '无效的批次 ID';
    return null;
  }
  batchLoading.value = true;
  batchError.value = '';
  try {
    const raw = asRecord(await getInventoryBatch(batchId.value));
    batch.value = normalizeBatch(raw);
    return batch.value;
  } catch (err) {
    batchError.value = errText(err);
    batch.value = null;
    return null;
  } finally {
    batchLoading.value = false;
  }
}

// ---------------- 左栏员工列表 ----------------
const employeeRows = ref<Record<string, unknown>[]>([]);
const empTotal = ref(0);
const empPage = ref(1);
const EMP_PAGE_SIZE = 100;
const empLoading = ref(false);
const empError = ref('');
const empKeywordInput = ref('');
const empKeywordApplied = ref('');
const onlyCalibrated = ref(false);

const selectedRow = ref<Record<string, unknown> | null>(null);
const selectedEmployeeNo = computed(() => (selectedRow.value ? rowEmployeeNo(selectedRow.value) : ''));

const calibrations = ref<CalibrationItem[]>([]);
const calibsLoading = ref(false);
const calibsError = ref('');

const calibMap = computed(() => {
  const map = new Map<string, CalibrationItem>();
  for (const item of calibrations.value) {
    if (item.employeeNo) map.set(item.employeeNo, item);
  }
  return map;
});

const displayedEmployees = computed(() => {
  let list = employeeRows.value;
  if (onlyCalibrated.value) {
    list = list.filter((row) => calibMap.value.has(rowEmployeeNo(row)));
  }
  if (onlyCalibrated.value && empKeywordApplied.value) {
    const kw = empKeywordApplied.value.toLowerCase();
    list = list.filter(
      (row) =>
        rowEmployeeNo(row).toLowerCase().includes(kw) ||
        rowDisplayName(row).toLowerCase().includes(kw),
    );
  }
  return list;
});

const calibratedCount = computed(() => calibrations.value.filter((c) => c.employeeNo).length);

async function fetchAllEmployeeRows(): Promise<Record<string, unknown>[]> {
  const first = await getInventoryStagingRows(batchId.value, {
    entityType: 'EMPLOYEE',
    pageSize: EMP_PAGE_SIZE,
    page: 1,
  });
  const all = asArray<Record<string, unknown>>(first.items);
  const totalPages = Math.ceil((first.total ?? 0) / EMP_PAGE_SIZE);
  if (totalPages > 200) throw new Error('本批超过 2 万行，请取消筛选并按工号搜索。');
  const pages: number[] = [];
  for (let p = 2; p <= totalPages; p++) pages.push(p);
  for (let i = 0; i < pages.length; i += 6) {
    const chunk = pages.slice(i, i + 6);
    const results = await Promise.all(
      chunk.map((page) =>
        getInventoryStagingRows(batchId.value, { entityType: 'EMPLOYEE', pageSize: EMP_PAGE_SIZE, page }),
      ),
    );
    for (const res of results) all.push(...asArray<Record<string, unknown>>(res.items));
  }
  return all;
}

async function loadEmployees(keepSelection = true): Promise<void> {
  if (!Number.isFinite(batchId.value) || batchId.value <= 0) return;
  if (empLoading.value) return;
  const previous = keepSelection ? selectedRow.value : null;
  clearSelection();
  empLoading.value = true;
  empError.value = '';
  try {
    if (onlyCalibrated.value) {
      const all = await fetchAllEmployeeRows();
      employeeRows.value = all;
      empTotal.value = all.length;
    } else {
      const params: Record<string, string | number> = {
        entityType: 'EMPLOYEE',
        pageSize: EMP_PAGE_SIZE,
        page: empPage.value,
      };
      if (empKeywordApplied.value) params.keyword = empKeywordApplied.value;
      const res = await getInventoryStagingRows(batchId.value, params);
      employeeRows.value = asArray<Record<string, unknown>>(res.items);
      empTotal.value = res.total ?? 0;
    }
    if (onlyCalibrated.value || !empKeywordApplied.value) rosterSize.value = empTotal.value;
    const next = previous && displayedEmployees.value.find(row =>
      previous.id != null ? row.id === previous.id : rowEmployeeNo(row) === rowEmployeeNo(previous));
    const first = next || displayedEmployees.value[0];
    if (first) selectEmployee(first);
  } catch (err) {
    employeeRows.value = [];
    empError.value = errText(err);
  } finally {
    empLoading.value = false;
  }
}

async function changeList(page: number, only = onlyCalibrated.value, keyword = empKeywordApplied.value) {
  if (busy.value) return;
  if (!await allowDiscard()) {
    empKeywordInput.value = empKeywordApplied.value;
    return;
  }
  onlyCalibrated.value = only;
  empKeywordApplied.value = empKeywordInput.value = keyword;
  empPage.value = page;
  await loadEmployees(true);
}

function search() {
  void changeList(1, onlyCalibrated.value, empKeywordInput.value.trim());
}

function empMetaLine(row: Record<string, unknown>): string {
  const { org: department, position, level } = jobNames(row, directory.value);
  return [department, position, level].filter(Boolean).join(' · ') || '部门和岗位未填写';
}

const tenure = computed(() => {
  if (!selectedRow.value) return '';
  const months = numOrNull(rowField(selectedRow.value, ['level_tenure_months', 'levelTenureMonths'], ['现职级任职月数', 'level_tenure_months']));
  const years = numOrNull(rowField(selectedRow.value, ['tenure_years', 'tenureYears'], ['司龄（年）', '司龄', 'tenure_years']));
  return [months !== null ? `现职级任职 ${months} 个月` : '', years !== null ? `司龄 ${years} 年` : ''].filter(Boolean).join(' · ');
});

function empPerf(row: Record<string, unknown>) {
  return asText(rowField(row, ['performance_rating', 'performanceRating'], ['绩效等级', '绩效', 'performance_rating']), '');
}
function empPotential(row: Record<string, unknown>) {
  return asText(rowField(row, ['potential_level', 'potentialLevel'], ['潜力等级', '潜力', 'potential_level']), '');
}

async function loadCalibrations(): Promise<void> {
  calibsLoading.value = true;
  calibsError.value = '';
  try {
    const res = await getInventoryCalibrations(batchId.value);
    calibrations.value = asArray<Record<string, unknown>>(res).map(normalizeCalibration);
  } catch (err) {
    calibrations.value = [];
    calibsError.value = errText(err);
  } finally {
    calibsLoading.value = false;
  }
}

// ---------------- 中栏员工相关线索与项目 ----------------
const allIssues = ref<InventoryIssue[]>([]);
const issuesLoading = ref(false);
const issuesLoadError = ref('');
const relatedIssues = computed(() => {
  const rowId = numOrNull(selectedRow.value?.id);
  return allIssues.value.filter(issue =>
    (selectedEmployeeNo.value && issue.bizKey === selectedEmployeeNo.value) ||
    (rowId !== null && (numOrNull(issue.stagingRowId) === rowId || asArray(issue.relatedRowIds).some(id => numOrNull(id) === rowId))));
});

async function loadIssues() {
  issuesLoading.value = true;
  issuesLoadError.value = '';
  allIssues.value = [];
  try {
    const items: InventoryIssue[] = [];
    for (let page = 1; page <= 30; page++) {
      const res = await getInventoryIssues(batchId.value, { page, pageSize: 100 });
      items.push(...res.items);
      if (items.length >= res.total) break;
      if (!res.items.length || page === 30) {
        issuesLoadError.value = '仅显示部分问题，请到材料与规则检查页核对全部记录。';
        break;
      }
    }
    allIssues.value = items;
  } catch {
    issuesLoadError.value = '暂时无法获取检查结果，请刷新批次。';
  } finally {
    issuesLoading.value = false;
  }
}

const employeeProjects = ref<Record<string, unknown>[]>([]);
const projectsLoading = ref(false);
const projectsWarning = ref('');
let projectRequest = 0;

async function loadProjects(empNo: string) {
  const request = ++projectRequest;
  employeeProjects.value = [];
  projectsWarning.value = '';
  projectsLoading.value = !!empNo;
  if (!empNo) return;
  try {
    const rows: Record<string, unknown>[] = [];
    for (let page = 1; page <= 30; page++) {
      const res = await getInventoryStagingRows(batchId.value, { entityType: 'PROJECT', keyword: empNo, page, pageSize: 100 });
      if (request !== projectRequest) return;
      rows.push(...res.items);
      if (rows.length >= res.total) break;
      if (!res.items.length || page === 30) {
        projectsWarning.value = '仅显示部分经历，请在导入明细中核对。';
        break;
      }
    }
    employeeProjects.value = rows.filter(row => rowEmployeeNo(row) === empNo);
  } catch {
    if (request === projectRequest) projectsWarning.value = '项目经历加载失败。';
  } finally {
    if (request === projectRequest) projectsLoading.value = false;
  }
}

// ---------------- 右栏校准表单 ----------------
const editFields = [
  { key: 'proposedPerf', label: '绩效等级', options: PERF_OPTIONS, test: 'proposed-perf-select' },
  { key: 'proposedPotential', label: '潜力等级', options: POTENTIAL_OPTIONS, test: 'proposed-potential-select' },
  { key: 'proposedReadiness', label: '上岗准备度', options: READINESS_OPTIONS, test: 'proposed-readiness-select' },
] as const;
const calibForm = reactive({
  proposedPerf: '',
  proposedPotential: '',
  proposedReadiness: '',
  reasonCode: '',
  reasonDetail: '',
  evidenceNote: '',
});

const selectedCalibration = computed<CalibrationItem | null>(() => {
  if (!selectedEmployeeNo.value) return null;
  return calibMap.value.get(selectedEmployeeNo.value) ?? null;
});

const selectedBase = computed(() => {
  const row = selectedRow.value;
  const saved = selectedCalibration.value;
  if (!row) return { perf: null as string | null, potential: null as string | null, readiness: null as string | null };
  const perf = saved?.basePerf ?? normalizePerf(empPerf(row));
  const potential = saved?.basePotential ?? normalizePotential(empPotential(row));
  const readiness =
    saved?.baseReadiness ??
    normalizeReadiness(rowField(row, ['readiness', 'successor_readiness'], ['上岗准备度']));
  return { perf, potential, readiness };
});

const savedForm = ref({ ...calibForm });
function resetCalibForm(): void {
  const saved = selectedCalibration.value;
  const base = selectedBase.value;
  calibForm.proposedPerf = saved?.proposedPerf ?? base.perf ?? '';
  calibForm.proposedPotential = saved?.proposedPotential ?? base.potential ?? '';
  calibForm.proposedReadiness = saved?.proposedReadiness ?? base.readiness ?? '';
  calibForm.reasonCode = saved?.reasonCode ?? '';
  calibForm.reasonDetail = saved?.reasonDetail ?? '';
  calibForm.evidenceNote = saved?.evidenceNote ?? '';
  savedForm.value = { ...calibForm };
  calibSaveError.value = '';
  calibSavedTip.value = '';
}

const dirty = computed(() => (Object.keys(calibForm) as Array<keyof typeof calibForm>)
  .some(key => calibForm[key] !== savedForm.value[key]));


const effPerf = computed(() => calibForm.proposedPerf || selectedBase.value.perf || null);
const effPotential = computed(() => calibForm.proposedPotential || selectedBase.value.potential || null);
const effReadiness = computed(() => calibForm.proposedReadiness || selectedBase.value.readiness || null);

const perfChanged = computed(() => effPerf.value !== selectedBase.value.perf);
const potentialChanged = computed(() => effPotential.value !== selectedBase.value.potential);
const readinessChanged = computed(() => effReadiness.value !== selectedBase.value.readiness);
const hasChanges = computed(() =>
  Boolean(selectedRow.value && (perfChanged.value || potentialChanged.value || readinessChanged.value)),
);

const reasonDetailLen = computed(() => calibForm.reasonDetail.trim().length);
const evidenceNoteLen = computed(() => calibForm.evidenceNote.trim().length);

const formMissingItems = computed<string[]>(() => {
  if (!hasChanges.value) return ['请至少调整一项评价，或还原为已存值。'];
  const items: string[] = [];
  if (!calibForm.reasonCode) items.push('请选择调整原因');
  if (reasonDetailLen.value < 10) items.push(`理由说明还差 ${10 - reasonDetailLen.value} 字`);
  if (evidenceNoteLen.value < 10) items.push(`材料依据还差 ${10 - evidenceNoteLen.value} 字`);
  return items;
});

const isEditableStatus = computed(() =>
  !isLocked.value && ['CALIBRATING', 'DATA_CHECKED', 'REJECTED'].includes(batch.value?.status ?? ''),
);
const canEditForm = computed(() => canCalibrate.value && isEditableStatus.value && !!selectedEmployeeNo.value && !calibsError.value);
const busy = computed(() => initializing.value || empLoading.value || batchLoading.value || savingCalibration.value || actionSubmitting.value || calibsLoading.value);
const canSaveForm = computed(() => canEditForm.value && dirty.value && !busy.value && !refreshRequired.value && formMissingItems.value.length === 0);

const nineBoxMovePreview = computed(() => {
  const fromPerf = perfBandLabel(perfBandOf(selectedBase.value.perf));
  const fromPot = potentialBandLabel(selectedBase.value.potential);
  const toPerf = perfBandLabel(perfBandOf(effPerf.value));
  const toPot = potentialBandLabel(effPotential.value);
  return {
    fromText: `${fromPerf} × ${fromPot}`,
    toText: `${toPerf} × ${toPot}`,
    moved: fromPerf !== toPerf || fromPot !== toPot,
  };
});

const comparison = computed(() => {
  const current = selectedBase.value;
  const row = selectedRow.value;
  if (!row) return [];
  const perf = current.perf || empPerf(row) || '未填写';
  const potential = displayValue('potential_level', current.potential || empPotential(row) || '未填写');
  return [
    { label: '绩效等级', from: perf, to: effPerf.value || perf, changed: perfChanged.value },
    { label: '潜力等级', from: potential, to: effPotential.value ? potentialLabel(effPotential.value) : potential, changed: potentialChanged.value },
    { label: '上岗准备度', from: readinessLabel(current.readiness), to: readinessLabel(effReadiness.value), changed: readinessChanged.value },
  ];
});

async function allowDiscard() {
  if (!dirty.value) return true;
  try {
    await ElMessageBox.confirm('这名员工还有未保存的修改，继续会丢失这些修改。', '放弃本次修改？', {
      confirmButtonText: '放弃修改', cancelButtonText: '继续编辑', type: 'warning',
    });
    return true;
  } catch {
    return false;
  }
}

async function chooseEmployee(row: Record<string, unknown>) {
  if (busy.value || row === selectedRow.value || !await allowDiscard()) return;
  selectEmployee(row);
}

function selectEmployee(row: Record<string, unknown>): void {
  selectedRow.value = row;
  resetCalibForm();
  void loadProjects(rowEmployeeNo(row));
}

function clearSelection(): void {
  selectedRow.value = null;
  resetCalibForm();
  void loadProjects('');
}

const refreshRequired = ref(false);
const savingCalibration = ref(false);
const calibSaveError = ref('');
const calibSavedTip = ref('');

async function saveCalibration(): Promise<void> {
  if (!batch.value || !canSaveForm.value) return;
  calibSaveError.value = '';
  calibSavedTip.value = '';
  savingCalibration.value = true;
  const empNo = selectedEmployeeNo.value;
  try {
    const body: Record<string, unknown> = {
      proposedPerf: calibForm.proposedPerf || null,
      proposedPotential: calibForm.proposedPotential || null,
      proposedReadiness: calibForm.proposedReadiness || null,
      reasonCode: calibForm.reasonCode,
      reasonDetail: calibForm.reasonDetail.trim(),
      evidenceNote: calibForm.evidenceNote.trim(),
      attachmentKeys: selectedCalibration.value?.attachmentKeys ?? [],
      expectedVersion: batch.value.version,
    };
    const resp = asRecord(await saveInventoryCalibration(batchId.value, empNo, body));
    const batchVersion = numOrNull(resp.batchVersion);
    if (batchVersion !== null && batch.value) {
      batch.value = { ...batch.value, version: batchVersion };
    }
    await Promise.all([refreshBatch(), loadCalibrations()]);
    if (calibsError.value || !selectedCalibration.value) {
      savedForm.value = { ...calibForm };
      refreshRequired.value = true;
      ElMessage.warning('已保存，但未能重新读取结果。请刷新批次后核对。');
      return;
    }
    resetCalibForm();
    calibSavedTip.value = '草稿已保存，整批审批通过后生效。';
    ElMessage.success('校准草稿保存成功');
  } catch (err) {
    calibSaveError.value = errText(err);
    if (errCode(err) === 40004 || errCode(err) === 45010) {
      refreshRequired.value = true;
      calibSaveError.value = '';
    }
  } finally {
    savingCalibration.value = false;
  }
}

function projectField(p: Record<string, unknown>, keys: string[]): string {
  const val =
    pickFirst(asRecord(p.parsedJson), keys) ??
    pickFirst(asRecord(p.rawJson), keys);
  return asText(val, '-');
}

// ---------------- 审批流转与操作 ----------------
const approvals = ref<Record<string, unknown>[]>([]);
const approvalsLoading = ref(false);
const approvalsError = ref('');
const actionComment = ref('');
const actionError = ref('');
const actionSubmitting = ref(false);

interface ApprovalViewItem {
  key: string;
  action: string;
  actionLabel: string;
  tagType: TagType;
  transitionText: string;
  operatorText: string;
  rolesText: string;
  comment: string;
  createdAtText: string;
  revisionText: string;
  hashFull: string;
}

const ROLE_LABELS: Record<string, string> = {
  HR_MANAGER: 'HR 负责人',
  BIZ_MANAGER: '业务管理者',
  INTERVIEWER: '面试官',
  REVIEWER: '复核人',
};

const approvalItems = computed<ApprovalViewItem[]>(() => {
  return approvals.value.map((item, idx) => {
    const action = asText(item.action).toUpperCase();
    const meta = APPROVAL_ACTION_META[action] ?? { label: action || '审批动作', tagType: 'info' as TagType };
    const roles = asArray(item.operatorRoleSnapshot).map((r) => ROLE_LABELS[asText(r)] || asText(r));
    const hashFull = asText(item.snapshotHash) || asText(item.snapshot_hash);
    const rev = numOrNull(item.revision);
    const fromStatus = asText(item.fromStatus);
    const toStatus = asText(item.toStatus);
    return {
      key: asText(item.id) || `${action}-${idx}`,
      action,
      actionLabel: meta.label,
      tagType: meta.tagType,
      transitionText: `${fromStatus ? batchStatusLabel(fromStatus) : '-'} → ${toStatus ? batchStatusLabel(toStatus) : '-'}`,
      operatorText: asText(item.operatorName) || (numOrNull(item.operatorId) !== null ? `用户 #${item.operatorId}` : '系统记录'),
      rolesText: roles.join(' / '),
      comment: asText(item.comment),
      createdAtText: fmtDateTime(item.createdAt ?? item.ca),
      revisionText: rev !== null ? `R${rev}` : '',
      hashFull,
    };
  });
});

const latestSubmitHash = computed(() => {
  for (let i = approvals.value.length - 1; i >= 0; i--) {
    const item = approvals.value[i];
    if (asText(item.action).toUpperCase() === 'SUBMIT') {
      const hash = asText(item.snapshotHash) || asText(item.snapshot_hash);
      if (hash) return hash;
    }
  }
  return '';
});

const submitSnapshotHashToSend = computed(
  () => asText(batch.value?.submitSnapshotHash).trim() || latestSubmitHash.value || undefined,
);

async function loadApprovals(): Promise<void> {
  approvalsLoading.value = true;
  approvalsError.value = '';
  try {
    const res = await getInventoryApprovals(batchId.value);
    approvals.value = asArray<Record<string, unknown>>(res);
  } catch (err) {
    approvals.value = [];
    approvalsError.value = errText(err);
  } finally {
    approvalsLoading.value = false;
  }
}

const submitBlockReasons = computed<string[]>(() => {
  const b = batch.value;
  if (!b) return ['批次信息未加载'];
  const reasons: string[] = [];
  if (dirty.value) reasons.push('当前员工有未保存修改，请先保存或还原。');
  if (refreshRequired.value) reasons.push('批次已更新，请刷新后再提交。');
  if (calibsError.value) reasons.push('校准记录读取失败，请刷新批次后再提交。');
  if (b.currentRevision < 1) reasons.push('请先导入员工底表');
  if ((b.blockerCount ?? 0) > 0) reasons.push(`仍有 ${b.blockerCount} 个阻断问题未消除`);
  if ((b.openWarningCount ?? 0) > 0) reasons.push(`仍有 ${b.openWarningCount} 个提示未填写核实说明`);
  return reasons;
});

const canShowWithdraw = computed(() => {
  const b = batch.value;
  if (!b || b.status !== 'PENDING_APPROVAL') return false;
  const isOwner = b.submittedBy !== null && b.submittedBy !== undefined && currentUserId.value !== null &&
    Number(b.submittedBy) === Number(currentUserId.value);
  return isOwner || userRoles.value.includes('HR_MANAGER');
});

function handleApprovalError(err: unknown): void {
  actionError.value = errText(err);
  ElMessage.error(actionError.value);
  if ([40004, 45010, 45020, 45025].includes(errCode(err) ?? 0)) {
    void initLoad();
  }
}

async function doSubmit(): Promise<void> {
  if (!batch.value || busy.value || submitBlockReasons.value.length || !isEditableStatus.value || !canSubmitPerm.value) return;
  actionError.value = '';
  actionSubmitting.value = true;
  try {
    await submitInventoryBatch(batchId.value, batch.value.version, actionComment.value.trim() || undefined);
    ElMessage.success('已提交审批，批次进入待审批锁定状态');
    actionComment.value = '';
    await initLoad();
  } catch (err) {
    handleApprovalError(err);
  } finally {
    actionSubmitting.value = false;
  }
}

async function doWithdraw(): Promise<void> {
  if (!batch.value || busy.value || !canShowWithdraw.value) return;
  actionError.value = '';
  actionSubmitting.value = true;
  try {
    await withdrawInventoryBatch(batchId.value, actionComment.value.trim() || undefined);
    ElMessage.success('已撤回审批申请，批次恢复为校准中状态，可继续修改');
    actionComment.value = '';
    await initLoad();
  } catch (err) {
    handleApprovalError(err);
  } finally {
    actionSubmitting.value = false;
  }
}

const approveDialogVisible = ref(false);
const approveComment = ref('');
const approveError = ref('');

const approveTargetText = computed(() => {
  const b = batch.value;
  const count = numOrNull(b?.employeeRowCount) ?? rosterSize.value;
  const scope = count === null ? '本批全部员工' : `本批全部员工（底表共 ${count} 行）`;
  return `批准将使${scope}的评价正式生效，包括当前未显示的员工。生效后不能直接修改或删除。`;
});

function openApproveDialog(): void {
  if (isSelfSubmitter.value) {
    ElMessage.warning('您是提交人，禁止自审');
    return;
  }
  approveComment.value = '';
  approveError.value = '';
  approveDialogVisible.value = true;
}

async function doApprove(): Promise<void> {
  if (!batch.value || !canReview.value || busy.value || calibsError.value || approvalsError.value) return;
  approveError.value = '';
  actionSubmitting.value = true;
  try {
    const resp = asRecord(
      await approveInventoryBatch(
        batchId.value,
        batch.value.version,
        submitSnapshotHashToSend.value,
        approveComment.value.trim() || undefined,
      ),
    );
    const officialCount = numOrNull(resp.officialCount);
    ElMessage.success(
      officialCount !== null ? `批次已批准生效，写入正式评价 ${officialCount} 条` : '批次已批准生效，正式评价快照已写入',
    );
    approveDialogVisible.value = false;
    actionComment.value = '';
    await initLoad();
  } catch (err) {
    approveError.value = errText(err);
    if (errCode(err) === 40004 || errCode(err) === 45025 || errCode(err) === 45010) {
      actionError.value = '本次批准未完成，批次已变化。请重新核对评价后再操作。';
      ElMessage.warning(actionError.value);
      approveDialogVisible.value = false;
      await initLoad();
    }
  } finally {
    actionSubmitting.value = false;
  }
}

const rejectDialogVisible = ref(false);
const rejectComment = ref('');
const rejectError = ref('');
const rejectValid = computed(() => rejectComment.value.trim().length >= 5);

function openRejectDialog(): void {
  if (isSelfSubmitter.value) {
    ElMessage.warning('您是提交人，禁止自审');
    return;
  }
  rejectComment.value = '';
  rejectError.value = '';
  rejectDialogVisible.value = true;
}

async function doReject(): Promise<void> {
  if (!batch.value || !canReview.value || !rejectValid.value || busy.value) return;
  rejectError.value = '';
  actionSubmitting.value = true;
  try {
    await rejectInventoryBatch(batchId.value, batch.value.version, rejectComment.value.trim());
    ElMessage.success('已驳回该批次，提交人修改后可重新提交');
    rejectDialogVisible.value = false;
    actionComment.value = '';
    await initLoad();
  } catch (err) {
    rejectError.value = errText(err);
    if (errCode(err) === 40004 || errCode(err) === 45025 || errCode(err) === 45010) {
      actionError.value = '本次驳回未完成，批次已变化。请重新核对审批状态。';
      ElMessage.warning(actionError.value);
      rejectDialogVisible.value = false;
      await initLoad();
    }
  } finally {
    actionSubmitting.value = false;
  }
}

function goImport(): void {
  void router.push(`/talent/inventory/${batchId.value}/import`);
}

function goDevelopment(): void {
  void router.push('/talent/development');
}

const selectedDevEmployeeId = computed(() => {
  if (!selectedRow.value) return null;
  return numOrNull(
    pickFirst(asRecord(selectedRow.value.parsedJson), ['employee_id', 'employeeId']) ??
      pickFirst(asRecord(selectedRow.value.rawJson), ['employee_id', 'employeeId']),
  );
});

function goEmployeeDevelopment(): void {
  if (!selectedDevEmployeeId.value) return;
  void router.push(`/talent/development/${selectedDevEmployeeId.value}`);
}

const approved = computed(() => batch.value?.status === 'APPROVED');
const pending = computed(() => batch.value?.status === 'PENDING_APPROVAL');
const canReview = computed(() => pending.value && canApprovePerm.value && !isSelfSubmitter.value);
const canSubmit = computed(() => canSubmitPerm.value && isEditableStatus.value);
const approvalPanel = ref<HTMLElement>();
const lastApproval = computed(() => approvalItems.value.slice().reverse().find(item => item.action === 'APPROVE'));
const statusHint = computed(() => {
  if (approved.value) {
    const by = lastApproval.value;
    return (by ? `${by.operatorText} 于 ${by.createdAtText} 批准。` : '') + '正式评价已生效，可核对每人的调整和依据。';
  }
  if (pending.value) {
    if (isSelfSubmitter.value) return '您提交了本批次，请等待其他审批人复核。需要修改时可先撤回。';
    return canReview.value ? '请核对调整和依据，再决定是否批准整批评价。' : '批次正在审批，暂时不能修改。';
  }
  if (batch.value?.status === 'ARCHIVED') return '本批次已归档，仅供查阅。';
  if (batch.value?.status === 'DRAFT_IMPORT') return '请先在材料与规则检查中导入员工底表。';
  if (!canCalibrate.value) return '您可以查看员工评价和校准依据。';
  if (batch.value?.status === 'REJECTED') return '请查看驳回意见，修正后重新提交。';
  return '选择员工，核对评价。需要调整时请保存个人草稿，完成后再提交整批审批。';
});

async function initLoad(): Promise<void> {
  if (initializing.value) return;
  initializing.value = true;
  try {
    const b = await refreshBatch();
    if (!b) return;
    refreshRequired.value = false;
    actionComment.value = '';
    rosterSize.value = numOrNull(b.employeeRowCount);
    await Promise.all([loadCalibrations(), loadApprovals(), loadDirectory(), loadIssues()]);
    if (calibsError.value) onlyCalibrated.value = false;
    await loadEmployees(true);
  } finally {
    initializing.value = false;
  }
}

async function handleFullRefresh() {
  if (busy.value || !await allowDiscard()) return;
  await initLoad();
}

watch(batchId, () => {
  batch.value = null;
  clearSelection();
  empKeywordInput.value = empKeywordApplied.value = actionComment.value = actionError.value = '';
  empPage.value = 1;
  onlyCalibrated.value = false;
  approvals.value = [];
  employeeRows.value = [];
  calibrations.value = [];
  approveDialogVisible.value = rejectDialogVisible.value = false;
  void initLoad();
});

function canNavigate() {
  if (savingCalibration.value || actionSubmitting.value) {
    ElMessage.info('操作正在保存，请稍候。');
    return false;
  }
  return allowDiscard();
}

function protectChanges(event: BeforeUnloadEvent) {
  if (dirty.value) {
    event.preventDefault();
    event.returnValue = true;
  }
}

onBeforeRouteLeave(canNavigate);
onBeforeRouteUpdate((to, from) => to.params.id === from.params.id || (!busy.value && canNavigate()));
onBeforeUnmount(() => window.removeEventListener('beforeunload', protectChanges));
onMounted(async () => {
  window.addEventListener('beforeunload', protectChanges);
  await talentStore.load();
  await initLoad();
});
</script>

<template>
  <div class="inventory-calibration-page page-stage">
    <InventoryBatchHeader
      :batch="batch"
      :batch-id="batchId"
      active="calibration"
      :refreshing="batchLoading"
      @refresh="handleFullRefresh"
    />

    <div v-if="batchError" class="section-gap">
      <el-alert type="error" :title="batchError" :closable="false" show-icon data-testid="calib-batch-error">
        <el-button size="small" type="danger" plain data-testid="retry-batch-btn" @click="initLoad">重试加载批次</el-button>
      </el-alert>
    </div>

    <template v-else-if="batch">
      <div class="notice" :class="{ success: approved }" :data-testid="approved ? 'approved-banner' : undefined">
        <span :data-testid="pending && isSelfSubmitter ? 'self-approve-warning' : undefined">{{ statusHint }}</span>
        <div class="row">
          <el-button v-if="approved && canViewDev" link type="primary" data-testid="go-dev-btn" @click="goDevelopment">员工发展</el-button>
          <el-button v-if="batch.status === 'DRAFT_IMPORT'" type="primary" link @click="goImport">导入材料</el-button>
          <el-button link type="primary" @click="approvalPanel?.focus()">{{ canReview || canSubmit ? '整批审批' : '查看审批记录' }} ↓</el-button>
        </div>
      </div>

      <el-alert v-if="refreshRequired" title="批次已变化。请复制需要保留的修改，再刷新批次核对最新评价。" type="warning" :closable="false" data-testid="refresh-required">
        <el-button type="primary" link @click="handleFullRefresh">刷新批次</el-button>
      </el-alert>
      <div v-loading="initializing" class="workbench">
        <section class="zpy-card roster" data-testid="emp-list-panel" aria-label="员工名单">
          <div class="row spread">
            <h3>员工名单</h3>
            <span v-if="rosterSize !== null" class="muted">共 {{ rosterSize }} 行</span>
          </div>
          <form class="row search" @submit.prevent="search">
            <el-input v-model="empKeywordInput" placeholder="工号或姓名" aria-label="搜索员工" clearable
              data-testid="emp-search-input" :disabled="busy" @clear="changeList(1, onlyCalibrated, '')" />
            <el-button type="primary" plain native-type="submit" :disabled="busy" data-testid="emp-search-btn">搜索</el-button>
          </form>
          <el-checkbox :model-value="onlyCalibrated" data-testid="only-calibrated-check" :disabled="busy || !!calibsError"
            @change="changeList(1, !!$event)">
            只看有调整的员工{{ calibsError ? '' : `（${calibratedCount} 人）` }}
          </el-checkbox>
          <div v-if="empError" data-testid="emp-list-error">
            <p>{{ empError }}</p><el-button @click="loadEmployees(true)">重试</el-button>
          </div>
          <div v-else-if="displayedEmployees.length" :key="empPage + empKeywordApplied + onlyCalibrated" class="employee-scroll">
            <button v-for="row in displayedEmployees" :key="asText(row.id) || rowEmployeeNo(row)" type="button"
              :class="{ selected: selectedRow === row }" :aria-pressed="selectedRow === row"
              :data-testid="`emp-item-${rowEmployeeNo(row)}`" :disabled="busy" @click="chooseEmployee(row)">
              <span class="row spread">
                <strong>{{ rowDisplayName(row) || '未填姓名' }}</strong>
                <small v-if="calibMap.has(rowEmployeeNo(row))">已调整</small>
                <small v-if="numOrZero(row.relatedIssueCount)" class="warning">{{ row.relatedIssueCount }} 项问题</small>
              </span>
              <span class="muted">{{ rowEmployeeNo(row) || '工号缺失' }} · {{ empMetaLine(row) }}</span>
              <span class="roster-rating">原绩效 {{ empPerf(row) || '未填写' }} · 潜力 {{ displayValue('potential_level', empPotential(row) || '未填写') }}</span>
            </button>
          </div>
          <p v-else-if="!empLoading" data-testid="emp-list-empty">
            {{ empKeywordApplied ? '未找到匹配的员工' : onlyCalibrated ? '暂无调整' : '本批暂无员工' }}
            <el-button v-if="empKeywordApplied || onlyCalibrated" type="primary" link @click="changeList(1, false, '')">显示全部</el-button>
            <el-button v-else-if="isEditableStatus || batch.status === 'DRAFT_IMPORT'" link @click="goImport">检查导入材料</el-button>
          </p>
          <div v-if="!onlyCalibrated && empTotal > EMP_PAGE_SIZE" class="row spread pager">
            <el-button size="small" :disabled="empPage <= 1 || busy" @click="changeList(empPage - 1)">上一页</el-button>
            <span>{{ empPage }} / {{ Math.ceil(empTotal / EMP_PAGE_SIZE) }}</span>
            <el-button size="small" :disabled="empPage * EMP_PAGE_SIZE >= empTotal || busy" @click="changeList(empPage + 1)">下一页</el-button>
          </div>
        </section>

        <section class="zpy-card profile" data-testid="emp-detail-panel" aria-label="员工评价" v-loading="empLoading">
          <el-alert v-if="calibsError" title="校准记录读取失败，请刷新批次后再核对评价。" type="warning" :closable="false" />
          <template v-if="selectedRow">
            <div class="row spread">
              <div>
                <h2>{{ rowDisplayName(selectedRow) || '未填姓名' }} <span class="muted">{{ selectedEmployeeNo || '工号缺失' }}</span></h2>
                <div>{{ empMetaLine(selectedRow) }}</div>
                <div v-if="tenure" class="muted">{{ tenure }}</div>
              </div>
              <el-tag v-if="dirty" type="warning" data-testid="unsaved">有未保存修改</el-tag>
              <el-tag v-else-if="!calibsError" :type="selectedCalibration ? 'success' : 'info'">
                {{ !selectedCalibration ? '无调整' : approved ? '调整已生效' : pending ? '调整待审批' : '调整已保存' }}
              </el-tag>
            </div>

            <template v-if="!calibsError">
              <table class="comparison" aria-label="评价对比" data-testid="rating-comparison">
                <thead>
                  <tr>
                    <th scope="col">评价项目</th><th scope="col">导入时</th>
                    <th scope="col">{{ approved ? '生效结果' : pending ? '待审批结果' : '调整后' }}</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="item in comparison" :key="item.label" :class="{ changed: item.changed }">
                    <th scope="row">{{ item.label }}</th><td>{{ item.from }}</td>
                    <td><b>{{ item.to }}</b> <small v-if="item.changed">已调整</small></td>
                  </tr>
                </tbody>
              </table>
              <p v-if="effPerf && effPotential" class="muted">
                九宫格位置
                <template v-if="nineBoxMovePreview.moved && selectedBase.perf && selectedBase.potential">{{ nineBoxMovePreview.fromText }} → </template>
                {{ nineBoxMovePreview.toText }}
              </p>
            </template>
            <div v-if="selectedCalibration" class="basis" data-testid="saved-evidence">
              <div class="row spread">
                <h3>{{ dirty ? '上次保存的依据' : '校准依据' }}</h3>
                <span>{{ reasonCodeLabel(selectedCalibration.reasonCode) }}</span>
              </div>
              <p><b>理由</b>{{ selectedCalibration.reasonDetail || '未填写' }}</p>
              <p><b>材料</b>{{ selectedCalibration.evidenceNote || '未填写' }}</p>
            </div>
            <details :key="asText(selectedRow.id) || selectedEmployeeNo" class="source">
              <summary>核对导入明细 <span class="muted">{{ selectedRow.sheetName || '员工底表' }}<template v-if="selectedRow.rowIndex"> · 第 {{ selectedRow.rowIndex }} 行（含表头）</template></span></summary>
              <InventoryRowFacts :row="selectedRow" :directory="directory" />
            </details>

            <div v-if="canEditForm" class="section" data-testid="calib-form-panel">
              <h3>调整评价</h3>
              <el-form label-position="top" :disabled="busy" @submit.prevent>
                <div class="fields">
                  <el-form-item v-for="field in editFields" :key="field.key" :label="field.label">
                    <el-select v-model="calibForm[field.key]" clearable placeholder="保持原值" :data-testid="field.test">
                      <el-option v-for="opt in field.options" :key="opt.value" :label="opt.label" :value="opt.value" />
                    </el-select>
                  </el-form-item>
                </div>
                <el-form-item label="调整原因" required>
                  <el-select v-model="calibForm.reasonCode" placeholder="选择原因" data-testid="reason-code-select">
                    <el-option v-for="opt in REASON_CODE_OPTIONS" :key="opt.value" :label="opt.label" :value="opt.value" />
                  </el-select>
                </el-form-item>
                <el-form-item label="理由说明（至少 10 字）" required>
                  <el-input v-model="calibForm.reasonDetail" type="textarea" :rows="2" maxlength="1000" show-word-limit
                    placeholder="哪些事实支持这次调整？" data-testid="reason-detail-input" />
                </el-form-item>
                <el-form-item label="材料依据（至少 10 字）" required>
                  <el-input v-model="calibForm.evidenceNote" type="textarea" :rows="2" maxlength="1000" show-word-limit
                    placeholder="填写项目记录、考核材料或会议纪要的出处与要点" data-testid="evidence-note-input" />
                </el-form-item>
              </el-form>
              <p v-if="refreshRequired" class="warning">批次已更新。请先保留需要的内容，再 <el-button type="primary" link @click="handleFullRefresh">刷新批次</el-button></p>
              <p v-else-if="dirty && formMissingItems.length" class="warning" aria-live="polite">{{ formMissingItems.join('，') }}</p>
              <p v-else-if="!dirty" class="muted" data-testid="no-change-hint">当前没有待保存的修改。</p>
              <el-alert v-if="calibSaveError" type="error" :title="calibSaveError" data-testid="calib-save-error" @close="calibSaveError = ''" />
              <p v-if="calibSavedTip && !dirty" role="status">{{ calibSavedTip }}</p>
              <el-button type="primary" :loading="savingCalibration" :disabled="!canSaveForm" data-testid="save-calibration-btn" @click="saveCalibration">保存校准草稿</el-button>
              <el-button :disabled="!dirty || busy" @click="resetCalibForm">还原为已存值</el-button>
            </div>
            <div v-else-if="!selectedEmployeeNo" class="warning">缺少工号，请先核对员工底表。</div>

            <div class="section" data-testid="projects" v-loading="projectsLoading">
              <h3>项目经历</h3>
              <p v-if="projectsWarning" class="warning">{{ projectsWarning }} <el-button link @click="loadProjects(selectedEmployeeNo)">重试</el-button></p>
              <div v-for="(p, index) in employeeProjects" :key="index">
                <b>{{ projectField(p, ['project_name', 'projectName', '项目名称']) }}</b>
                <div class="muted">
                  {{ projectField(p, ['role_in_project', 'roleInProject', '承担角色']) }} ·
                  {{ projectField(p, ['start_date', 'startDate', '开始日期']) }} 至 {{ projectField(p, ['end_date', 'endDate', '结束日期']) }}
                </div>
              </div>
              <p v-if="!projectsLoading && !projectsWarning && !employeeProjects.length" class="muted">本批次未找到这名员工的项目经历。</p>
              <el-button v-if="canViewDev && selectedDevEmployeeId" link type="primary" @click="goEmployeeDevelopment">查看员工发展详情</el-button>
            </div>
            <div class="section" v-loading="issuesLoading">
              <h3>相关问题</h3>
              <p v-if="issuesLoadError" class="warning">{{ issuesLoadError }}</p>
              <div v-for="issue in relatedIssues" :key="issue.id">
                <el-tag :type="severityTag(issue.severity)" size="small">{{ severityLabel(issue.severity) }}</el-tag>
                {{ issue.ruleName || ruleNameLabel(issue.ruleCode) }}
                <p>{{ issue.detail }}</p>
              </div>
              <p v-if="!issuesLoading && !issuesLoadError && !relatedIssues.length" class="muted">没有找到直接关联的问题。汇总问题可在材料与规则检查中查看。</p>
            </div>
          </template>
          <el-empty v-else description="请选择员工查看评价" :image-size="64" data-testid="emp-detail-empty" />
        </section>

        <section ref="approvalPanel" tabindex="-1" class="zpy-card approval" data-testid="approval-panel" aria-label="批次审批">
          <div class="row spread">
            <h3>批次审批</h3>
            <el-button link type="primary" :loading="approvalsLoading" data-testid="refresh-approvals-btn" @click="loadApprovals">刷新记录</el-button>
          </div>
          <p class="muted">审批范围为本批全部员工，搜索和筛选不影响审批范围。</p>
          <template v-if="canSubmit || canShowWithdraw">
            <el-input v-model="actionComment" type="textarea" :rows="2" maxlength="500" :disabled="busy"
              :aria-label="canSubmit ? '提交意见' : '撤回说明'" :placeholder="canSubmit ? '提交意见（选填）' : '撤回说明（选填）'" />
          </template>
          <div v-if="canSubmit" class="action">
            <el-button type="primary" :disabled="busy || !!submitBlockReasons.length" data-testid="submit-batch-btn" @click="doSubmit">提交整批审批</el-button>
            <ul v-if="submitBlockReasons.length" class="warning" data-testid="submit-block-reasons">
              <li v-for="reason in submitBlockReasons" :key="reason">{{ reason }}</li>
            </ul>
            <el-button v-if="batch.blockerCount || batch.openWarningCount || !batch.currentRevision" link type="primary" @click="goImport">去核对材料</el-button>
          </div>
          <div v-if="canShowWithdraw" class="action">
            <el-button :disabled="busy" data-testid="withdraw-batch-btn" @click="doWithdraw">撤回审批申请</el-button>
          </div>
          <div v-if="canReview" class="action">
            <el-button type="primary" :disabled="busy || !!calibsError || !!approvalsError" data-testid="approve-batch-btn" @click="openApproveDialog">批准整批</el-button>
            <el-button type="danger" plain :disabled="busy" data-testid="reject-batch-btn" @click="openRejectDialog">驳回批次</el-button>
          </div>
          <el-alert v-if="actionError" type="error" :title="actionError" data-testid="approval-action-error" @close="actionError = ''">
            <el-button link @click="handleFullRefresh">刷新批次</el-button>
          </el-alert>
          <el-alert v-if="approvalsError" type="error" title="审批记录加载失败，请刷新记录。" :closable="false" />
          <el-timeline v-else-if="approvalItems.length" class="timeline" data-testid="approval-timeline">
            <el-timeline-item v-for="item in approvalItems" :key="item.key" :type="item.tagType" :timestamp="item.createdAtText" placement="top">
              <b>{{ item.actionLabel }}</b> · {{ item.operatorText }}
              <div class="muted">{{ item.transitionText }}</div>
              <p v-if="item.comment">{{ item.comment }}</p>
              <details v-if="item.hashFull || item.rolesText">
                <summary>核对审批信息</summary>
                <div>{{ item.revisionText }} {{ item.rolesText }}</div>
                <div v-if="item.hashFull">记录指纹 {{ item.hashFull }}</div>
              </details>
            </el-timeline-item>
          </el-timeline>
          <p v-else-if="!approvalsLoading" data-testid="approvals-empty">暂无审批记录。</p>
        </section>
      </div>
    </template>

    <!-- 批准确认弹窗 -->
    <el-dialog
      append-to-body
      v-model="approveDialogVisible"
      title="确认批准本批次"
      width="min(560px, 94vw)"
      :close-on-click-modal="false"
      class="approve-confirm-dialog"
      data-testid="approve-confirm-dialog"
    >
      <div class="approve-warning-box">
        <el-alert type="warning" :closable="false" show-icon title="请确认整批评价" :description="approveTargetText" />
      </div>
      <div class="approve-detail-grid">
        <div class="detail-cell">
          <div class="zpy-eyebrow">批次号</div>
          <div class="zpy-num">{{ batch?.batchNo }}</div>
        </div>
        <div>材料第 {{ batch?.currentRevision }} 版</div>
        <div>有调整的员工 {{ calibratedCount }} 人</div>
      </div>
      <p>确认后将记录本次审批意见，员工发展建议将使用正式评价。</p>
      <el-form label-position="top" @submit.prevent>
        <el-form-item label="批准意见（选填）">
          <el-input v-model="approveComment" type="textarea" :rows="2" maxlength="500" placeholder="可填写审批通过说明" data-testid="approve-comment-input" />
        </el-form-item>
      </el-form>
      <el-alert v-if="approveError" type="error" :title="approveError" :closable="false" show-icon class="form-alert" data-testid="approve-error-alert" />
      <template #footer>
        <el-button @click="approveDialogVisible = false">取消</el-button>
        <el-button
          type="success"
          :loading="actionSubmitting"
          :disabled="isSelfSubmitter"
          class="approve-confirm-btn"
          data-testid="approve-confirm-btn"
          @click="doApprove"
        >
          确认批准并生效
        </el-button>
      </template>
    </el-dialog>

    <!-- 驳回弹窗 -->
    <el-dialog
      append-to-body
      v-model="rejectDialogVisible"
      title="驳回盘点批次"
      width="min(520px, 94vw)"
      :close-on-click-modal="false"
      data-testid="reject-dialog"
    >
      <p class="reject-tip">驳回后批次进入「已驳回」状态，提交人可修改校准或重新上传材料后再次提交。</p>
      <el-form label-position="top" @submit.prevent>
        <el-form-item label="驳回理由（必填，至少 5 个字）" required>
          <el-input
            v-model="rejectComment"
            type="textarea"
            :rows="4"
            maxlength="500"
            placeholder="请说明驳回的具体原因与需补充修正的事项（至少 5 个字）"
            class="reject-reason-input"
            data-testid="reject-reason-input"
          />
          <div class="char-count-row zpy-eyebrow" :class="{ 'is-error': rejectComment.length > 0 && !rejectValid }">
            当前 <span class="zpy-num">{{ rejectComment.trim().length }}</span> 字（至少 5 字）
          </div>
        </el-form-item>
      </el-form>
      <el-alert v-if="rejectError" type="error" :title="rejectError" :closable="false" show-icon class="form-alert" data-testid="reject-error-alert" />
      <template #footer>
        <el-button @click="rejectDialogVisible = false">取消</el-button>
        <el-button
          type="danger"
          :disabled="!rejectValid || isSelfSubmitter"
          :loading="actionSubmitting"
          class="reject-confirm-btn"
          data-testid="reject-confirm-btn"
          @click="doReject"
        >
          确认驳回
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.inventory-calibration-page { color: var(--zpy-ink); font-size: 14px; line-height: 1.6; overflow-wrap: anywhere; }
.notice, .row, .action, .approve-detail-grid { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.notice, .spread { justify-content: space-between; }
.notice { padding: 12px 18px; border-radius: 10px; background: var(--zpy-accent-soft); margin-bottom: 16px; }
.notice.success { background: var(--zpy-success-soft); color: var(--zpy-success); }
.workbench { display: grid; grid-template-columns: minmax(234px, 22fr) minmax(0, 52fr) minmax(252px, 26fr);
  gap: 16px; align-items: start; }
.workbench > section { padding: 20px; min-width: 0; }
.workbench .roster { position: sticky; top: 0; padding: 16px; }
h2, h3, p { margin: 0; }
h2 { font-size: 20px; line-height: 1.4; margin-bottom: 4px; }
h3 { font-size: 16px; }
p, .action { margin: 10px 0; white-space: pre-line; }
.muted { font-size: 13px; color: var(--zpy-ink-2); font-weight: 400; }
.warning { color: var(--zpy-warning); }
.search { flex-wrap: nowrap; margin: 12px 0 4px; }
.search :deep(.el-input) { min-width: 0; }
.employee-scroll { overflow-y: auto; max-height: clamp(210px, 100vh - 525px, 650px); margin-top: 6px; padding: 2px; }
.employee-scroll button { display: block; width: 100%; padding: 10px; margin-bottom: 4px; font: inherit; color: inherit;
  background: transparent; border: 1px solid transparent; border-radius: 8px; text-align: left; cursor: pointer; }
.employee-scroll button:hover { background: var(--zpy-paper); }
.employee-scroll .selected { border-color: var(--zpy-accent); background: var(--zpy-accent-soft); }
small, .selected strong { color: var(--zpy-accent); }
.roster-rating { display: block; font-size: 12px; color: var(--zpy-ink-2); }
.pager { padding-top: 12px; border-top: 1px solid var(--zpy-line); }
.comparison { width: 100%; margin: 18px 0 8px; border-collapse: collapse; text-align: left; table-layout: fixed; }
.comparison th, .comparison td { padding: 10px; border-bottom: 1px solid var(--zpy-line); }
.comparison th { color: var(--zpy-ink-2); font-weight: 500; }
.comparison thead { background: var(--zpy-paper); }
.changed td:last-child { color: var(--zpy-accent); background: var(--zpy-accent-soft); }
.changed b { margin-right: 4px; }
.basis { margin: 18px 0; }
.basis p { display: flex; gap: 14px; }
.basis b { flex-shrink: 0; font-weight: 500; color: var(--zpy-ink-2); }
.basis .row span { color: var(--zpy-ink-2); font-size: 13px; }
summary { color: var(--zpy-accent); cursor: pointer; }
.source { margin: 14px 0 0; }
.source span { margin-left: 6px; }
.section { border-top: 1px solid var(--zpy-line); margin-top: 16px; padding-top: 16px; }
.section h3 { margin-bottom: 10px; }
.fields { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 10px; }
.approval { scroll-margin: 12px; }
.timeline { margin: 20px 0 0; padding-left: 4px; }
.timeline p { background: var(--zpy-paper); padding: 8px 10px; border-radius: 6px; }
.timeline details { font-size: 13px; }
.action .el-button { margin-left: 0; }
.approve-detail-grid { justify-content: space-between; margin-top: 16px; }
@media (max-width: 1350px) {
  .workbench { grid-template-columns: minmax(228px, 28%) minmax(0, 1fr); }
  .roster { grid-row: 1 / 3; }
  .approval { grid-column: 2; }
}
@media (max-width: 980px) {
  .workbench { display: block; }
  .workbench > section { padding: 14px; margin-bottom: 10px; }
  .workbench .roster { position: static; }
  .employee-scroll { display: flex; max-height: none; gap: 6px; overflow-x: auto; }
  .employee-scroll button { flex: 0 0 218px; margin: 0; }
  .pager { padding-top: 6px; }
  .notice { padding: 10px 12px; margin-bottom: 10px; }
}
@media (max-width: 580px) {
  .fields { grid-template-columns: 1fr; gap: 0; }
  .comparison th, .comparison td { padding: 8px 4px; }
  .source span { display: block; margin-left: 14px; }
}
</style>
