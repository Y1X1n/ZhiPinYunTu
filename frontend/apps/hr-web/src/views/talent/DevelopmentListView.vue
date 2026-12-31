<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { useTalentStore } from '../../stores/talent';
import { onBeforeRouteLeave, useRoute, useRouter } from 'vue-router';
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

const route = useRoute();
const talent = useTalentStore();
const restored = talent.takeListFilters(route.path);
const items = ref<DevEmployeeRow[]>([]);
const total = ref(0);
const page = ref(Number(restored.page) || 1);
const pageSize = ref(Number(restored.size) || 10);
const loading = ref(false);
const errorMsg = ref('');

const filters = reactive({
  orgId: (Number(restored.orgId) || '') as number | '',
  evidenceLevel: String(restored.evidenceLevel ?? ''),
  status: String(restored.status ?? ''),
  keyword: String(restored.keyword ?? ''),
});
const appliedKeyword = ref(filters.keyword);
onBeforeRouteLeave(to => {
  if (to.path.startsWith('/talent/development/')) {
    talent.listReturn = { path: route.path, filters: {
      ...filters, keyword: appliedKeyword.value, page: page.value, size: pageSize.value,
    } };
  }
});

const orgOptions = ref<FlatOrgOption[]>([]);
const orgLoading = ref(false);
const orgError = ref('');

const statsLoading = ref(false);
const statsError = ref('');
const scopeOptions = [{ value: '', label: '授权范围人数' }, ...EVIDENCE_FILTER_OPTIONS];
const counts = ref<number[]>([]);
const pageWishes = computed(() => items.value.filter(row => row.hasValidWish).length);
const pagePlans = computed(() => items.value.filter(row =>
  ['DRAFT', 'CONFIRMED', 'COMMUNICATED'].includes(row.latestPlanStatus)).length);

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

let listRequest = 0;
async function loadList(): Promise<void> {
  const request = ++listRequest;
  appliedKeyword.value = filters.keyword.trim();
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
    if (request !== listRequest) return;
    const nextTotal = typeof res.total === 'number' ? res.total : Number(res.total ?? 0);
    const list = (Array.isArray(res.items) ? res.items : []).map(parseEmployeeRow);
    if (list.length === 0 && page.value > Math.max(1, Math.ceil(nextTotal / pageSize.value))) {
      page.value = Math.max(1, Math.ceil(nextTotal / pageSize.value));
      await loadList();
      return;
    }
    items.value = list;
    total.value = Number.isFinite(nextTotal) ? nextTotal : list.length;
  } catch (err) {
    if (request !== listRequest) return;
    items.value = [];
    total.value = 0;
    errorMsg.value = errText(err, '加载员工发展列表失败');
  } finally {
    if (request === listRequest) loading.value = false;
  }
}

let statsRequest = 0;
async function loadStats(): Promise<void> {
  const request = ++statsRequest;
  statsLoading.value = true;
  statsError.value = '';
  counts.value = [];
  try {
    // Use the server's permission-scoped totals. Never extrapolate from a page of employees.
    const totals = await Promise.all(scopeOptions.map(async option => {
      const { total } = await listDevEmployees({ page: 1, pageSize: 1, evidenceLevel: option.value || undefined });
      if (!Number.isSafeInteger(total) || total < 0) throw new Error();
      return total;
    }));
    if (request !== statsRequest) return;
    if (totals[0] !== totals.slice(1).reduce((sum, count) => sum + count, 0)) {
      statsError.value = '统计期间员工数据发生变化，请重试';
      return;
    }
    counts.value = totals;
  } catch {
    if (request === statsRequest) statsError.value = '暂时无法获取完整统计';
  } finally {
    if (request === statsRequest) statsLoading.value = false;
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

function showScope(level: string): void {
  filters.orgId = '';
  filters.evidenceLevel = level;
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
        <span class="zpy-eyebrow">员工发展</span>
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

    <div v-if="!statsError" v-loading="statsLoading" class="stats-block">
      <div class="stats-grid" data-testid="development-stats">
        <button
          v-for="(opt, i) in scopeOptions" :key="opt.value" type="button"
          class="stat-card zpy-card" :disabled="statsLoading"
          :aria-pressed="filters.evidenceLevel === opt.value && !filters.orgId && !filters.status && !appliedKeyword"
          @click="showScope(opt.value)"
        >
          <span class="stat-label">{{ opt.label }}</span>
          <strong class="stat-value zpy-num">{{ counts[i] ?? '—' }}</strong>
        </button>
      </div>
      <p class="stats-scope-note">按全部授权员工统计。选择上方人数可查看名单，并清除其他筛选条件。</p>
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
            @keyup.enter="onFilterChange"
            @clear="onFilterChange"
          />

          <el-button type="primary" class="search-btn" data-testid="search-btn" :loading="loading" @click="onFilterChange">
            查询
          </el-button>
          <el-button class="reset-btn" @click="showScope('')">重置</el-button>
        </div>
        <span v-if="!loading && !errorMsg" class="filter-meta" role="status">
          共 {{ total }} 名员工
          <template v-if="items.length"> · 本页 {{ pageWishes }} 人已提交有效意愿，{{ pagePlans }} 人已有草稿或定稿</template>
        </span>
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
        <div v-loading="loading" class="roster" data-testid="dev-employee-table">
          <el-empty v-if="!items.length && !loading" :description="emptyDescription" :image-size="90" />
          <article v-for="row in items" :key="row.employeeId" class="dev-row">
            <div>
              <strong>{{ row.displayName || '未命名员工' }} <small>{{ row.employeeNo }}</small></strong>
              <span>{{ [row.orgName, row.positionName, row.jobLevel].filter(Boolean).join(' · ') || '暂无岗位信息' }}</span>
              <small v-if="row.jobFamily">{{ row.jobFamily }}</small>
            </div>
            <div v-if="row.officialEvalCount">
              <span>绩效 {{ row.latestPerf || '—' }} · 潜力 {{ potentialLabel(row.latestPotential) }}</span>
              <small>{{ row.latestPeriod || '最近正式评价' }} · 共 {{ row.officialEvalCount }} 期</small>
            </div>
            <small v-else>暂无已审批评价</small>
            <div>
              <span>{{ row.hasValidWish ? row.wishDirection || '已提交有效意愿' : '暂无有效意愿' }}</span>
              <small>{{ planStatusMeta(row.latestPlanStatus).label }}</small>
            </div>
            <div>
              <el-tag :type="evidenceBadge(row.evidenceLevel).type" effect="light">
                {{ evidenceBadge(row.evidenceLevel).label }}
              </el-tag>
              <small v-if="row.missingCount > 0">待补 {{ row.missingCount }} 项</small>
            </div>
            <el-button type="primary" link data-testid="enter-dev-discussion" :disabled="!row.employeeId || loading"
              :aria-label="`进入${row.displayName || row.employeeNo}的发展讨论`" @click="goDetail(row)">
              进入发展讨论
            </el-button>
          </article>
        </div>

        <div class="pagination-bar">
          <el-pagination
            background
            layout="sizes, prev, pager, next" :pager-count="5"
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
  grid-template-columns: repeat(4, minmax(0, 1fr));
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

.stat-card { font: inherit; text-align: left; cursor: pointer; border: 1px solid var(--zpy-line); }
.stat-card:hover, .stat-card[aria-pressed="true"] { border-color: var(--zpy-accent); }
.stat-card[aria-pressed="true"] .stat-value { color: var(--zpy-accent); }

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

.filter-controls { flex: 1 1 100%; }
.filter-select, .keyword-input { flex: 1 1 155px; min-width: 0; }

.filter-controls .el-button + .el-button {
  margin-left: 0;
}

.filter-meta {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.roster { min-height: 90px; }
.dev-row {
  display: grid;
  grid-template-columns: minmax(0, 1.5fr) minmax(0, 1.1fr) minmax(0, 1fr) 112px auto;
  align-items: center;
  gap: 14px;
  padding: 16px 0;
  border-top: 1px solid var(--zpy-line);
  color: var(--zpy-ink-2);
  font-size: 13px;
  line-height: 1.6;
  overflow-wrap: anywhere;
}
.dev-row > div { display: grid; justify-items: start; gap: 3px; }
.dev-row strong { color: var(--zpy-ink); font-size: 15px; }
.dev-row small { color: var(--zpy-ink-2); font-size: 12px; font-weight: 400; }
.pagination-bar :deep(.el-pagination) { flex-wrap: wrap; row-gap: 8px; }
@media (max-width: 1080px) {
  .dev-row { grid-template-columns: 1fr 1fr; }
  .dev-row > :first-child { grid-column: 1 / -1; }
  .dev-row > .el-button { justify-self: start; }
}
@media (max-width: 860px) {
  .stats-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; }
  .table-card, .stat-card { padding: 14px; }
}
@media (max-width: 560px) {
  .filter-select, .keyword-input { flex-basis: 100%; }
  .pagination-bar :deep(.el-pagination__sizes) { width: 100%; }
}
</style>
