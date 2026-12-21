<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { fetchApplications, fetchMyCompany, fetchMyJobs } from '../api';
import type { ApplicationListItem, Company } from '../api';
import ZpyEmpty from '../components/ZpyEmpty.vue';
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
    <div class="page-head">
      <div class="page-head-main">
        <h2 class="page-head-title zpy-display">工作台</h2>
        <p class="page-head-desc">企业认证、职位管理与候选人投递概览</p>
      </div>
      <div class="page-head-actions">
        <el-button @click="goOnboarding">企业认证</el-button>
        <el-button @click="goJobs">职位管理</el-button>
        <el-button @click="goAnalytics">查看招聘数据</el-button>
        <el-button type="primary" @click="goJobCreate">发布职位</el-button>
      </div>
    </div>

    <div class="kpi-grid">
      <div v-loading="companyLoading" class="kpi-card zpy-card is-wide">
        <div class="kpi-label">企业认证状态</div>
        <template v-if="companyFailed">
          <div class="kpi-value zpy-num is-empty">--</div>
          <div class="kpi-sub">数据加载失败，请稍后重试</div>
        </template>
        <template v-else>
          <div class="kpi-status">
            <el-tag :type="certTag" effect="light" size="large">{{ certLabel }}</el-tag>
          </div>
          <div class="kpi-sub kpi-sub-ellipsis" :title="company ? company.name : ''">
            {{ company ? company.name : '尚未填写企业资料' }}
          </div>
        </template>
      </div>

      <div v-loading="jobsLoading" class="kpi-card zpy-card">
        <div class="kpi-label">职位总数</div>
        <template v-if="jobsFailed">
          <div class="kpi-value zpy-num is-empty">--</div>
          <div class="kpi-sub">数据加载失败，请稍后重试</div>
        </template>
        <template v-else>
          <div class="kpi-value zpy-num">{{ jobsTotal }}</div>
          <div class="kpi-sub">招聘中 {{ publishedCount }} · 审核中 {{ reviewingCount }}</div>
        </template>
      </div>

      <div v-loading="appsLoading" class="kpi-card zpy-card">
        <div class="kpi-label">投递总数</div>
        <template v-if="appsFailed">
          <div class="kpi-value zpy-num is-empty">--</div>
          <div class="kpi-sub">数据加载失败，请稍后重试</div>
        </template>
        <template v-else>
          <div class="kpi-value zpy-num">{{ appsTotal }}</div>
          <div class="kpi-sub">下方展示最新 {{ latestApps.length }} 条投递</div>
        </template>
      </div>
    </div>

    <section class="zpy-card latest-card">
      <div class="card-header latest-head">
        <div>
          <div class="card-title">最新投递</div>
          <div class="card-extra">按投递时间展示最近 {{ latestApps.length }} 条</div>
        </div>
        <el-button link type="primary" @click="goCandidates">查看全部</el-button>
      </div>

      <ZpyEmpty
        v-if="appsFailed"
        title="投递数据加载失败"
        description="暂时无法获取投递数据，请稍后重试"
      />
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
          <ZpyEmpty compact description="暂无候选人投递" :size="36" />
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
          <template #default="{ row }">
            <span class="time-num zpy-num">{{ formatDateTime(row.createdAt) }}</span>
          </template>
        </el-table-column>
      </el-table>
    </section>
  </div>
</template>

<style scoped>
.kpi-grid {
  display: grid;
  grid-template-columns: 1.2fr 1fr 1fr;
  gap: 16px;
  margin-bottom: 16px;
}

.kpi-card {
  min-height: 124px;
  padding: 20px 24px;
}

.kpi-label {
  font-size: 13px;
  color: var(--zpy-ink-3);
}

.kpi-value {
  margin-top: 12px;
  font-size: 30px;
  font-weight: 500;
  line-height: 1.1;
  color: var(--zpy-ink);
}

.kpi-value.is-empty {
  font-size: 20px;
  line-height: 1.6;
  color: var(--zpy-ink-3);
}

.kpi-status {
  display: flex;
  align-items: center;
  min-height: 33px;
  margin-top: 10px;
}

.kpi-status :deep(.el-tag) {
  height: 28px;
  padding: 0 10px;
  font-size: 14px;
}

.kpi-sub {
  margin-top: 10px;
  font-size: 12px;
  line-height: 1.5;
  color: var(--zpy-ink-3);
}

.kpi-sub-ellipsis {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.latest-card {
  overflow: hidden;
}

.latest-head {
  padding: 16px 24px;
  border-bottom: 1px solid var(--zpy-line);
}

.latest-table {
  width: 100%;
}

.latest-table :deep(.el-table__row) {
  cursor: pointer;
}

.time-num {
  font-size: 12px;
  color: var(--zpy-ink-2);
}

@media (max-width: 1100px) {
  .kpi-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 760px) {
  .kpi-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
