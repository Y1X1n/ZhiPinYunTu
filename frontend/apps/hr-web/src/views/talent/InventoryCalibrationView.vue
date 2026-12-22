<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import type { InventoryBatch, InventoryIssue } from '../../api/inventory';
import {
  approveInventoryBatch,
  getInventoryApprovals,
  getInventoryBatch,
  getInventoryCalibrations,
  getInventoryIssues,
  getInventoryStagingRows,
  rejectInventoryBatch,
  saveInventoryCalibration,
  submitInventoryBatch,
  withdrawInventoryBatch,
} from '../../api/inventory';
import { useTalentStore } from '../../stores/talent';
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
  batchStatusTag,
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
  shortHash,
} from '../../components/talent/inventory/inventoryMeta';
import type { CalibrationItem, TagType } from '../../components/talent/inventory/inventoryMeta';

const route = useRoute();
const router = useRouter();
const talentStore = useTalentStore();

const batchId = computed(() => Number(route.params.id));
const batch = ref<InventoryBatch | null>(null);
const batchLoading = ref(false);
const batchError = ref('');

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
  const totalPages = Math.min(Math.ceil((first.total ?? 0) / EMP_PAGE_SIZE), 200);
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
    if (!keepSelection || !selectedRow.value) {
      const first = displayedEmployees.value[0];
      if (first) selectEmployee(first);
      else clearSelection();
    }
  } catch (err) {
    employeeRows.value = [];
    empError.value = errText(err);
  } finally {
    empLoading.value = false;
  }
}

function applyEmpSearch(): void {
  empKeywordApplied.value = empKeywordInput.value.trim();
  empPage.value = 1;
  void loadEmployees(false);
}

function onOnlyCalibratedChange(): void {
  empPage.value = 1;
  void loadEmployees(true);
}

function onEmpPageChange(nextPage: number): void {
  empPage.value = nextPage;
  void loadEmployees(false);
}

function empMetaLine(row: Record<string, unknown>): string {
  const org = asText(rowField(row, ['org_name', 'orgName', 'org_code'], ['部门名称', '部门编码']), '');
  const pos = asText(rowField(row, ['position_name', 'positionName', 'position_code'], ['岗位名称', '岗位编码']), '');
  const level = asText(rowField(row, ['job_level', 'jobLevel'], ['职级', 'job_level']), '');
  return [org, pos, level].filter(Boolean).join(' · ') || '部门/岗位信息见原始字段';
}

function empPerf(row: Record<string, unknown>): string {
  return asText(rowField(row, ['performance_rating', 'performanceRating'], ['绩效等级']), '-');
}

function empPotential(row: Record<string, unknown>): string {
  return asText(rowField(row, ['potential_level', 'potentialLevel'], ['潜力等级']), '-');
}

async function loadCalibrations(): Promise<void> {
  calibsLoading.value = true;
  calibsError.value = '';
  try {
    const res = await getInventoryCalibrations(batchId.value);
    calibrations.value = asArray<Record<string, unknown>>(res).map(normalizeCalibration);
  } catch (err) {
    calibsError.value = errText(err);
  } finally {
    calibsLoading.value = false;
  }
}

// ---------------- 中栏员工相关线索与项目 ----------------
const relatedIssues = ref<InventoryIssue[]>([]);
const issuesLoading = ref(false);
const issuesLoadError = ref('');

const employeeProjects = ref<Record<string, unknown>[]>([]);
const projectsLoading = ref(false);
let projectCache: Record<string, unknown>[] | null = null;
let issueCache: InventoryIssue[] | null = null;

async function loadSelectedAuxiliary(row: Record<string, unknown>): Promise<void> {
  const empNo = rowEmployeeNo(row);
  const rowId = numOrNull(row.id);
  issuesLoading.value = true;
  issuesLoadError.value = '';
  projectsLoading.value = true;
  try {
    if (!issueCache) {
      const collected: InventoryIssue[] = [];
      let page = 1;
      for (; page <= 30; page++) {
        const res = await getInventoryIssues(batchId.value, { page, pageSize: 100 });
        collected.push(...asArray<InventoryIssue>(res.items));
        if (collected.length >= (res.total ?? 0) || (res.items?.length ?? 0) === 0) break;
      }
      issueCache = collected;
    }
    relatedIssues.value = issueCache.filter((issue) => {
      if (empNo && asText(issue.bizKey) === empNo) return true;
      if (rowId !== null && numOrNull(issue.stagingRowId) === rowId) return true;
      const related = asArray(issue.relatedRowIds).map((v) => numOrNull(v));
      return rowId !== null && related.includes(rowId);
    });
  } catch (err) {
    relatedIssues.value = [];
    issuesLoadError.value = errText(err);
  } finally {
    issuesLoading.value = false;
  }

  try {
    if (!projectCache) {
      const collected: Record<string, unknown>[] = [];
      for (let page = 1; page <= 30; page++) {
        const res = await getInventoryStagingRows(batchId.value, {
          entityType: 'PROJECT',
          pageSize: 100,
          page,
        });
        collected.push(...asArray<Record<string, unknown>>(res.items));
        if (collected.length >= (res.total ?? 0) || (res.items?.length ?? 0) === 0) break;
      }
      projectCache = collected;
    }
    employeeProjects.value = projectCache.filter((p) => {
      const pEmp = asText(
        pickFirst(asRecord(p.parsedJson), ['employee_no', 'employeeNo']) ??
          pickFirst(asRecord(p.rawJson), ['员工工号', '工号', 'employee_no']),
      ).trim();
      return empNo !== '' && pEmp === empNo;
    });
  } catch {
    employeeProjects.value = [];
  } finally {
    projectsLoading.value = false;
  }
}

// ---------------- 右栏校准表单 ----------------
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
  const perf =
    saved?.basePerf ??
    normalizePerf(rowField(row, ['performance_rating', 'performanceRating'], ['绩效等级', 'performance_rating']));
  const potential =
    saved?.basePotential ??
    normalizePotential(rowField(row, ['potential_level', 'potentialLevel'], ['潜力等级', 'potential_level']));
  const readiness =
    saved?.baseReadiness ??
    normalizeReadiness(rowField(row, ['readiness', 'successor_readiness'], ['上岗准备度']));
  return { perf, potential, readiness };
});

function resetCalibForm(): void {
  const saved = selectedCalibration.value;
  const base = selectedBase.value;
  calibForm.proposedPerf = saved?.proposedPerf ?? base.perf ?? '';
  calibForm.proposedPotential = saved?.proposedPotential ?? base.potential ?? '';
  calibForm.proposedReadiness = saved?.proposedReadiness ?? base.readiness ?? '';
  calibForm.reasonCode = saved?.reasonCode ?? '';
  calibForm.reasonDetail = saved?.reasonDetail ?? '';
  calibForm.evidenceNote = saved?.evidenceNote ?? '';
  calibSaveError.value = '';
}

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
  if (!hasChanges.value) return [];
  const items: string[] = [];
  if (!calibForm.reasonCode) items.push('请选择校准理由分类 reasonCode');
  if (reasonDetailLen.value < 10) items.push(`校准理由说明 reasonDetail 需 ≥10 字（当前 ${reasonDetailLen.value} 字）`);
  if (evidenceNoteLen.value < 10) items.push(`依据材料说明 evidenceNote 需 ≥10 字（当前 ${evidenceNoteLen} 字）`);
  return items;
});

const isEditableStatus = computed(() =>
  !isLocked.value && ['CALIBRATING', 'DATA_CHECKED', 'REJECTED'].includes(batch.value?.status ?? ''),
);
const canEditForm = computed(() => canCalibrate.value && isEditableStatus.value);
const canSaveForm = computed(() => canEditForm.value && hasChanges.value && formMissingItems.value.length === 0);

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

const selectedRawEntries = computed<Array<{ key: string; value: string }>>(() => {
  if (!selectedRow.value) return [];
  return Object.entries(asRecord(selectedRow.value.rawJson)).map(([key, value]) => ({
    key,
    value: value === null || value === undefined ? '' : typeof value === 'string' ? value : String(value),
  }));
});

function selectEmployee(row: Record<string, unknown>): void {
  selectedRow.value = row;
  resetCalibForm();
  void loadSelectedAuxiliary(row);
}

function clearSelection(): void {
  selectedRow.value = null;
  relatedIssues.value = [];
  employeeProjects.value = [];
  resetCalibForm();
}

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
    resetCalibForm();
    calibSavedTip.value = '校准草稿已保存（仅保存为校准草案，审批通过前不影响正式评价）。';
    ElMessage.success('校准草稿保存成功');
  } catch (err) {
    calibSaveError.value = errText(err);
    if (errCode(err) === 40004 || errCode(err) === 45010) {
      void refreshBatch();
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
  hashShort: string;
  hashFull: string;
  rawAction: string;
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
      rawAction: action,
      actionLabel: meta.label,
      tagType: meta.tagType,
      transitionText: `${fromStatus ? batchStatusLabel(fromStatus) : '-'} → ${toStatus ? batchStatusLabel(toStatus) : '-'}`,
      operatorText: asText(item.operatorName) || (numOrNull(item.operatorId) !== null ? `用户 #${item.operatorId}` : '系统记录'),
      rolesText: roles.join(' / '),
      comment: asText(item.comment),
      createdAtText: fmtDateTime(item.createdAt ?? item.ca),
      revisionText: rev !== null ? `R${rev}` : '',
      hashShort: shortHash(hashFull, 12),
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
    approvalsError.value = errText(err);
  } finally {
    approvalsLoading.value = false;
  }
}

const submitBlockReasons = computed<string[]>(() => {
  const b = batch.value;
  if (!b) return ['批次信息未加载'];
  const reasons: string[] = [];
  if (b.currentRevision < 1) reasons.push('当前修订版为 R0，尚未导入员工底表材料');
  if ((b.blockerCount ?? 0) > 0) reasons.push(`仍有 ${b.blockerCount} 个阻断问题（BLOCKER）未消除`);
  if ((b.openWarningCount ?? 0) > 0) reasons.push(`仍有 ${b.openWarningCount} 个提示（WARNING）未填写核实说明`);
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
  if (errCode(err) === 40004 || errCode(err) === 45020 || errCode(err) === 45025) {
    void refreshBatch();
    void loadApprovals();
  }
}

async function doSubmit(): Promise<void> {
  if (!batch.value || actionSubmitting.value) return;
  actionError.value = '';
  actionSubmitting.value = true;
  try {
    await submitInventoryBatch(batchId.value, batch.value.version, actionComment.value.trim() || undefined);
    ElMessage.success('已提交审批，批次进入待审批锁定状态');
    actionComment.value = '';
    await Promise.all([refreshBatch(), loadApprovals(), loadCalibrations()]);
  } catch (err) {
    handleApprovalError(err);
  } finally {
    actionSubmitting.value = false;
  }
}

async function doWithdraw(): Promise<void> {
  if (!batch.value || actionSubmitting.value) return;
  actionError.value = '';
  actionSubmitting.value = true;
  try {
    await withdrawInventoryBatch(batchId.value, actionComment.value.trim() || undefined);
    ElMessage.success('已撤回审批申请，批次恢复为校准中状态，可继续修改');
    actionComment.value = '';
    await Promise.all([refreshBatch(), loadApprovals(), loadCalibrations(), loadEmployees(true)]);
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
  const n = numOrNull(b?.employeeRowCount) ?? (empTotal.value > 0 ? empTotal.value : null);
  if (n !== null) {
    return `将把本批 ${n} 名员工的评价以当前校准后结果写入正式评价快照，且不可在系统内直接改删。`;
  }
  return '将把本批次员工底表内全部员工的评价以当前校准后结果写入正式评价快照，且不可在系统内直接改删。';
});

function openApproveDialog(): void {
  if (isSelfSubmitter.value) {
    ElMessage.warning('您是提交人，禁止自审');
    return;
  }
  approveComment.value = actionComment.value;
  approveError.value = '';
  approveDialogVisible.value = true;
}

async function doApprove(): Promise<void> {
  if (!batch.value || isSelfSubmitter.value || actionSubmitting.value) return;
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
    await Promise.all([refreshBatch(), loadApprovals(), loadCalibrations()]);
  } catch (err) {
    approveError.value = errText(err);
    if (errCode(err) === 40004 || errCode(err) === 45025) {
      await refreshBatch();
      await loadApprovals();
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
  if (!batch.value || isSelfSubmitter.value || !rejectValid.value || actionSubmitting.value) return;
  rejectError.value = '';
  actionSubmitting.value = true;
  try {
    await rejectInventoryBatch(batchId.value, batch.value.version, rejectComment.value.trim());
    ElMessage.success('已驳回该批次，提交人修改后可重新提交');
    rejectDialogVisible.value = false;
    actionComment.value = '';
    await Promise.all([refreshBatch(), loadApprovals()]);
  } catch (err) {
    rejectError.value = errText(err);
    if (errCode(err) === 40004 || errCode(err) === 45025) {
      await refreshBatch();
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

function prettyJson(value: unknown): string {
  try {
    return JSON.stringify(value ?? {}, null, 2);
  } catch {
    return String(value);
  }
}

async function initLoad(): Promise<void> {
  const b = await refreshBatch();
  if (b) {
    await Promise.all([loadEmployees(true), loadCalibrations(), loadApprovals()]);
    if (!selectedRow.value && displayedEmployees.value.length > 0) {
      selectEmployee(displayedEmployees.value[0]);
    } else if (selectedRow.value) {
      resetCalibForm();
    }
  }
}

function handleFullRefresh(): void {
  void initLoad();
}

watch(batchId, () => {
  selectedRow.value = null;
  projectCache = null;
  issueCache = null;
});

onMounted(async () => {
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

    <template v-else>
      <!-- 正式生效绿色横幅 -->
      <div v-if="batch?.status === 'APPROVED'" class="approved-banner" data-testid="approved-banner">
        <el-alert type="success" :closable="false" show-icon title="本批次已审批生效，正式评价已写入不可改快照">
          <p class="banner-desc">
            本批次已于 {{ fmtDateTime(batch.approvedAt) }} 审批生效<span v-if="batch.approvedBy">（批准人 ID：<span class="zpy-num">{{ batch.approvedBy }}</span>）</span>，正式评价已写入不可改快照；发展建议仅引用正式生效评价，不使用未生效校准草稿。您可前往员工发展模块使用正式评价。
          </p>
          <el-button v-if="canViewDev" size="small" type="success" class="go-dev-btn" data-testid="go-dev-btn" @click="goDevelopment">
            前往员工发展模块
          </el-button>
        </el-alert>
      </div>

      <el-alert
        v-else-if="batch?.status === 'PENDING_APPROVAL'"
        type="info"
        :closable="false"
        show-icon
        class="status-banner"
        title="批次待审批锁定中：校准表单、材料上传与异常确认均已锁定"
        description="如需调整材料或校准内容，请由提交人或 HR 负责人点击下方「撤回申请」，或在有权限时由其他审批人处理。"
      />

      <el-alert
        v-else-if="batch?.status === 'REJECTED'"
        type="warning"
        :closable="false"
        show-icon
        class="status-banner"
        title="本批次审批已被驳回，可修改校准或重新上传材料后再次提交"
        :description="batch.rejectReason ? `驳回原因：${batch.rejectReason}` : undefined"
      />

      <el-alert
        v-if="isSelfSubmitter"
        type="warning"
        :closable="false"
        show-icon
        class="status-banner self-review-tip"
        title="您是提交人，禁止自审"
        description="您是本批次的提交人，根据职责分离规则不能审批本人提交的批次；审批按钮已禁用（服务端亦会硬拦 45022）。"
        data-testid="self-approve-warning"
      />

      <!-- 三栏工作区 -->
      <div class="calib-three-col">
        <!-- 左栏：员工列表 -->
        <section class="zpy-card emp-list-panel" data-testid="emp-list-panel">
          <div class="panel-head">
            <h3 class="card-title">员工底表列表</h3>
            <span class="zpy-eyebrow">已校准 <b class="zpy-num">{{ calibratedCount }}</b> 人</span>
          </div>

          <div class="emp-filter-box">
            <div class="emp-search-row">
              <el-input
                v-model="empKeywordInput"
                size="small"
                placeholder="按工号 / 姓名搜索"
                clearable
                class="emp-search-input"
                data-testid="emp-search-input"
                @keyup.enter="applyEmpSearch"
                @clear="applyEmpSearch"
              />
              <el-button size="small" type="primary" plain data-testid="emp-search-btn" @click="applyEmpSearch">搜索</el-button>
            </div>
            <el-checkbox v-model="onlyCalibrated" class="only-calibrated-check" data-testid="only-calibrated-check" @change="onOnlyCalibratedChange">
              仅看已被校准员工
            </el-checkbox>
          </div>

          <el-alert v-if="calibsError" type="warning" :closable="false" class="small-alert" :title="`校准列表读取失败：${calibsError}`" />

          <div v-loading="empLoading" class="emp-list-scroll">
            <el-alert
              v-if="empError"
              type="error"
              :title="empError"
              :closable="false"
              show-icon
              class="small-alert"
              data-testid="emp-list-error"
            >
              <el-button size="small" @click="loadEmployees(true)">重试</el-button>
            </el-alert>

            <template v-else-if="displayedEmployees.length > 0">
              <button
                v-for="row in displayedEmployees"
                :key="asText(row.id) || rowEmployeeNo(row)"
                type="button"
                class="emp-list-item"
                :class="{ 'is-active': selectedRow && asText(selectedRow.id) === asText(row.id) }"
                :data-testid="`emp-item-${rowEmployeeNo(row)}`"
                @click="selectEmployee(row)"
              >
                <div class="emp-item-top">
                  <span class="emp-no zpy-num">{{ rowEmployeeNo(row) || '（工号缺失）' }}</span>
                  <span class="emp-name">{{ rowDisplayName(row) || '未填姓名' }}</span>
                  <el-tag v-if="calibMap.has(rowEmployeeNo(row))" size="small" type="success" effect="plain" class="calib-flag-tag">
                    已校准
                  </el-tag>
                </div>
                <div class="emp-item-meta">{{ empMetaLine(row) }}</div>
                <div class="emp-item-bottom">
                  <span class="zpy-eyebrow">绩效 {{ empPerf(row) }} / 潜力 {{ empPotential(row) }}</span>
                  <el-tag v-if="numOrZero(row.relatedIssueCount) > 0" size="small" type="warning" effect="plain">
                    {{ row.relatedIssueCount }} 条线索
                  </el-tag>
                </div>
              </button>
            </template>

            <el-empty
              v-else-if="!empLoading"
              :description="onlyCalibrated ? '当前数据范围内暂无已校准员工（或当前筛选条件下无匹配）' : '暂无员工底表暂存行，请先前往「材料与规则检查」导入员工底表'"
              :image-size="80"
              data-testid="emp-list-empty"
            >
              <el-button v-if="!onlyCalibrated" size="small" type="primary" @click="goImport">前往导入材料</el-button>
            </el-empty>
          </div>

          <div class="emp-pager">
            <template v-if="!onlyCalibrated">
              <el-button size="small" :disabled="empPage <= 1 || empLoading" @click="onEmpPageChange(empPage - 1)">上一页</el-button>
              <span class="zpy-eyebrow zpy-num">第 {{ empPage }} 页 / 共 {{ empTotal }} 行</span>
              <el-button size="small" :disabled="empPage * EMP_PAGE_SIZE >= empTotal || empLoading" @click="onEmpPageChange(empPage + 1)">
                下一页
              </el-button>
            </template>
            <span v-else class="zpy-eyebrow">已跨分页筛选全部已校准员工，共 {{ displayedEmployees.length }} 人</span>
          </div>
        </section>

        <!-- 中栏：员工原始档案与已存校准 -->
        <section class="zpy-card emp-detail-panel" data-testid="emp-detail-panel">
          <template v-if="selectedRow">
            <div class="detail-header">
              <div>
                <div class="detail-name-line">
                  <h3 class="detail-emp-name">{{ rowDisplayName(selectedRow) || '未填姓名' }}</h3>
                  <span class="detail-emp-no zpy-num">{{ selectedEmployeeNo || '-' }}</span>
                </div>
                <div class="cell-sub">{{ empMetaLine(selectedRow) }}</div>
              </div>
              <el-tag size="small" effect="plain" type="info">暂存行 #{{ selectedRow.id }}</el-tag>
            </div>

            <div class="zpy-eyebrow source-loc">
              来源：{{ selectedRow.sheetName || '-' }} · 含表头第 {{ selectedRow.rowIndex ?? '-' }} 行
            </div>

            <div class="detail-section">
              <div class="section-caption">原始底表字段（rawJson 原值）</div>
              <table v-if="selectedRawEntries.length > 0" class="kv-table">
                <tbody>
                  <tr v-for="entry in selectedRawEntries" :key="entry.key">
                    <td class="kv-key">{{ entry.key }}</td>
                    <td class="kv-value">{{ entry.value === '' ? '（空）' : entry.value }}</td>
                  </tr>
                </tbody>
              </table>
              <el-empty v-else description="rawJson 为空" :image-size="48" />
            </div>

            <el-collapse class="json-collapse">
              <el-collapse-item title="查看解析后字段（parsedJson）" name="parsed">
                <pre class="json-pre">{{ prettyJson(selectedRow.parsedJson) }}</pre>
              </el-collapse-item>
            </el-collapse>

            <div class="detail-section">
              <div class="section-caption">已存校准草稿（当前修订版 R{{ batch?.currentRevision ?? 0 }}）</div>
              <div v-if="selectedCalibration" class="saved-calib-card">
                <div class="saved-grid">
                  <div class="saved-cell">
                    <div class="zpy-eyebrow">绩效 base → proposed</div>
                    <div class="zpy-num saved-val">
                      {{ selectedCalibration.basePerf || '-' }} → <b>{{ selectedCalibration.proposedPerf || '不调整' }}</b>
                    </div>
                  </div>
                  <div class="saved-cell">
                    <div class="zpy-eyebrow">潜力 base → proposed</div>
                    <div class="zpy-num saved-val">
                      {{ potentialLabel(selectedCalibration.basePotential) }} → <b>{{ selectedCalibration.proposedPotential ? potentialLabel(selectedCalibration.proposedPotential) : '不调整' }}</b>
                    </div>
                  </div>
                  <div class="saved-cell">
                    <div class="zpy-eyebrow">准备度 base → proposed</div>
                    <div class="saved-val-text">
                      {{ readinessLabel(selectedCalibration.baseReadiness) }} → {{ selectedCalibration.proposedReadiness ? readinessLabel(selectedCalibration.proposedReadiness) : '不调整' }}
                    </div>
                  </div>
                </div>
                <div class="saved-meta-row">
                  <el-tag size="small" type="success" effect="light">{{ reasonCodeLabel(selectedCalibration.reasonCode) }}</el-tag>
                  <span class="zpy-eyebrow">校准版本 v<span class="zpy-num">{{ selectedCalibration.version }}</span> · {{ fmtDateTime(selectedCalibration.updatedAt) }}</span>
                </div>
                <div class="saved-text"><b>理由说明：</b>{{ selectedCalibration.reasonDetail || '-' }}</div>
                <div class="saved-text"><b>依据材料：</b>{{ selectedCalibration.evidenceNote || '-' }}</div>
              </div>
              <div v-else class="soft-panel no-calib-box">该员工当前修订版尚未保存校准草稿</div>
            </div>

            <div class="detail-section">
              <div class="section-caption">相关规则异常与线索</div>
              <div v-loading="issuesLoading">
                <el-alert v-if="issuesLoadError" type="warning" :title="issuesLoadError" :closable="false" class="small-alert" />
                <template v-else-if="relatedIssues.length > 0">
                  <div v-for="issue in relatedIssues" :key="issue.id" class="related-issue-item">
                    <div class="ri-top">
                      <el-tag size="small" :type="severityTag(issue.severity)">{{ severityLabel(issue.severity) }}</el-tag>
                      <span class="zpy-num ri-code">{{ issue.ruleCode }}</span>
                      <span class="zpy-eyebrow">{{ ruleNameLabel(issue.ruleCode) }}</span>
                    </div>
                    <div class="ri-detail">{{ issue.detail }}</div>
                  </div>
                </template>
                <div v-else class="zpy-eyebrow related-empty">未检索到直接关联该员工的异常记录（汇总类比例异常见分析页）</div>
              </div>
            </div>

            <div class="detail-section" v-loading="projectsLoading">
              <div class="section-caption">项目经历与历练摘要</div>
              <template v-if="employeeProjects.length > 0">
                <div v-for="(p, idx) in employeeProjects" :key="idx" class="project-item">
                  <div class="project-name">{{ projectField(p, ['project_name', 'projectName', '项目名称']) }}</div>
                  <div class="zpy-eyebrow">
                    角色：{{ projectField(p, ['role_in_project', 'roleInProject', '承担角色']) }} ·
                    周期：{{ projectField(p, ['start_date', 'startDate', '开始日期']) }} ~ {{ projectField(p, ['end_date', 'endDate', '结束日期']) }}
                  </div>
                </div>
              </template>
              <div v-else class="zpy-eyebrow related-empty">本批次未导入该员工的项目经历记录</div>
            </div>

            <div v-if="canViewDev && selectedDevEmployeeId" class="detail-footer-link">
              <el-button size="small" plain type="primary" @click="goEmployeeDevelopment">查看该员工发展详情</el-button>
            </div>
          </template>

          <el-empty v-else description="请从左侧员工列表选择一名员工查看档案与校准详情" :image-size="96" data-testid="emp-detail-empty" />
        </section>

        <!-- 右栏：校准表单 -->
        <section class="zpy-card calib-form-panel" data-testid="calib-form-panel">
          <div class="panel-head">
            <h3 class="card-title">人工校准表单</h3>
            <el-tag v-if="hasChanges" size="small" type="warning" effect="light">有未保存改动</el-tag>
            <el-tag v-else size="small" type="info" effect="plain">未调整评价</el-tag>
          </div>

          <el-alert v-if="!canCalibrate" type="info" :closable="false" show-icon class="form-banner" title="当前账号无校准编辑权限（inv:calibrate），表单只读展示" />
          <el-alert v-else-if="!isEditableStatus && batch" type="warning" :closable="false" show-icon class="form-banner" :title="`当前批次状态「${batchStatusLabel(batch.status)}」不可编辑校准草稿（需为已规则校验、校准中或驳回后修改状态）`" />

          <template v-if="selectedRow">
            <el-form label-position="top" class="calib-form" @submit.prevent>
              <el-form-item>
                <template #label>
                  <div class="field-label-row">
                    <span>拟调整绩效（proposedPerf）</span>
                    <span class="base-badge">原值：{{ selectedBase.perf || '未填' }}</span>
                  </div>
                </template>
                <el-select
                  v-model="calibForm.proposedPerf"
                  clearable
                  placeholder="不调整该项（保持原值）"
                  class="calib-select perf-select"
                  :disabled="!canEditForm"
                  data-testid="proposed-perf-select"
                >
                  <el-option v-for="opt in PERF_OPTIONS" :key="opt.value" :label="opt.label" :value="opt.value" />
                </el-select>
              </el-form-item>

              <el-form-item>
                <template #label>
                  <div class="field-label-row">
                    <span>拟调整潜力（proposedPotential）</span>
                    <span class="base-badge">原值：{{ potentialLabel(selectedBase.potential) }}</span>
                  </div>
                </template>
                <el-select
                  v-model="calibForm.proposedPotential"
                  clearable
                  placeholder="不调整该项（保持原值）"
                  class="calib-select potential-select"
                  :disabled="!canEditForm"
                  data-testid="proposed-potential-select"
                >
                  <el-option v-for="opt in POTENTIAL_OPTIONS" :key="opt.value" :label="opt.label" :value="opt.value" />
                </el-select>
              </el-form-item>

              <el-form-item>
                <template #label>
                  <div class="field-label-row">
                    <span>拟调整上岗准备度（proposedReadiness）</span>
                    <span class="base-badge">原值：{{ selectedBase.readiness ? readinessLabel(selectedBase.readiness) : '无后备记录' }}</span>
                  </div>
                </template>
                <el-select
                  v-model="calibForm.proposedReadiness"
                  clearable
                  placeholder="不调整该项（保持原值）"
                  class="calib-select readiness-select"
                  :disabled="!canEditForm"
                  data-testid="proposed-readiness-select"
                >
                  <el-option v-for="opt in READINESS_OPTIONS" :key="opt.value" :label="opt.label" :value="opt.value" />
                </el-select>
              </el-form-item>

              <!-- 原值 → 拟调整值 对比与九宫格预览 -->
              <div class="compare-preview-box" :class="{ 'has-change': hasChanges }">
                <div class="compare-row">
                  <span>绩效</span>
                  <b class="zpy-num">{{ selectedBase.perf || '-' }}</b>
                  <span class="arrow">→</span>
                  <b class="zpy-num" :class="{ 'changed-val': perfChanged }">{{ effPerf || '-' }}</b>
                </div>
                <div class="compare-row">
                  <span>潜力</span>
                  <b>{{ potentialLabel(selectedBase.potential) }}</b>
                  <span class="arrow">→</span>
                  <b :class="{ 'changed-val': potentialChanged }">{{ potentialLabel(effPotential) }}</b>
                </div>
                <div class="compare-row">
                  <span>准备度</span>
                  <span class="small-val">{{ readinessLabel(selectedBase.readiness) }}</span>
                  <span class="arrow">→</span>
                  <span class="small-val" :class="{ 'changed-val': readinessChanged }">{{ readinessLabel(effReadiness) }}</span>
                </div>
                <div class="nine-move-preview">
                  <div class="zpy-eyebrow">九宫格格位预览</div>
                  <div class="nine-move-text">
                    <span>{{ nineBoxMovePreview.fromText }}</span>
                    <span class="arrow"> → </span>
                    <b :class="{ 'changed-val': nineBoxMovePreview.moved }">{{ nineBoxMovePreview.toText }}</b>
                    <el-tag v-if="nineBoxMovePreview.moved" size="small" type="warning" effect="plain" class="move-tag">格位移动</el-tag>
                  </div>
                </div>
              </div>

              <el-divider class="form-divider" content-position="left">
                校准依据{{ hasChanges ? '（必填）' : '（有改动时必填）' }}
              </el-divider>

              <el-form-item label="校准理由分类（reasonCode）" :required="hasChanges">
                <el-select
                  v-model="calibForm.reasonCode"
                  clearable
                  placeholder="请选择校准理由分类（5 类枚举）"
                  class="calib-select reason-code-select"
                  :disabled="!canEditForm"
                  data-testid="reason-code-select"
                >
                  <el-option v-for="opt in REASON_CODE_OPTIONS" :key="opt.value" :label="opt.label" :value="opt.value" />
                </el-select>
              </el-form-item>

              <el-form-item label="校准理由说明（reasonDetail，≥10 字）" :required="hasChanges">
                <el-input
                  v-model="calibForm.reasonDetail"
                  type="textarea"
                  :rows="3"
                  maxlength="1000"
                  placeholder="请说明调整该员工评价的具体事实理由（至少 10 个字）"
                  :disabled="!canEditForm"
                  class="reason-detail-input"
                  data-testid="reason-detail-input"
                />
                <div class="char-count-row zpy-eyebrow" :class="{ 'is-error': hasChanges && reasonDetailLen < 10 }">
                  已输入 <span class="zpy-num">{{ reasonDetailLen }}</span> 字（至少 10 字）
                </div>
              </el-form-item>

              <el-form-item label="依据材料说明（evidenceNote，≥10 字）" :required="hasChanges">
                <el-input
                  v-model="calibForm.evidenceNote"
                  type="textarea"
                  :rows="3"
                  maxlength="1000"
                  placeholder="请写明依据的项目材料、考核记录或校准讨论纪要要点（至少 10 个字）"
                  :disabled="!canEditForm"
                  class="evidence-note-input"
                  data-testid="evidence-note-input"
                />
                <div class="char-count-row zpy-eyebrow" :class="{ 'is-error': hasChanges && evidenceNoteLen < 10 }">
                  已输入 <span class="zpy-num">{{ evidenceNoteLen }}</span> 字（至少 10 字）
                </div>
              </el-form-item>
            </el-form>

            <!-- 保存预检提示 -->
            <div class="form-precheck-hints">
              <div v-if="!hasChanges" class="hint-item hint-neutral" data-testid="no-change-hint">
                未修改任何评价维度，无需保存校准草稿。
              </div>
              <template v-else-if="formMissingItems.length > 0">
                <div v-for="(msg, idx) in formMissingItems" :key="idx" class="hint-item hint-warning">• {{ msg }}</div>
              </template>
              <div v-else class="hint-item hint-ok">已满足校准保存校验，可点击保存提交校准草稿。</div>
            </div>

            <el-alert v-if="calibSaveError" type="error" :title="calibSaveError" :closable="true" show-icon class="form-alert" data-testid="calib-save-error" @close="calibSaveError = ''" />
            <el-alert v-if="calibSavedTip" type="success" :title="calibSavedTip" :closable="true" show-icon class="form-alert" @close="calibSavedTip = ''" />

            <div class="form-submit-row">
              <el-button
                type="primary"
                class="save-calibration-btn"
                data-testid="save-calibration-btn"
                :disabled="!canSaveForm"
                :loading="savingCalibration"
                @click="saveCalibration"
              >
                保存校准草稿
              </el-button>
              <el-button :disabled="!canEditForm || savingCalibration" @click="resetCalibForm">还原为已存值</el-button>
            </div>
          </template>

          <el-empty v-else description="请先选择左侧员工后再填写校准表单" :image-size="80" />
        </section>
      </div>

      <!-- 底部审批流转面板 -->
      <section class="zpy-card approval-panel" data-testid="approval-panel">
        <div class="card-header approval-header">
          <div>
            <h3 class="card-title">审批流转与操作</h3>
            <p class="card-sub-desc">提交 → 审批人批准 / 驳回，或提交人撤回；审批流水只追加不可修改，批准后写入正式评价快照。</p>
          </div>
          <div class="approval-status-right">
            <span class="zpy-eyebrow">当前状态</span>
            <el-tag :type="batchStatusTag(batch?.status)" effect="light">{{ batchStatusLabel(batch?.status) }}</el-tag>
            <el-button size="small" :loading="approvalsLoading" data-testid="refresh-approvals-btn" @click="loadApprovals">刷新审批记录</el-button>
          </div>
        </div>

        <div class="approval-body-grid">
          <!-- 左：审批流水时间线 -->
          <div class="timeline-col">
            <div v-loading="approvalsLoading">
              <el-alert v-if="approvalsError" type="error" :title="approvalsError" :closable="false" show-icon class="section-alert">
                <el-button size="small" @click="loadApprovals">重试</el-button>
              </el-alert>
              <el-timeline v-else-if="approvalItems.length > 0" class="approval-timeline" data-testid="approval-timeline">
                <el-timeline-item
                  v-for="item in approvalItems"
                  :key="item.key"
                  :type="item.tagType"
                  :timestamp="item.createdAtText"
                  placement="top"
                >
                  <div class="timeline-card">
                    <div class="timeline-head">
                      <el-tag size="small" :type="item.tagType" effect="light">{{ item.actionLabel }}</el-tag>
                      <span class="timeline-transition">{{ item.transitionText }}</span>
                      <span v-if="item.revisionText" class="zpy-num timeline-rev">{{ item.revisionText }}</span>
                    </div>
                    <div class="timeline-operator">
                      操作人：<b>{{ item.operatorText }}</b>
                      <span v-if="item.rolesText">（{{ item.rolesText }}）</span>
                    </div>
                    <p v-if="item.comment" class="timeline-comment">{{ item.comment }}</p>
                    <div v-if="item.hashShort" class="zpy-eyebrow hash-line" :title="`完整快照 Hash：${item.hashFull}`">
                      快照 Hash：<span class="zpy-num">{{ item.hashShort }}</span>
                    </div>
                  </div>
                </el-timeline-item>
              </el-timeline>
              <el-empty v-else description="暂无审批流水记录（尚未提交过审批）" :image-size="80" data-testid="approvals-empty" />
            </div>
          </div>

          <!-- 右：审批动作按钮区 -->
          <div class="actions-col">
            <div class="approver-meta-box">
              <div class="meta-line">
                提交人：
                <span v-if="batch?.submittedBy !== null && batch?.submittedBy !== undefined" class="zpy-num">用户 #{{ batch.submittedBy }}</span>
                <span v-else class="zpy-eyebrow">尚未提交</span>
              </div>
              <div class="meta-line">
                校准草稿数：<b class="zpy-num">{{ calibrations.length }}</b> 人
              </div>
              <div v-if="batch?.approvedBy" class="meta-line">
                批准人 ID：<span class="zpy-num">{{ batch.approvedBy }}</span> · {{ fmtDateTime(batch.approvedAt) }}
              </div>
            </div>

            <el-form label-position="top" @submit.prevent>
              <el-form-item label="审批 / 提交意见（选填）">
                <el-input
                  v-model="actionComment"
                  type="textarea"
                  :rows="2"
                  maxlength="500"
                  placeholder="填写提交说明或审批意见（随审批动作一并写入流水）"
                  class="action-comment-input"
                />
              </el-form-item>
            </el-form>

            <!-- 提交审批 -->
            <div v-if="canSubmitPerm && ['CALIBRATING', 'DATA_CHECKED', 'REJECTED'].includes(batch?.status ?? '')" class="action-btn-group">
              <el-button
                type="primary"
                class="submit-batch-btn"
                data-testid="submit-batch-btn"
                :disabled="submitBlockReasons.length > 0 || actionSubmitting"
                :loading="actionSubmitting"
                @click="doSubmit"
              >
                提交审批（锁定 R{{ batch?.currentRevision }}）
              </el-button>
              <ul v-if="submitBlockReasons.length > 0" class="precheck-reasons" data-testid="submit-block-reasons">
                <li v-for="(reason, idx) in submitBlockReasons" :key="idx">{{ reason }}</li>
              </ul>
              <el-button v-if="submitBlockReasons.length > 0" size="small" link type="primary" @click="goImport">
                前往材料与异常检查页处理
              </el-button>
            </div>

            <!-- 撤回申请 -->
            <div v-if="canShowWithdraw" class="action-btn-group">
              <el-button
                type="warning"
                plain
                class="withdraw-batch-btn"
                data-testid="withdraw-batch-btn"
                :loading="actionSubmitting"
                @click="doWithdraw"
              >
                撤回申请（恢复校准中）
              </el-button>
            </div>

            <!-- 审批通过 / 驳回 -->
            <div v-if="canApprovePerm && batch?.status === 'PENDING_APPROVAL'" class="action-btn-group approve-group">
              <el-button
                type="success"
                class="approve-batch-btn"
                data-testid="approve-batch-btn"
                :disabled="isSelfSubmitter || actionSubmitting"
                @click="openApproveDialog"
              >
                批准通过（写入正式评价快照）
              </el-button>
              <el-button
                type="danger"
                plain
                class="reject-batch-btn"
                data-testid="reject-batch-btn"
                :disabled="isSelfSubmitter || actionSubmitting"
                @click="openRejectDialog"
              >
                驳回批次
              </el-button>
            </div>

            <div v-if="batch?.status === 'APPROVED'" class="approved-readonly-note">
              批次已正式生效并锁定，不再允许提交、撤回或编辑。
            </div>
            <div v-else-if="!canSubmitPerm && !canApprovePerm && !canShowWithdraw" class="no-approval-perm-note zpy-eyebrow">
              当前账号仅有盘点查看权限，可查看左侧审批流水；提交需 inv:submit，审批需 inv:approve。
            </div>

            <el-alert
              v-if="actionError"
              type="error"
              :title="actionError"
              :closable="true"
              show-icon
              class="form-alert"
              data-testid="approval-action-error"
              @close="actionError = ''"
            >
              <el-button size="small" plain @click="refreshBatch(); loadApprovals()">刷新批次状态</el-button>
            </el-alert>
          </div>
        </div>
      </section>
    </template>

    <!-- 批准确认弹窗 -->
    <el-dialog
      v-model="approveDialogVisible"
      title="批准盘点批次确认"
      width="560px"
      :close-on-click-modal="false"
      class="approve-confirm-dialog"
      data-testid="approve-confirm-dialog"
    >
      <div class="approve-warning-box">
        <el-alert type="warning" :closable="false" show-icon title="批准后正式评价快照将立即生效且不可直接改删" :description="approveTargetText" />
      </div>
      <div class="approve-detail-grid">
        <div class="detail-cell">
          <div class="zpy-eyebrow">批次号</div>
          <div class="zpy-num">{{ batch?.batchNo }}</div>
        </div>
        <div class="detail-cell">
          <div class="zpy-eyebrow">锁定修订版 / 乐观锁</div>
          <div class="zpy-num">R{{ batch?.currentRevision }} / v{{ batch?.version }}</div>
        </div>
        <div class="detail-cell is-wide">
          <div class="zpy-eyebrow">提交快照 Hash 校验（submitSnapshotHash）</div>
          <div class="zpy-num hash-display">{{ submitSnapshotHashToSend || '由服务端校验当前批次存值' }}</div>
        </div>
        <div class="detail-cell">
          <div class="zpy-eyebrow">应用校准草稿人数</div>
          <div class="zpy-num">{{ calibrations.length }} 人</div>
        </div>
      </div>
      <p class="approve-irreversible-tip">
        系统将执行 CAS 版本与快照哈希复核，并在同一事务内写入不可改删的正式评价快照（official_evaluations）；发展建议后续仅引用该正式评价。本操作会记录审批流水与审计日志。
      </p>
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
          确认批准并写入正式快照
        </el-button>
      </template>
    </el-dialog>

    <!-- 驳回弹窗 -->
    <el-dialog
      v-model="rejectDialogVisible"
      title="驳回盘点批次"
      width="520px"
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
.section-gap {
  margin-bottom: 16px;
}

.status-banner {
  margin-bottom: 14px;
}

.approved-banner {
  margin-bottom: 14px;
}

.approved-banner :deep(.el-alert) {
  border: 1px solid rgba(46, 125, 91, 0.35);
  background: var(--zpy-success-soft);
  padding: 16px 20px;
}

.approved-banner :deep(.el-alert__title) {
  font-size: 16px;
  color: var(--zpy-success);
}

.banner-desc {
  margin: 6px 0 10px;
  font-size: 13px;
  line-height: 1.7;
  color: var(--zpy-ink);
}

.self-review-tip :deep(.el-alert__title) {
  font-weight: 700;
  font-size: 14px;
}

.calib-three-col {
  display: grid;
  grid-template-columns: 300px minmax(0, 1fr) minmax(360px, 400px);
  gap: 16px;
  align-items: start;
  margin-bottom: 16px;
}

.emp-list-panel,
.emp-detail-panel,
.calib-form-panel {
  padding: 16px;
}

.panel-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 12px;
}

.emp-filter-box {
  margin-bottom: 10px;
  padding-bottom: 10px;
  border-bottom: 1px solid var(--zpy-line);
}

.emp-search-row {
  display: flex;
  gap: 6px;
  margin-bottom: 8px;
}

.emp-search-input {
  flex: 1;
  min-width: 0;
}

.only-calibrated-check {
  height: auto;
}

.emp-list-scroll {
  max-height: 680px;
  min-height: 260px;
  overflow-y: auto;
  padding-right: 4px;
}

.emp-list-item {
  appearance: none;
  width: 100%;
  display: flex;
  flex-direction: column;
  gap: 5px;
  text-align: left;
  padding: 10px 12px;
  margin-bottom: 8px;
  border: 1px solid var(--zpy-line);
  border-radius: 10px;
  background: var(--zpy-surface);
  cursor: pointer;
  transition: border-color var(--zpy-dur-fast) var(--zpy-ease), background-color var(--zpy-dur-fast) var(--zpy-ease);
}

.emp-list-item:hover {
  border-color: var(--zpy-accent-line);
  background: var(--zpy-surface-2);
}

.emp-list-item.is-active {
  border-color: var(--zpy-accent);
  background: var(--zpy-accent-soft);
}

.emp-item-top {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}

.emp-no {
  font-size: 13px;
  font-weight: 600;
  color: var(--zpy-accent);
}

.emp-name {
  font-size: 13px;
  font-weight: 500;
  color: var(--zpy-ink);
}

.calib-flag-tag {
  margin-left: auto;
}

.emp-item-meta {
  font-size: 12px;
  color: var(--zpy-ink-2);
  line-height: 1.4;
}

.emp-item-bottom {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 6px;
}

.emp-pager {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
  margin-top: 10px;
  padding-top: 10px;
  border-top: 1px solid var(--zpy-line);
}

.emp-pager .el-button + .el-button {
  margin-left: 0;
}

.small-alert {
  margin-bottom: 8px;
}

.detail-header {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
}

.detail-name-line {
  display: flex;
  align-items: baseline;
  gap: 10px;
}

.detail-emp-name {
  margin: 0;
  font-size: 18px;
  font-weight: 600;
  color: var(--zpy-ink);
}

.detail-emp-no {
  font-size: 14px;
  color: var(--zpy-accent);
  font-weight: 600;
}

.cell-sub {
  margin-top: 4px;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.source-loc {
  margin: 8px 0 12px;
}

.detail-section {
  margin-top: 14px;
}

.section-caption {
  font-size: 13px;
  font-weight: 600;
  color: var(--zpy-ink);
  margin-bottom: 8px;
}

.kv-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 12px;
}

.kv-table td {
  border: 1px solid var(--zpy-line);
  padding: 6px 8px;
  vertical-align: top;
  word-break: break-word;
}

.kv-key {
  width: 34%;
  background: var(--zpy-surface-2);
  color: var(--zpy-ink-2);
}

.kv-value {
  color: var(--zpy-ink);
}

.json-collapse {
  margin-top: 12px;
}

.json-pre {
  margin: 0;
  padding: 10px;
  background: var(--zpy-surface-2);
  border-radius: 8px;
  font-family: var(--zpy-font-mono);
  font-size: 11px;
  line-height: 1.5;
  max-height: 240px;
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-all;
}

.saved-calib-card {
  padding: 12px;
  border: 1px solid rgba(46, 125, 91, 0.25);
  background: rgba(46, 125, 91, 0.04);
  border-radius: 10px;
}

.saved-grid {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.saved-val {
  margin-top: 2px;
  font-size: 14px;
  color: var(--zpy-ink);
}

.saved-val b {
  color: var(--zpy-success);
}

.saved-val-text {
  margin-top: 2px;
  font-size: 12px;
  color: var(--zpy-ink);
}

.saved-meta-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-top: 10px;
}

.saved-text {
  margin-top: 6px;
  font-size: 12px;
  color: var(--zpy-ink-2);
  line-height: 1.6;
  word-break: break-word;
}

.no-calib-box {
  padding: 10px 12px;
  font-size: 12px;
}

.related-issue-item {
  padding: 10px 12px;
  border: 1px solid var(--zpy-line);
  border-radius: 8px;
  margin-bottom: 8px;
  background: var(--zpy-surface-2);
}

.ri-top {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}

.ri-code {
  font-size: 11px;
  color: var(--zpy-ink);
  font-weight: 600;
}

.ri-detail {
  margin-top: 6px;
  font-size: 12px;
  color: var(--zpy-ink-2);
  line-height: 1.5;
}

.related-empty {
  line-height: 1.6;
}

.project-item {
  padding: 8px 10px;
  border: 1px solid var(--zpy-line);
  border-radius: 8px;
  margin-bottom: 6px;
}

.project-name {
  font-size: 13px;
  color: var(--zpy-ink);
  font-weight: 500;
}

.detail-footer-link {
  margin-top: 14px;
  padding-top: 12px;
  border-top: 1px dashed var(--zpy-line);
}

.form-banner {
  margin-bottom: 12px;
}

.field-label-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  width: 100%;
  gap: 8px;
}

.base-badge {
  font-size: 11px;
  color: var(--zpy-ink-3);
  font-weight: 400;
}

.calib-select {
  width: 100%;
}

.calib-form :deep(.el-form-item) {
  margin-bottom: 16px;
}

.compare-preview-box {
  padding: 12px;
  background: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: 10px;
  margin-bottom: 8px;
}

.compare-preview-box.has-change {
  border-color: var(--zpy-accent-line);
  background: var(--zpy-accent-soft);
}

.compare-row {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12px;
  color: var(--zpy-ink-2);
  margin-bottom: 6px;
}

.small-val {
  font-size: 11px;
}

.arrow {
  color: var(--zpy-ink-3);
}

.changed-val {
  color: var(--zpy-accent) !important;
}

.nine-move-preview {
  margin-top: 10px;
  padding-top: 8px;
  border-top: 1px dashed var(--zpy-line-strong);
}

.nine-move-text {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px;
  margin-top: 4px;
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.move-tag {
  margin-left: 6px;
}

.form-divider {
  margin: 18px 0 16px;
}

.char-count-row {
  width: 100%;
  margin-top: 4px;
  text-align: right;
}

.char-count-row.is-error {
  color: var(--zpy-danger);
}

.form-precheck-hints {
  margin: 4px 0 12px;
}

.hint-item {
  font-size: 12px;
  line-height: 1.6;
}

.hint-neutral {
  color: var(--zpy-ink-3);
}

.hint-warning {
  color: var(--zpy-warning);
}

.hint-ok {
  color: var(--zpy-success);
}

.form-alert {
  margin-bottom: 12px;
}

.form-alert :deep(.el-button) {
  margin-top: 6px;
}

.form-submit-row {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  margin-top: 8px;
}

.form-submit-row .el-button + .el-button {
  margin-left: 0;
}

/* 审批面板 */
.approval-panel {
  padding: 20px 22px 22px;
}

.card-sub-desc {
  margin: 5px 0 0;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.approval-header {
  margin-bottom: 16px;
}

.approval-status-right {
  display: flex;
  align-items: center;
  gap: 8px;
}

.approval-body-grid {
  display: grid;
  grid-template-columns: minmax(0, 1.25fr) minmax(340px, 1fr);
  gap: 24px;
  align-items: start;
}

.approval-timeline {
  padding-left: 4px;
}

.timeline-card {
  padding: 10px 14px;
  background: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: 10px;
}

.timeline-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.timeline-transition {
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.timeline-rev {
  font-size: 12px;
  color: var(--zpy-accent);
  font-weight: 600;
}

.timeline-operator {
  margin-top: 6px;
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.timeline-comment {
  margin: 6px 0 0;
  font-size: 13px;
  color: var(--zpy-ink);
  line-height: 1.6;
  word-break: break-word;
}

.hash-line {
  margin-top: 6px;
  cursor: help;
}

.approver-meta-box {
  padding: 12px 14px;
  background: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: 10px;
  margin-bottom: 14px;
}

.meta-line {
  font-size: 13px;
  color: var(--zpy-ink-2);
  line-height: 1.8;
}

.action-btn-group {
  margin-bottom: 14px;
}

.action-btn-group > .el-button {
  width: 100%;
  margin-left: 0 !important;
}

.approve-group {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.precheck-reasons {
  margin: 8px 0 4px;
  padding-left: 18px;
  font-size: 12px;
  color: var(--zpy-danger);
  line-height: 1.7;
}

.approved-readonly-note {
  padding: 10px 12px;
  background: var(--zpy-success-soft);
  color: var(--zpy-success);
  font-size: 13px;
  border-radius: 8px;
  margin-bottom: 12px;
}

.no-approval-perm-note {
  margin-top: 10px;
  line-height: 1.6;
}

.approve-detail-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 12px;
  margin: 14px 0;
}

.detail-cell {
  padding: 10px 12px;
  background: var(--zpy-surface-2);
  border-radius: 8px;
}

.detail-cell.is-wide {
  grid-column: 1 / -1;
}

.hash-display {
  font-size: 11px;
  word-break: break-all;
}

.approve-irreversible-tip {
  font-size: 12px;
  color: var(--zpy-ink-2);
  line-height: 1.7;
  margin: 0 0 12px;
}

.reject-tip {
  margin: 0 0 12px;
  font-size: 13px;
  color: var(--zpy-ink-2);
}

@media (max-width: 1440px) {
  .calib-three-col {
    grid-template-columns: 280px minmax(0, 1fr) 350px;
  }
}
</style>
