<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { useRouter } from 'vue-router';
import { listDevEmployees } from '../../api/development';
import { getOrgTree } from '../../api/talentMember';
import {
  asBool,
  asNum,
  asStr,
  asRecord,
  errText,
  evidenceLevelMeta,
  flattenOrgTree,
  planStatusMeta,
  potentialLabel,
  type TagType,
} from '../../components/talent/dev/devUtils';

interface DevEmployeeRow {
  employeeId: number;
  employeeNo: string;
  displayName: string;
  orgId: number | null;
  orgName: string;
  positionId: number | null;
  positionName: string;
  jobFamily: string;
  jobLevel: string;
  officialEvalCount: number;
  latestPerf: string;
  latestPotential: string;
  latestPeriod: string;
  hasValidWish: boolean;
  wishDirection: string;
  evidenceLevel: string;
  missingCount: number;
  latestPlanId: number | null;
  latestPlanStatus: string;
}

interface FlatOrgOption {
  id: number;
  label: string;
  orgName: string;
}

const EVIDENCE_FILTER_OPTIONS: Array<{ value: string; label: string }> = [
  { value: 'SUFFICIENT', label: '证据完备' },
  { value: 'PARTIAL', label: '部分缺项' },
  { value: 'INSUFFICIENT', label: '核心证据不足' },
];

const PLAN_STATUS_FILTER_OPTIONS: Array<{ value: string; label: string }> = [
  { value: 'DRAFT', label: '草稿' },
  { value: 'CONFIRMED', label: '已确认定稿' },
  { value: 'COMMUNICATED', label: '已沟通' },
  { value: 'NEED_MORE_EVIDENCE', label: '证据不足待补充' },
  { value: 'GENERATING', label: '生成中' },
  { value: 'GENERATE_FAILED', label: '生成失败' },
];

const router = useRouter();

function parseEmployeeRow(raw: unknown): DevEmployeeRow {
  const rec = asRecord(raw) ?? {};
  return {
    employeeId: asNum(rec.employeeId ?? rec.id) ?? 0,
    employeeNo: asStr(rec.employeeNo),
    displayName: asStr(rec.displayName ?? rec.name),
    orgId: asNum(rec.orgId),
    orgName: asStr(rec.orgName),
    positionId: asNum(rec.positionId),
    positionName: asStr(rec.positionName),
    jobFamily: asStr(rec.jobFamily),
    jobLevel: asStr(rec.jobLevel),
    officialEvalCount: asNum(rec.officialEvalCount) ?? 0,
    latestPerf: asStr(rec.latestPerf),
    latestPotential: asStr(rec.latestPotential),
    latestPeriod: asStr(rec.latestPeriod),
    hasValidWish: asBool(rec.hasValidWish),
    wishDirection: asStr(rec.wishDirection),
    evidenceLevel: asStr(rec.evidenceLevel),
    missingCount: asNum(rec.missingCount) ?? 0,
    latestPlanId: asNum(rec.latestPlanId),
    latestPlanStatus: asStr(rec.latestPlanStatus),
  };
}

const items = ref<DevEmployeeRow[]>([]);
const total = ref(0);
const page = ref(1);
const pageSize = ref(10);
const loading = ref(false);
const errorMsg = ref('');

const filters = reactive({
  orgId: '' as number | '',
  evidenceLevel: '',
  status: '',
  keyword: '',
});

const orgOptions = ref<FlatOrgOption[]>([]);
const orgLoading = ref(false);
const orgError = ref('');

const statsLoading = ref(false);
const statsError = ref('');
const statsSummary = ref({
  total: 0,
  sampleSize: 0,
  validWish: 0,
  sufficient: 0,
  draftOrFinal: 0,
  insufficient: 0,
});

const hasActiveFilter = computed(
  () =>
    filters.orgId !== '' ||
    filters.evidenceLevel !== '' ||
    filters.status !== '' ||
    filters.keyword.trim() !== '',
);

const emptyDescription = computed(() =>
  hasActiveFilter.value
    ? '当前筛选条件下暂无员工记录，可调整部门、证据完备度或关键字后重试'
    : '当前授权范围内暂无员工发展档案，请先确认盘点与员工主档数据',
);

async function loadList(): Promise<void> {
  loading.value = true;
  errorMsg.value = '';
  const params: Record<string, string | number | undefined> = {
    page: page.value,
    pageSize: pageSize.value,
  };
  if (filters.orgId !== '') params.orgId = Number(filters.orgId);
  if (filters.evidenceLevel) params.evidenceLevel = filters.evidenceLevel;
  if (filters.status) params.status = filters.status;
  if (filters.keyword.trim()) params.keyword = filters.keyword.trim();
  try {
    const res = await listDevEmployees(params);
    const nextTotal = typeof res.total === 'number' ? res.total : Number(res.total ?? 0);
    const list = (Array.isArray(res.items) ? res.items : []).map(parseEmployeeRow);
    if (list.length === 0 && nextTotal > 0 && page.value > 1) {
      page.value = Math.max(1, Math.ceil(nextTotal / pageSize.value));
      await loadList();
      return;
    }
    items.value = list;
    total.value = Number.isFinite(nextTotal) ? nextTotal : list.length;
  } catch (err) {
    items.value = [];
    total.value = 0;
    errorMsg.value = errText(err, '加载员工发展列表失败');
  } finally {
    loading.value = false;
  }
}

async function loadStats(): Promise<void> {
  statsLoading.value = true;
  statsError.value = '';
  try {
    const res = await listDevEmployees({ page: 1, pageSize: 100 });
    const list = (Array.isArray(res.items) ? res.items : []).map(parseEmployeeRow);
    const draftOrFinalStatuses = new Set(['DRAFT', 'CONFIRMED', 'COMMUNICATED']);
    statsSummary.value = {
      total: typeof res.total === 'number' ? res.total : list.length,
      sampleSize: list.length,
      validWish: list.filter((r) => r.hasValidWish).length,
      sufficient: list.filter((r) => r.evidenceLevel === 'SUFFICIENT').length,
      draftOrFinal: list.filter((r) => draftOrFinalStatuses.has(r.latestPlanStatus)).length,
      insufficient: list.filter((r) => r.evidenceLevel === 'INSUFFICIENT').length,
    };
  } catch (err) {
    statsError.value = errText(err, '加载发展统计摘要失败');
  } finally {
    statsLoading.value = false;
  }
}

async function loadOrgs(): Promise<void> {
  orgLoading.value = true;
  orgError.value = '';
  try {
    const tree = await getOrgTree();
    orgOptions.value = flattenOrgTree(Array.isArray(tree) ? tree : []);
  } catch (err) {
    orgOptions.value = [];
    orgError.value = errText(err, '加载部门树失败');
  } finally {
    orgLoading.value = false;
  }
}

function onFilterChange(): void {
  page.value = 1;
  void loadList();
}

function onSearch(): void {
  page.value = 1;
  void loadList();
}

function onReset(): void {
  filters.orgId = '';
  filters.evidenceLevel = '';
  filters.status = '';
  filters.keyword = '';
  page.value = 1;
  void loadList();
}

function onPageChange(next: number): void {
  page.value = next;
  void loadList();
}

function onSizeChange(size: number): void {
  pageSize.value = size;
  page.value = 1;
  void loadList();
}

function goDetail(row: DevEmployeeRow): void {
  if (!row.employeeId) return;
  void router.push(`/talent/development/${row.employeeId}`);
}

function evidenceBadge(level: string): { label: string; type: TagType } {
  return evidenceLevelMeta(level);
}

function refreshAll(): void {
  void loadList();
  void loadStats();
}

onMounted(() => {
  void loadOrgs();
  void loadStats();
  void loadList();
});
</script>

<template>
  <div class="dev-list-page" data-testid="development-list-page">
    <div class="page-head">
      <div class="page-head-main">
        <span class="zpy-eyebrow">GJ-DEV · 员工发展总览</span>
        <h2 class="page-head-title zpy-display">员工发展总览</h2>
        <p class="page-head-desc">
          基于已审批正式评价、已核实项目经历与本人有效意愿开展发展讨论；评价随周期动态变化，不构成固定人才标签。
        </p>
      </div>
      <div class="page-head-actions">
        <el-button :loading="loading || statsLoading" @click="refreshAll">刷新</el-button>
      </div>
    </div>

    <el-alert
      v-if="statsError"
      type="error"
      show-icon
      :closable="false"
      class="section-alert"
      :title="statsError"
    >
      <template #default>
        <div class="alert-body-row">
          <span>统计摘要暂未加载成功，可单独重试，不影响下方列表查询。</span>
          <el-button size="small" @click="loadStats">重试统计</el-button>
        </div>
      </template>
    </el-alert>

    <div v-loading="statsLoading" class="stats-block">
      <div class="stats-grid" data-testid="development-stats">
        <div class="stat-card zpy-card">
          <span class="stat-label">授权范围人数</span>
          <strong class="stat-value zpy-num">{{ statsSummary.total }}</strong>
          <span class="stat-note">按数据权限过滤的员工数</span>
        </div>
        <div class="stat-card zpy-card">
          <span class="stat-label">有效意愿人数</span>
          <strong class="stat-value zpy-num accent">{{ statsSummary.validWish }}</strong>
          <span class="stat-note">样本内已提交且未过期</span>
        </div>
        <div class="stat-card zpy-card">
          <span class="stat-label">证据完备人数</span>
          <strong class="stat-value zpy-num success">{{ statsSummary.sufficient }}</strong>
          <span class="stat-note">证据等级 SUFFICIENT</span>
        </div>
        <div class="stat-card zpy-card">
          <span class="stat-label">已有草稿 / 定稿</span>
          <strong class="stat-value zpy-num accent">{{ statsSummary.draftOrFinal }}</strong>
          <span class="stat-note">含草稿、已定稿与已沟通</span>
        </div>
        <div class="stat-card zpy-card">
          <span class="stat-label">证据不足人数</span>
          <strong class="stat-value zpy-num danger">{{ statsSummary.insufficient }}</strong>
          <span class="stat-note">核心证据不足待补充</span>
        </div>
      </div>
      <p class="stats-scope-note">
        统计口径：基于当前账号数据权限范围内未筛选的员工摘要，抽取前 {{ statsSummary.sampleSize }} 条计算细分指标（范围内共
        <span class="zpy-num">{{ statsSummary.total }}</span> 人<span v-if="statsSummary.total > statsSummary.sampleSize">，超出前 100 条的员工未计入下方四项细分计数</span><span v-else>，已覆盖全部范围内员工</span>）；上方筛选条件仅影响列表，不改变统计口径。
      </p>
    </div>

    <el-alert
      v-if="orgError"
      type="warning"
      show-icon
      :closable="false"
      class="section-alert"
      :title="`部门筛选数据加载失败：${orgError}`"
    >
      <template #default>
        <el-button size="small" @click="loadOrgs">重试加载部门</el-button>
      </template>
    </el-alert>

    <section class="zpy-card table-card">
      <div class="filter-bar" data-testid="development-filters">
        <div class="filter-controls">
          <el-select
            v-model="filters.orgId"
            clearable
            filterable
            :loading="orgLoading"
            placeholder="全部部门（可搜索）"
            class="filter-select dept-select"
            data-testid="org-filter"
            @change="onFilterChange"
          >
            <el-option
              v-for="opt in orgOptions"
              :key="opt.id"
              :label="opt.label"
              :value="opt.id"
            />
          </el-select>

          <el-select
            v-model="filters.evidenceLevel"
            clearable
            placeholder="证据完备度（全部）"
            class="filter-select"
            data-testid="evidence-level-filter"
            @change="onFilterChange"
          >
            <el-option
              v-for="opt in EVIDENCE_FILTER_OPTIONS"
              :key="opt.value"
              :label="opt.label"
              :value="opt.value"
            />
          </el-select>

          <el-select
            v-model="filters.status"
            clearable
            placeholder="最新计划状态（全部）"
            class="filter-select plan-status-select"
            @change="onFilterChange"
          >
            <el-option
              v-for="opt in PLAN_STATUS_FILTER_OPTIONS"
              :key="opt.value"
              :label="opt.label"
              :value="opt.value"
            />
          </el-select>

          <el-input
            v-model="filters.keyword"
            clearable
            placeholder="按工号或姓名搜索"
            class="keyword-input"
            data-testid="keyword-input"
            @keyup.enter="onSearch"
            @clear="onSearch"
          />

          <el-button type="primary" class="search-btn" data-testid="search-btn" :loading="loading" @click="onSearch">
            查询
          </el-button>
          <el-button class="reset-btn" @click="onReset">重置</el-button>
        </div>
        <span class="filter-meta">共 <span class="zpy-num">{{ total }}</span> 名员工</span>
      </div>

      <el-alert
        v-if="errorMsg"
        type="error"
        show-icon
        :closable="false"
        class="section-alert"
        data-testid="list-error-alert"
        :title="errorMsg"
      >
        <template #default>
          <div class="alert-body-row">
            <span>列表加载失败，请检查网络或权限后重试。</span>
            <el-button size="small" type="danger" plain data-testid="retry-list-btn" @click="loadList">
              重试
            </el-button>
          </div>
        </template>
      </el-alert>

      <template v-if="!errorMsg">
        <el-table
          v-loading="loading"
          :data="items"
          row-key="employeeId"
          class="dev-table"
          data-testid="dev-employee-table"
        >
          <template #empty>
            <el-empty :description="emptyDescription" :image-size="90" />
          </template>

          <el-table-column label="工号与姓名" min-width="160">
            <template #default="{ row }">
              <div class="emp-cell">
                <span class="emp-no zpy-num">{{ row.employeeNo || '—' }}</span>
                <span class="emp-name">{{ row.displayName || '—' }}</span>
              </div>
            </template>
          </el-table-column>

          <el-table-column label="部门 / 岗位 / 职级" min-width="230">
            <template #default="{ row }">
              <div class="org-pos-cell">
                <span class="org-name">{{ row.orgName || '—' }}</span>
                <span class="pos-line">
                  {{ row.positionName || '—' }}
                  <el-tag v-if="row.jobLevel" size="small" effect="plain" type="info" class="level-tag">
                    {{ row.jobLevel }}
                  </el-tag>
                </span>
                <span v-if="row.jobFamily" class="family-text">{{ row.jobFamily }}</span>
              </div>
            </template>
          </el-table-column>

          <el-table-column label="最近正式评价" min-width="220">
            <template #default="{ row }">
              <div v-if="row.latestPeriod || row.latestPerf || row.latestPotential" class="eval-cell">
                <span class="eval-line">
                  <span class="zpy-num">{{ row.latestPeriod || '—' }}</span>
                  <span>绩效 {{ row.latestPerf || '—' }}</span>
                  <span>/ 潜力 {{ potentialLabel(row.latestPotential) }}</span>
                </span>
                <span class="eval-sub">仅已审批快照 · 共 {{ row.officialEvalCount }} 期</span>
              </div>
              <span v-else class="no-eval-text">暂无已审批评价</span>
            </template>
          </el-table-column>

          <el-table-column label="意愿方向" min-width="170" show-overflow-tooltip>
            <template #default="{ row }">
              <el-tag v-if="row.hasValidWish" type="primary" effect="light" class="wish-tag">
                {{ row.wishDirection || '已提交有效意愿' }}
              </el-tag>
              <el-tag v-else type="info" effect="light" class="wish-tag wish-empty">未提交意愿</el-tag>
            </template>
          </el-table-column>

          <el-table-column label="证据完备度" width="150">
            <template #default="{ row }">
              <div class="evidence-cell">
                <el-tag :type="evidenceBadge(row.evidenceLevel).type" effect="light">
                  {{ evidenceBadge(row.evidenceLevel).label }}
                </el-tag>
                <span v-if="row.missingCount > 0" class="missing-count">
                  待补 <span class="zpy-num">{{ row.missingCount }}</span> 项
                </span>
              </div>
            </template>
          </el-table-column>

          <el-table-column label="最新计划状态" width="150">
            <template #default="{ row }">
              <el-tag :type="planStatusMeta(row.latestPlanStatus).type" effect="plain">
                {{ planStatusMeta(row.latestPlanStatus).label }}
              </el-tag>
            </template>
          </el-table-column>

          <el-table-column label="操作" width="160" fixed="right">
            <template #default="{ row }">
              <el-button
                type="primary"
                link
                class="enter-discussion-btn"
                data-testid="enter-dev-discussion"
                :disabled="!row.employeeId"
                @click="goDetail(row)"
              >
                进入发展讨论
              </el-button>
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
            :page-sizes="[10, 20, 50]"
            data-testid="dev-pagination"
            @current-change="onPageChange"
            @size-change="onSizeChange"
          />
        </div>
      </template>
    </section>
  </div>
</template>

<style scoped>
.section-alert {
  margin-bottom: 14px;
}

.alert-body-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-top: 4px;
}

.stats-block {
  margin-bottom: 18px;
}

.stats-grid {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 14px;
}

.stat-card {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 18px 20px;
}

.stat-label {
  font-size: 13px;
  color: var(--zpy-ink-2);
}

.stat-value {
  font-size: 30px;
  font-weight: 600;
  line-height: 1.2;
  color: var(--zpy-ink);
}

.stat-value.accent {
  color: var(--zpy-accent);
}

.stat-value.success {
  color: var(--zpy-success);
}

.stat-value.danger {
  color: var(--zpy-danger);
}

.stat-note {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.stats-scope-note {
  margin: 10px 2px 0;
  font-size: 12px;
  line-height: 1.6;
  color: var(--zpy-ink-3);
}

.table-card {
  padding: 20px 22px;
}

.filter-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 16px;
}

.filter-controls {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}

.filter-select {
  width: 186px;
}

.dept-select {
  width: 220px;
}

.plan-status-select {
  width: 196px;
}

.keyword-input {
  width: 210px;
}

.filter-controls .el-button + .el-button {
  margin-left: 0;
}

.filter-meta {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.emp-cell {
  display: flex;
  align-items: baseline;
  gap: 10px;
}

.emp-no {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.emp-name {
  font-size: 14px;
  font-weight: 500;
  color: var(--zpy-ink);
}

.org-pos-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.org-name {
  font-weight: 500;
  color: var(--zpy-ink);
}

.pos-line {
  display: flex;
  align-items: center;
  gap: 6px;
  color: var(--zpy-ink-2);
}

.family-text {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.eval-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.eval-line {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  color: var(--zpy-ink);
}

.eval-sub {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.no-eval-text {
  font-size: 13px;
  color: var(--zpy-ink-3);
}

.wish-tag {
  max-width: 100%;
}

.evidence-cell {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 4px;
}

.missing-count {
  font-size: 12px;
  color: var(--zpy-warning);
}

@media (max-width: 1280px) {
  .stats-grid {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}

@media (max-width: 860px) {
  .stats-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
