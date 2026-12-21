<script setup lang="ts">
import { onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { fetchMyJobs, offlineJob, pauseJob, resumeJob, submitJob } from '../api';
import type { JobCard, JobStatus } from '../api';
import ZpyEmpty from '../components/ZpyEmpty.vue';
import { JOB_STATUS_FILTER_OPTIONS, jobStatusLabel, jobStatusTag } from '../constants/labels';
import { formatDateTime, formatSalary, getErrorMessage } from '../utils/format';

/**
 * 职位管理列表（HR-JOB-04 / HR-JOB-03）：
 * - GET /api/job/jobs/mine?status=&page=&pageSize=10 分页 + 状态筛选；
 * - 行操作按状态显示：编辑（DRAFT/REJECTED）、提交发布（DRAFT/REJECTED，确认后 POST submit）、
 *   暂停（PUBLISHED → /pause）、恢复（PAUSED → /resume）、下线（PUBLISHED/PAUSED → /offline，确认）；
 * - REJECTED 行展示驳回原因；操作成功后刷新列表并提示。
 */
const PAGE_SIZE = 10;

const router = useRouter();

/** 状态筛选值（空串表示全部；来自 el-radio-group 的 string 值，提交时收敛为 JobStatus） */
const statusFilter = ref('');
const page = ref(1);
const total = ref(0);
const items = ref<JobCard[]>([]);
const loading = ref(false);
/** 行操作进行中标记：`${id}-${action}`，防止重复提交 */
const busyKey = ref<string | null>(null);

async function loadJobs(): Promise<void> {
  loading.value = true;
  try {
    const res = await fetchMyJobs({
      status: (statusFilter.value || undefined) as JobStatus | undefined,
      page: page.value,
      pageSize: PAGE_SIZE,
    });
    items.value = res.items ?? [];
    total.value = res.total ?? 0;
  } catch (err) {
    items.value = [];
    total.value = 0;
    ElMessage.error(getErrorMessage(err));
  } finally {
    loading.value = false;
  }
}

function onStatusChange(value: string | number | boolean | undefined): void {
  statusFilter.value = typeof value === 'string' ? value : '';
  page.value = 1;
  void loadJobs();
}

function onPageChange(nextPage: number): void {
  page.value = nextPage;
  void loadJobs();
}

function goCreate(): void {
  void router.push('/jobs/new');
}

function goEdit(row: JobCard): void {
  void router.push(`/jobs/${row.id}/edit`);
}

function canEdit(row: JobCard): boolean {
  return row.status === 'DRAFT' || row.status === 'REJECTED';
}

function canSubmit(row: JobCard): boolean {
  return row.status === 'DRAFT' || row.status === 'REJECTED';
}

function rowKey(row: JobCard, action: string): string {
  return `${row.id}-${action}`;
}

async function runAction(
  row: JobCard,
  action: string,
  task: () => Promise<unknown>,
  successMessage: string,
): Promise<void> {
  if (busyKey.value) {
    return;
  }
  busyKey.value = rowKey(row, action);
  try {
    await task();
    ElMessage.success(successMessage);
    await loadJobs();
  } catch (err) {
    ElMessage.error(getErrorMessage(err));
  } finally {
    busyKey.value = null;
  }
}

async function confirmAction(message: string, title: string, confirmText: string): Promise<boolean> {
  try {
    await ElMessageBox.confirm(message, title, {
      type: 'warning',
      confirmButtonText: confirmText,
      cancelButtonText: '取消',
      closeOnClickModal: false,
    });
    return true;
  } catch {
    // 用户取消 / 关闭弹窗
    return false;
  }
}

async function onSubmit(row: JobCard): Promise<void> {
  if (busyKey.value) {
    return;
  }
  const confirmed = await confirmAction(
    `提交后职位《${row.title}》将进入内容风控审核（AI 机审 + 平台人工审核），审核通过后自动上线。是否继续？`,
    '提交发布',
    '提交发布',
  );
  if (!confirmed) {
    return;
  }
  await runAction(row, 'submit', () => submitJob(row.id), '已提交发布，等待风控审核');
}

async function onPause(row: JobCard): Promise<void> {
  await runAction(row, 'pause', () => pauseJob(row.id), '职位已暂停招聘');
}

async function onResume(row: JobCard): Promise<void> {
  await runAction(row, 'resume', () => resumeJob(row.id), '职位已恢复招聘');
}

async function onOffline(row: JobCard): Promise<void> {
  if (busyKey.value) {
    return;
  }
  const confirmed = await confirmAction(
    `下线后职位《${row.title}》将不再对求职者展示，是否确认下线？`,
    '下线职位',
    '确认下线',
  );
  if (!confirmed) {
    return;
  }
  await runAction(row, 'offline', () => offlineJob(row.id), '职位已下线');
}

onMounted(() => {
  void loadJobs();
});
</script>

<template>
  <div class="job-list-page">
    <div class="page-head">
      <div class="page-head-main">
        <h2 class="page-head-title zpy-display">职位管理</h2>
        <p class="page-head-desc">发布、审核与上下线管理企业职位</p>
      </div>
      <div class="page-head-actions">
        <el-button type="primary" @click="goCreate">新建职位</el-button>
      </div>
    </div>

    <div class="zpy-card table-card">
      <div class="toolbar">
        <div class="toolbar-left">
          <el-radio-group :model-value="statusFilter" @change="onStatusChange">
            <el-radio-button
              v-for="opt in JOB_STATUS_FILTER_OPTIONS"
              :key="opt.value || 'ALL'"
              :value="opt.value"
            >
              {{ opt.label }}
            </el-radio-button>
          </el-radio-group>
        </div>
        <span class="toolbar-meta">共 {{ total }} 个职位</span>
      </div>

      <el-table :data="items" v-loading="loading" row-key="id" class="job-table">
        <template #empty>
          <ZpyEmpty compact description="暂无职位，点击右上角「新建职位」开始发布" :size="40">
            <el-button type="primary" size="small" @click="goCreate">新建职位</el-button>
          </ZpyEmpty>
        </template>

        <el-table-column label="职位名称" min-width="220">
          <template #default="{ row }">
            <div class="job-title">{{ row.title }}</div>
            <el-tooltip
              v-if="row.status === 'REJECTED'"
              :content="row.rejectReason || '未提供驳回原因'"
              placement="top"
            >
              <div class="job-reject">
                驳回原因：{{ row.rejectReason || '未提供驳回原因' }}
              </div>
            </el-tooltip>
          </template>
        </el-table-column>

        <el-table-column label="城市" width="110">
          <template #default="{ row }">{{ row.city || '-' }}</template>
        </el-table-column>

        <el-table-column label="薪资" width="160">
          <template #default="{ row }">
            <span class="num-cell zpy-num">{{ formatSalary(row) }}</span>
          </template>
        </el-table-column>

        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag :type="jobStatusTag(row.status)" effect="light">
              {{ jobStatusLabel(row.status) }}
            </el-tag>
          </template>
        </el-table-column>

        <el-table-column label="浏览 / 投递" width="120" align="center">
          <template #default="{ row }">
            <span class="num-cell zpy-num">{{ row.viewCount ?? 0 }} / {{ row.applyCount ?? 0 }}</span>
          </template>
        </el-table-column>

        <el-table-column label="更新时间" width="170">
          <template #default="{ row }">
            <span class="num-cell zpy-num">{{ formatDateTime(row.updatedAt || row.createdAt) }}</span>
          </template>
        </el-table-column>

        <el-table-column label="操作" width="250" fixed="right">
          <template #default="{ row }">
            <div class="row-actions">
              <el-button
                v-if="canEdit(row)"
                link
                type="primary"
                :disabled="busyKey !== null"
                @click="goEdit(row)"
              >
                编辑
              </el-button>
              <el-button
                v-if="canSubmit(row)"
                link
                type="primary"
                :loading="busyKey === row.id + '-submit'"
                :disabled="busyKey !== null && busyKey !== row.id + '-submit'"
                @click="onSubmit(row)"
              >
                提交发布
              </el-button>
              <el-button
                v-if="row.status === 'PUBLISHED'"
                link
                type="warning"
                :loading="busyKey === row.id + '-pause'"
                :disabled="busyKey !== null && busyKey !== row.id + '-pause'"
                @click="onPause(row)"
              >
                暂停
              </el-button>
              <el-button
                v-if="row.status === 'PAUSED'"
                link
                type="primary"
                :loading="busyKey === row.id + '-resume'"
                :disabled="busyKey !== null && busyKey !== row.id + '-resume'"
                @click="onResume(row)"
              >
                恢复
              </el-button>
              <el-button
                v-if="row.status === 'PUBLISHED' || row.status === 'PAUSED'"
                link
                type="danger"
                :loading="busyKey === row.id + '-offline'"
                :disabled="busyKey !== null && busyKey !== row.id + '-offline'"
                @click="onOffline(row)"
              >
                下线
              </el-button>
            </div>
          </template>
        </el-table-column>
      </el-table>

      <div class="pagination-bar">
        <el-pagination
          background
          layout="total, prev, pager, next, jumper"
          :total="total"
          :current-page="page"
          :page-size="PAGE_SIZE"
          @current-change="onPageChange"
        />
      </div>
    </div>
  </div>
</template>

<style scoped>
.table-card {
  padding: 20px 24px;
}

.job-title {
  font-weight: 500;
  color: var(--zpy-ink);
  word-break: break-all;
}

.job-reject {
  max-width: 220px;
  margin-top: 4px;
  overflow: hidden;
  font-size: 12px;
  color: var(--zpy-danger);
  text-overflow: ellipsis;
  white-space: nowrap;
  cursor: default;
}

.num-cell {
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.row-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px 12px;
}

.row-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}
</style>
