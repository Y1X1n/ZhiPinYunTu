<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import type { UploadInstance, UploadUserFile } from 'element-plus';
import type { InventoryBatch, InventoryIssue, InventorySamplePackage } from '../../api/inventory';
import {
  ackInventoryIssue,
  downloadInventoryTemplate,
  getInventoryBatch,
  getInventoryIssues,
  getInventoryReconcile,
  getInventoryStagingRows,
  getRelatedInventoryRows,
  type RelatedLocation,
  importInventorySample,
  listInventorySamples,
  uploadInventoryFiles,
  validateInventoryBatch,
} from '../../api/inventory';
import { useTalentStore } from '../../stores/talent';
import InventoryBatchHeader from '../../components/talent/inventory/InventoryBatchHeader.vue';
import {
  CATEGORY_OPTIONS,
  ENTITY_OPTIONS,
  RULE_OPTIONS,
  asArray,
  asRecord,
  asText,
  categoryLabel,
  entityLabel,
  errCode,
  errText,
  fmtDateTime,
  isBatchLocked,
  issueStatusLabel,
  normalizeBatch,
  numOrNull,
  numOrZero,
  pickFirst,
  rowEmployeeNo,
  ruleNameLabel,
  severityLabel,
  severityTag,
  shortHash,
} from '../../components/talent/inventory/inventoryMeta';
import type { ReconcileRow, ReconcileSummary } from '../../components/talent/inventory/inventoryMeta';

const route = useRoute();
const router = useRouter();
const talentStore = useTalentStore();

const batchId = computed(() => Number(route.params.id));
const batch = ref<InventoryBatch | null>(null);
const batchLoading = ref(false);
const batchError = ref('');

const isLocked = computed(() => isBatchLocked(batch.value?.status));
const canImportPerm = computed(() => talentStore.hasPerm('inv:import'));
const canImportOps = computed(() => canImportPerm.value && !isLocked.value);
const canCalibrate = computed(() => talentStore.hasPerm('inv:calibrate'));

const actionError = ref('');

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
    return null;
  } finally {
    batchLoading.value = false;
  }
}

async function syncBatchAfterWrite(resp?: Record<string, unknown>): Promise<void> {
  const returnedVersion = resp ? numOrNull(resp.version) : null;
  if (returnedVersion !== null && batch.value) {
    batch.value = { ...batch.value, version: returnedVersion };
  }
  await refreshBatch();
}

function onWriteError(err: unknown): void {
  const message = errText(err);
  actionError.value = message;
  ElMessage.error(message);
  if (errCode(err) === 40004 || errCode(err) === 45025) {
    void refreshBatch();
  }
}

// ---------------- 模板下载、上传与测试包 ----------------
const uploadRef = ref<UploadInstance | null>(null);
const uploadFileList = ref<UploadUserFile[]>([]);
const uploading = ref(false);
const importingSample = ref(false);
const validating = ref(false);
const templateDownloading = ref<'xlsx' | 'csv' | ''>('');
const lastImportResult = ref<Record<string, unknown> | null>(null);
const lastValidateResult = ref<Record<string, unknown> | null>(null);

const samples = ref<InventorySamplePackage[]>([]);
const samplesLoading = ref(false);
const samplesError = ref('');
const selectedSampleCode = ref('');

const selectedSample = computed(
  () => samples.value.find((item) => item.code === selectedSampleCode.value) ?? null,
);

async function loadSamples(): Promise<void> {
  if (!canImportPerm.value) return;
  samplesLoading.value = true;
  samplesError.value = '';
  try {
    samples.value = asArray<InventorySamplePackage>(await listInventorySamples());
  } catch (err) {
    samplesError.value = errText(err);
  } finally {
    samplesLoading.value = false;
  }
}

const batchFiles = computed<Record<string, unknown>[]>(() => {
  const b = batch.value;
  if (!b) return [];
  return asArray<Record<string, unknown>>(b.files ?? b.latestFiles ?? b.fileList);
});

const ignoredSensitiveColumns = computed<string[]>(() => {
  const set = new Set<string>();
  const collect = (value: unknown): void => {
    for (const item of asArray(value)) {
      const text = asText(item).trim();
      if (text) set.add(text);
    }
  };
  collect(lastImportResult.value?.ignoredSensitiveColumns);
  for (const file of batchFiles.value) {
    collect(file.ignoredSensitiveColumns);
  }
  return Array.from(set);
});

const ignoredCellCount = computed<number | null>(() => {
  const n = numOrNull(lastImportResult.value?.ignoredSensitiveCellCount);
  return n;
});

const currentIgnoredFromFiles = computed(() => {
  if (ignoredSensitiveColumns.value.length > 0) return true;
  return batchFiles.value.some((file) => asArray(file.ignoredSensitiveColumns).length > 0);
});

function validateSelectedFiles(files: File[]): string {
  if (files.length === 0) return '请先选择要上传的 .xlsx 或 .csv 文件';
  const hasXlsx = files.some((f) => f.name.toLowerCase().endsWith('.xlsx'));
  for (const file of files) {
    const lower = file.name.toLowerCase();
    if (!lower.endsWith('.xlsx') && !lower.endsWith('.csv')) {
      return `文件「${file.name}」类型不支持，仅支持 .xlsx 或 .csv`;
    }
    if (file.size > 10 * 1024 * 1024) {
      return `文件「${file.name}」超过 10MB 上限，请拆分后再上传`;
    }
  }
  if (hasXlsx && files.length > 1) {
    return '多 Sheet .xlsx 请单独上传 1 个文件；多文件上传请全部选择 .csv';
  }
  return '';
}

async function submitUploadFiles(): Promise<void> {
  if (!batch.value || !canImportOps.value) return;
  actionError.value = '';
  const files = uploadFileList.value
    .map((item) => item.raw)
    .filter((item) => !!item) as File[];
  const invalid = validateSelectedFiles(files);
  if (invalid) {
    ElMessage.warning(invalid);
    return;
  }
  uploading.value = true;
  try {
    const resp = asRecord(await uploadInventoryFiles(batchId.value, files, batch.value.version));
    lastImportResult.value = resp;
    uploadFileList.value = [];
    uploadRef.value?.clearFiles();
    ElMessage.success(asText(resp.message) || '材料上传与规则校验已完成');
    await Promise.all([syncBatchAfterWrite(resp), loadReconcile(), loadIssues(), loadSuccessorCount()]);
    if (stagingLoadedOnce.value) await loadStaging();
  } catch (err) {
    onWriteError(err);
  } finally {
    uploading.value = false;
  }
}

async function submitSampleImport(): Promise<void> {
  if (!batch.value || !canImportOps.value) return;
  if (!selectedSampleCode.value) {
    ElMessage.warning('请先选择要载入的受控测试包');
    return;
  }
  actionError.value = '';
  importingSample.value = true;
  try {
    const resp = asRecord(
      await importInventorySample(batchId.value, selectedSampleCode.value, batch.value.version),
    );
    lastImportResult.value = resp;
    ElMessage.success(asText(resp.message) || '受控测试包已载入并完成规则校验');
    await Promise.all([syncBatchAfterWrite(resp), loadReconcile(), loadIssues(), loadSuccessorCount()]);
    if (stagingLoadedOnce.value) await loadStaging();
  } catch (err) {
    onWriteError(err);
  } finally {
    importingSample.value = false;
  }
}

async function runValidate(): Promise<void> {
  if (!batch.value || !canImportOps.value) return;
  actionError.value = '';
  validating.value = true;
  try {
    const resp = asRecord(await validateInventoryBatch(batchId.value, batch.value.version));
    lastValidateResult.value = resp;
    ElMessage.success('已按当前规则配置重新运行校验');
    await Promise.all([syncBatchAfterWrite(resp), loadReconcile(), loadIssues(), loadSuccessorCount()]);
  } catch (err) {
    onWriteError(err);
  } finally {
    validating.value = false;
  }
}

async function downloadTemplate(format: 'xlsx' | 'csv'): Promise<void> {
  templateDownloading.value = format;
  try {
    await downloadInventoryTemplate(format);
    ElMessage.success(format === 'xlsx' ? 'Excel 标准模板已开始下载' : 'CSV 模板包已开始下载');
  } catch (err) {
    ElMessage.error(errText(err));
  } finally {
    templateDownloading.value = '';
  }
}

const entityCountsList = computed<Array<{ key: string; label: string; count: number }>>(() => {
  const counts = asRecord(lastImportResult.value?.entityCounts);
  return Object.entries(counts).map(([key, value]) => ({
    key,
    label: entityLabel(key),
    count: numOrZero(value),
  }));
});

// ---------------- 人数对账 ----------------
const reconcileLoading = ref(false);
const reconcileError = ref('');
const reconcileSummary = ref<ReconcileSummary | null>(null);
const reconcileRows = ref<ReconcileRow[]>([]);

const mismatchRowCount = computed<number | null>(() => {
  if (reconcileLoading.value && reconcileRows.value.length === 0) return null;
  if (reconcileError.value) return null;
  return reconcileRows.value.filter((row) => row.mismatch).length;
});

async function loadReconcile(): Promise<void> {
  if (!Number.isFinite(batchId.value) || batchId.value <= 0) return;
  reconcileLoading.value = true;
  reconcileError.value = '';
  try {
    const data = asRecord(await getInventoryReconcile(batchId.value));
    const s = asRecord(data.summary);
    reconcileSummary.value = {
      rosterRows: numOrNull(s.rosterRows),
      distinctEmployees: numOrNull(s.distinctEmployees),
      reportedTotal: numOrNull(s.reportedTotal),
      authorizedTotal: numOrNull(s.authorizedTotal),
    };
    reconcileRows.value = asArray<Record<string, unknown>>(data.rows).map((row) => {
      const rowCount = numOrZero(row.rosterRowCount);
      const reported = numOrZero(row.reportedHeadcount);
      const diff = numOrNull(row.diff) ?? rowCount - reported;
      const flag = row.mismatch === true || row.mismatch === 'true';
      return {
        orgCode: asText(row.orgCode),
        orgName: asText(row.orgName),
        positionCode: asText(row.positionCode),
        positionName: asText(row.positionName),
        rosterRowCount: rowCount,
        distinctEmployeeCount: numOrZero(row.distinctEmployeeCount),
        reportedHeadcount: reported,
        authorizedHeadcount: numOrZero(row.authorizedHeadcount),
        diff,
        mismatch: flag || diff !== 0,
      };
    });
  } catch (err) {
    reconcileError.value = errText(err);
  } finally {
    reconcileLoading.value = false;
  }
}

function reconcileRowClass({ row }: { row: ReconcileRow }): string {
  return row.mismatch ? 'reconcile-mismatch-row' : '';
}

function summaryText(value: number | null | undefined): string {
  return value === null || value === undefined ? '—' : String(value);
}

const successorIssueTotal = ref<number | null>(null);

async function loadSuccessorCount(): Promise<void> {
  try {
    const res = await getInventoryIssues(batchId.value, {
      category: 'SUCCESSOR',
      page: 1,
      pageSize: 1,
    });
    successorIssueTotal.value = res.total ?? 0;
  } catch {
    successorIssueTotal.value = null;
  }
}

// ---------------- 异常问题列表 ----------------
const mainTab = ref<'issues' | 'staging'>('issues');
const issues = ref<InventoryIssue[]>([]);
const issuesTotal = ref(0);
const issuesPage = ref(1);
const issuesPageSize = ref(20);
const issuesLoading = ref(false);
const issuesError = ref('');

const issueFilters = reactive({
  severity: '',
  ruleCode: '',
  status: '',
  category: '',
});

async function loadIssues(): Promise<void> {
  if (!Number.isFinite(batchId.value) || batchId.value <= 0) return;
  issuesLoading.value = true;
  issuesError.value = '';
  try {
    const params: Record<string, string | number> = {
      page: issuesPage.value,
      pageSize: issuesPageSize.value,
    };
    if (issueFilters.severity) params.severity = issueFilters.severity;
    if (issueFilters.ruleCode) params.ruleCode = issueFilters.ruleCode;
    if (issueFilters.status) params.status = issueFilters.status;
    if (issueFilters.category) params.category = issueFilters.category;
    const res = await getInventoryIssues(batchId.value, params);
    issues.value = asArray<InventoryIssue>(res.items);
    issuesTotal.value = res.total ?? 0;
  } catch (err) {
    issues.value = [];
    issuesTotal.value = 0;
    issuesError.value = errText(err);
  } finally {
    issuesLoading.value = false;
  }
}

function applyIssueFilters(): void {
  issuesPage.value = 1;
  mainTab.value = 'issues';
  void loadIssues();
}

function resetIssueFilters(): void {
  issueFilters.severity = '';
  issueFilters.ruleCode = '';
  issueFilters.status = '';
  issueFilters.category = '';
  issuesPage.value = 1;
  void loadIssues();
}

function onIssueFilterChange(): void {
  issuesPage.value = 1;
  void loadIssues();
}

function onIssuesPageChange(nextPage: number): void {
  issuesPage.value = nextPage;
  void loadIssues();
}

function onIssuesSizeChange(nextSize: number): void {
  issuesPageSize.value = nextSize;
  issuesPage.value = 1;
  void loadIssues();
}

function focusPendingIssues(): void {
  mainTab.value = 'issues';
  issueFilters.category = '';
  if ((batch.value?.blockerCount ?? 0) > 0) {
    issueFilters.severity = 'BLOCKER';
  } else {
    issueFilters.severity = 'WARNING';
  }
  issueFilters.status = 'OPEN';
  issuesPage.value = 1;
  void loadIssues();
}

// ---------------- ACK 核实说明 ----------------
const ackDialogVisible = ref(false);
const ackIssue = ref<InventoryIssue | null>(null);
const ackNote = ref('');
const ackSubmitting = ref(false);
const ackError = ref('');

const ackValid = computed(() => ackNote.value.trim().length >= 5);

function openAckDialog(row: InventoryIssue): void {
  ackIssue.value = row;
  ackNote.value = '';
  ackError.value = '';
  ackDialogVisible.value = true;
}

function fillAckTemplate(): void {
  const target = ackIssue.value;
  ackNote.value = `已与业务部门核实：${target ? `${target.ruleCode} 涉及 ${target.bizKey || '相关数据'}，` : ''}情况属实，差异原因已线下确认并留存说明材料。`;
}

async function submitAck(): Promise<void> {
  if (!batch.value || !ackIssue.value) return;
  ackError.value = '';
  if (!ackValid.value) {
    ackError.value = '核实说明不能为空且至少填写 5 个字';
    return;
  }
  ackSubmitting.value = true;
  try {
    await ackInventoryIssue(batchId.value, ackIssue.value.id, ackNote.value.trim(), batch.value.version);
    ElMessage.success('核实说明已保存，该异常已标记为已说明');
    ackDialogVisible.value = false;
    await Promise.all([syncBatchAfterWrite(), loadIssues(), loadSuccessorCount()]);
  } catch (err) {
    ackError.value = errText(err);
    if (errCode(err) === 40004 || errCode(err) === 45010) {
      void refreshBatch();
    }
  } finally {
    ackSubmitting.value = false;
  }
}

// ---------------- 原始行抽屉与暂存预览 ----------------
const rawDrawerVisible = ref(false);
const rawDrawerLoading = ref(false);
const rawDrawerError = ref('');
const rawDrawerIssue = ref<InventoryIssue | null>(null);
const rawDrawerTitle = ref('原始暂存行');
const rawDrawerRows = ref<Record<string, unknown>[]>([]);
const rawDrawerMissingIds = ref<number[]>([]);

const RAW_FIELD_ALIAS: Record<string, string> = {
  工号: 'employee_no',
  员工编号: 'employee_no',
  姓名: 'display_name',
  '姓名/代号': 'display_name',
  部门编码: 'org_code',
  岗位编码: 'position_code',
  职级: 'job_level',
  绩效等级: 'performance_rating',
  潜力等级: 'potential_level',
  核定编制人数: 'authorized_headcount',
  上报在岗人数: 'reported_headcount',
  后备员工工号: 'candidate_employee_no',
  上岗准备度: 'readiness',
};

function isHighlightedField(key: string): boolean {
  const field = rawDrawerIssue.value?.fieldName;
  if (!field) return false;
  return key === field || RAW_FIELD_ALIAS[key] === field || key.toLowerCase() === field.toLowerCase();
}

function rawEntries(row: Record<string, unknown>): Array<{ key: string; value: string }> {
  const raw = asRecord(row.rawJson);
  return Object.entries(raw).map(([key, value]) => ({
    key,
    value: value === null || value === undefined ? '' : typeof value === 'string' ? value : String(value),
  }));
}

function prettyJson(value: unknown): string {
  if (value === null || value === undefined) return '{}';
  try {
    return JSON.stringify(value, null, 2);
  } catch {
    return String(value);
  }
}

async function fetchAllStagingPages(entityType?: string): Promise<Record<string, unknown>[]> {
  const pageSize = 100;
  const first = await getInventoryStagingRows(batchId.value, {
    page: 1,
    pageSize,
    ...(entityType ? { entityType } : {}),
  });
  const all: Record<string, unknown>[] = asArray<Record<string, unknown>>(first.items);
  const totalPages = Math.min(Math.ceil((first.total ?? 0) / pageSize), 200);
  const pages: number[] = [];
  for (let p = 2; p <= totalPages; p++) pages.push(p);
  for (let i = 0; i < pages.length; i += 6) {
    const chunk = pages.slice(i, i + 6);
    const results = await Promise.all(
      chunk.map((p) =>
        getInventoryStagingRows(batchId.value, {
          page: p,
          pageSize,
          ...(entityType ? { entityType } : {}),
        }),
      ),
    );
    for (const res of results) {
      all.push(...asArray<Record<string, unknown>>(res.items));
    }
  }
  return all;
}

const relatedPage = ref(1);
const relatedCount = ref(0);
const relatedRows = ref<RelatedLocation[]>([]);
let drawerRequest = 0;
watch([batchId, () => batch.value?.currentRevision], () => {
  drawerRequest++;
  rawDrawerVisible.value = false;
  relatedRows.value = [];
});

function pageRelated(page: number): void {
  if (rawDrawerIssue.value && page !== relatedPage.value) void openIssueRawRows(rawDrawerIssue.value, page);
}

async function openIssueRawRows(issue: InventoryIssue, page = 1): Promise<void> {
  const request = ++drawerRequest;
  relatedRows.value = [];
  // Keep the current group's total during a page change. A transient zero
  // makes Element Plus clamp the page to 1 and emit another current-change.
  if (rawDrawerIssue.value?.id !== issue.id) relatedCount.value = 0;
  relatedPage.value = page;
  rawDrawerIssue.value = issue;
  rawDrawerTitle.value = `原始行对照 · ${issue.ruleCode}`;
  rawDrawerVisible.value = true;
  rawDrawerLoading.value = true;
  rawDrawerError.value = '';
  rawDrawerRows.value = [];
  rawDrawerMissingIds.value = [];

  if (issue.relatedTruncated) {
    rawDrawerTitle.value = '重复行来源 · 分页核对';
    const revision = batch.value?.currentRevision;
    try {
      if (!revision) throw new Error('请刷新批次后重试');
      const result = await getRelatedInventoryRows(batchId.value, issue.id, revision, page);
      if (request !== drawerRequest || revision !== batch.value?.currentRevision) return;
      if (result.revision !== revision) throw new Error('批次版本已变更，请刷新');
      relatedRows.value = result.items;
      relatedCount.value = result.total;
    } catch (err) {
      if (request === drawerRequest) rawDrawerError.value = errText(err);
    } finally {
      if (request === drawerRequest) rawDrawerLoading.value = false;
    }
    return;
  }
  const ids: number[] = [];
  if (numOrNull(issue.stagingRowId) !== null) ids.push(Number(issue.stagingRowId));
  for (const rid of asArray(issue.relatedRowIds)) {
    const n = numOrNull(rid);
    if (n !== null && !ids.includes(n)) ids.push(n);
  }
  if (ids.length === 0) {
    rawDrawerLoading.value = false;
    return;
  }

  try {
    const all = await fetchAllStagingPages();
    if (request !== drawerRequest) return;
    const map = new Map<number, Record<string, unknown>>();
    for (const item of all) {
      const id = numOrNull(item.id);
      if (id !== null && ids.includes(id)) map.set(id, item);
    }
    rawDrawerRows.value = ids
      .map((id) => map.get(id))
      .filter((r): r is Record<string, unknown> => !!r);
    rawDrawerMissingIds.value = ids.filter((id) => !map.has(id));
  } catch (err) {
    if (request === drawerRequest) rawDrawerError.value = errText(err);
  } finally {
    if (request === drawerRequest) rawDrawerLoading.value = false;
  }
}

function openSingleStagingRow(row: Record<string, unknown>): void {
  drawerRequest++;
  rawDrawerIssue.value = null;
  rawDrawerTitle.value = `原始暂存行 #${asText(row.id)}`;
  rawDrawerRows.value = [row];
  rawDrawerMissingIds.value = [];
  rawDrawerError.value = '';
  rawDrawerVisible.value = true;
  rawDrawerLoading.value = false;
}

const stagingRows = ref<Record<string, unknown>[]>([]);
const stagingTotal = ref(0);
const stagingPage = ref(1);
const stagingPageSize = ref(20);
const stagingLoading = ref(false);
const stagingError = ref('');
const stagingLoadedOnce = ref(false);
const stagingEntityType = ref('EMPLOYEE');
const stagingKeywordInput = ref('');
const stagingKeywordApplied = ref('');

async function loadStaging(): Promise<void> {
  if (!Number.isFinite(batchId.value) || batchId.value <= 0) return;
  stagingLoading.value = true;
  stagingError.value = '';
  try {
    const params: Record<string, string | number> = {
      entityType: stagingEntityType.value,
      page: stagingPage.value,
      pageSize: stagingPageSize.value,
    };
    if (stagingKeywordApplied.value) params.keyword = stagingKeywordApplied.value;
    const res = await getInventoryStagingRows(batchId.value, params);
    stagingRows.value = asArray<Record<string, unknown>>(res.items);
    stagingTotal.value = res.total ?? 0;
    stagingLoadedOnce.value = true;
  } catch (err) {
    stagingRows.value = [];
    stagingTotal.value = 0;
    stagingError.value = errText(err);
  } finally {
    stagingLoading.value = false;
  }
}

watch(mainTab, (next) => {
  if (next === 'staging' && !stagingLoadedOnce.value && !stagingLoading.value) {
    void loadStaging();
  }
});

function onStagingEntityChange(): void {
  stagingPage.value = 1;
  void loadStaging();
}

function applyStagingKeyword(): void {
  stagingKeywordApplied.value = stagingKeywordInput.value.trim();
  stagingPage.value = 1;
  void loadStaging();
}

function onStagingPageChange(nextPage: number): void {
  stagingPage.value = nextPage;
  void loadStaging();
}

function onStagingSizeChange(nextSize: number): void {
  stagingPageSize.value = nextSize;
  stagingPage.value = 1;
  void loadStaging();
}

function stagingPreview(row: Record<string, unknown>): string {
  const entries = rawEntries(row);
  return entries
    .slice(0, 6)
    .map((e) => `${e.key}: ${e.value || '（空）'}`)
    .join('  |  ') + (entries.length > 6 ? ' …' : '');
}

// ---------------- 对账差异工号明细抽屉 ----------------
const reconcileDetailVisible = ref(false);
const reconcileDetailLoading = ref(false);
const reconcileDetailError = ref('');
const reconcileDetailTarget = ref<ReconcileRow | null>(null);
const reconcileDetailRows = ref<Record<string, unknown>[]>([]);

async function openReconcileDetail(row: ReconcileRow): Promise<void> {
  reconcileDetailTarget.value = row;
  reconcileDetailVisible.value = true;
  reconcileDetailLoading.value = true;
  reconcileDetailError.value = '';
  reconcileDetailRows.value = [];
  try {
    const all = await fetchAllStagingPages('EMPLOYEE');
    reconcileDetailRows.value = all.filter((item) => {
      const orgCode = asText(pickFirst(asRecord(item.parsedJson), ['org_code', 'orgCode']) ?? pickFirst(asRecord(item.rawJson), ['部门编码', 'org_code']));
      const posCode = asText(pickFirst(asRecord(item.parsedJson), ['position_code', 'positionCode']) ?? pickFirst(asRecord(item.rawJson), ['岗位编码', 'position_code']));
      return (!row.orgCode || orgCode === row.orgCode) && (!row.positionCode || posCode === row.positionCode);
    });
  } catch (err) {
    reconcileDetailError.value = errText(err);
  } finally {
    reconcileDetailLoading.value = false;
  }
}

function goCalibration(): void {
  void router.push(`/talent/inventory/${batchId.value}/calibration`);
}

onMounted(async () => {
  await talentStore.load();
  const b = await refreshBatch();
  if (b) {
    await Promise.all([loadReconcile(), loadIssues(), loadSuccessorCount(), loadSamples()]);
  }
});
</script>

<template>
  <div class="inventory-import-page page-stage">
    <InventoryBatchHeader
      :batch="batch"
      :batch-id="batchId"
      active="import"
      :refreshing="batchLoading"
      @refresh="refreshBatch(); loadReconcile(); loadIssues(); loadSuccessorCount()"
    />

    <div v-if="batchError" class="section-gap">
      <el-alert type="error" :title="batchError" :closable="false" show-icon data-testid="batch-load-error">
        <el-button
          size="small"
          type="danger"
          plain
          data-testid="retry-batch-btn"
          @click="refreshBatch().then((b) => { if (b) { loadReconcile(); loadIssues(); loadSuccessorCount(); } })"
        >
          重试加载批次
        </el-button>
      </el-alert>
    </div>

    <template v-else>
      <!-- 导入材料区 -->
      <section class="zpy-card section-card import-card">
        <div class="card-header">
          <div>
            <h3 class="card-title">材料归集与规则检查</h3>
            <p class="card-sub-desc">支持单份多 Sheet .xlsx 或一次多份 .csv；每次上传或载入测试包都会递增修订版（R+1）并完整保留旧版留档。</p>
          </div>
          <div class="header-btns">
            <el-button
              v-if="canImportPerm"
              size="small"
              class="download-xlsx-btn"
              data-testid="download-xlsx-btn"
              :loading="templateDownloading === 'xlsx'"
              @click="downloadTemplate('xlsx')"
            >
              下载标准 Excel 模板
            </el-button>
            <el-button
              v-if="canImportPerm"
              size="small"
              class="download-csv-btn"
              data-testid="download-csv-btn"
              :loading="templateDownloading === 'csv'"
              @click="downloadTemplate('csv')"
            >
              下载 CSV 模板说明
            </el-button>
          </div>
        </div>

        <el-alert
          v-if="isLocked"
          type="info"
          :closable="false"
          show-icon
          class="section-alert"
          :title="batch?.status === 'APPROVED' ? '批次已审批生效，材料与校准均已锁定只读' : '批次处于锁定状态，暂不可上传、替换材料或重跑规则'"
          :description="batch?.status === 'PENDING_APPROVAL' ? '如需修改材料，请先由提交人或 HR 在「校准与审批」页撤回申请。' : '如需新一轮盘点，请返回批次列表新建批次。'"
        />
        <el-alert
          v-else-if="!canImportPerm"
          type="info"
          :closable="false"
          show-icon
          class="section-alert"
          title="您当前没有材料导入权限（inv:import），以下为只读检查结果"
        />

        <template v-if="canImportOps">
          <div class="import-grid">
            <div class="upload-panel">
              <div class="panel-label">方式一：上传盘点文件</div>
              <el-upload
                ref="uploadRef"
                v-model:file-list="uploadFileList"
                class="inventory-file-upload"
                drag
                multiple
                action="#"
                :auto-upload="false"
                accept=".xlsx,.csv"
                data-testid="inventory-upload"
              >
                <div class="upload-inner">
                  <div class="upload-main-text">点击选择或拖拽文件到此处</div>
                  <div class="upload-sub-text">支持 1 个 .xlsx（含员工底表、编制上报、后备、项目多 Sheet）或多个 .csv（单文件 ≤10MB）</div>
                </div>
              </el-upload>
              <div class="upload-actions">
                <el-button
                  type="primary"
                  :loading="uploading"
                  class="upload-submit-btn"
                  data-testid="upload-files-btn"
                  @click="submitUploadFiles"
                >
                  上传所选文件并运行规则
                </el-button>
                <el-button :disabled="uploading" @click="uploadFileList = []; uploadRef?.clearFiles()">清空列表</el-button>
              </div>
            </div>

            <div class="sample-panel">
              <div class="panel-label">方式二：一键载入受控测试包（开箱演示）</div>
              <div class="sample-select-row">
                <el-select
                  v-model="selectedSampleCode"
                  placeholder="请选择受控测试包"
                  class="sample-select"
                  data-testid="sample-package-select"
                  :loading="samplesLoading"
                >
                  <el-option v-for="pkg in samples" :key="pkg.code" :label="`${pkg.name}`" :value="pkg.code" />
                </el-select>
                <el-button
                  type="primary"
                  plain
                  :loading="importingSample"
                  :disabled="!selectedSampleCode"
                  class="load-sample-btn"
                  data-testid="load-sample-btn"
                  @click="submitSampleImport"
                >
                  一键载入测试包
                </el-button>
              </div>
              <div v-if="selectedSample" class="sample-info-box">
                <div class="sample-code-line zpy-num">{{ selectedSample.code }}</div>
                <p class="sample-desc-text">{{ selectedSample.description }}</p>
                <div v-if="selectedSample.expectedIssueHighlights?.length" class="sample-tags">
                  <el-tag
                    v-for="(h, i) in selectedSample.expectedIssueHighlights"
                    :key="i"
                    size="small"
                    type="warning"
                    effect="plain"
                  >
                    {{ h }}
                  </el-tag>
                </div>
              </div>
              <div v-if="samplesError" class="samples-error-row">
                <el-alert type="warning" :title="`测试包列表获取失败：${samplesError}`" :closable="false" />
                <el-button size="small" @click="loadSamples">重试</el-button>
              </div>
              <div v-else-if="!samplesLoading && samples.length === 0" class="zpy-eyebrow sample-empty-tip">
                暂无可用测试包枚举（不影响手动上传 Excel/CSV）
              </div>
            </div>
          </div>
        </template>

        <el-alert
          type="warning"
          :closable="false"
          show-icon
          class="section-alert security-tip"
          title="敏感信息安全提示：如文件包含身份证号、手机号、银行卡、婚育等非必要敏感列，系统会自动忽略且不写入数据库（raw_json 亦不保存原值）。"
        />

        <!-- 敏感列忽略醒目提示 -->
        <el-alert
          v-if="currentIgnoredFromFiles && ignoredSensitiveColumns.length > 0"
          type="warning"
          :closable="false"
          show-icon
          class="ignored-sensitive-alert section-alert"
          :title="`安全提示：已忽略敏感列 ${ignoredSensitiveColumns.length} 个（${ignoredSensitiveColumns.join('、')}），已按最小化原则未写入数据库、未入库`"
          :description="ignoredCellCount !== null ? `累计忽略敏感单元格 ${ignoredCellCount} 个；敏感列名仅作审计提示，列内原值未入库。` : '敏感列内原始值未读取、未入库，可在下方原始暂存行预览中核对。'"
          data-testid="ignored-sensitive-alert"
        />

        <!-- 最近导入摘要 -->
        <div v-if="lastImportResult" class="import-summary-box" data-testid="import-summary-box">
          <div class="summary-head">
            <span class="summary-title">最近一次导入结果</span>
            <el-tag size="small" type="primary" effect="plain" class="zpy-num">R{{ lastImportResult.revision ?? '-' }}</el-tag>
            <span v-if="lastImportResult.batchStatus" class="zpy-eyebrow">批次状态：{{ lastImportResult.batchStatus }}</span>
          </div>
          <p v-if="lastImportResult.message" class="summary-message">{{ lastImportResult.message }}</p>
          <div class="summary-chips">
            <span class="summary-chip">总解析行数 <b class="zpy-num">{{ lastImportResult.totalRows ?? '—' }}</b></span>
            <span v-for="ec in entityCountsList" :key="ec.key" class="summary-chip">
              {{ ec.label }} <b class="zpy-num">{{ ec.count }}</b>
            </span>
            <span class="summary-chip">阻断 <b class="zpy-num num-danger">{{ lastImportResult.blockerCount ?? 0 }}</b></span>
            <span class="summary-chip">提示 <b class="zpy-num num-warning">{{ lastImportResult.warningCount ?? 0 }}</b></span>
            <span class="summary-chip">线索 <b class="zpy-num">{{ lastImportResult.infoCount ?? 0 }}</b></span>
          </div>
        </div>

        <!-- 批次当前文件元数据（若详情接口返回） -->
        <div v-if="batchFiles.length > 0" class="files-meta-list">
          <div v-for="(file, idx) in batchFiles" :key="idx" class="file-meta-item">
            <span class="file-role-tag">{{ file.fileRole || file.file_role || '文件' }}</span>
            <span class="file-name">{{ file.fileName || file.file_name || '-' }}</span>
            <el-tooltip :content="`SHA-256: ${file.fileHash || file.file_hash || '-'}`" placement="top">
              <span class="file-hash zpy-num">SHA {{ shortHash(file.fileHash || file.file_hash, 10) || '—' }}</span>
            </el-tooltip>
            <span v-if="file.encoding" class="zpy-eyebrow">编码 {{ file.encoding }}</span>
            <span v-if="asArray(file.sheetNames).length" class="zpy-eyebrow">
              Sheet：{{ asArray(file.sheetNames).join('、') }}
            </span>
          </div>
        </div>
      </section>

      <!-- 规则结果指标卡 -->
      <section class="kpi-section section-gap">
        <div class="kpi-grid">
          <div class="zpy-card kpi-card" :class="{ 'is-danger': (batch?.blockerCount ?? 0) > 0 }">
            <div class="kpi-label">阻断问题 BLOCKER</div>
            <div class="kpi-value zpy-num num-danger">{{ batch?.blockerCount ?? 0 }}</div>
            <div class="kpi-foot">须修正源文件后重新导入消除</div>
          </div>
          <div class="zpy-card kpi-card" :class="{ 'is-warning': (batch?.warningCount ?? 0) > 0 }">
            <div class="kpi-label">提示问题 WARNING</div>
            <div class="kpi-value zpy-num num-warning">{{ batch?.warningCount ?? 0 }}</div>
            <div class="kpi-foot">填写核实说明后可提交</div>
          </div>
          <div class="zpy-card kpi-card">
            <div class="kpi-label">人数不一致行数</div>
            <div class="kpi-value zpy-num">{{ mismatchRowCount === null ? '—' : mismatchRowCount }}</div>
            <div class="kpi-foot">来自下方人数对账差异项</div>
          </div>
          <div class="zpy-card kpi-card">
            <div class="kpi-label">后备异常数</div>
            <div class="kpi-value zpy-num">{{ successorIssueTotal === null ? '—' : successorIssueTotal }}</div>
            <div class="kpi-foot">后备缺口与推荐类异常记录</div>
          </div>
          <div class="zpy-card kpi-card kpi-clickable" @click="focusPendingIssues">
            <div class="kpi-label">未说明提示 openWarningCount</div>
            <div class="kpi-value zpy-num" :class="{ 'num-warning': (batch?.openWarningCount ?? 0) > 0 }">
              {{ batch?.openWarningCount ?? 0 }}
            </div>
            <div class="kpi-foot">点击筛选 OPEN 状态提示</div>
          </div>
        </div>
        <div class="rule-meta-bar">
          <span>当前修订版 <b class="zpy-num">R{{ batch?.currentRevision ?? 0 }}</b></span>
          <span v-if="batch?.activeRuleConfigId">生效规则配置 ID <b class="zpy-num">{{ batch.activeRuleConfigId }}</b></span>
          <span v-if="batch?.dataHash">数据指纹 <b class="zpy-num" :title="asText(batch.dataHash)">{{ shortHash(batch.dataHash, 12) }}</b></span>
          <span v-if="lastValidateResult">上次重跑结果：<b class="zpy-num">{{ lastValidateResult.blockerCount ?? 0 }}</b> 阻断 / <b class="zpy-num">{{ lastValidateResult.warningCount ?? 0 }}</b> 提示</span>
        </div>
      </section>

      <!-- 人数对账表 -->
      <section class="zpy-card section-card reconcile-card">
        <div class="card-header">
          <div>
            <h3 class="card-title">人数对账表（原始行口径，不去重冒充）</h3>
            <p class="card-sub-desc">底表行数、去重工号数、业务上报人数与核定编制分开列示；差异行已高亮，点击「工号明细」可核对具体员工。</p>
          </div>
          <el-button size="small" :loading="reconcileLoading" data-testid="refresh-reconcile-btn" @click="loadReconcile">刷新对账</el-button>
        </div>

        <div v-if="reconcileSummary" class="reconcile-summary-strip">
          <div class="rec-summary-item">
            <span class="zpy-eyebrow">底表总行数</span>
            <b class="zpy-num">{{ summaryText(reconcileSummary.rosterRows) }}</b>
          </div>
          <div class="rec-summary-item">
            <span class="zpy-eyebrow">去重员工工号数</span>
            <b class="zpy-num">{{ summaryText(reconcileSummary.distinctEmployees) }}</b>
          </div>
          <div class="rec-summary-item">
            <span class="zpy-eyebrow">上报在岗合计</span>
            <b class="zpy-num">{{ summaryText(reconcileSummary.reportedTotal) }}</b>
          </div>
          <div class="rec-summary-item">
            <span class="zpy-eyebrow">核定编制合计</span>
            <b class="zpy-num">{{ summaryText(reconcileSummary.authorizedTotal) }}</b>
          </div>
          <div class="rec-summary-item">
            <span class="zpy-eyebrow">差异组合数</span>
            <b class="zpy-num" :class="{ 'num-danger': (mismatchRowCount ?? 0) > 0 }">{{ mismatchRowCount ?? 0 }}</b>
          </div>
        </div>

        <el-alert
          v-if="reconcileError"
          type="error"
          :title="reconcileError"
          :closable="false"
          show-icon
          class="section-alert"
          data-testid="reconcile-error-alert"
        >
          <el-button size="small" type="danger" plain @click="loadReconcile">重试</el-button>
        </el-alert>

        <el-table
          v-else
          v-loading="reconcileLoading"
          :data="reconcileRows"
          :row-class-name="reconcileRowClass"
          class="reconcile-table"
          data-testid="reconcile-table"
        >
          <template #empty>
            <el-empty description="暂无人数对账数据（导入编制上报表与员工底表后自动生成）" :image-size="80" />
          </template>
          <el-table-column label="部门" min-width="150">
            <template #default="{ row }">
              <div>{{ row.orgName || '-' }}</div>
              <div class="cell-sub zpy-num">{{ row.orgCode || '-' }}</div>
            </template>
          </el-table-column>
          <el-table-column label="岗位" min-width="170">
            <template #default="{ row }">
              <div>{{ row.positionName || '-' }}</div>
              <div class="cell-sub zpy-num">{{ row.positionCode || '-' }}</div>
            </template>
          </el-table-column>
          <el-table-column label="底表行数" width="100" align="right">
            <template #default="{ row }"><span class="zpy-num">{{ row.rosterRowCount }}</span></template>
          </el-table-column>
          <el-table-column label="去重工号数" width="106" align="right">
            <template #default="{ row }"><span class="zpy-num">{{ row.distinctEmployeeCount }}</span></template>
          </el-table-column>
          <el-table-column label="上报在岗人数" width="116" align="right">
            <template #default="{ row }"><span class="zpy-num">{{ row.reportedHeadcount }}</span></template>
          </el-table-column>
          <el-table-column label="核定编制" width="96" align="right">
            <template #default="{ row }"><span class="zpy-num">{{ row.authorizedHeadcount }}</span></template>
          </el-table-column>
          <el-table-column label="差异（底表-上报）" width="142" align="right">
            <template #default="{ row }">
              <b class="zpy-num diff-value" :class="{ 'num-danger': row.mismatch }">
                {{ row.diff > 0 ? `+${row.diff}` : row.diff }}
              </b>
            </template>
          </el-table-column>
          <el-table-column label="对账状态" width="110">
            <template #default="{ row }">
              <el-tag :type="row.mismatch ? 'danger' : 'success'" size="small" effect="light">
                {{ row.mismatch ? '人数不一致' : '一致' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="操作" width="110" fixed="right">
            <template #default="{ row }">
              <el-button size="small" link type="primary" class="btn-reconcile-detail" @click="openReconcileDetail(row)">
                工号明细
              </el-button>
            </template>
          </el-table-column>
        </el-table>
      </section>

      <!-- 异常列表与原始暂存预览 Tab -->
      <section class="zpy-card section-card issues-card">
        <el-tabs v-model="mainTab" class="import-main-tabs">
          <el-tab-pane label="异常问题列表" name="issues">
            <div class="issues-filter-bar">
              <el-select
                v-model="issueFilters.severity"
                placeholder="严重级（全部）"
                clearable
                class="filter-select-sm"
                data-testid="issue-severity-filter"
                @change="onIssueFilterChange"
              >
                <el-option label="阻断 BLOCKER" value="BLOCKER" />
                <el-option label="提示 WARNING" value="WARNING" />
                <el-option label="线索 INFO" value="INFO" />
              </el-select>

              <el-select
                v-model="issueFilters.ruleCode"
                placeholder="规则码（全部）"
                clearable
                filterable
                class="filter-select-rule"
                data-testid="issue-rule-filter"
                @change="onIssueFilterChange"
              >
                <el-option v-for="r in RULE_OPTIONS" :key="r.code" :label="`${r.code.slice(0, 3)} ${r.name}`" :value="r.code" />
              </el-select>

              <el-select
                v-model="issueFilters.status"
                placeholder="处理状态（全部）"
                clearable
                class="filter-select-sm"
                data-testid="issue-status-filter"
                @change="onIssueFilterChange"
              >
                <el-option label="待处理（OPEN）" value="OPEN" />
                <el-option label="已说明（ACKNOWLEDGED）" value="ACKNOWLEDGED" />
              </el-select>

              <el-select
                v-model="issueFilters.category"
                placeholder="问题类别（全部）"
                clearable
                class="filter-select-md"
                data-testid="issue-category-filter"
                @change="onIssueFilterChange"
              >
                <el-option v-for="c in CATEGORY_OPTIONS" :key="c.value" :label="c.label" :value="c.value" />
              </el-select>

              <el-button type="primary" plain data-testid="issue-search-btn" @click="applyIssueFilters">筛选</el-button>
              <el-button data-testid="issue-reset-btn" @click="resetIssueFilters">重置</el-button>
              <span class="toolbar-meta issues-count-text">共 <b class="zpy-num">{{ issuesTotal }}</b> 条记录</span>
            </div>

            <el-alert
              v-if="issuesError"
              type="error"
              :title="issuesError"
              :closable="false"
              show-icon
              class="section-alert"
              data-testid="issues-error-alert"
            >
              <el-button size="small" type="danger" plain @click="loadIssues">重试</el-button>
            </el-alert>

            <template v-else>
              <el-table v-loading="issuesLoading" :data="issues" row-key="id" class="issues-table" data-testid="issues-table">
                <template #empty>
                  <el-empty
                    :description="issueFilters.severity || issueFilters.ruleCode || issueFilters.status || issueFilters.category ? '当前筛选条件下没有匹配的异常记录' : '当前修订版未发现规则异常，材料质量良好'"
                    :image-size="88"
                    data-testid="issues-empty"
                  />
                </template>

                <el-table-column type="expand" width="36">
                  <template #default="{ row }">
                    <div class="issue-expand-box">
                      <div class="expand-line"><b>问题详情：</b>{{ row.detail }}</div>
                      <div v-if="row.fieldName" class="expand-line"><b>涉及字段：</b><span class="zpy-num">{{ row.fieldName }}</span></div>
                      <div v-if="row.metricValue !== null && row.metricValue !== undefined" class="expand-line">
                        <b>实测 / 对比值：</b><span class="zpy-num">{{ row.metricValue }} / {{ row.compareValue ?? '-' }}</span>
                      </div>
                      <div v-if="row.handleNote" class="expand-line ack-note-line">
                        <b>核实说明：</b>{{ row.handleNote }}
                        <span class="zpy-eyebrow">（{{ fmtDateTime(row.handledAt) }}）</span>
                      </div>
                      <div class="expand-line">
                        <b>关联暂存行 ID：</b>
                        <span v-if="row.relatedTruncated" class="zpy-num">{{ row.relatedCount ? '共 ' + row.relatedCount + ' 行重复' : '重复行' }}，查看分页来源</span>
                        <span v-else class="zpy-num">{{ [...new Set([row.stagingRowId, ...asArray(row.relatedRowIds)])].filter((v) => v !== null && v !== undefined).join(', ') || '无（汇总类异常）' }}</span>
                      </div>
                    </div>
                  </template>
                </el-table-column>

                <el-table-column label="严重级" width="92">
                  <template #default="{ row }">
                    <el-tag :type="severityTag(row.severity)" size="small" effect="light">{{ severityLabel(row.severity) }}</el-tag>
                  </template>
                </el-table-column>

                <el-table-column label="规则码与名称" min-width="205">
                  <template #default="{ row }">
                    <div class="rule-code-text zpy-num">{{ row.ruleCode }}</div>
                    <div class="cell-sub">{{ row.ruleName || ruleNameLabel(row.ruleCode) || categoryLabel(row.category) }}</div>
                  </template>
                </el-table-column>

                <el-table-column label="位置" min-width="155">
                  <template #default="{ row }">
                    <span v-if="row.sheetName" class="zpy-num loc-text">{{ row.sheetName }}!第{{ row.rowIndex ?? '-' }}行</span>
                    <span v-else class="cell-sub">全局 / 汇总</span>
                    <div v-if="row.sheetName" class="cell-sub">含表头第 {{ row.rowIndex ?? '-' }} 行</div>
                  </template>
                </el-table-column>

                <el-table-column label="关联键" width="110" show-overflow-tooltip>
                  <template #default="{ row }">
                    <span class="zpy-num">{{ row.bizKey || '-' }}</span>
                  </template>
                </el-table-column>

                <el-table-column label="原始值" width="110" show-overflow-tooltip>
                  <template #default="{ row }">
                    <span v-if="row.rawValue === ''" class="empty-raw">（空）</span>
                    <span v-else>{{ row.rawValue ?? '-' }}</span>
                  </template>
                </el-table-column>

                <el-table-column label="规则期望 / 对比" min-width="190" show-overflow-tooltip>
                  <template #default="{ row }">
                    <div class="expected-text">{{ row.expectedDesc || row.detail || '-' }}</div>
                    <div v-if="row.metricValue !== null && row.metricValue !== undefined" class="cell-sub zpy-num">
                      实测 {{ row.metricValue }}<span v-if="row.compareValue !== null && row.compareValue !== undefined"> / 对比 {{ row.compareValue }}</span>
                    </div>
                  </template>
                </el-table-column>

                <el-table-column label="状态" width="104">
                  <template #default="{ row }">
                    <el-tag :type="row.status === 'ACKNOWLEDGED' ? 'success' : 'warning'" size="small" effect="plain">
                      {{ issueStatusLabel(row.status) }}
                    </el-tag>
                  </template>
                </el-table-column>

                <el-table-column label="操作" width="218" fixed="right">
                  <template #default="{ row }">
                    <div class="issue-actions">
                      <el-button
                        size="small"
                        link
                        type="primary"
                        class="btn-view-raw"
                        :data-testid="`view-raw-${row.id}`"
                        @click="openIssueRawRows(row)"
                      >
                        查看原始行
                      </el-button>
                      <el-button
                        v-if="(row.severity === 'WARNING' || row.severity === 'INFO') && row.status === 'OPEN' && canCalibrate"
                        size="small"
                        type="primary"
                        plain
                        class="btn-ack-issue"
                        :data-testid="`ack-issue-${row.id}`"
                        @click="openAckDialog(row)"
                      >
                        核实说明
                      </el-button>
                      <span v-else-if="row.severity === 'BLOCKER'" class="blocker-hint">须修正源数据</span>
                    </div>
                  </template>
                </el-table-column>
              </el-table>

              <div class="pagination-bar">
                <el-pagination
                  background
                  layout="total, sizes, prev, pager, next"
                  :total="issuesTotal"
                  :current-page="issuesPage"
                  :page-size="issuesPageSize"
                  :page-sizes="[10, 20, 50, 100]"
                  data-testid="issues-pagination"
                  @current-change="onIssuesPageChange"
                  @size-change="onIssuesSizeChange"
                />
              </div>
            </template>
          </el-tab-pane>

          <el-tab-pane label="原始暂存行预览" name="staging" data-testid="staging-tab-pane">
            <div class="staging-toolbar">
              <el-radio-group v-model="stagingEntityType" @change="onStagingEntityChange">
                <el-radio-button v-for="opt in ENTITY_OPTIONS" :key="opt.value" :value="opt.value" :data-testid="`staging-entity-${opt.value}`">
                  {{ opt.label }}
                </el-radio-button>
              </el-radio-group>
              <div class="staging-search">
                <el-input
                  v-model="stagingKeywordInput"
                  size="small"
                  placeholder="按业务键 / 工号搜索暂存行"
                  clearable
                  class="staging-keyword-input"
                  data-testid="staging-keyword-input"
                  @keyup.enter="applyStagingKeyword"
                  @clear="applyStagingKeyword"
                />
                <el-button size="small" type="primary" plain @click="applyStagingKeyword">查询</el-button>
              </div>
            </div>

            <div class="staging-notice zpy-eyebrow">
              只读原样暂存数据（staging_rows.raw_json 永不覆盖修改；行号为含表头的 Excel 实际行号，数据首行从 2 开始）
            </div>

            <el-alert
              v-if="stagingError"
              type="error"
              :title="stagingError"
              :closable="false"
              show-icon
              class="section-alert"
            >
              <el-button size="small" type="danger" plain @click="loadStaging">重试</el-button>
            </el-alert>

            <template v-else>
              <el-table v-loading="stagingLoading" :data="stagingRows" row-key="id" class="staging-table" data-testid="staging-table">
                <template #empty>
                  <el-empty :description="`「${entityLabel(stagingEntityType)}」暂无暂存数据行`" :image-size="80" />
                </template>
                <el-table-column label="行 ID" width="88">
                  <template #default="{ row }"><span class="zpy-num">{{ row.id }}</span></template>
                </el-table-column>
                <el-table-column label="Sheet / 行号" min-width="150">
                  <template #default="{ row }">
                    <div>{{ row.sheetName || '-' }}</div>
                    <div class="cell-sub zpy-num">第 {{ row.rowIndex ?? '-' }} 行</div>
                  </template>
                </el-table-column>
                <el-table-column label="业务键" width="120">
                  <template #default="{ row }"><span class="zpy-num">{{ row.bizKey || '-' }}</span></template>
                </el-table-column>
                <el-table-column label="关联异常" width="96" align="center">
                  <template #default="{ row }">
                    <el-tag v-if="numOrZero(row.relatedIssueCount) > 0" type="warning" size="small" effect="plain" class="zpy-num">
                      {{ row.relatedIssueCount }}
                    </el-tag>
                    <span v-else class="zpy-eyebrow">0</span>
                  </template>
                </el-table-column>
                <el-table-column label="rawJson 原值摘要" min-width="340" show-overflow-tooltip>
                  <template #default="{ row }">
                    <span class="raw-preview-text">{{ stagingPreview(row) || '-' }}</span>
                  </template>
                </el-table-column>
                <el-table-column label="操作" width="100" fixed="right">
                  <template #default="{ row }">
                    <el-button size="small" link type="primary" @click="openSingleStagingRow(row)">查看原值</el-button>
                  </template>
                </el-table-column>
              </el-table>

              <div class="pagination-bar">
                <el-pagination
                  background
                  layout="total, sizes, prev, pager, next"
                  :total="stagingTotal"
                  :current-page="stagingPage"
                  :page-size="stagingPageSize"
                  :page-sizes="[10, 20, 50, 100]"
                  @current-change="onStagingPageChange"
                  @size-change="onStagingSizeChange"
                />
              </div>
            </template>
          </el-tab-pane>
        </el-tabs>
      </section>

      <!-- 吸底操作栏 -->
      <div class="bottom-action-bar zpy-card">
        <div class="precheck-status">
          <template v-if="(batch?.blockerCount ?? 0) > 0 || (batch?.openWarningCount ?? 0) > 0">
            <span class="precheck-dot is-warning"></span>
            <span>
              提交前预检提示：尚有
              <b class="zpy-num num-danger">{{ batch?.blockerCount ?? 0 }}</b> 个阻断问题、
              <b class="zpy-num num-warning">{{ batch?.openWarningCount ?? 0 }}</b> 个提示未确认
            </span>
            <el-button size="small" link type="primary" data-testid="focus-pending-btn" @click="focusPendingIssues">去处理</el-button>
          </template>
          <template v-else>
            <span class="precheck-dot is-ok"></span>
            <span>规则预检状态良好：无未消除阻断问题、无未说明提示（提交仍需服务端复核员工底表非空）</span>
          </template>
        </div>
        <div class="bottom-actions">
          <el-button
            v-if="canImportOps"
            :loading="validating"
            class="validate-batch-btn"
            data-testid="validate-batch-btn"
            @click="runValidate"
          >
            重新运行规则
          </el-button>
          <el-button type="primary" class="go-calibration-btn" data-testid="go-calibration-btn" @click="goCalibration">
            进入校准工作台
          </el-button>
        </div>
      </div>

      <el-alert
        v-if="actionError"
        type="error"
        :title="actionError"
        :closable="true"
        show-icon
        class="floating-error-alert"
        data-testid="import-action-error"
        @close="actionError = ''"
      />
    </template>

    <!-- ACK 弹窗 -->
    <el-dialog
      v-model="ackDialogVisible"
      title="填写核实说明（ACK）"
      width="560px"
      :close-on-click-modal="false"
      data-testid="ack-dialog"
      class="ack-dialog"
    >
      <template v-if="ackIssue">
        <div class="ack-issue-summary soft-panel">
          <div class="ack-summary-top">
            <el-tag :type="severityTag(ackIssue.severity)" size="small">{{ severityLabel(ackIssue.severity) }}</el-tag>
            <span class="zpy-num rule-code-text">{{ ackIssue.ruleCode }}</span>
            <span v-if="ackIssue.bizKey" class="zpy-eyebrow">关联键：{{ ackIssue.bizKey }}</span>
          </div>
          <p class="ack-detail-text">{{ ackIssue.detail }}</p>
        </div>
        <el-form label-position="top" @submit.prevent>
          <el-form-item required label="核实说明（至少 5 个字，提交后状态变为已说明）">
            <el-input
              v-model="ackNote"
              type="textarea"
              :rows="4"
              maxlength="500"
              placeholder="请说明已核实的业务原因、差异来源或线下处理结论（至少 5 个字）"
              class="ack-note-input"
              data-testid="ack-note-input"
            />
            <div class="ack-counter-row">
              <span :class="{ 'ack-invalid-hint': ackNote.trim().length > 0 && !ackValid }" class="zpy-eyebrow">
                当前 {{ ackNote.trim().length }} 字<span v-if="!ackValid">（还需至少 {{ Math.max(0, 5 - ackNote.trim().length) }} 个字）</span>
              </span>
              <el-button size="small" link type="primary" @click="fillAckTemplate">填入参考模板</el-button>
            </div>
          </el-form-item>
        </el-form>
        <el-alert v-if="ackError" type="error" :title="ackError" :closable="false" show-icon data-testid="ack-error-alert" />
      </template>
      <template #footer>
        <el-button @click="ackDialogVisible = false">取消</el-button>
        <el-button
          type="primary"
          :disabled="!ackValid"
          :loading="ackSubmitting"
          class="submit-ack-btn"
          data-testid="submit-ack-btn"
          @click="submitAck"
        >
          确认提交说明
        </el-button>
      </template>
    </el-dialog>

    <!-- 原始行抽屉 -->
    <el-drawer v-model="rawDrawerVisible" :title="rawDrawerTitle" size="780px" class="raw-rows-drawer" data-testid="raw-rows-drawer">
      <div v-if="rawDrawerIssue" class="drawer-issue-context soft-panel">
        <div class="ack-summary-top">
          <el-tag :type="severityTag(rawDrawerIssue.severity)" size="small">{{ severityLabel(rawDrawerIssue.severity) }}</el-tag>
          <b class="zpy-num">{{ rawDrawerIssue.ruleCode }}</b>
          <span class="zpy-eyebrow">规则位置：{{ rawDrawerIssue.sheetName || '-' }} 第 {{ rawDrawerIssue.rowIndex ?? '-' }} 行</span>
        </div>
        <p class="ack-detail-text">{{ rawDrawerIssue.detail }}</p>
      </div>

      <div v-loading="rawDrawerLoading">
        <el-alert
          v-if="rawDrawerError"
          type="error"
          :title="rawDrawerError"
          :closable="false"
          show-icon
          class="section-alert"
        >
          <el-button size="small" type="danger" plain @click="rawDrawerIssue && openIssueRawRows(rawDrawerIssue, relatedPage)">重试</el-button>
        </el-alert>

        <el-alert
          v-if="rawDrawerMissingIds.length > 0"
          type="info"
          :closable="false"
          :title="`部分关联暂存行（ID: ${rawDrawerMissingIds.join(', ')}）不在当前账号数据范围内或未找到`"
          class="section-alert"
        />

        <template v-if="rawDrawerIssue?.relatedTruncated">
          <el-table :data="relatedRows" max-height="480" row-key="stagingRowId" data-testid="related-row-page">
            <el-table-column prop="sheetName" label="工作表" />
            <el-table-column prop="rowIndex" label="源行号" />
            <el-table-column prop="stagingRowId" label="暂存 ID" />
          </el-table>
          <el-pagination :total="relatedCount" :page-size="50" :current-page="relatedPage"
            layout="total, prev, pager, next" @current-change="pageRelated" />
        </template>
        <template v-else-if="rawDrawerRows.length > 0">
          <div v-for="row in rawDrawerRows" :key="asText(row.id)" class="raw-row-card zpy-card">
            <div class="raw-row-head">
              <div class="raw-row-title">
                <el-tag size="small" effect="plain">{{ row.entityType ? entityLabel(asText(row.entityType)) : '暂存行' }}</el-tag>
                <b>{{ row.sheetName || '-' }}!第 {{ row.rowIndex ?? '-' }} 行</b>
                <span class="zpy-eyebrow">（含表头第 {{ row.rowIndex ?? '-' }} 行 · 暂存 ID <span class="zpy-num">{{ row.id }}</span>）</span>
              </div>
              <span class="zpy-eyebrow">业务键：<span class="zpy-num">{{ row.bizKey || rowEmployeeNo(row) || '-' }}</span></span>
            </div>

            <div class="raw-parsed-grid">
              <div class="raw-col">
                <div class="col-caption">raw_json 原始单元格值（原样保留）</div>
                <table class="kv-table">
                  <tbody>
                    <tr v-for="entry in rawEntries(row)" :key="entry.key" :class="{ 'is-highlight': isHighlightedField(entry.key) }">
                      <td class="kv-key">{{ entry.key }}</td>
                      <td class="kv-value">{{ entry.value === '' ? '（空）' : entry.value }}</td>
                    </tr>
                    <tr v-if="rawEntries(row).length === 0">
                      <td colspan="2" class="zpy-eyebrow">rawJson 为空对象</td>
                    </tr>
                  </tbody>
                </table>
              </div>
              <div class="parsed-col">
                <div class="col-caption">parsed_json 解析与枚举映射结果</div>
                <pre class="json-pre">{{ prettyJson(row.parsedJson) }}</pre>
              </div>
            </div>
          </div>
        </template>

        <el-empty
          v-else-if="!rawDrawerLoading && !rawDrawerError"
          :description="rawDrawerIssue ? '该问题为全局/汇总统计类异常，未关联具体暂存行，可在「原始暂存行预览」中查看底表' : '未找到对应的暂存行数据'"
          :image-size="88"
          data-testid="raw-drawer-empty"
        />
      </div>
    </el-drawer>

    <!-- 对账差异工号明细抽屉 -->
    <el-drawer v-model="reconcileDetailVisible" title="部门岗位员工工号明细" size="680px" data-testid="reconcile-detail-drawer">
      <template v-if="reconcileDetailTarget">
        <div class="soft-panel rec-detail-summary">
          <div>{{ reconcileDetailTarget.orgName }}（{{ reconcileDetailTarget.orgCode }}） · {{ reconcileDetailTarget.positionName }}（{{ reconcileDetailTarget.positionCode }}）</div>
          <div class="rec-detail-nums zpy-num">
            底表行数 {{ reconcileDetailTarget.rosterRowCount }} · 去重工号 {{ reconcileDetailTarget.distinctEmployeeCount }} · 上报在岗 {{ reconcileDetailTarget.reportedHeadcount }} · 核定编制 {{ reconcileDetailTarget.authorizedHeadcount }} · 差异 {{ reconcileDetailTarget.diff }}
          </div>
        </div>
        <div v-loading="reconcileDetailLoading">
          <el-alert v-if="reconcileDetailError" type="error" :title="reconcileDetailError" :closable="false" />
          <template v-else>
            <div class="rec-detail-count">匹配到当前范围内员工底表行 <b class="zpy-num">{{ reconcileDetailRows.length }}</b> 行</div>
            <el-table v-if="reconcileDetailRows.length > 0" :data="reconcileDetailRows" size="small" max-height="62vh">
              <el-table-column label="工号" width="120">
                <template #default="{ row }"><span class="zpy-num">{{ row.bizKey || rowEmployeeNo(row) || '-' }}</span></template>
              </el-table-column>
              <el-table-column label="Excel 行号" width="110">
                <template #default="{ row }"><span class="zpy-num">{{ row.sheetName }}!{{ row.rowIndex }}</span></template>
              </el-table-column>
              <el-table-column label="绩效 / 潜力" min-width="130">
                <template #default="{ row }">
                  <span class="zpy-num">
                    {{ pickFirst(asRecord(row.rawJson), ['绩效等级']) ?? '-' }} / {{ pickFirst(asRecord(row.rawJson), ['潜力等级']) ?? '-' }}
                  </span>
                </template>
              </el-table-column>
            </el-table>
            <el-empty v-else description="未匹配到该部门岗位的底表行（可能存在上报编制有数但底表缺人的情况）" :image-size="80" />
          </template>
        </div>
      </template>
    </el-drawer>
  </div>
</template>

<style scoped>
.section-gap {
  margin-bottom: 16px;
}

.section-card {
  margin-bottom: 16px;
}

.import-card,
.reconcile-card,
.issues-card {
  padding: 20px 22px;
}

.card-sub-desc {
  margin: 6px 0 0;
  font-size: 12px;
  color: var(--zpy-ink-3);
  line-height: 1.5;
}

.header-btns {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.header-btns .el-button + .el-button {
  margin-left: 0;
}

.section-alert {
  margin-top: 14px;
}

.section-alert :deep(.el-button) {
  margin-top: 8px;
}

.import-grid {
  display: grid;
  grid-template-columns: minmax(0, 1.15fr) minmax(0, 1fr);
  gap: 20px;
  margin-top: 16px;
}

.upload-panel,
.sample-panel {
  padding: 16px;
  border: 1px solid var(--zpy-line);
  border-radius: 12px;
  background: var(--zpy-surface-2);
}

.panel-label {
  font-size: 13px;
  font-weight: 600;
  color: var(--zpy-ink);
  margin-bottom: 12px;
}

.upload-inner {
  padding: 14px 12px;
}

.upload-main-text {
  font-size: 14px;
  color: var(--zpy-accent);
  font-weight: 500;
}

.upload-sub-text {
  margin-top: 6px;
  font-size: 12px;
  color: var(--zpy-ink-3);
  line-height: 1.5;
}

.upload-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 12px;
}

.upload-actions .el-button + .el-button {
  margin-left: 0;
}

.sample-select-row {
  display: flex;
  gap: 10px;
}

.sample-select {
  flex: 1;
  min-width: 0;
}

.sample-select-row .el-button {
  margin-left: 0;
  flex-shrink: 0;
}

.sample-info-box {
  margin-top: 12px;
  padding: 12px;
  background: var(--zpy-surface);
  border: 1px solid var(--zpy-line);
  border-radius: 8px;
}

.sample-code-line {
  font-size: 12px;
  color: var(--zpy-accent);
  font-weight: 600;
}

.sample-desc-text {
  margin: 6px 0 0;
  font-size: 12px;
  color: var(--zpy-ink-2);
  line-height: 1.6;
}

.sample-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 8px;
}

.samples-error-row {
  margin-top: 10px;
}

.samples-error-row .el-button {
  margin-top: 6px;
}

.sample-empty-tip {
  margin-top: 10px;
}

.security-tip {
  background-color: var(--zpy-surface-2);
}

.ignored-sensitive-alert {
  border: 2px solid var(--zpy-warning);
  padding: 14px 18px;
}

.ignored-sensitive-alert :deep(.el-alert__title) {
  font-size: 14px;
  font-weight: 700;
  color: var(--zpy-ink);
}

.ignored-sensitive-alert :deep(.el-alert__description) {
  color: var(--zpy-ink);
}

.import-summary-box {
  margin-top: 14px;
  padding: 12px 16px;
  border: 1px solid var(--zpy-accent-line);
  background: var(--zpy-accent-soft);
  border-radius: 10px;
}

.summary-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.summary-title {
  font-weight: 600;
  font-size: 13px;
  color: var(--zpy-ink);
}

.summary-message {
  margin: 6px 0 0;
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.summary-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 8px;
}

.summary-chip {
  padding: 2px 8px;
  background: var(--zpy-surface);
  border-radius: 6px;
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.files-meta-list {
  margin-top: 12px;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.file-meta-item {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  font-size: 12px;
  color: var(--zpy-ink-2);
  padding: 6px 10px;
  background: var(--zpy-surface-2);
  border-radius: 6px;
}

.file-role-tag {
  color: var(--zpy-accent);
  font-weight: 600;
}

.file-name {
  color: var(--zpy-ink);
  font-weight: 500;
}

.file-hash {
  font-size: 11px;
  color: var(--zpy-ink-3);
  cursor: help;
}

.kpi-grid {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 14px;
}

.kpi-card {
  padding: 16px 18px;
  border-top: 3px solid var(--zpy-line-strong);
}

.kpi-card.is-danger {
  border-top-color: var(--zpy-danger);
}

.kpi-card.is-warning {
  border-top-color: var(--zpy-warning);
}

.kpi-clickable {
  cursor: pointer;
}

.kpi-clickable:hover {
  border-top-color: var(--zpy-accent);
}

.kpi-label {
  font-size: 12px;
  color: var(--zpy-ink-2);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.kpi-value {
  margin-top: 8px;
  font-size: 30px;
  font-weight: 700;
  line-height: 1.15;
  color: var(--zpy-ink);
}

.kpi-foot {
  margin-top: 8px;
  font-size: 11px;
  color: var(--zpy-ink-3);
}

.num-danger {
  color: var(--zpy-danger) !important;
}

.num-warning {
  color: var(--zpy-warning) !important;
}

.rule-meta-bar {
  display: flex;
  flex-wrap: wrap;
  gap: 20px;
  margin-top: 10px;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.rule-meta-bar b {
  color: var(--zpy-ink-2);
  font-weight: 500;
}

.reconcile-summary-strip {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 12px;
  padding: 12px 16px;
  margin: 14px 0;
  background: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: 10px;
}

.rec-summary-item {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.rec-summary-item b {
  font-size: 20px;
  color: var(--zpy-ink);
}

.reconcile-table :deep(.reconcile-mismatch-row > td.el-table__cell) {
  background-color: var(--zpy-danger-soft) !important;
}

.cell-sub {
  font-size: 12px;
  color: var(--zpy-ink-3);
  line-height: 1.4;
}

.diff-value {
  font-size: 14px;
}

.issues-filter-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  margin-bottom: 14px;
}

.filter-select-sm {
  width: 168px;
}

.filter-select-md {
  width: 170px;
}

.filter-select-rule {
  width: 240px;
}

.issues-count-text {
  margin-left: auto;
}

.issue-expand-box {
  padding: 8px 16px 8px 46px;
  background: var(--zpy-surface-2);
  font-size: 13px;
  line-height: 1.8;
  color: var(--zpy-ink-2);
}

.expand-line {
  word-break: break-word;
}

.ack-note-line {
  color: var(--zpy-success);
}

.rule-code-text {
  font-size: 12px;
  font-weight: 600;
  color: var(--zpy-ink);
}

.loc-text {
  font-size: 12px;
  color: var(--zpy-ink);
}

.empty-raw {
  color: var(--zpy-danger);
  font-size: 12px;
}

.expected-text {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.issue-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.issue-actions .el-button + .el-button {
  margin-left: 0;
}

.blocker-hint {
  font-size: 12px;
  color: var(--zpy-danger);
}

.staging-toolbar {
  display: flex;
  flex-wrap: wrap;
  justify-content: space-between;
  align-items: center;
  gap: 12px;
  margin-bottom: 10px;
}

.staging-search {
  display: flex;
  align-items: center;
  gap: 8px;
}

.staging-keyword-input {
  width: 230px;
}

.staging-notice {
  margin-bottom: 12px;
}

.raw-preview-text {
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.bottom-action-bar {
  position: sticky;
  bottom: 12px;
  z-index: 12;
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 14px 20px;
  margin-top: 4px;
  box-shadow: var(--zpy-shadow-md);
}

.precheck-status {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  color: var(--zpy-ink-2);
}

.precheck-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
}

.precheck-dot.is-warning {
  background: var(--zpy-warning);
}

.precheck-dot.is-ok {
  background: var(--zpy-success);
}

.bottom-actions {
  display: flex;
  gap: 10px;
}

.bottom-actions .el-button + .el-button {
  margin-left: 0;
}

.floating-error-alert {
  position: fixed;
  right: 24px;
  bottom: 86px;
  z-index: 30;
  width: 460px;
  max-width: calc(100vw - 48px);
  box-shadow: var(--zpy-shadow-md);
}

.ack-issue-summary {
  margin-bottom: 14px;
}

.ack-summary-top {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.ack-detail-text {
  margin: 8px 0 0;
  font-size: 13px;
  color: var(--zpy-ink-2);
  line-height: 1.6;
}

.ack-counter-row {
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: 4px;
}

.ack-invalid-hint {
  color: var(--zpy-danger);
}

.drawer-issue-context {
  margin-bottom: 16px;
}

.raw-row-card {
  padding: 14px 16px;
  margin-bottom: 14px;
}

.raw-row-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 10px;
}

.raw-row-title {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  font-size: 13px;
}

.raw-parsed-grid {
  display: grid;
  grid-template-columns: minmax(0, 1.15fr) minmax(0, 1fr);
  gap: 14px;
}

.col-caption {
  font-size: 12px;
  color: var(--zpy-ink-3);
  margin-bottom: 6px;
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

.kv-table tr.is-highlight td {
  background: var(--zpy-danger-soft);
  color: var(--zpy-danger);
  font-weight: 600;
}

.kv-key {
  width: 38%;
  background: var(--zpy-surface-2);
  color: var(--zpy-ink-2);
}

.kv-value {
  color: var(--zpy-ink);
}

.json-pre {
  margin: 0;
  padding: 10px;
  background: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: 8px;
  font-family: var(--zpy-font-mono);
  font-size: 11px;
  line-height: 1.5;
  max-height: 360px;
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-all;
}

.rec-detail-summary {
  margin-bottom: 14px;
}

.rec-detail-nums {
  margin-top: 6px;
  color: var(--zpy-ink);
}

.rec-detail-count {
  font-size: 13px;
  color: var(--zpy-ink-2);
  margin-bottom: 10px;
}

@media (max-width: 1360px) {
  .kpi-grid {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}
</style>
