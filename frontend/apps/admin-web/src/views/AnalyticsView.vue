<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { ElMessage } from 'element-plus';
import { ApiError, fetchAdminDashboard, fetchAdminInsight } from '../api';
import type { AdminDashboardStats, AnalyticsInsight } from '../api';
import StatCard from '../components/StatCard.vue';
import { applicationStatusMeta } from '../utils/dict';
import { formatNumber, formatPercent } from '../utils/format';

/**
 * 数据分析（PRD 8.3 / ADM-ANA-01 ~ ADM-ANA-03，M3_CONTRACTS §2、§6.3）：
 * - GET /api/analytics/admin/dashboard 一次加载：核心指标卡片、申请状态分布（中文 + 占比条）、
 *   近 7 天趋势（投递 / 新增职位两个系列，纯 CSS 柱状）；
 * - 「AI 运营分析」按钮 → POST /api/analytics/admin/insight（loading）→ 展示 summary / highlights / suggestions 卡片；
 * - 刷新按钮；loading / 错误重试 / 空态。
 */

/** 投递状态展示顺序（其余未知状态排在末尾并按字母序） */
const APPLICATION_STATUS_ORDER = [
  'SUBMITTED',
  'MATCHING',
  'TO_REVIEW',
  'CHATTING',
  'INVITED',
  'INTERVIEWING',
  'INTERVIEW_DONE',
  'OFFER_SENT',
  'ACCEPTED',
  'DECLINED',
  'OFFER_EXPIRED',
  'REJECTED',
];

function statusRank(status: string): number {
  const index = APPLICATION_STATUS_ORDER.indexOf(status);
  return index === -1 ? APPLICATION_STATUS_ORDER.length : index;
}

function errorMessage(err: unknown, fallback: string): string {
  return err instanceof ApiError ? err.message : fallback;
}

/* ------------------------------ 看板数据 ------------------------------ */

const loading = ref(false);
const error = ref('');
const stats = ref<AdminDashboardStats | null>(null);
let statsSeq = 0;

async function loadStats(): Promise<void> {
  const seq = ++statsSeq;
  loading.value = true;
  error.value = '';
  try {
    const data = await fetchAdminDashboard();
    if (seq !== statsSeq) {
      return;
    }
    stats.value = data;
  } catch (err) {
    if (seq !== statsSeq) {
      return;
    }
    stats.value = null;
    error.value = errorMessage(err, '加载数据看板失败，请稍后重试');
    ElMessage.error(error.value);
  } finally {
    if (seq === statsSeq) {
      loading.value = false;
    }
  }
}

const userTotal = computed(() => {
  const users = stats.value?.users;
  return users ? users.seekers + users.hrs + users.admins : 0;
});

/* ------------------------------ 申请状态分布 ------------------------------ */

interface StatusRow {
  status: string;
  label: string;
  count: number;
  percentText: string;
  barWidth: number;
}

const statusRows = computed<StatusRow[]>(() => {
  const applications = stats.value?.applications;
  if (!applications) {
    return [];
  }
  const entries = Object.entries(applications.statusCounts).filter(
    (entry): entry is [string, number] => typeof entry[1] === 'number' && Number.isFinite(entry[1]),
  );
  const counted = entries.reduce((sum, [, count]) => sum + count, 0);
  const base = counted > 0 ? counted : applications.total;
  entries.sort(([a], [b]) => {
    const diff = statusRank(a) - statusRank(b);
    return diff !== 0 ? diff : a.localeCompare(b);
  });
  return entries.map(([status, count]) => {
    const ratio = base > 0 ? count / base : 0;
    const percent = Math.round(ratio * 1000) / 10;
    const barWidth = count > 0 ? Math.min(100, Math.max(2, percent)) : 0;
    return {
      status,
      label: applicationStatusMeta(status).label,
      count,
      percentText: `${percent}%`,
      barWidth,
    };
  });
});

/* ------------------------------ 近 7 天趋势 ------------------------------ */

interface TrendRow {
  date: string;
  label: string;
  applications: number;
  jobs: number;
  appHeight: number;
  jobHeight: number;
}

const MAX_BAR_HEIGHT = 80;

const trendRows = computed<TrendRow[]>(() => {
  const trend = stats.value?.trend ?? [];
  if (trend.length === 0) {
    return [];
  }
  const max = Math.max(1, ...trend.map((item) => Math.max(item.applications, item.jobs)));
  const toHeight = (value: number): number =>
    value > 0 ? Math.max(2, Math.round((value / max) * MAX_BAR_HEIGHT)) : 0;
  return trend.map((item) => ({
    date: item.date,
    label: item.date.length >= 10 ? item.date.slice(5) : item.date,
    applications: item.applications,
    jobs: item.jobs,
    appHeight: toHeight(item.applications),
    jobHeight: toHeight(item.jobs),
  }));
});

/* ------------------------------ AI 运营分析 ------------------------------ */

const insight = ref<AnalyticsInsight | null>(null);
const insightLoading = ref(false);
const insightError = ref('');

async function onGenerateInsight(): Promise<void> {
  if (insightLoading.value) {
    return;
  }
  insightLoading.value = true;
  insightError.value = '';
  try {
    insight.value = await fetchAdminInsight();
  } catch (err) {
    const message = errorMessage(err, '生成 AI 运营分析失败，请稍后重试');
    insightError.value = message;
    ElMessage.error(message);
  } finally {
    insightLoading.value = false;
  }
}

onMounted(() => {
  void loadStats();
});
</script>

<template>
  <div class="analytics-page">
    <div class="page-toolbar">
      <h3 class="page-title">平台运营数据</h3>
      <div class="toolbar-spacer" />
      <el-button :loading="loading" @click="loadStats">刷新</el-button>
      <el-button type="primary" :loading="insightLoading" @click="onGenerateInsight">
        AI 运营分析
      </el-button>
    </div>

    <!-- 加载中（首次加载） -->
    <el-card v-if="loading && !stats" shadow="never" class="main-card">
      <el-skeleton :rows="8" animated />
    </el-card>

    <!-- 加载失败：错误提示 + 重试 -->
    <el-card v-else-if="error && !stats" shadow="never" class="main-card">
      <el-result icon="error" title="数据加载失败" :sub-title="error">
        <template #extra>
          <el-button type="primary" :loading="loading" @click="loadStats">重试</el-button>
        </template>
      </el-result>
    </el-card>

    <template v-else-if="stats">
      <!-- 核心指标卡片 -->
      <el-card shadow="never" class="main-card">
        <div class="section-head">
          <h3 class="section-title">核心指标</h3>
        </div>
        <div class="stat-grid">
          <StatCard
            label="用户总数"
            :value="formatNumber(userTotal)"
            :hint="`求职者 ${formatNumber(stats.users.seekers)} · HR ${formatNumber(stats.users.hrs)} · 管理员 ${formatNumber(stats.users.admins)}`"
            tone="primary"
          />
          <StatCard
            label="企业总数"
            :value="formatNumber(stats.companies.total)"
            :hint="`已认证 ${formatNumber(stats.companies.approved)} · 审核中 ${formatNumber(stats.companies.reviewing)} · 已驳回 ${formatNumber(stats.companies.rejected)}`"
            tone="success"
          />
          <StatCard
            label="职位总数"
            :value="formatNumber(stats.jobs.total)"
            :hint="`招聘中 ${formatNumber(stats.jobs.published)} · 审核中 ${formatNumber(stats.jobs.reviewing)} · 已暂停 ${formatNumber(stats.jobs.paused)} · 已下线 ${formatNumber(stats.jobs.offline)}`"
            tone="primary"
          />
          <StatCard
            label="投递总数"
            :value="formatNumber(stats.applications.total)"
            hint="全部候选人投递记录"
            tone="default"
          />
          <StatCard
            label="面试完成"
            :value="formatNumber(stats.interviews.completed)"
            :hint="`面试总数 ${formatNumber(stats.interviews.total)}`"
            tone="default"
          />
          <StatCard
            label="Offer 已接受"
            :value="formatNumber(stats.offers.accepted)"
            :hint="`Offer 总数 ${formatNumber(stats.offers.total)} · 待接受 ${formatNumber(stats.offers.sent)} · 已拒绝 ${formatNumber(stats.offers.declined)} · 已过期 ${formatNumber(stats.offers.expired)}`"
            tone="success"
          />
          <StatCard
            label="中枢任务失败"
            :value="formatNumber(stats.hub.failed)"
            :hint="`失败率 ${formatPercent(stats.hub.failRate)} · 完成 ${formatNumber(stats.hub.done)} · 运行中 ${formatNumber(stats.hub.running)} · 待处理 ${formatNumber(stats.hub.pending)}`"
            :tone="stats.hub.failed > 0 ? 'danger' : 'default'"
          />
        </div>
      </el-card>

      <div class="two-col">
        <!-- 申请状态分布 -->
        <el-card shadow="never" class="main-card">
          <div class="section-head">
            <h3 class="section-title">申请状态分布</h3>
            <span class="section-sub">投递总数 {{ formatNumber(stats.applications.total) }}</span>
          </div>
          <div v-if="statusRows.length > 0" class="status-list">
            <div v-for="row in statusRows" :key="row.status" class="status-row">
              <div class="status-head">
                <span class="status-name">
                  <el-tag :type="applicationStatusMeta(row.status).type" size="small" effect="light">
                    {{ row.label }}
                  </el-tag>
                  <span class="status-key">{{ row.status }}</span>
                </span>
                <span class="status-count">
                  {{ formatNumber(row.count) }}
                  <span class="muted-text">（{{ row.percentText }}）</span>
                </span>
              </div>
              <div class="status-bar">
                <div
                  class="status-bar-inner"
                  :class="`status-bar-inner--${applicationStatusMeta(row.status).type}`"
                  :style="{ width: `${row.barWidth}%` }"
                />
              </div>
            </div>
          </div>
          <el-empty v-else description="暂无投递状态数据" :image-size="60" />
        </el-card>

        <!-- 近 7 天趋势 -->
        <el-card shadow="never" class="main-card">
          <div class="section-head">
            <h3 class="section-title">近 7 天趋势</h3>
            <div class="trend-legend">
              <span class="legend-item">
                <i class="legend-dot legend-dot--applications" />投递数
              </span>
              <span class="legend-item">
                <i class="legend-dot legend-dot--jobs" />新增职位数
              </span>
            </div>
          </div>
          <div v-if="trendRows.length > 0" class="trend-chart">
            <div v-for="row in trendRows" :key="row.date" class="trend-col">
              <div class="trend-bars">
                <div class="trend-bar-wrap">
                  <span class="trend-value">{{ row.applications }}</span>
                  <div
                    class="trend-bar trend-bar--applications"
                    :style="{ height: `${row.appHeight}%` }"
                    :title="`${row.date} 投递：${row.applications}`"
                  />
                </div>
                <div class="trend-bar-wrap">
                  <span class="trend-value">{{ row.jobs }}</span>
                  <div
                    class="trend-bar trend-bar--jobs"
                    :style="{ height: `${row.jobHeight}%` }"
                    :title="`${row.date} 新增职位：${row.jobs}`"
                  />
                </div>
              </div>
              <div class="trend-date">{{ row.label }}</div>
            </div>
          </div>
          <el-empty v-else description="暂无趋势数据" :image-size="60" />
        </el-card>
      </div>

      <!-- AI 运营分析 -->
      <el-card shadow="never" class="main-card">
        <div class="section-head">
          <h3 class="section-title">AI 运营分析</h3>
          <el-button
            type="primary"
            plain
            :loading="insightLoading"
            @click="onGenerateInsight"
          >
            {{ insight ? '重新生成' : '生成分析' }}
          </el-button>
        </div>

        <el-skeleton v-if="insightLoading" :rows="4" animated />

        <template v-else-if="insight">
          <div class="insight-block">
            <div class="insight-label">总体分析</div>
            <p class="insight-summary">{{ insight.summary || '暂无总体分析' }}</p>
          </div>
          <div class="insight-block">
            <div class="insight-label">核心发现</div>
            <ul v-if="insight.highlights.length > 0" class="insight-list">
              <li v-for="(item, idx) in insight.highlights" :key="`highlight-${idx}`">{{ item }}</li>
            </ul>
            <p v-else class="muted-text">暂无核心发现</p>
          </div>
          <div class="insight-block">
            <div class="insight-label">运营建议</div>
            <ul v-if="insight.suggestions.length > 0" class="insight-list">
              <li v-for="(item, idx) in insight.suggestions" :key="`suggestion-${idx}`">{{ item }}</li>
            </ul>
            <p v-else class="muted-text">暂无运营建议</p>
          </div>
        </template>

        <div v-else class="insight-empty">
          <p class="muted-text">
            {{
              insightError
                ? `生成失败：${insightError}`
                : '点击「AI 运营分析」，基于当前平台统计数据生成运营洞察与建议。'
            }}
          </p>
          <el-button
            v-if="insightError"
            type="primary"
            plain
            :loading="insightLoading"
            @click="onGenerateInsight"
          >
            重试
          </el-button>
        </div>
      </el-card>
    </template>

    <!-- 空态 -->
    <el-card v-else shadow="never" class="main-card">
      <el-empty description="暂无统计数据" :image-size="72">
        <el-button type="primary" @click="loadStats">重新加载</el-button>
      </el-empty>
    </el-card>
  </div>
</template>

<style scoped>
.analytics-page {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.page-toolbar {
  display: flex;
  align-items: center;
  gap: 8px;
}

.page-title {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
  color: #1f2d3d;
}

.toolbar-spacer {
  flex: 1;
}

.main-card {
  border-radius: 6px;
}

.section-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 16px;
}

.section-title {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
  color: #1f2d3d;
}

.section-sub {
  font-size: 13px;
  color: #909399;
}

.stat-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(220px, 1fr));
  gap: 12px;
}

.two-col {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(380px, 1fr));
  gap: 16px;
  align-items: stretch;
}

/* 申请状态分布 */
.status-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.status-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 6px;
}

.status-name {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.status-key {
  font-size: 12px;
  color: #c0c4cc;
}

.status-count {
  font-size: 13px;
  font-weight: 600;
  color: #303133;
  white-space: nowrap;
}

.status-bar {
  height: 8px;
  overflow: hidden;
  background-color: #f0f2f5;
  border-radius: 4px;
}

.status-bar-inner {
  height: 100%;
  border-radius: 4px;
  background-color: #909399;
  transition: width 0.3s ease;
}

.status-bar-inner--primary {
  background-color: #409eff;
}

.status-bar-inner--success {
  background-color: #67c23a;
}

.status-bar-inner--warning {
  background-color: #e6a23c;
}

.status-bar-inner--danger {
  background-color: #f56c6c;
}

.status-bar-inner--info {
  background-color: #a8abb2;
}

/* 近 7 天趋势 */
.trend-legend {
  display: inline-flex;
  align-items: center;
  gap: 14px;
  font-size: 12px;
  color: #606266;
}

.legend-item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.legend-dot {
  display: inline-block;
  width: 10px;
  height: 10px;
  border-radius: 2px;
}

.legend-dot--applications {
  background-color: #409eff;
}

.legend-dot--jobs {
  background-color: #67c23a;
}

.trend-chart {
  display: flex;
  align-items: flex-end;
  gap: 8px;
  padding: 8px 4px 0;
}

.trend-col {
  flex: 1;
  min-width: 0;
}

.trend-bars {
  display: flex;
  align-items: flex-end;
  justify-content: center;
  gap: 4px;
  height: 170px;
  border-bottom: 1px solid #ebeef5;
}

.trend-bar-wrap {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: flex-end;
  width: 50%;
  max-width: 26px;
  height: 100%;
}

.trend-value {
  margin-bottom: 4px;
  font-size: 11px;
  color: #909399;
}

.trend-bar {
  width: 100%;
  min-width: 10px;
  border-radius: 3px 3px 0 0;
  transition: height 0.3s ease;
}

.trend-bar--applications {
  background-color: #409eff;
}

.trend-bar--jobs {
  background-color: #67c23a;
}

.trend-date {
  margin-top: 8px;
  overflow: hidden;
  font-size: 12px;
  color: #909399;
  text-align: center;
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* AI 运营分析 */
.insight-block + .insight-block {
  margin-top: 16px;
  padding-top: 14px;
  border-top: 1px solid #ebeef5;
}

.insight-label {
  margin-bottom: 8px;
  font-size: 13px;
  font-weight: 600;
  color: #606266;
}

.insight-summary {
  margin: 0;
  padding: 12px 14px;
  font-size: 14px;
  line-height: 1.8;
  color: #303133;
  white-space: pre-wrap;
  word-break: break-word;
  background-color: #f8fafc;
  border: 1px solid #ebeef5;
  border-radius: 6px;
}

.insight-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin: 0;
  padding-left: 20px;
  font-size: 13px;
  line-height: 1.7;
  color: #303133;
  word-break: break-word;
}

.insight-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12px;
  padding: 12px 0 8px;
  text-align: center;
}

.muted-text {
  margin: 0;
  font-size: 13px;
  color: #909399;
  word-break: break-word;
}
</style>
