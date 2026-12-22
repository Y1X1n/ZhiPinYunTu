<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import type { InventoryBatch, InventorySamplePackage } from '../../api/inventory';
import {
  createInventoryBatch,
  listInventoryBatches,
  listInventorySamples,
} from '../../api/inventory';
import { getOrgTree } from '../../api/talentMember';
import { useTalentStore } from '../../stores/talent';
import {
  BATCH_STATUS_OPTIONS,
  asArray,
  asRecord,
  batchStatusLabel,
  batchStatusTag,
  errText,
  flattenOrgTree,
  fmtDateTime,
  normalizeBatch,
} from '../../components/talent/inventory/inventoryMeta';
import type { FlatOrgOption } from '../../components/talent/inventory/inventoryMeta';

const router = useRouter();
const talentStore = useTalentStore();

const batches = ref<InventoryBatch[]>([]);
const total = ref(0);
const page = ref(1);
const pageSize = ref(20);
const loading = ref(false);
const loadError = ref('');
const statusFilter = ref('');
const keywordInput = ref('');
const keywordApplied = ref('');
const pendingApprovalTotal = ref(0);
const pendingCountLoading = ref(false);

const canCreate = computed(() => talentStore.hasPerm('inv:import'));
const canApprove = computed(() => talentStore.hasPerm('inv:approve'));
const isAllCompanyScope = computed(() => talentStore.context?.dataScope === 'ALL_COMPANY');
const scopeText = computed(() => (isAllCompanyScope.value ? '全公司' : '本部门管辖范围'));

const emptyDescription = computed(() => {
  if (statusFilter.value || keywordApplied.value) {
    return '未找到符合当前筛选条件的盘点批次，请调整状态或关键字后重试';
  }
  return canCreate.value
    ? '暂无盘点批次，点击右上角「新建批次」创建第一个盘点批次'
    : '当前数据范围内暂无盘点批次';
});

async function loadBatches(): Promise<void> {
  loading.value = true;
  loadError.value = '';
  try {
    const params: Record<string, string | number> = {
      page: page.value,
      pageSize: pageSize.value,
    };
    if (statusFilter.value) params.status = statusFilter.value;
    if (keywordApplied.value) params.keyword = keywordApplied.value;
    const res = await listInventoryBatches(params);
    batches.value = asArray<Record<string, unknown>>(res.items).map(normalizeBatch);
    total.value = res.total ?? 0;
  } catch (err) {
    batches.value = [];
    total.value = 0;
    loadError.value = errText(err);
  } finally {
    loading.value = false;
  }
}

async function loadPendingApprovalCount(): Promise<void> {
  if (!canApprove.value) return;
  pendingCountLoading.value = true;
  try {
    const res = await listInventoryBatches({ status: 'PENDING_APPROVAL', page: 1, pageSize: 1 });
    pendingApprovalTotal.value = res.total ?? 0;
  } catch {
    pendingApprovalTotal.value = 0;
  } finally {
    pendingCountLoading.value = false;
  }
}

function applyFilters(): void {
  keywordApplied.value = keywordInput.value.trim();
  page.value = 1;
  void loadBatches();
}

function resetFilters(): void {
  statusFilter.value = '';
  keywordInput.value = '';
  keywordApplied.value = '';
  page.value = 1;
  void loadBatches();
}

function onStatusChange(): void {
  page.value = 1;
  void loadBatches();
}

function filterPendingApprovals(): void {
  statusFilter.value = 'PENDING_APPROVAL';
  page.value = 1;
  void loadBatches();
}

function onPageChange(nextPage: number): void {
  page.value = nextPage;
  void loadBatches();
}

function onPageSizeChange(nextSize: number): void {
  pageSize.value = nextSize;
  page.value = 1;
  void loadBatches();
}

function goBatch(row: { id: number }, target: 'import' | 'analysis' | 'calibration'): void {
  void router.push(`/talent/inventory/${row.id}/${target}`);
}

// ---------------- 新建批次对话框 ----------------
const createDialogVisible = ref(false);
const creating = ref(false);
const createError = ref('');
const createForm = reactive({
  title: '',
  periodLabel: '',
  scopeMode: 'COMPANY' as 'COMPANY' | 'DEPT',
  scopeOrgId: undefined as number | undefined,
  samplePackageCode: '',
});

const allOrgOptions = ref<FlatOrgOption[]>([]);
const orgLoading = ref(false);
const orgError = ref('');

const orgOptions = computed<FlatOrgOption[]>(() => {
  if (isAllCompanyScope.value) return allOrgOptions.value;
  const allowed = new Set((talentStore.context?.orgIds ?? []).map(Number));
  if (allowed.size === 0) return allOrgOptions.value;
  const filtered = allOrgOptions.value.filter((item) => allowed.has(item.id));
  return filtered.length > 0 ? filtered : allOrgOptions.value;
});

const samples = ref<InventorySamplePackage[]>([]);
const samplesLoading = ref(false);
const samplesLoaded = ref(false);
const samplesError = ref('');

const selectedSample = computed(
  () => samples.value.find((item) => item.code === createForm.samplePackageCode) ?? null,
);

async function loadOrgOptions(): Promise<void> {
  orgLoading.value = true;
  orgError.value = '';
  try {
    const tree = await getOrgTree();
    allOrgOptions.value = flattenOrgTree(asArray(tree));
    if (createForm.scopeMode === 'DEPT' && !createForm.scopeOrgId && orgOptions.value.length > 0) {
      createForm.scopeOrgId = orgOptions.value[0].id;
    }
  } catch (err) {
    orgError.value = errText(err);
  } finally {
    orgLoading.value = false;
  }
}

async function loadSamples(): Promise<void> {
  if (!canCreate.value) return;
  samplesLoading.value = true;
  samplesError.value = '';
  try {
    const res = await listInventorySamples();
    samples.value = asArray<InventorySamplePackage>(res);
    samplesLoaded.value = true;
  } catch (err) {
    samplesError.value = errText(err);
  } finally {
    samplesLoading.value = false;
  }
}

async function openCreateDialog(): Promise<void> {
  await talentStore.load();
  createForm.title = '';
  const now = new Date();
  createForm.periodLabel = `${now.getFullYear()}H${now.getMonth() < 6 ? 1 : 2}`;
  createForm.scopeMode = isAllCompanyScope.value ? 'COMPANY' : 'DEPT';
  createForm.scopeOrgId = undefined;
  createForm.samplePackageCode = '';
  createError.value = '';
  createDialogVisible.value = true;

  void loadOrgOptions();
  if (!samplesLoaded.value) void loadSamples();
}

function onScopeModeChange(): void {
  if (createForm.scopeMode === 'COMPANY') {
    createForm.scopeOrgId = undefined;
  } else if (!createForm.scopeOrgId && orgOptions.value.length > 0) {
    createForm.scopeOrgId = orgOptions.value[0].id;
  }
}

async function submitCreate(): Promise<void> {
  createError.value = '';
  const title = createForm.title.trim();
  const periodLabel = createForm.periodLabel.trim();
  if (!title) {
    createError.value = '请填写批次标题';
    return;
  }
  if (title.length > 120) {
    createError.value = '批次标题不能超过 120 字';
    return;
  }
  if (!periodLabel) {
    createError.value = '请填写盘点周期（如 2026H2）';
    return;
  }
  if (createForm.scopeMode === 'COMPANY' && !isAllCompanyScope.value) {
    createError.value = '当前账号无全公司数据范围，只能创建本部门批次';
    return;
  }
  if (createForm.scopeMode === 'DEPT' && !createForm.scopeOrgId) {
    createError.value = '请选择部门范围对应的部门';
    return;
  }

  creating.value = true;
  try {
    const body: Record<string, unknown> = {
      title,
      periodLabel,
      scopeMode: createForm.scopeMode,
      scopeOrgId: createForm.scopeMode === 'DEPT' ? createForm.scopeOrgId : null,
    };
    if (createForm.samplePackageCode) {
      body.samplePackageCode = createForm.samplePackageCode;
    }
    const created = asRecord(await createInventoryBatch(body));
    const batch = normalizeBatch(created);
    ElMessage.success(
      createForm.samplePackageCode ? '批次已创建并载入受控测试包' : '盘点批次创建成功',
    );
    createDialogVisible.value = false;
    void loadPendingApprovalCount();
    if (batch.id) {
      await router.push(`/talent/inventory/${batch.id}/import`);
    } else {
      await router.push('/talent/inventory');
    }
  } catch (err) {
    createError.value = errText(err);
  } finally {
    creating.value = false;
  }
}

onMounted(async () => {
  await talentStore.load();
  await Promise.all([loadBatches(), loadPendingApprovalCount()]);
});
</script>

<template>
  <div class="inventory-list-page page-stage">
    <div class="page-head">
      <div class="page-head-main">
        <div class="zpy-eyebrow page-eyebrow">人才盘点 · GJ-INV</div>
        <h2 class="page-head-title zpy-display">人才盘点批次</h2>
        <p class="page-head-desc">
          归集盘点底表与编制材料，执行确定性规则检查、梯队分布分析与多人校准审批。当前数据范围：{{ scopeText }}。
        </p>
      </div>
      <div class="page-head-actions">
        <el-badge
          v-if="canApprove"
          :value="pendingApprovalTotal"
          :hidden="pendingApprovalTotal === 0 && !pendingCountLoading"
          :max="99"
          class="pending-badge"
          type="warning"
        >
          <el-button :loading="loading" data-testid="filter-pending-btn" class="filter-pending-btn" @click="filterPendingApprovals">
            待审批批次
          </el-button>
        </el-badge>
        <el-button :loading="loading" data-testid="refresh-list-btn" @click="loadBatches(); loadPendingApprovalCount()">
          刷新
        </el-button>
        <el-button
          v-if="canCreate"
          type="primary"
          class="create-batch-btn"
          data-testid="create-batch-btn"
          @click="openCreateDialog"
        >
          新建批次
        </el-button>
      </div>
    </div>

    <div class="zpy-card filter-card">
      <div class="filter-bar">
        <div class="filter-left">
          <span class="filter-label">批次状态</span>
          <el-select
            v-model="statusFilter"
            placeholder="全部状态"
            clearable
            class="status-select"
            data-testid="batch-status-filter"
            @change="onStatusChange"
          >
            <el-option label="全部状态" value="" />
            <el-option v-for="opt in BATCH_STATUS_OPTIONS" :key="opt.value" :label="opt.label" :value="opt.value" />
          </el-select>
          <el-input
            v-model="keywordInput"
            placeholder="搜索批次号、标题或周期关键字"
            clearable
            class="keyword-input"
            data-testid="batch-keyword-input"
            @keyup.enter="applyFilters"
            @clear="applyFilters"
          />
          <el-button type="primary" plain data-testid="search-batch-btn" @click="applyFilters">查询</el-button>
          <el-button data-testid="reset-batch-filter-btn" @click="resetFilters">重置</el-button>
        </div>
        <div class="filter-meta toolbar-meta">共 <span class="zpy-num">{{ total }}</span> 个批次</div>
      </div>
    </div>

    <div v-if="loadError" class="error-block">
      <el-alert type="error" :title="loadError" :closable="false" show-icon data-testid="batches-error-alert">
        <el-button size="small" type="danger" plain data-testid="retry-batches-btn" @click="loadBatches">
          重试加载
        </el-button>
      </el-alert>
    </div>

    <div class="zpy-card table-card">
      <el-table
        v-loading="loading"
        :data="batches"
        row-key="id"
        class="inventory-batch-table"
        data-testid="inventory-batch-table"
      >
        <template #empty>
          <el-empty :description="emptyDescription" :image-size="96" data-testid="batches-empty">
            <el-button v-if="canCreate" type="primary" @click="openCreateDialog">新建批次</el-button>
          </el-empty>
        </template>

        <el-table-column label="批次号" min-width="165" show-overflow-tooltip>
          <template #default="{ row }">
            <button type="button" class="batch-no-link zpy-num" @click="goBatch(row, 'import')">
              {{ row.batchNo || '-' }}
            </button>
          </template>
        </el-table-column>

        <el-table-column prop="title" label="批次标题" min-width="200" show-overflow-tooltip />

        <el-table-column label="盘点范围" min-width="150">
          <template #default="{ row }">
            <el-tag v-if="row.scopeOrgId === null || row.scopeOrgId === undefined" type="primary" effect="light">
              全公司
            </el-tag>
            <el-tag v-else type="info" effect="plain" :title="`部门 ID：${row.scopeOrgId}`">
              {{ row.scopeOrgName || `部门 #${row.scopeOrgId}` }}
            </el-tag>
          </template>
        </el-table-column>

        <el-table-column prop="periodLabel" label="周期" width="124">
          <template #default="{ row }">
            <span class="mono-period">{{ row.periodLabel || '-' }}</span>
          </template>
        </el-table-column>

        <el-table-column label="修订版" width="96" align="center">
          <template #default="{ row }">
            <span class="revision-text zpy-num">R{{ row.currentRevision }}</span>
          </template>
        </el-table-column>

        <el-table-column label="状态" width="122">
          <template #default="{ row }">
            <el-tag :type="batchStatusTag(row.status)" effect="light">{{ batchStatusLabel(row.status) }}</el-tag>
          </template>
        </el-table-column>

        <el-table-column label="阻断 / 提示" width="148">
          <template #default="{ row }">
            <div class="issue-counts zpy-num">
              <span :class="{ 'num-danger': (row.blockerCount ?? 0) > 0 }">{{ row.blockerCount ?? 0 }}</span>
              <span class="sep">/</span>
              <span :class="{ 'num-warning': (row.warningCount ?? 0) > 0 }">{{ row.warningCount ?? 0 }}</span>
            </div>
            <div v-if="row.openWarningCount !== undefined" class="open-warning-sub">
              未说明 <span class="zpy-num">{{ row.openWarningCount }}</span>
            </div>
          </template>
        </el-table-column>

        <el-table-column label="更新时间" width="158">
          <template #default="{ row }">
            <span class="time-text zpy-num">{{ fmtDateTime(row.updatedAt) }}</span>
          </template>
        </el-table-column>

        <el-table-column label="操作" fixed="right" width="276">
          <template #default="{ row }">
            <div class="row-actions">
              <el-button
                size="small"
                class="btn-go-import"
                :data-testid="`batch-import-${row.id}`"
                @click="goBatch(row, 'import')"
              >
                导入检查
              </el-button>
              <el-button
                size="small"
                class="btn-go-analysis"
                :data-testid="`batch-analysis-${row.id}`"
                @click="goBatch(row, 'analysis')"
              >
                分布分析
              </el-button>
              <el-button
                size="small"
                :type="row.status === 'PENDING_APPROVAL' && canApprove ? 'primary' : 'default'"
                :plain="!(row.status === 'PENDING_APPROVAL' && canApprove)"
                class="btn-go-calibration"
                :data-testid="`batch-calibration-${row.id}`"
                @click="goBatch(row, 'calibration')"
              >
                {{ row.status === 'PENDING_APPROVAL' && canApprove ? '审批处理' : '校准审批' }}
              </el-button>
            </div>
          </template>
        </el-table-column>
      </el-table>

      <div class="pagination-bar">
        <el-pagination
          background
          layout="total, sizes, prev, pager, next, jumper"
          :total="total"
          :current-page="page"
          :page-size="pageSize"
          :page-sizes="[10, 20, 50, 100]"
          data-testid="batch-pagination"
          @current-change="onPageChange"
          @size-change="onPageSizeChange"
        />
      </div>
    </div>

    <el-dialog
      v-model="createDialogVisible"
      title="新建人才盘点批次"
      width="600px"
      :close-on-click-modal="false"
      class="create-batch-dialog"
      data-testid="create-batch-dialog"
    >
      <div class="create-scope-hint">
        <span class="zpy-eyebrow">当前账号数据范围</span>
        <el-tag size="small" :type="isAllCompanyScope ? 'primary' : 'info'" effect="plain">{{ scopeText }}</el-tag>
        <span class="zpy-eyebrow">创建后锁定当前已发布知识包与 INVENTORY 生效规则版本</span>
      </div>

      <el-form label-position="top" class="create-form" @submit.prevent>
        <el-form-item label="批次标题（必填）" required>
          <el-input
            v-model="createForm.title"
            maxlength="120"
            show-word-limit
            placeholder="例如：2026 下半年全公司人才盘点（模拟）"
            class="create-title-input"
            data-testid="create-title-input"
          />
        </el-form-item>

        <el-form-item label="盘点周期（必填）" required>
          <el-input
            v-model="createForm.periodLabel"
            maxlength="40"
            placeholder="例如：2026H2 或 2026 下半年"
            class="create-period-input"
            data-testid="create-period-input"
          />
        </el-form-item>

        <el-form-item label="盘点范围" required>
          <el-radio-group v-model="createForm.scopeMode" class="scope-mode-group" @change="onScopeModeChange">
            <el-radio value="COMPANY" :disabled="!isAllCompanyScope" data-testid="scope-mode-company">全公司</el-radio>
            <el-radio value="DEPT" data-testid="scope-mode-dept">本部门</el-radio>
          </el-radio-group>
          <div v-if="!isAllCompanyScope" class="field-hint">
            您的角色为部门管辖范围，仅可创建本部门批次（全公司选项已锁定）。
          </div>
        </el-form-item>

        <el-form-item v-if="createForm.scopeMode === 'DEPT'" label="所属部门（必选）" required>
          <el-select
            v-model="createForm.scopeOrgId"
            filterable
            placeholder="请选择部门"
            class="scope-org-select"
            data-testid="scope-org-select"
            :loading="orgLoading"
          >
            <el-option v-for="opt in orgOptions" :key="opt.id" :label="opt.label" :value="opt.id" />
          </el-select>
          <div v-if="orgError" class="field-error-row">
            <el-alert type="error" :title="orgError" :closable="false" size="small" />
            <el-button size="small" @click="loadOrgOptions">重试部门树</el-button>
          </div>
        </el-form-item>

        <el-form-item label="同时载入受控测试包（可选）">
          <el-select
            v-model="createForm.samplePackageCode"
            clearable
            filterable
            placeholder="不载入（创建后手动上传材料）"
            class="sample-package-select"
            data-testid="create-sample-select"
            :loading="samplesLoading"
          >
            <el-option v-for="pkg in samples" :key="pkg.code" :label="`${pkg.name}（${pkg.code}）`" :value="pkg.code">
              <div class="sample-option">
                <div class="sample-option-name">{{ pkg.name }} <span class="zpy-num sample-code">{{ pkg.code }}</span></div>
                <div class="sample-option-desc">{{ pkg.description }}</div>
              </div>
            </el-option>
          </el-select>
          <div v-if="selectedSample" class="sample-detail soft-panel">
            <div class="sample-desc">{{ selectedSample.description }}</div>
            <div v-if="selectedSample.expectedIssueHighlights?.length" class="sample-highlights">
              <span class="zpy-eyebrow">预期演示重点：</span>
              <el-tag
                v-for="(highlight, idx) in selectedSample.expectedIssueHighlights"
                :key="idx"
                size="small"
                type="warning"
                effect="plain"
              >
                {{ highlight }}
              </el-tag>
            </div>
          </div>
          <div v-if="samplesError" class="field-error-row">
            <el-alert type="warning" :title="`测试包列表加载失败：${samplesError}`" :closable="false" />
            <el-button size="small" @click="loadSamples">重试</el-button>
          </div>
        </el-form-item>
      </el-form>

      <el-alert
        v-if="createError"
        type="error"
        :title="createError"
        :closable="false"
        show-icon
        class="create-error-alert"
        data-testid="create-error-alert"
      />

      <template #footer>
        <el-button @click="createDialogVisible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="creating"
          class="submit-create-btn"
          data-testid="submit-create-btn"
          @click="submitCreate"
        >
          创建并进入材料导入
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.page-eyebrow {
  margin-bottom: 6px;
}

.pending-badge {
  margin-right: 4px;
}

.filter-card {
  padding: 16px 20px;
  margin-bottom: 16px;
}

.filter-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.filter-left {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}

.filter-label {
  font-size: 13px;
  color: var(--zpy-ink-2);
}

.status-select {
  width: 180px;
}

.keyword-input {
  width: 280px;
}

.error-block {
  margin-bottom: 16px;
}

.error-block :deep(.el-button) {
  margin-top: 8px;
}

.table-card {
  padding: 8px 20px 20px;
}

.batch-no-link {
  appearance: none;
  background: none;
  border: none;
  padding: 0;
  color: var(--zpy-accent);
  font-size: 13px;
  cursor: pointer;
  text-align: left;
}

.batch-no-link:hover {
  text-decoration: underline;
}

.mono-period {
  color: var(--zpy-ink-2);
  font-size: 13px;
}

.revision-text {
  font-weight: 600;
  color: var(--zpy-accent);
}

.issue-counts {
  font-size: 14px;
  font-weight: 600;
  color: var(--zpy-ink);
}

.issue-counts .sep {
  color: var(--zpy-ink-3);
  margin: 0 5px;
  font-weight: 400;
}

.num-danger {
  color: var(--zpy-danger);
}

.num-warning {
  color: var(--zpy-warning);
}

.open-warning-sub {
  font-size: 11px;
  color: var(--zpy-ink-3);
}

.time-text {
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.row-actions {
  display: flex;
  align-items: center;
  gap: 6px;
}

.row-actions .el-button + .el-button {
  margin-left: 0;
}

.create-scope-hint {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  padding: 10px 12px;
  margin-bottom: 16px;
  background: var(--zpy-surface-2);
  border-radius: 8px;
}

.create-form :deep(.el-form-item) {
  margin-bottom: 18px;
}

.field-hint {
  margin-top: 6px;
  font-size: 12px;
  color: var(--zpy-ink-3);
  line-height: 1.5;
}

.scope-org-select,
.sample-package-select {
  width: 100%;
}

.field-error-row {
  width: 100%;
  margin-top: 8px;
}

.field-error-row .el-button {
  margin-top: 6px;
}

.sample-option {
  padding: 4px 0;
}

.sample-option-name {
  font-size: 13px;
  color: var(--zpy-ink);
}

.sample-code {
  color: var(--zpy-ink-3);
  font-size: 12px;
  margin-left: 4px;
}

.sample-option-desc {
  font-size: 12px;
  color: var(--zpy-ink-3);
  white-space: normal;
  line-height: 1.4;
}

.sample-detail {
  width: 100%;
  margin-top: 8px;
  padding: 10px 12px;
}

.sample-desc {
  color: var(--zpy-ink-2);
  font-size: 12px;
}

.sample-highlights {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  margin-top: 8px;
}

.create-error-alert {
  margin-top: 4px;
}
</style>
