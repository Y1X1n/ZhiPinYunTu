<script setup lang="ts">
import { computed, nextTick, onMounted, reactive, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import type { FormInstance, FormRules } from 'element-plus';
import {
  ApiError,
  approveAdminParticipation,
  createAdminFair,
  fetchAdminFairs,
  fetchAdminParticipations,
  offlineAdminFair,
  publishAdminFair,
  rejectAdminParticipation,
  updateAdminFair,
} from '../api';
import type {
  AdminFairListItem,
  AdminParticipationItem,
  FairType,
  FairUpsertPayload,
  ParticipationStatus,
} from '../api';
import ZpyEmpty from '../components/ZpyEmpty.vue';
import { fairStatusMeta, fairTypeMeta, participationStatusMeta } from '../utils/dict';
import { displayText, formatDateTime } from '../utils/format';

/**
 * 招聘会管理（PRD 8.3 / ADM-FAIR-01 ~ ADM-FAIR-03，M3_CONTRACTS §1、§6.3）：
 * - Tab「招聘会」：GET /api/fair/admin/fairs?status=&page=&pageSize=10；状态筛选（全部/DRAFT/PUBLISHED/OFFLINE）；
 *   新建 / 编辑弹窗（POST /api/fair/admin/fairs、PUT /api/fair/admin/fairs/{id}，时间转 ISO 提交、前端校验 endAt > startAt）；
 *   发布（仅 DRAFT → POST .../publish）、下线（仅 PUBLISHED → POST .../offline）；操作成功刷新 + 提示；
 * - Tab「参展报名审核」：GET /api/fair/admin/participations?status=&page=&pageSize=10；
 *   状态筛选（PENDING 默认 / APPROVED / REJECTED / 全部）；PENDING 行可「通过」（confirm → POST .../approve）
 *   或「驳回」（弹窗 reason* → POST .../reject）；操作成功刷新 + 提示。
 */

const PAGE_SIZE = 10;

type MainTab = 'fairs' | 'participations';

const FAIR_STATUS_OPTIONS: Array<{ value: string; label: string }> = [
  { value: '', label: '全部状态' },
  { value: 'DRAFT', label: '草稿' },
  { value: 'PUBLISHED', label: '已发布' },
  { value: 'OFFLINE', label: '已下线' },
];

const FAIR_TYPE_OPTIONS: Array<{ value: FairType; label: string }> = [
  { value: 'CAMPUS', label: '校园招聘会' },
  { value: 'SOCIAL', label: '社会招聘会' },
];

const PARTICIPATION_STATUS_OPTIONS: Array<{ value: ParticipationStatus | ''; label: string }> = [
  { value: 'PENDING', label: '待审核' },
  { value: 'APPROVED', label: '已通过' },
  { value: 'REJECTED', label: '已驳回' },
  { value: '', label: '全部' },
];

const STATE_INVALID_CODES = [42001, 42002, 42005];

function errorMessage(err: unknown, fallback: string): string {
  return err instanceof ApiError ? err.message : fallback;
}

function isStateError(err: unknown): boolean {
  return err instanceof ApiError && STATE_INVALID_CODES.includes(err.code);
}

const activeTab = ref<MainTab>('fairs');

/* ========================================================================== */
/* Tab 1：招聘会列表                                                           */
/* ========================================================================== */

const fairStatus = ref('');
const fairPage = ref(1);
const fairTotal = ref(0);
const fairsLoading = ref(false);
const fairs = ref<AdminFairListItem[]>([]);
let fairsSeq = 0;

const fairsEmptyText = computed(() => (fairsLoading.value ? '加载中…' : '暂无招聘会数据'));

async function loadFairs(): Promise<void> {
  const seq = ++fairsSeq;
  fairsLoading.value = true;
  try {
    const result = await fetchAdminFairs({
      status: fairStatus.value,
      page: fairPage.value,
      pageSize: PAGE_SIZE,
    });
    if (seq !== fairsSeq) {
      return;
    }
    fairs.value = result && Array.isArray(result.items) ? result.items : [];
    fairTotal.value = result && typeof result.total === 'number' ? result.total : 0;
    // 当前页已无数据但总数非 0（如状态变化后列表缩短）：回退到最后一个有效页
    if (fairs.value.length === 0 && fairTotal.value > 0 && fairPage.value > 1) {
      const lastPage = Math.max(1, Math.ceil(fairTotal.value / PAGE_SIZE));
      if (lastPage < fairPage.value) {
        fairPage.value = lastPage;
        void loadFairs();
        return;
      }
    }
  } catch (err) {
    if (seq !== fairsSeq) {
      return;
    }
    fairs.value = [];
    fairTotal.value = 0;
    ElMessage.error(errorMessage(err, '加载招聘会列表失败，请稍后重试'));
  } finally {
    if (seq === fairsSeq) {
      fairsLoading.value = false;
    }
  }
}

function onFairStatusChange(): void {
  fairPage.value = 1;
  void loadFairs();
}

function onFairRefresh(): void {
  void loadFairs();
}

function onFairPageChange(): void {
  void loadFairs();
}

/* ------------------------------ 新建 / 编辑弹窗 ------------------------------ */

const fairDialogVisible = ref(false);
const fairDialogMode = ref<'create' | 'edit'>('create');
const editingFairId = ref<number | null>(null);
const fairFormRef = ref<FormInstance>();
const fairSubmitting = ref(false);

interface FairFormModel {
  title: string;
  type: FairType;
  /** el-date-picker 值（本地时间 `YYYY-MM-DD HH:mm:ss`），提交时转 ISO */
  startAt: string;
  endAt: string;
  location: string;
  onlineUrl: string;
  description: string;
  coverUrl: string;
}

const fairForm = reactive<FairFormModel>({
  title: '',
  type: 'SOCIAL',
  startAt: '',
  endAt: '',
  location: '',
  onlineUrl: '',
  description: '',
  coverUrl: '',
});

const fairDialogTitle = computed(() => (fairDialogMode.value === 'create' ? '新建招聘会' : '编辑招聘会'));

function pad2(input: number): string {
  return String(input).padStart(2, '0');
}

/** ISO-8601 → el-date-picker 可识别的本地时间字符串 `YYYY-MM-DD HH:mm:ss` */
function isoToPickerValue(value: string | null | undefined): string {
  if (!value) {
    return '';
  }
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) {
    return '';
  }
  return `${date.getFullYear()}-${pad2(date.getMonth() + 1)}-${pad2(date.getDate())} ${pad2(
    date.getHours(),
  )}:${pad2(date.getMinutes())}:${pad2(date.getSeconds())}`;
}

/** el-date-picker 值（本地时间）→ Date 时间戳；空值/非法值返回 NaN */
function pickerValueToTime(value: string | null | undefined): number {
  if (typeof value !== 'string' || value.trim() === '') {
    return Number.NaN;
  }
  return new Date(value.replace(' ', 'T')).getTime();
}

const fairRules: FormRules = {
  title: [
    {
      required: true,
      trigger: 'blur',
      validator: (_rule, value, callback) => {
        if (typeof value === 'string' && value.trim() !== '') {
          callback();
        } else {
          callback(new Error('请输入招聘会标题'));
        }
      },
    },
  ],
  type: [{ required: true, message: '请选择招聘会类型', trigger: 'change' }],
  startAt: [{ required: true, message: '请选择开始时间', trigger: 'change' }],
  endAt: [
    {
      required: true,
      trigger: 'change',
      validator: (_rule, value, callback) => {
        if (typeof value !== 'string' || value.trim() === '') {
          callback(new Error('请选择结束时间'));
          return;
        }
        const startTime = pickerValueToTime(fairForm.startAt);
        const endTime = pickerValueToTime(value);
        if (Number.isNaN(endTime)) {
          callback(new Error('结束时间格式不正确'));
          return;
        }
        if (!Number.isNaN(startTime) && !(endTime > startTime)) {
          callback(new Error('结束时间必须晚于开始时间'));
          return;
        }
        callback();
      },
    },
  ],
};

function onStartAtChange(): void {
  if (fairForm.endAt && fairFormRef.value) {
    fairFormRef.value.validateField('endAt').catch(() => undefined);
  }
}

function resetFairForm(): void {
  fairForm.title = '';
  fairForm.type = 'SOCIAL';
  fairForm.startAt = '';
  fairForm.endAt = '';
  fairForm.location = '';
  fairForm.onlineUrl = '';
  fairForm.description = '';
  fairForm.coverUrl = '';
}

function openCreateDialog(): void {
  fairDialogMode.value = 'create';
  editingFairId.value = null;
  resetFairForm();
  fairDialogVisible.value = true;
  void nextTick(() => fairFormRef.value?.clearValidate());
}

function openEditDialog(fair: AdminFairListItem): void {
  if (fair.status === 'OFFLINE') {
    return;
  }
  fairDialogMode.value = 'edit';
  editingFairId.value = fair.id;
  fairForm.title = fair.title ?? '';
  fairForm.type = fair.type === 'CAMPUS' ? 'CAMPUS' : 'SOCIAL';
  fairForm.startAt = isoToPickerValue(fair.startAt);
  fairForm.endAt = isoToPickerValue(fair.endAt);
  fairForm.location = fair.location ?? '';
  fairForm.onlineUrl = fair.onlineUrl ?? '';
  fairForm.description = fair.description ?? '';
  fairForm.coverUrl = fair.coverUrl ?? '';
  fairDialogVisible.value = true;
  void nextTick(() => fairFormRef.value?.clearValidate());
}

async function submitFair(): Promise<void> {
  if (fairSubmitting.value) {
    return;
  }
  const formEl = fairFormRef.value;
  if (!formEl) {
    return;
  }
  try {
    await formEl.validate();
  } catch {
    // 校验未通过：错误信息由 el-form-item 内联展示
    return;
  }
  const startTime = pickerValueToTime(fairForm.startAt);
  const endTime = pickerValueToTime(fairForm.endAt);
  if (Number.isNaN(startTime) || Number.isNaN(endTime)) {
    ElMessage.error('请选择有效的开始时间与结束时间');
    return;
  }
  if (!(endTime > startTime)) {
    ElMessage.error('结束时间必须晚于开始时间');
    return;
  }
  const payload: FairUpsertPayload = {
    title: fairForm.title.trim(),
    type: fairForm.type,
    startAt: new Date(startTime).toISOString(),
    endAt: new Date(endTime).toISOString(),
    location: fairForm.location.trim(),
    onlineUrl: fairForm.onlineUrl.trim(),
    description: fairForm.description.trim(),
    coverUrl: fairForm.coverUrl.trim(),
  };

  fairSubmitting.value = true;
  try {
    if (fairDialogMode.value === 'create') {
      await createAdminFair(payload);
      fairDialogVisible.value = false;
      ElMessage.success('招聘会已创建');
      fairPage.value = 1;
      void loadFairs();
    } else {
      const id = editingFairId.value;
      if (id === null) {
        fairDialogVisible.value = false;
        return;
      }
      await updateAdminFair(id, payload);
      fairDialogVisible.value = false;
      ElMessage.success('招聘会已更新');
      void loadFairs();
    }
  } catch (err) {
    ElMessage.error(errorMessage(err, '操作失败，请稍后重试'));
    if (isStateError(err)) {
      // 招聘会状态已变化（如已被下线）：刷新列表以展示最新状态
      void loadFairs();
    }
  } finally {
    fairSubmitting.value = false;
  }
}

/* ------------------------------ 发布 / 下线 ------------------------------ */

const actingFairId = ref<number | null>(null);

async function onPublishFair(fair: AdminFairListItem): Promise<void> {
  if (actingFairId.value !== null) {
    return;
  }
  try {
    await ElMessageBox.confirm(
      `确认发布招聘会「${fair.title}」吗？发布后求职者端与 HR 端将可见该招聘会。`,
      '发布招聘会',
      { type: 'warning', confirmButtonText: '确认发布', cancelButtonText: '取消' },
    );
  } catch {
    return;
  }
  actingFairId.value = fair.id;
  try {
    await publishAdminFair(fair.id);
    ElMessage.success('招聘会已发布');
    void loadFairs();
  } catch (err) {
    ElMessage.error(errorMessage(err, '发布失败，请稍后重试'));
    if (isStateError(err)) {
      void loadFairs();
    }
  } finally {
    actingFairId.value = null;
  }
}

async function onOfflineFair(fair: AdminFairListItem): Promise<void> {
  if (actingFairId.value !== null) {
    return;
  }
  try {
    await ElMessageBox.confirm(
      `确认下线招聘会「${fair.title}」吗？下线后前端将不再展示该招聘会，且不可再编辑。`,
      '下线招聘会',
      { type: 'warning', confirmButtonText: '确认下线', cancelButtonText: '取消' },
    );
  } catch {
    return;
  }
  actingFairId.value = fair.id;
  try {
    await offlineAdminFair(fair.id);
    ElMessage.success('招聘会已下线');
    void loadFairs();
  } catch (err) {
    ElMessage.error(errorMessage(err, '下线失败，请稍后重试'));
    if (isStateError(err)) {
      void loadFairs();
    }
  } finally {
    actingFairId.value = null;
  }
}

/* ========================================================================== */
/* Tab 2：参展报名审核                                                         */
/* ========================================================================== */

const partStatus = ref<ParticipationStatus | ''>('PENDING');
const partPage = ref(1);
const partTotal = ref(0);
const partLoading = ref(false);
const participations = ref<AdminParticipationItem[]>([]);
const partLoaded = ref(false);
let partSeq = 0;

const partEmptyText = computed(() => (partLoading.value ? '加载中…' : '暂无参展报名数据'));

async function loadParticipations(): Promise<void> {
  const seq = ++partSeq;
  partLoading.value = true;
  try {
    const result = await fetchAdminParticipations({
      status: partStatus.value,
      page: partPage.value,
      pageSize: PAGE_SIZE,
    });
    if (seq !== partSeq) {
      return;
    }
    participations.value = result && Array.isArray(result.items) ? result.items : [];
    partTotal.value = result && typeof result.total === 'number' ? result.total : 0;
    partLoaded.value = true;
    if (participations.value.length === 0 && partTotal.value > 0 && partPage.value > 1) {
      const lastPage = Math.max(1, Math.ceil(partTotal.value / PAGE_SIZE));
      if (lastPage < partPage.value) {
        partPage.value = lastPage;
        void loadParticipations();
        return;
      }
    }
  } catch (err) {
    if (seq !== partSeq) {
      return;
    }
    participations.value = [];
    partTotal.value = 0;
    partLoaded.value = true;
    ElMessage.error(errorMessage(err, '加载参展报名列表失败，请稍后重试'));
  } finally {
    if (seq === partSeq) {
      partLoading.value = false;
    }
  }
}

function onPartStatusChange(): void {
  partPage.value = 1;
  void loadParticipations();
}

function onPartPageChange(): void {
  void loadParticipations();
}

function onTabChange(name: string | number): void {
  if (name === 'participations' && !partLoaded.value) {
    void loadParticipations();
  }
}

/** 页面头刷新：刷新当前 Tab 的数据 */
function onRefreshActive(): void {
  if (activeTab.value === 'participations') {
    void loadParticipations();
  } else {
    onFairRefresh();
  }
}

/* ------------------------------ 通过 / 驳回 ------------------------------ */

const partActingId = ref<number | null>(null);

async function onApproveParticipation(item: AdminParticipationItem): Promise<void> {
  if (partActingId.value !== null) {
    return;
  }
  try {
    await ElMessageBox.confirm(
      `确认通过企业「${displayText(item.companyName)}」对招聘会「${displayText(item.fairTitle)}」的参展报名吗？通过后将通知该企业 HR。`,
      '通过参展报名',
      { type: 'warning', confirmButtonText: '确认通过', cancelButtonText: '取消' },
    );
  } catch {
    return;
  }
  partActingId.value = item.id;
  try {
    await approveAdminParticipation(item.id);
    ElMessage.success('参展报名已通过');
    void loadParticipations();
  } catch (err) {
    ElMessage.error(errorMessage(err, '操作失败，请稍后重试'));
    if (isStateError(err)) {
      void loadParticipations();
    }
  } finally {
    partActingId.value = null;
  }
}

const rejectDialogVisible = ref(false);
const rejectTarget = ref<AdminParticipationItem | null>(null);
const rejectFormRef = ref<FormInstance>();
const rejectForm = reactive({ reason: '' });
const rejectSubmitting = ref(false);
const rejectRules: FormRules = {
  reason: [
    {
      required: true,
      trigger: 'blur',
      validator: (_rule, value, callback) => {
        if (typeof value === 'string' && value.trim() !== '') {
          callback();
        } else {
          callback(new Error('请输入驳回原因'));
        }
      },
    },
  ],
};

function openRejectDialog(item: AdminParticipationItem): void {
  if (partActingId.value !== null) {
    return;
  }
  rejectTarget.value = item;
  rejectForm.reason = '';
  rejectDialogVisible.value = true;
  void nextTick(() => rejectFormRef.value?.clearValidate());
}

async function submitReject(): Promise<void> {
  if (rejectSubmitting.value) {
    return;
  }
  const target = rejectTarget.value;
  const formEl = rejectFormRef.value;
  if (!target || !formEl) {
    return;
  }
  try {
    await formEl.validate();
  } catch {
    return;
  }
  const reason = rejectForm.reason.trim();
  if (!reason) {
    return;
  }
  rejectSubmitting.value = true;
  try {
    await rejectAdminParticipation(target.id, reason);
    rejectDialogVisible.value = false;
    ElMessage.success('已驳回该参展报名');
    void loadParticipations();
  } catch (err) {
    ElMessage.error(errorMessage(err, '操作失败，请稍后重试'));
    if (isStateError(err)) {
      rejectDialogVisible.value = false;
      void loadParticipations();
    }
  } finally {
    rejectSubmitting.value = false;
  }
}

onMounted(() => {
  void loadFairs();
});
</script>

<template>
  <div class="admin-page fairs-page">
    <header class="page-head">
      <div class="page-head-main">
        <h1 class="page-head-title zpy-display">招聘会与报名审核</h1>
        <p class="page-head-desc">创建、编辑与发布招聘会，审核企业参展报名</p>
      </div>
      <div class="page-head-actions">
        <el-button
          :loading="activeTab === 'participations' ? partLoading : fairsLoading"
          @click="onRefreshActive"
        >
          刷新
        </el-button>
        <el-button type="primary" @click="openCreateDialog">新建招聘会</el-button>
      </div>
    </header>

    <section class="zpy-card admin-panel">
      <el-tabs v-model="activeTab" class="panel-tabs" @tab-change="onTabChange">
        <!-- Tab 1：招聘会 -->
        <el-tab-pane label="招聘会" name="fairs">
          <div class="filter-bar">
            <el-select
              v-model="fairStatus"
              class="filter-select"
              placeholder="全部状态"
              @change="onFairStatusChange"
            >
              <el-option
                v-for="opt in FAIR_STATUS_OPTIONS"
                :key="`fair-status-${opt.value}`"
                :label="opt.label"
                :value="opt.value"
              />
            </el-select>
          </div>

          <el-table v-loading="fairsLoading" :data="fairs" row-key="id" class="data-table">
            <el-table-column prop="title" label="标题" min-width="180" show-overflow-tooltip>
              <template #default="{ row }">
                <span class="cell-primary">{{ displayText(row.title) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="类型" width="80" align="center">
              <template #default="{ row }">
                <el-tag :type="fairTypeMeta(row.type).type" effect="light">
                  {{ fairTypeMeta(row.type).label }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="时间" min-width="180">
              <template #default="{ row }">
                <div class="cell-time zpy-num">{{ formatDateTime(row.startAt) }}</div>
                <div class="cell-sub zpy-num">至 {{ formatDateTime(row.endAt) }}</div>
              </template>
            </el-table-column>
            <el-table-column label="地点 / 线上" min-width="150">
              <template #default="{ row }">
                <template v-if="row.location || row.onlineUrl">
                  <div v-if="row.location" class="cell-ellipsis" :title="row.location">
                    {{ row.location }}
                  </div>
                  <div
                    v-if="row.onlineUrl"
                    class="muted-text cell-ellipsis"
                    :title="row.onlineUrl"
                  >
                    线上：{{ row.onlineUrl }}
                  </div>
                </template>
                <span v-else class="muted-text">-</span>
              </template>
            </el-table-column>
            <el-table-column label="参展企业" width="96" align="center">
              <template #default="{ row }">
                <div class="zpy-num">{{ displayText(row.companyCount) }}</div>
                <div
                  v-if="typeof row.pendingCount === 'number' && row.pendingCount > 0"
                  class="cell-sub"
                >
                  待审核 {{ row.pendingCount }}
                </div>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="88" align="center">
              <template #default="{ row }">
                <el-tag :type="fairStatusMeta(row.status).type" effect="light">
                  {{ fairStatusMeta(row.status).label }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="160" align="center" fixed="right">
              <template #default="{ row }">
                <template v-if="row.status !== 'OFFLINE'">
                  <el-button link type="primary" @click="openEditDialog(row)">编辑</el-button>
                  <el-button
                    v-if="row.status === 'DRAFT'"
                    link
                    type="success"
                    :loading="actingFairId === row.id"
                    :disabled="actingFairId !== null && actingFairId !== row.id"
                    @click="onPublishFair(row)"
                  >
                    发布
                  </el-button>
                  <el-button
                    v-if="row.status === 'PUBLISHED'"
                    link
                    type="warning"
                    :loading="actingFairId === row.id"
                    :disabled="actingFairId !== null && actingFairId !== row.id"
                    @click="onOfflineFair(row)"
                  >
                    下线
                  </el-button>
                </template>
                <span v-else class="muted-text">-</span>
              </template>
            </el-table-column>
            <template #empty>
              <ZpyEmpty :description="fairsEmptyText" compact />
            </template>
          </el-table>

          <div class="pagination-wrap">
            <el-pagination
              v-model:current-page="fairPage"
              :page-size="PAGE_SIZE"
              :total="fairTotal"
              layout="total, prev, pager, next, jumper"
              @current-change="onFairPageChange"
            />
          </div>
        </el-tab-pane>

        <!-- Tab 2：参展报名审核 -->
        <el-tab-pane label="参展报名审核" name="participations" lazy>
          <div class="filter-bar">
            <el-select
              v-model="partStatus"
              class="filter-select"
              placeholder="待审核"
              @change="onPartStatusChange"
            >
              <el-option
                v-for="opt in PARTICIPATION_STATUS_OPTIONS"
                :key="`part-status-${opt.value}`"
                :label="opt.label"
                :value="opt.value"
              />
            </el-select>
          </div>

          <el-table
            v-loading="partLoading"
            :data="participations"
            row-key="id"
            class="data-table"
          >
            <el-table-column prop="fairTitle" label="招聘会标题" min-width="190" show-overflow-tooltip>
              <template #default="{ row }">
                <span class="cell-primary">{{ displayText(row.fairTitle) }}</span>
              </template>
            </el-table-column>
            <el-table-column prop="companyName" label="企业名称" min-width="190" show-overflow-tooltip>
              <template #default="{ row }">
                {{ displayText(row.companyName) }}
              </template>
            </el-table-column>
            <el-table-column prop="createdAt" label="报名时间" min-width="160">
              <template #default="{ row }">
                <span class="cell-time zpy-num">{{ formatDateTime(row.createdAt) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="100" align="center">
              <template #default="{ row }">
                <el-tag :type="participationStatusMeta(row.status).type" effect="light">
                  {{ participationStatusMeta(row.status).label }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="驳回原因" min-width="160" show-overflow-tooltip>
              <template #default="{ row }">
                {{ displayText(row.rejectReason) }}
              </template>
            </el-table-column>
            <el-table-column label="操作" width="140" align="center" fixed="right">
              <template #default="{ row }">
                <template v-if="row.status === 'PENDING'">
                  <el-button
                    link
                    type="success"
                    :loading="partActingId === row.id"
                    :disabled="partActingId !== null && partActingId !== row.id"
                    @click="onApproveParticipation(row)"
                  >
                    通过
                  </el-button>
                  <el-button
                    link
                    type="danger"
                    :disabled="partActingId !== null"
                    @click="openRejectDialog(row)"
                  >
                    驳回
                  </el-button>
                </template>
                <span v-else class="muted-text">-</span>
              </template>
            </el-table-column>
            <template #empty>
              <ZpyEmpty :description="partEmptyText" compact />
            </template>
          </el-table>

          <div class="pagination-wrap">
            <el-pagination
              v-model:current-page="partPage"
              :page-size="PAGE_SIZE"
              :total="partTotal"
              layout="total, prev, pager, next, jumper"
              @current-change="onPartPageChange"
            />
          </div>
        </el-tab-pane>
      </el-tabs>
    </section>

    <!-- 新建 / 编辑招聘会弹窗 -->
    <el-dialog
      v-model="fairDialogVisible"
      :title="fairDialogTitle"
      width="600px"
      append-to-body
      :close-on-click-modal="false"
      :close-on-press-escape="!fairSubmitting"
      :show-close="!fairSubmitting"
    >
      <el-form
        ref="fairFormRef"
        :model="fairForm"
        :rules="fairRules"
        label-width="96px"
        @submit.prevent
      >
        <el-form-item label="标题" prop="title">
          <el-input
            v-model="fairForm.title"
            maxlength="200"
            show-word-limit
            placeholder="请输入招聘会标题"
          />
        </el-form-item>
        <el-form-item label="类型" prop="type">
          <el-select v-model="fairForm.type" class="form-control" placeholder="请选择类型">
            <el-option
              v-for="opt in FAIR_TYPE_OPTIONS"
              :key="opt.value"
              :label="opt.label"
              :value="opt.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="开始时间" prop="startAt">
          <el-date-picker
            v-model="fairForm.startAt"
            class="form-control"
            type="datetime"
            value-format="YYYY-MM-DD HH:mm:ss"
            placeholder="请选择开始时间"
            :clearable="!fairSubmitting"
            @change="onStartAtChange"
          />
        </el-form-item>
        <el-form-item label="结束时间" prop="endAt">
          <el-date-picker
            v-model="fairForm.endAt"
            class="form-control"
            type="datetime"
            value-format="YYYY-MM-DD HH:mm:ss"
            placeholder="请选择结束时间（须晚于开始时间）"
            :clearable="!fairSubmitting"
          />
        </el-form-item>
        <el-form-item label="地点" prop="location">
          <el-input
            v-model="fairForm.location"
            maxlength="200"
            placeholder="线下地点（选填）"
          />
        </el-form-item>
        <el-form-item label="线上链接" prop="onlineUrl">
          <el-input
            v-model="fairForm.onlineUrl"
            maxlength="500"
            placeholder="线上招聘会链接（选填）"
          />
        </el-form-item>
        <el-form-item label="封面图" prop="coverUrl">
          <el-input
            v-model="fairForm.coverUrl"
            maxlength="500"
            placeholder="封面图片地址（选填）"
          />
        </el-form-item>
        <el-form-item label="简介" prop="description">
          <el-input
            v-model="fairForm.description"
            type="textarea"
            :rows="4"
            placeholder="招聘会简介（选填）"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="fairSubmitting" @click="fairDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="fairSubmitting" @click="submitFair">
          {{ fairDialogMode === 'create' ? '创建' : '保存' }}
        </el-button>
      </template>
    </el-dialog>

    <!-- 驳回参展报名弹窗：reason 必填 -->
    <el-dialog
      v-model="rejectDialogVisible"
      title="驳回参展报名"
      width="480px"
      append-to-body
      :close-on-click-modal="false"
      :close-on-press-escape="!rejectSubmitting"
      :show-close="!rejectSubmitting"
    >
      <div v-if="rejectTarget" class="reject-target">
        企业「{{ displayText(rejectTarget.companyName) }}」报名招聘会「{{
          displayText(rejectTarget.fairTitle)
        }}」
      </div>
      <el-form
        ref="rejectFormRef"
        :model="rejectForm"
        :rules="rejectRules"
        label-position="top"
        @submit.prevent
      >
        <el-form-item label="驳回原因" prop="reason">
          <el-input
            v-model="rejectForm.reason"
            type="textarea"
            :rows="4"
            maxlength="500"
            show-word-limit
            placeholder="请填写驳回原因（必填），将通知企业 HR"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="rejectSubmitting" @click="rejectDialogVisible = false">取消</el-button>
        <el-button type="danger" :loading="rejectSubmitting" @click="submitReject">确认驳回</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.filter-select {
  width: 160px;
}

.data-table {
  width: 100%;
}

.cell-ellipsis {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.form-control {
  width: 100%;
}

.reject-target {
  margin-bottom: 16px;
  font-size: 13px;
  line-height: 1.6;
  color: var(--zpy-ink-2);
  word-break: break-word;
}
</style>
