<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { fetchApplications, fetchMyCompany, fetchMyJobs } from '../api';
import type { ApplicationListItem, Company } from '../api';
import {
  CERT_STATUS_LABEL,
  CERT_STATUS_TAG,
  applicationStatusLabel,
  applicationStatusTag,
  type TagType,
} from '../constants/labels';
import { formatDateTime } from '../utils/format';

/**
 * 工作台（HR-WS-01 轻量版）：
 * - GET /api/company/companies/mine           认证状态
 * - GET /api/job/jobs/mine?pageSize=100       职位总数 / 招聘中数量
 * - GET /api/application/applications?pageSize=5  最新投递
 * 三个接口各自独立静默降级：失败仅展示占位提示，不阻塞页面、不弹错误。
 */
const router = useRouter();

const companyLoading = ref(true);
const companyFailed = ref(false);
const company = ref<Company | null>(null);

const jobsLoading = ref(true);
const jobsFailed = ref(false);
const jobsTotal = ref(0);
const publishedCount = ref(0);
const reviewingCount = ref(0);

const appsLoading = ref(true);
const appsFailed = ref(false);
const appsTotal = ref(0);
const latestApps = ref<ApplicationListItem[]>([]);

const certLabel = computed(() =>
  company.value ? CERT_STATUS_LABEL[company.value.certStatus] : '尚未填写',
);
const certTag = computed<TagType>(() =>
  company.value ? CERT_STATUS_TAG[company.value.certStatus] : 'info',
);

async function loadCompany(): Promise<void> {
  companyLoading.value = true;
  companyFailed.value = false;
  try {
    company.value = await fetchMyCompany();
  } catch {
    companyFailed.value = true;
    company.value = null;
  } finally {
    companyLoading.value = false;
  }
}

async function loadJobs(): Promise<void> {
  jobsLoading.value = true;
  jobsFailed.value = false;
  try {
    const res = await fetchMyJobs({ page: 1, pageSize: 100 });
    const items = res.items ?? [];
    jobsTotal.value = res.total ?? items.length;
    publishedCount.value = items.filter((job) => job.status === 'PUBLISHED').length;
    reviewingCount.value = items.filter((job) => job.status === 'REVIEWING').length;
  } catch {
    jobsFailed.value = true;
    jobsTotal.value = 0;
    publishedCount.value = 0;
    reviewingCount.value = 0;
  } finally {
    jobsLoading.value = false;
  }
}

async function loadApplications(): Promise<void> {
  appsLoading.value = true;
  appsFailed.value = false;
  try {
    const res = await fetchApplications({ page: 1, pageSize: 5 });
    const items = res.items ?? [];
    latestApps.value = items;
    appsTotal.value = res.total ?? items.length;
  } catch {
    appsFailed.value = true;
    latestApps.value = [];
    appsTotal.value = 0;
  } finally {
    appsLoading.value = false;
  }
}

function goOnboarding(): void {
  void router.push('/onboarding');
}

function goJobs(): void {
  void router.push('/jobs');
}

function goJobCreate(): void {
  void router.push('/jobs/new');
}

function goAnalytics(): void {
  void router.push('/analytics');
}

function goCandidates(): void {
  void router.push('/candidates');
}

function goCandidateDetail(row: ApplicationListItem): void {
  void router.push(`/candidates/${row.id}`);
}

onMounted(() => {
  void loadCompany();
  void loadJobs();
  void loadApplications();
});
</script>

<template>
  <div class="dashboard-page">
    <el-card shadow="never" class="welcome-card">
      <div class="welcome-bar">
        <div>
          <h2 class="welcome-title">工作台</h2>
          <p class="welcome-desc">企业认证、职位管理与候选人投递概览。</p>
        </div>
        <div class="welcome-actions">
          <el-button @click="goOnboarding">企业认证</el-button>
          <el-button @click="goJobs">职位管理</el-button>
          <el-button @click="goAnalytics">查看招聘数据</el-button>
          <el-button type="primary" @click="goJobCreate">发布职位</el-button>
        </div>
      </div>
    </el-card>

    <el-row :gutter="16" class="stat-row">
      <el-col :span="8">
        <el-card shadow="never" class="stat-card" v-loading="companyLoading">
          <div class="stat-label">企业认证状态</div>
          <template v-if="companyFailed">
            <div class="stat-value">--</div>
            <div class="stat-sub">数据加载失败，请稍后重试</div>
          </template>
          <template v-else>
            <div class="stat-value stat-value-inline">
              <el-tag :type="certTag" effect="light" size="large">{{ certLabel }}</el-tag>
            </div>
            <div class="stat-sub">{{ company ? company.name : '尚未填写企业资料' }}</div>
          </template>
        </el-card>
      </el-col>

      <el-col :span="8">
        <el-card shadow="never" class="stat-card" v-loading="jobsLoading">
          <div class="stat-label">职位总数</div>
          <template v-if="jobsFailed">
            <div class="stat-value">--</div>
            <div class="stat-sub">数据加载失败，请稍后重试</div>
          </template>
          <template v-else>
            <div class="stat-value">{{ jobsTotal }}</div>
            <div class="stat-sub">招聘中 {{ publishedCount }} · 审核中 {{ reviewingCount }}</div>
          </template>
        </el-card>
      </el-col>

      <el-col :span="8">
        <el-card shadow="never" class="stat-card" v-loading="appsLoading">
          <div class="stat-label">投递总数</div>
          <template v-if="appsFailed">
            <div class="stat-value">--</div>
            <div class="stat-sub">数据加载失败，请稍后重试</div>
          </template>
          <template v-else>
            <div class="stat-value">{{ appsTotal }}</div>
            <div class="stat-sub">下方展示最新 {{ latestApps.length }} 条投递</div>
          </template>
        </el-card>
      </el-col>
    </el-row>

    <el-card shadow="never" class="section-card">
      <template #header>
        <div class="card-header">
          <span class="card-title">最新投递</span>
          <el-button link type="primary" @click="goCandidates">查看全部</el-button>
        </div>
      </template>

      <el-empty v-if="appsFailed" description="暂时无法获取投递数据，请稍后重试" :image-size="72" />
      <el-table
        v-else
        v-loading="appsLoading"
        :data="latestApps"
        size="small"
        row-key="id"
        class="latest-table"
        @row-click="goCandidateDetail"
      >
        <template #empty>
          <el-empty description="暂无候选人投递" :image-size="72" />
        </template>
        <el-table-column label="候选人" min-width="120">
          <template #default="{ row }">{{ row.seekerName || '未命名候选人' }}</template>
        </el-table-column>
        <el-table-column prop="jobTitle" label="应聘职位" min-width="200" show-overflow-tooltip />
        <el-table-column label="状态" width="130">
          <template #default="{ row }">
            <el-tag :type="applicationStatusTag(row.status)" effect="light" size="small">
              {{ applicationStatusLabel(row.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="投递时间" width="170">
          <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
        </el-table-column>
      </el-table>
    </el-card>
  </div>
</template>

<style scoped>
.welcome-card {
  margin-bottom: 16px;
}

.welcome-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.welcome-title {
  margin: 0 0 6px;
  font-size: 20px;
  font-weight: 600;
  color: #1f2d3d;
}

.welcome-desc {
  margin: 0;
  font-size: 13px;
  color: #909399;
}

.welcome-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.welcome-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

.stat-row {
  margin-bottom: 16px;
}

.stat-card {
  min-height: 118px;
}

.stat-label {
  font-size: 13px;
  color: #909399;
}

.stat-value {
  margin-top: 10px;
  font-size: 28px;
  font-weight: 600;
  line-height: 1.2;
  color: #1f2d3d;
}

.stat-value-inline {
  font-size: 16px;
}

.stat-sub {
  margin-top: 8px;
  overflow: hidden;
  font-size: 13px;
  color: #606266;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.card-title {
  font-size: 15px;
  font-weight: 600;
  color: #1f2d3d;
}

.latest-table :deep(.el-table__row) {
  cursor: pointer;
}
</style>
