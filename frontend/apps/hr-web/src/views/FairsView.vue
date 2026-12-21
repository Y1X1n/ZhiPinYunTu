<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import {
  ApiError,
  addFairJob,
  applyFair,
  fetchFairs,
  fetchMyFairDetail,
  fetchMyFairs,
  fetchMyJobs,
  removeFairJob,
} from '../api';
import type { FairJobLink, FairSummary, FairType, JobCard, MyFairDetail, MyFairItem } from '../api';
import ZpyEmpty from '../components/ZpyEmpty.vue';
import {
  fairStatusLabel,
  fairStatusTag,
  fairTypeLabel,
  fairTypeTag,
  jobStatusLabel,
  jobStatusTag,
  participationStatusLabel,
  participationStatusTag,
} from '../constants/labels';
import { formatDateTime, getErrorMessage } from '../utils/format';

/**
 * 招聘会（HR-FAIR-01 / HR-FAIR-02 / HR-FAIR-03，见 docs/M3_CONTRACTS.md §1、§6.2）：
 * - Tab「招聘会」：GET /api/fair/fairs?type=&page=&pageSize=10 已发布招聘会卡片列表；
 * - 点击卡片打开右侧抽屉：GET /api/fair/fairs/{id}/my-fair 展示招聘会信息 + 本企业报名状态：
 *   - participation=null → 「报名参展」（POST /api/fair/fairs/{id}/apply，成功刷新详情，错误展示 ApiError.message）；
 *   - PENDING → 「报名审核中」；REJECTED → 「已驳回」+ 驳回原因（不提供重复报名）；
 *   - APPROVED → 「已通过」+「关联职位」：展示已关联职位并支持解除（DELETE /api/fair/fairs/{fairId}/jobs/{jobId}），
 *     「添加职位」弹窗从 GET /api/job/jobs/mine?status=PUBLISHED&pageSize=100 选择未关联职位（POST .../jobs）；
 * - Tab「我的报名」：GET /api/fair/my-fairs?page=&pageSize=10 本企业报名记录表格（点击标题可回看详情）。
 */
const PAGE_SIZE = 10;

type TabName = 'list' | 'mine';

const TYPE_FILTER_OPTIONS: { label: string; value: FairType | '' }[] = [
  { label: '全部', value: '' },
  { label: '校园招聘会', value: 'CAMPUS' },
  { label: '社会招聘会', value: 'SOCIAL' },
];

const activeTab = ref<TabName>('list');

/* ------------------------------ Tab 1：招聘会列表 ------------------------------ */

const fairType = ref<FairType | ''>('');
const fairPage = ref(1);
const fairTotal = ref(0);
const fairs = ref<FairSummary[]>([]);
const fairsLoading = ref(false);
const fairsError = ref<string | null>(null);

async function loadFairs(): Promise<void> {
  fairsLoading.value = true;
  fairsError.value = null;
  try {
    const res = await fetchFairs({
      type: (fairType.value || undefined) as FairType | undefined,
      page: fairPage.value,
      pageSize: PAGE_SIZE,
    });
    fairs.value = res.items ?? [];
    fairTotal.value = res.total ?? 0;
  } catch (err) {
    fairs.value = [];
    fairTotal.value = 0;
    fairsError.value = getErrorMessage(err, '招聘会列表加载失败');
    ElMessage.error(fairsError.value);
  } finally {
    fairsLoading.value = false;
  }
}

function onFairTypeChange(value: string | number | boolean | undefined): void {
  fairType.value = value === 'CAMPUS' || value === 'SOCIAL' ? value : '';
  fairPage.value = 1;
  void loadFairs();
}

function onFairPageChange(nextPage: number): void {
  fairPage.value = nextPage;
  void loadFairs();
}

/* ------------------------------ 详情抽屉 ------------------------------ */

const drawerVisible = ref(false);
const detailFairId = ref<number | null>(null);
const detailLoading = ref(false);
const detailError = ref<string | null>(null);
const detail = ref<MyFairDetail | null>(null);
const applying = ref(false);
const removingJobId = ref<number | null>(null);

/* 添加职位弹窗 */
const addDialogVisible = ref(false);
const availableJobs = ref<JobCard[]>([]);
const availableLoading = ref(false);
const availableError = ref<string | null>(null);
const addingJobId = ref<number | null>(null);

const detailFair = computed(() => detail.value?.fair ?? null);
const participation = computed(() => detail.value?.participation ?? null);
/** 契约 §1 中已关联职位位于 my-fair 顶层 jobs；同时兼容内嵌于 participation.jobs 的实现 */
const participationJobs = computed<FairJobLink[]>(
  () => detail.value?.jobs ?? detail.value?.participation?.jobs ?? [],
);

function openDetail(fairId: number): void {
  drawerVisible.value = true;
  detailFairId.value = fairId;
  detail.value = null;
  detailError.value = null;
  void loadDetail(fairId);
}

async function loadDetail(fairId: number): Promise<void> {
  detailLoading.value = true;
  detailError.value = null;
  try {
    const res = await fetchMyFairDetail(fairId);
    if (detailFairId.value === fairId) {
      detail.value = res;
    }
  } catch (err) {
    if (detailFairId.value === fairId) {
      detail.value = null;
      detailError.value = getErrorMessage(err, '招聘会详情加载失败');
      ElMessage.error(detailError.value);
    }
  } finally {
    if (detailFairId.value === fairId) {
      detailLoading.value = false;
    }
  }
}

function retryDetail(): void {
  if (detailFairId.value !== null) {
    void loadDetail(detailFairId.value);
  }
}

function onDrawerClosed(): void {
  detailFairId.value = null;
  detail.value = null;
  detailError.value = null;
  detailLoading.value = false;
  applying.value = false;
  removingJobId.value = null;
  addDialogVisible.value = false;
}

async function onApply(): Promise<void> {
  const fairId = detailFairId.value;
  if (fairId === null || applying.value) {
    return;
  }
  applying.value = true;
  try {
    await applyFair(fairId);
    ElMessage.success('报名已提交，等待平台审核');
    await loadDetail(fairId);
  } catch (err) {
    // 30001 企业未认证 / 40012 未入驻 / 42004 已报名等：展示后端 ApiError.message
    ElMessage.error(getErrorMessage(err, '报名失败，请稍后重试'));
    // 42004（已存在报名记录）：刷新详情同步最新报名状态
    if (err instanceof ApiError && err.code === 42004) {
      await loadDetail(fairId);
    }
  } finally {
    applying.value = false;
  }
}

async function onRemoveJob(job: FairJobLink): Promise<void> {
  const fairId = detailFairId.value;
  if (fairId === null || removingJobId.value !== null) {
    return;
  }
  try {
    await ElMessageBox.confirm(
      `确定解除职位《${job.title}》与本场招聘会的关联吗？`,
      '解除职位关联',
      {
        type: 'warning',
        confirmButtonText: '解除关联',
        cancelButtonText: '取消',
        closeOnClickModal: false,
      },
    );
  } catch {
    // 用户取消 / 关闭弹窗
    return;
  }
  removingJobId.value = job.jobId;
  try {
    await removeFairJob(fairId, job.jobId);
    ElMessage.success('已解除职位关联');
    await loadDetail(fairId);
  } catch (err) {
    ElMessage.error(getErrorMessage(err));
  } finally {
    removingJobId.value = null;
  }
}

async function loadAvailableJobs(): Promise<void> {
  availableLoading.value = true;
  availableError.value = null;
  try {
    const res = await fetchMyJobs({ status: 'PUBLISHED', page: 1, pageSize: 100 });
    const linkedIds = new Set(participationJobs.value.map((job) => job.jobId));
    availableJobs.value = (res.items ?? []).filter((job) => !linkedIds.has(job.id));
  } catch (err) {
    availableJobs.value = [];
    availableError.value = getErrorMessage(err, '招聘中职位加载失败');
  } finally {
    availableLoading.value = false;
  }
}

function openAddDialog(): void {
  if (!detail.value) {
    return;
  }
  addDialogVisible.value = true;
  void loadAvailableJobs();
}

function onAddDialogClosed(): void {
  availableJobs.value = [];
  availableError.value = null;
  addingJobId.value = null;
}

async function onAddJob(job: JobCard): Promise<void> {
  const fairId = detailFairId.value;
  if (fairId === null || addingJobId.value !== null) {
    return;
  }
  addingJobId.value = job.id;
  try {
    await addFairJob(fairId, job.id);
    ElMessage.success('职位已关联到招聘会');
    addDialogVisible.value = false;
    await loadDetail(fairId);
  } catch (err) {
    ElMessage.error(getErrorMessage(err));
  } finally {
    addingJobId.value = null;
  }
}

/* ------------------------------ Tab 2：我的报名 ------------------------------ */

const myFairPage = ref(1);
const myFairTotal = ref(0);
const myFairs = ref<MyFairItem[]>([]);
const myFairsLoading = ref(false);
const myFairsError = ref<string | null>(null);

async function loadMyFairs(): Promise<void> {
  myFairsLoading.value = true;
  myFairsError.value = null;
  try {
    const res = await fetchMyFairs({ page: myFairPage.value, pageSize: PAGE_SIZE });
    myFairs.value = res.items ?? [];
    myFairTotal.value = res.total ?? 0;
  } catch (err) {
    myFairs.value = [];
    myFairTotal.value = 0;
    myFairsError.value = getErrorMessage(err, '报名记录加载失败');
    ElMessage.error(myFairsError.value);
  } finally {
    myFairsLoading.value = false;
  }
}

function onTabChange(name: string | number): void {
  activeTab.value = name === 'mine' ? 'mine' : 'list';
  if (activeTab.value === 'mine') {
    void loadMyFairs();
  }
}

function onMyFairPageChange(nextPage: number): void {
  myFairPage.value = nextPage;
  void loadMyFairs();
}

function openFromMyFair(row: MyFairItem): void {
  activeTab.value = 'list';
  openDetail(row.fairId);
}

/* ------------------------------ 展示辅助 ------------------------------ */

function fairPlace(fair: { location?: string | null; onlineUrl?: string | null }): string {
  if (fair.location) {
    return fair.location;
  }
  if (fair.onlineUrl) {
    return '线上';
  }
  return '地点待定';
}

function fairTimeRange(fair: { startAt: string; endAt: string }): string {
  return `${formatDateTime(fair.startAt)} ~ ${formatDateTime(fair.endAt)}`;
}

onMounted(() => {
  void loadFairs();
});
</script>

<template>
  <div class="fairs-page">
    <div class="page-head">
      <div class="page-head-main">
        <h2 class="page-head-title zpy-display">招聘会</h2>
        <p class="page-head-desc">浏览平台招聘会，报名参展并管理本企业关联职位</p>
      </div>
    </div>

    <el-card shadow="never" class="fairs-card">
      <el-tabs v-model="activeTab" @tab-change="onTabChange">
        <!-- Tab 1：已发布招聘会 -->
        <el-tab-pane label="招聘会" name="list">
          <div class="toolbar">
            <div class="toolbar-left">
              <el-radio-group :model-value="fairType" @change="onFairTypeChange">
                <el-radio-button
                  v-for="opt in TYPE_FILTER_OPTIONS"
                  :key="opt.value || 'ALL'"
                  :value="opt.value"
                >
                  {{ opt.label }}
                </el-radio-button>
              </el-radio-group>
            </div>
            <el-button :loading="fairsLoading" @click="loadFairs">刷新</el-button>
          </div>

          <div v-if="fairsError && fairs.length === 0" class="state-block">
            <ZpyEmpty title="招聘会列表加载失败" :description="fairsError || ''">
              <el-button type="primary" :loading="fairsLoading" @click="loadFairs">重试</el-button>
            </ZpyEmpty>
          </div>

          <div v-else v-loading="fairsLoading" class="fair-list-wrap">
            <ZpyEmpty
              v-if="!fairsLoading && fairs.length === 0"
              description="暂无已发布的招聘会"
              :size="40"
            />
            <el-row v-else :gutter="16">
              <el-col
                v-for="fair in fairs"
                :key="fair.id"
                :xs="24"
                :sm="12"
                :lg="8"
                class="fair-col"
              >
                <el-card shadow="never" class="fair-item" @click="openDetail(fair.id)">
                  <div class="fair-item-head">
                    <span class="fair-item-title" :title="fair.title">{{ fair.title }}</span>
                    <el-tag :type="fairTypeTag(fair.type)" effect="light" size="small">
                      {{ fairTypeLabel(fair.type) }}
                    </el-tag>
                  </div>
                  <div class="fair-item-meta">
                    <span class="meta-label">时间</span>
                    <span>{{ fairTimeRange(fair) }}</span>
                  </div>
                  <div class="fair-item-meta">
                    <span class="meta-label">地点</span>
                    <span>{{ fairPlace(fair) }}</span>
                  </div>
                  <div class="fair-item-meta">
                    <span class="meta-label">参展企业</span>
                    <span>{{ fair.companyCount ?? 0 }} 家</span>
                  </div>
                  <p class="fair-item-desc">{{ fair.description || '暂无简介' }}</p>
                </el-card>
              </el-col>
            </el-row>

            <div class="pagination-bar">
              <el-pagination
                background
                layout="total, prev, pager, next, jumper"
                :total="fairTotal"
                :current-page="fairPage"
                :page-size="PAGE_SIZE"
                @current-change="onFairPageChange"
              />
            </div>
          </div>
        </el-tab-pane>

        <!-- Tab 2：我的报名 -->
        <el-tab-pane label="我的报名" name="mine" lazy>
          <div class="toolbar">
            <span class="toolbar-tip">共 {{ myFairTotal }} 条报名记录，点击招聘会标题可查看详情</span>
            <el-button :loading="myFairsLoading" @click="loadMyFairs">刷新</el-button>
          </div>

          <div v-if="myFairsError && myFairs.length === 0" class="state-block">
            <ZpyEmpty title="报名记录加载失败" :description="myFairsError || ''">
              <el-button type="primary" :loading="myFairsLoading" @click="loadMyFairs">重试</el-button>
            </ZpyEmpty>
          </div>

          <template v-else>
            <el-table
              v-loading="myFairsLoading"
              :data="myFairs"
              row-key="fairId"
              class="my-fair-table"
            >
              <template #empty>
                <ZpyEmpty compact description="暂无招聘会报名记录" :size="36" />
              </template>

              <el-table-column label="招聘会标题" min-width="200" show-overflow-tooltip>
                <template #default="{ row }">
                  <el-button link type="primary" @click="openFromMyFair(row)">
                    {{ row.title }}
                  </el-button>
                </template>
              </el-table-column>

              <el-table-column label="类型" width="120">
                <template #default="{ row }">
                  <el-tag :type="fairTypeTag(row.type)" effect="light" size="small">
                    {{ fairTypeLabel(row.type) }}
                  </el-tag>
                </template>
              </el-table-column>

              <el-table-column label="时间" min-width="230">
                <template #default="{ row }">{{ fairTimeRange(row) }}</template>
              </el-table-column>

              <el-table-column label="报名状态" width="120">
                <template #default="{ row }">
                  <el-tag
                    :type="participationStatusTag(row.participationStatus)"
                    effect="light"
                    size="small"
                  >
                    {{ participationStatusLabel(row.participationStatus) }}
                  </el-tag>
                </template>
              </el-table-column>

              <el-table-column label="驳回原因" min-width="160" show-overflow-tooltip>
                <template #default="{ row }">{{ row.rejectReason || '-' }}</template>
              </el-table-column>

              <el-table-column label="招聘会状态" width="110">
                <template #default="{ row }">
                  <el-tag :type="fairStatusTag(row.fairStatus)" effect="light" size="small">
                    {{ fairStatusLabel(row.fairStatus) }}
                  </el-tag>
                </template>
              </el-table-column>
            </el-table>

            <div class="pagination-bar">
              <el-pagination
                background
                layout="total, prev, pager, next, jumper"
                :total="myFairTotal"
                :current-page="myFairPage"
                :page-size="PAGE_SIZE"
                @current-change="onMyFairPageChange"
              />
            </div>
          </template>
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <!-- 招聘会详情抽屉（HR 视角：招聘会信息 + 本企业报名状态 + 关联职位） -->
    <el-drawer
      v-model="drawerVisible"
      :title="detailFair ? detailFair.title : '招聘会详情'"
      size="680px"
      @closed="onDrawerClosed"
    >
      <div class="drawer-body">
        <el-skeleton v-if="detailLoading && !detail" :rows="8" animated />
        <ZpyEmpty
          v-else-if="detailError && !detail"
          title="招聘会详情加载失败"
          :description="detailError || ''"
        >
          <el-button type="primary" :loading="detailLoading" @click="retryDetail">重试</el-button>
        </ZpyEmpty>

        <template v-else-if="detail && detailFair">
          <section class="detail-section">
            <div class="detail-title-row">
              <h3 class="detail-title">{{ detailFair.title }}</h3>
              <div class="detail-tags">
                <el-tag :type="fairTypeTag(detailFair.type)" effect="light" size="small">
                  {{ fairTypeLabel(detailFair.type) }}
                </el-tag>
                <el-tag :type="fairStatusTag(detailFair.status)" effect="light" size="small">
                  {{ fairStatusLabel(detailFair.status) }}
                </el-tag>
              </div>
            </div>
            <el-descriptions :column="1" border size="small" class="detail-desc">
              <el-descriptions-item label="时间">
                {{ fairTimeRange(detailFair) }}
              </el-descriptions-item>
              <el-descriptions-item label="地点">
                <span>{{ fairPlace(detailFair) }}</span>
                <el-link
                  v-if="detailFair.onlineUrl"
                  :href="detailFair.onlineUrl"
                  target="_blank"
                  rel="noopener noreferrer"
                  type="primary"
                  class="online-link"
                >
                  线上链接
                </el-link>
              </el-descriptions-item>
              <el-descriptions-item label="参展企业">
                {{ detailFair.companyCount ?? 0 }} 家
              </el-descriptions-item>
              <el-descriptions-item label="简介">
                {{ detailFair.description || '暂无简介' }}
              </el-descriptions-item>
            </el-descriptions>
          </section>

          <section class="detail-section">
            <div class="section-header">
              <h4 class="section-title">参展报名</h4>
              <el-tag
                v-if="participation"
                :type="participationStatusTag(participation.status)"
                effect="light"
              >
                {{ participationStatusLabel(participation.status) }}
              </el-tag>
            </div>

            <!-- 未报名：可报名参展 -->
            <div v-if="!participation" class="participation-box">
              <p class="participation-tip">
                本企业尚未报名本场招聘会。报名后由平台审核，审核通过即可关联本企业招聘中的职位。
              </p>
              <el-button type="primary" :loading="applying" @click="onApply">报名参展</el-button>
            </div>

            <!-- 报名审核中 -->
            <div v-else-if="participation.status === 'PENDING'" class="participation-box">
              <p class="participation-tip">报名已提交，正在等待平台审核，请耐心等待通知。</p>
            </div>

            <!-- 已驳回：展示驳回原因（后端 apply 对已存在记录返回 42004，不提供重复报名） -->
            <div v-else-if="participation.status === 'REJECTED'" class="participation-box">
              <p class="participation-tip">
                驳回原因：<span class="reject-reason">{{
                  participation.rejectReason || '平台未填写驳回原因'
                }}</span>
              </p>
              <p class="participation-tip participation-tip-muted">
                本次报名未通过审核，如需再次参展请联系平台管理员。
              </p>
            </div>

            <!-- 已通过：关联职位 -->
            <div v-else-if="participation.status === 'APPROVED'" class="participation-box">
              <div class="linked-header">
                <span class="linked-title">关联职位（{{ participationJobs.length }}）</span>
                <el-button type="primary" size="small" @click="openAddDialog">添加职位</el-button>
              </div>

              <ZpyEmpty
                v-if="participationJobs.length === 0"
                compact
                description="尚未关联职位，点击「添加职位」将本企业招聘中的职位关联到本场招聘会"
                :size="36"
              />

              <div v-else class="linked-list">
                <div v-for="job in participationJobs" :key="job.jobId" class="linked-item">
                  <div class="linked-item-main">
                    <span class="linked-item-title" :title="job.title">{{ job.title }}</span>
                    <el-tag :type="jobStatusTag(job.status)" effect="light" size="small">
                      {{ jobStatusLabel(job.status) }}
                    </el-tag>
                  </div>
                  <el-button
                    link
                    type="danger"
                    :loading="removingJobId === job.jobId"
                    :disabled="removingJobId !== null && removingJobId !== job.jobId"
                    @click="onRemoveJob(job)"
                  >
                    解除
                  </el-button>
                </div>
              </div>
            </div>
          </section>
        </template>
      </div>
    </el-drawer>

    <!-- 添加职位弹窗：从本企业招聘中职位选择未关联职位 -->
    <el-dialog
      v-model="addDialogVisible"
      title="添加职位"
      width="640px"
      :close-on-click-modal="false"
      @closed="onAddDialogClosed"
    >
      <p class="dialog-tip">仅展示本企业「招聘中」且尚未关联到本场招聘会的职位。</p>

      <ZpyEmpty v-if="availableError" title="职位加载失败" :description="availableError || ''" compact>
        <el-button type="primary" :loading="availableLoading" @click="loadAvailableJobs">
          重试
        </el-button>
      </ZpyEmpty>

      <el-table
        v-else
        v-loading="availableLoading"
        :data="availableJobs"
        row-key="id"
        max-height="360"
      >
        <template #empty>
          <ZpyEmpty compact description="暂无可关联的招聘中职位" :size="36" />
        </template>

        <el-table-column prop="title" label="职位名称" min-width="180" show-overflow-tooltip />

        <el-table-column label="城市" width="100">
          <template #default="{ row }">{{ row.city || '-' }}</template>
        </el-table-column>

        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag :type="jobStatusTag(row.status)" effect="light" size="small">
              {{ jobStatusLabel(row.status) }}
            </el-tag>
          </template>
        </el-table-column>

        <el-table-column label="操作" width="90" align="center">
          <template #default="{ row }">
            <el-button
              type="primary"
              link
              :loading="addingJobId === row.id"
              :disabled="addingJobId !== null && addingJobId !== row.id"
              @click="onAddJob(row)"
            >
              关联
            </el-button>
          </template>
        </el-table-column>
      </el-table>

      <template #footer>
        <el-button @click="addDialogVisible = false">关闭</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.state-block {
  padding: 16px 0;
}

.toolbar-tip {
  font-size: 13px;
  color: var(--zpy-ink-3);
}

.fair-list-wrap {
  min-height: 160px;
}

.fair-col {
  margin-bottom: 16px;
}

.fair-item {
  height: 100%;
  cursor: pointer;
  transition:
    border-color var(--zpy-dur-fast) var(--zpy-ease),
    background-color var(--zpy-dur-fast) var(--zpy-ease);
}

.fair-item:hover {
  background-color: var(--zpy-surface-2);
  border-color: var(--zpy-line-strong);
}

.fair-item-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 12px;
}

.fair-item-title {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  font-size: 15px;
  font-weight: 500;
  color: var(--zpy-ink);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.fair-item-meta {
  display: flex;
  gap: 8px;
  margin-bottom: 6px;
  font-size: 13px;
  line-height: 1.5;
  color: var(--zpy-ink-2);
}

.meta-label {
  flex: none;
  color: var(--zpy-ink-3);
}

.fair-item-desc {
  display: -webkit-box;
  min-height: 42px;
  margin: 12px 0 0;
  overflow: hidden;
  font-size: 13px;
  line-height: 1.6;
  color: var(--zpy-ink-3);
  word-break: break-all;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
}

/* 详情抽屉 */
.drawer-body {
  min-height: 200px;
}

.detail-section {
  margin-bottom: 24px;
}

.detail-title-row {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 12px;
}

.detail-title {
  margin: 0;
  font-size: 17px;
  font-weight: 500;
  color: var(--zpy-ink);
  word-break: break-all;
}

.detail-tags {
  display: flex;
  flex: none;
  gap: 6px;
}

.detail-desc :deep(.el-descriptions__label) {
  width: 84px;
  white-space: nowrap;
}

.online-link {
  margin-left: 8px;
}

.section-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 12px;
}

.section-title {
  margin: 0;
  font-size: 15px;
  font-weight: 500;
  color: var(--zpy-ink);
}

.participation-box {
  padding: 16px;
  background-color: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.participation-tip {
  margin: 0 0 12px;
  font-size: 13px;
  line-height: 1.7;
  color: var(--zpy-ink-2);
}

.participation-tip:last-child {
  margin-bottom: 0;
}

.participation-tip-muted {
  color: var(--zpy-ink-3);
}

.reject-reason {
  color: var(--zpy-danger);
  word-break: break-all;
}

.linked-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 12px;
}

.linked-title {
  font-size: 13px;
  font-weight: 500;
  color: var(--zpy-ink);
}

.linked-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.linked-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 10px 12px;
  background-color: var(--zpy-surface);
  border: 1px solid var(--zpy-line);
  border-radius: 8px;
}

.linked-item-main {
  display: flex;
  flex: 1;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.linked-item-title {
  overflow: hidden;
  font-size: 13px;
  color: var(--zpy-ink);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.dialog-tip {
  margin: 0 0 12px;
  font-size: 13px;
  color: var(--zpy-ink-3);
}
</style>
