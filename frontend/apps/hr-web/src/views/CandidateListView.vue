<script setup lang="ts">
import { onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import { fetchApplications, fetchMyJobs } from '../api';
import type { ApplicationListItem, ApplicationStatus, JobCard } from '../api';
import ZpyEmpty from '../components/ZpyEmpty.vue';
import { applicationStatusLabel, applicationStatusTag, matchStatusLabel } from '../constants/labels';
import { formatDateTime, getErrorMessage } from '../utils/format';

/**
 * 候选人列表（HR-CAND-01 / HR-CAND-03）：
 * - GET /api/application/applications?jobId=&status=&page=&pageSize=10（后端默认按匹配分降序）；
 * - 顶部筛选：职位下拉（GET /api/job/jobs/mine?pageSize=100）+ 状态下拉（全部 / 待查看 / 不合适）；
 * - 表格列：候选人、职位、状态（中文映射）、匹配分（matchStatus 占位）、投递时间；
 * - 点击行跳转 /candidates/:applicationId。
 */
const PAGE_SIZE = 10;

interface SelectOption<T> {
  label: string;
  value: T;
}

const STATUS_FILTER_OPTIONS: SelectOption<ApplicationStatus | ''>[] = [
  { label: '全部', value: '' },
  { label: '待查看', value: 'TO_REVIEW' },
  { label: '不合适', value: 'REJECTED' },
];

const router = useRouter();

const jobOptions = ref<JobCard[]>([]);
const jobIdFilter = ref<number | ''>('');
const statusFilter = ref<ApplicationStatus | ''>('');
const page = ref(1);
const total = ref(0);
const items = ref<ApplicationListItem[]>([]);
const loading = ref(false);

async function loadJobOptions(): Promise<void> {
  try {
    const res = await fetchMyJobs({ page: 1, pageSize: 100 });
    jobOptions.value = res.items ?? [];
  } catch (err) {
    jobOptions.value = [];
    ElMessage.error(getErrorMessage(err, '职位列表加载失败'));
  }
}

async function loadApplications(): Promise<void> {
  loading.value = true;
  try {
    const res = await fetchApplications({
      jobId: jobIdFilter.value === '' ? undefined : jobIdFilter.value,
      status: (statusFilter.value || undefined) as ApplicationStatus | undefined,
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

function onFilterChange(): void {
  page.value = 1;
  void loadApplications();
}

function onPageChange(nextPage: number): void {
  page.value = nextPage;
  void loadApplications();
}

function onRowClick(row: ApplicationListItem): void {
  void router.push(`/candidates/${row.id}`);
}

onMounted(() => {
  void loadJobOptions();
  void loadApplications();
});
</script>

<template>
  <div class="candidate-list-page">
    <div class="page-head">
      <div class="page-head-main">
        <h2 class="page-head-title zpy-display">候选人</h2>
        <p class="page-head-desc">查看投递候选人、匹配分与当前处理状态</p>
      </div>
      <div class="page-head-actions">
        <el-button :loading="loading" @click="loadApplications">刷新</el-button>
      </div>
    </div>

    <div class="zpy-card table-card">
      <div class="toolbar">
        <div class="toolbar-left">
          <span class="filter-label">职位</span>
          <el-select
            v-model="jobIdFilter"
            placeholder="全部职位"
            class="job-select"
            @change="onFilterChange"
          >
            <el-option label="全部职位" value="" />
            <el-option
              v-for="job in jobOptions"
              :key="job.id"
              :label="job.title"
              :value="job.id"
            />
          </el-select>

          <span class="filter-label">状态</span>
          <el-select
            v-model="statusFilter"
            placeholder="全部状态"
            class="status-select"
            @change="onFilterChange"
          >
            <el-option
              v-for="opt in STATUS_FILTER_OPTIONS"
              :key="opt.value || 'ALL'"
              :label="opt.label"
              :value="opt.value"
            />
          </el-select>

          <span class="click-tip">点击候选人行可查看简历与匹配详情</span>
        </div>
        <span class="toolbar-meta">共 {{ total }} 条投递</span>
      </div>

      <el-table
        v-loading="loading"
        :data="items"
        row-key="id"
        class="candidate-table"
        @row-click="onRowClick"
      >
        <template #empty>
          <ZpyEmpty compact description="暂无候选人投递" :size="40" />
        </template>

        <el-table-column label="候选人" min-width="140">
          <template #default="{ row }">
            <span class="seeker-name">{{ row.seekerName || '未命名候选人' }}</span>
          </template>
        </el-table-column>

        <el-table-column prop="jobTitle" label="职位" min-width="200" show-overflow-tooltip />

        <el-table-column label="状态" width="120">
          <template #default="{ row }">
            <el-tag :type="applicationStatusTag(row.status)" effect="light">
              {{ applicationStatusLabel(row.status) }}
            </el-tag>
          </template>
        </el-table-column>

        <el-table-column label="匹配分" width="120" align="center">
          <template #default="{ row }">
            <el-tag v-if="row.matchStatus === 'RUNNING'" type="warning" effect="plain" size="small">
              {{ matchStatusLabel(row.matchStatus) }}
            </el-tag>
            <el-tag v-else-if="row.matchStatus === 'FAILED'" type="danger" effect="plain" size="small">
              {{ matchStatusLabel(row.matchStatus) }}
            </el-tag>
            <el-tag v-else-if="row.matchStatus === 'PENDING'" type="info" effect="plain" size="small">
              {{ matchStatusLabel(row.matchStatus) }}
            </el-tag>
            <span v-else-if="typeof row.matchScore === 'number'" class="match-score zpy-num">
              {{ row.matchScore }}
            </span>
            <span v-else class="match-score-empty">-</span>
          </template>
        </el-table-column>

        <el-table-column label="投递时间" width="170">
          <template #default="{ row }">
            <span class="time-num zpy-num">{{ formatDateTime(row.createdAt) }}</span>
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

.filter-label {
  font-size: 13px;
  color: var(--zpy-ink-2);
}

.job-select {
  width: 220px;
}

.status-select {
  width: 140px;
}

.click-tip {
  margin-left: 4px;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.candidate-table :deep(.el-table__row) {
  cursor: pointer;
}

.seeker-name {
  font-weight: 500;
  color: var(--zpy-ink);
}

.match-score {
  font-size: 16px;
  font-weight: 500;
  color: var(--zpy-accent);
}

.match-score-empty {
  color: var(--zpy-ink-3);
}

.time-num {
  font-size: 12px;
  color: var(--zpy-ink-2);
}
</style>
