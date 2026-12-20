<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { ElMessage } from 'element-plus';
import { fetchHrDashboard, generateHrInsight } from '../api';
import type { ApplicationStatus, HrDashboard, HrInsightResult, HrTrendPoint } from '../api';
import {
  APPLICATION_STATUS_LABEL,
  applicationStatusLabel,
  applicationStatusTag,
  type TagType,
} from '../constants/labels';
import { getErrorMessage } from '../utils/format';

/**
 * 招聘数据看板（HR-ANA-01 / HR-ANA-02，见 docs/M3_CONTRACTS.md §2、§6.2）：
 * - GET  /api/analytics/hr/dashboard  指标卡片 / 投递状态分布 / 近 7 天投递趋势 / 转化率；
 * - POST /api/analytics/hr/insight    生成 AI 招聘分析（summary / highlights / suggestions），
 *   失败时 ElMessage 展示 ApiError.message 并保留旧结果，支持重新生成；
 * - 刷新按钮、初始骨架、错误状态与重试、空态。
 */
interface StatusDistItem {
  status: string;
  label: string;
  tag: TagType;
  count: number;
  percent: number;
}

const dashboard = ref<HrDashboard | null>(null);
const loading = ref(false);
const error = ref<string | null>(null);

const insight = ref<HrInsightResult | null>(null);
const insightLoading = ref(false);
const insightError = ref<string | null>(null);

async function loadDashboard(): Promise<void> {
  if (loading.value) {
    return;
  }
  loading.value = true;
  error.value = null;
  try {
    dashboard.value = await fetchHrDashboard();
  } catch (err) {
    const message = getErrorMessage(err, '招聘数据加载失败');
    // 首次加载失败：展示错误状态与重试；刷新失败：保留旧数据并 toast 提示
    if (!dashboard.value) {
      error.value = message;
    }
    ElMessage.error(message);
  } finally {
    loading.value = false;
  }
}

async function onGenerateInsight(): Promise<void> {
  if (insightLoading.value) {
    return;
  }
  insightLoading.value = true;
  insightError.value = null;
  try {
    insight.value = await generateHrInsight();
  } catch (err) {
    const message = getErrorMessage(err, 'AI 招聘分析生成失败，请稍后重试');
    insightError.value = message;
    // 保留已有分析结果，仅提示错误
    ElMessage.error(message);
  } finally {
    insightLoading.value = false;
  }
}

/** 投递状态分布：按契约状态顺序（已定义中文映射）输出非 0 状态，占比按分布合计计算 */
const statusDistribution = computed<StatusDistItem[]>(() => {
  const current = dashboard.value;
  if (!current) {
    return [];
  }
  const counts = current.applications.statusCounts ?? {};
  const known = Object.keys(APPLICATION_STATUS_LABEL) as ApplicationStatus[];
  const seen = new Set<string>();
  const entries: { status: string; count: number }[] = [];

  for (const status of known) {
    const count = typeof counts[status] === 'number' ? counts[status] : 0;
    if (count > 0) {
      entries.push({ status, count });
    }
    seen.add(status);
  }
  for (const [status, raw] of Object.entries(counts)) {
    const count = typeof raw === 'number' ? raw : 0;
    if (!seen.has(status) && count > 0) {
      entries.push({ status, count });
    }
  }

  const sum = entries.reduce((acc, item) => acc + item.count, 0);
  const base = sum > 0 ? sum : current.applications.total;
  return entries.map((item) => ({
    status: item.status,
    label: applicationStatusLabel(item.status),
    tag: applicationStatusTag(item.status),
    count: item.count,
    percent: base > 0 ? Math.round((item.count / base) * 1000) / 10 : 0,
  }));
});

const trendItems = computed<HrTrendPoint[]>(() => dashboard.value?.trend ?? []);
const trendMax = computed(() =>
  trendItems.value.reduce((max, point) => Math.max(max, point.applications ?? 0), 0),
);
const trendTotal = computed(() =>
  trendItems.value.reduce((sum, point) => sum + (point.applications ?? 0), 0),
);

/** 柱高按最大值归一（非 0 值至少 4% 保证可见） */
function trendBarHeight(value: number): string {
  const count = typeof value === 'number' && !Number.isNaN(value) ? value : 0;
  if (trendMax.value <= 0 || count <= 0) {
    return '0%';
  }
  return `${Math.max((count / trendMax.value) * 100, 4)}%`;
}

/** `YYYY-MM-DD` → `MM-DD` */
function shortDate(date: string): string {
  return date.length >= 10 ? date.slice(5, 10) : date;
}

function formatScore(value: number | null | undefined): string {
  if (typeof value !== 'number' || Number.isNaN(value)) {
    return '暂无';
  }
  return Number.isInteger(value) ? String(value) : value.toFixed(1);
}

function formatPercent(value: number | null | undefined): string {
  if (typeof value !== 'number' || Number.isNaN(value)) {
    return '暂无';
  }
  return `${value.toFixed(1)}%`;
}

onMounted(() => {
  void loadDashboard();
});
</script>

<template>
  <div class="analytics-page">
    <el-card shadow="never" class="header-card">
      <div class="header-bar">
        <div>
          <h2 class="page-title">招聘数据</h2>
          <p class="page-desc">本企业职位、投递、面试与 Offer 全流程数据概览，支持 AI 招聘分析。</p>
        </div>
        <div class="header-actions">
          <el-button :loading="loading" @click="loadDashboard">刷新</el-button>
        </div>
      </div>
    </el-card>

    <!-- 初始加载骨架 -->
    <el-card v-if="loading && !dashboard" shadow="never" class="section-card">
      <el-skeleton :rows="10" animated />
    </el-card>

    <!-- 首次加载失败：错误状态与重试 -->
    <el-card v-else-if="error && !dashboard" shadow="never" class="section-card">
      <el-result icon="error" title="招聘数据加载失败" :sub-title="error">
        <template #extra>
          <el-button type="primary" :loading="loading" @click="loadDashboard">重试</el-button>
        </template>
      </el-result>
    </el-card>

    <div v-else-if="dashboard" v-loading="loading" class="dashboard-body">
      <!-- 顶部指标卡片 -->
      <div class="metric-grid">
        <el-card shadow="never" class="metric-card">
          <div class="metric-label">职位总数</div>
          <div class="metric-value">{{ dashboard.jobs.total }}</div>
          <div class="metric-sub">招聘中 {{ dashboard.jobs.published }}</div>
        </el-card>
        <el-card shadow="never" class="metric-card">
          <div class="metric-label">投递总数</div>
          <div class="metric-value">{{ dashboard.applications.total }}</div>
          <div class="metric-sub">匹配评估完成 {{ dashboard.applications.matchDone }}</div>
        </el-card>
        <el-card shadow="never" class="metric-card">
          <div class="metric-label">平均匹配分</div>
          <div
            class="metric-value"
            :class="{ 'metric-value-empty': dashboard.applications.avgMatchScore === null }"
          >
            {{ formatScore(dashboard.applications.avgMatchScore) }}
          </div>
          <div class="metric-sub">基于已完成匹配评估的投递</div>
        </el-card>
        <el-card shadow="never" class="metric-card">
          <div class="metric-label">面试完成</div>
          <div class="metric-value">{{ dashboard.interviews.completed }}</div>
          <div class="metric-sub">共发起 {{ dashboard.interviews.total }}</div>
        </el-card>
        <el-card shadow="never" class="metric-card">
          <div class="metric-label">Offer 总数</div>
          <div class="metric-value">{{ dashboard.offers.total }}</div>
          <div class="metric-sub">已接受 {{ dashboard.offers.accepted }}</div>
        </el-card>
      </div>

      <el-row :gutter="16" class="chart-row">
        <!-- 投递状态分布 -->
        <el-col :xs="24" :lg="14">
          <el-card shadow="never" class="section-card panel-card">
            <template #header>
              <div class="card-header">
                <span class="card-title">投递状态分布</span>
                <span class="card-extra">共 {{ dashboard.applications.total }} 条投递</span>
              </div>
            </template>

            <el-empty
              v-if="statusDistribution.length === 0"
              description="暂无投递数据"
              :image-size="72"
            />
            <div v-else class="status-list">
              <div v-for="item in statusDistribution" :key="item.status" class="status-row">
                <div class="status-row-head">
                  <el-tag :type="item.tag" effect="light" size="small">{{ item.label }}</el-tag>
                  <span class="status-count">{{ item.count }}</span>
                </div>
                <div class="status-bar-track">
                  <div class="status-bar" :style="{ width: `${item.percent}%` }"></div>
                </div>
                <span class="status-percent">{{ item.percent.toFixed(1) }}%</span>
              </div>
            </div>
          </el-card>
        </el-col>

        <!-- 转化率 -->
        <el-col :xs="24" :lg="10">
          <el-card shadow="never" class="section-card panel-card">
            <template #header>
              <div class="card-header">
                <span class="card-title">转化率</span>
              </div>
            </template>
            <div class="conversion-list">
              <div class="conversion-item">
                <div class="conversion-label">投递 → 面试</div>
                <div class="conversion-value">
                  {{ formatPercent(dashboard.conversion.applyToInterviewRate) }}
                </div>
              </div>
              <div class="conversion-item">
                <div class="conversion-label">面试 → Offer</div>
                <div class="conversion-value">
                  {{ formatPercent(dashboard.conversion.interviewToOfferRate) }}
                </div>
              </div>
            </div>
          </el-card>
        </el-col>
      </el-row>

      <!-- 近 7 天投递趋势 -->
      <el-card shadow="never" class="section-card">
        <template #header>
          <div class="card-header">
            <span class="card-title">近 7 天投递趋势</span>
            <span class="card-extra">合计 {{ trendTotal }} 条投递</span>
          </div>
        </template>

        <el-empty
          v-if="trendItems.length === 0 || trendTotal === 0"
          description="近 7 天暂无投递数据"
          :image-size="72"
        />
        <div v-else class="trend-chart">
          <div v-for="point in trendItems" :key="point.date" class="trend-col">
            <div class="trend-bar-area">
              <div class="trend-bar" :style="{ height: trendBarHeight(point.applications) }">
                <span class="trend-value">{{ point.applications }}</span>
              </div>
            </div>
            <div class="trend-date" :title="point.date">{{ shortDate(point.date) }}</div>
          </div>
        </div>
      </el-card>

      <!-- AI 招聘分析 -->
      <el-card shadow="never" class="section-card insight-card">
        <template #header>
          <div class="card-header">
            <span class="card-title">AI 招聘分析</span>
            <el-button type="primary" :loading="insightLoading" @click="onGenerateInsight">
              {{ insight ? '重新生成' : '生成 AI 招聘分析' }}
            </el-button>
          </div>
        </template>

        <el-skeleton v-if="insightLoading && !insight" :rows="4" animated />

        <template v-else-if="insight">
          <div class="insight-block">
            <h4 class="insight-subtitle">总体概览</h4>
            <p class="insight-summary">{{ insight.summary }}</p>
          </div>
          <div class="insight-block">
            <h4 class="insight-subtitle">亮点</h4>
            <el-empty
              v-if="!insight.highlights || insight.highlights.length === 0"
              description="暂无亮点"
              :image-size="56"
            />
            <ul v-else class="insight-list">
              <li
                v-for="(item, index) in insight.highlights"
                :key="`highlight-${index}`"
                class="insight-item insight-item-highlight"
              >
                {{ item }}
              </li>
            </ul>
          </div>
          <div class="insight-block">
            <h4 class="insight-subtitle">优化建议</h4>
            <el-empty
              v-if="!insight.suggestions || insight.suggestions.length === 0"
              description="暂无建议"
              :image-size="56"
            />
            <ul v-else class="insight-list">
              <li
                v-for="(item, index) in insight.suggestions"
                :key="`suggestion-${index}`"
                class="insight-item insight-item-suggestion"
              >
                {{ item }}
              </li>
            </ul>
          </div>
          <p v-if="insightError" class="insight-hint insight-hint-error">
            最近一次生成失败：{{ insightError }}（已保留上次分析结果）
          </p>
        </template>

        <template v-else>
          <el-empty description="尚未生成 AI 招聘分析" :image-size="72">
            <p v-if="insightError" class="insight-hint insight-hint-error">{{ insightError }}</p>
            <el-button type="primary" :loading="insightLoading" @click="onGenerateInsight">
              生成 AI 招聘分析
            </el-button>
          </el-empty>
        </template>
      </el-card>
    </div>
  </div>
</template>

<style scoped>
.header-card {
  margin-bottom: 16px;
}

.header-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.page-title {
  margin: 0 0 6px;
  font-size: 20px;
  font-weight: 600;
  color: #1f2d3d;
}

.page-desc {
  margin: 0;
  font-size: 13px;
  color: #909399;
}

.header-actions {
  display: flex;
  gap: 8px;
}

.metric-grid {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 16px;
  margin-bottom: 16px;
}

@media (max-width: 1280px) {
  .metric-grid {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}

.metric-card {
  min-height: 118px;
}

.metric-label {
  font-size: 13px;
  color: #909399;
}

.metric-value {
  margin-top: 10px;
  font-size: 28px;
  font-weight: 600;
  line-height: 1.2;
  color: #1f2d3d;
}

.metric-value-empty {
  font-size: 20px;
  line-height: 34px;
  color: #909399;
}

.metric-sub {
  margin-top: 8px;
  overflow: hidden;
  font-size: 13px;
  color: #606266;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.chart-row {
  margin-bottom: 0;
}

.chart-row :deep(.el-col) {
  display: flex;
}

.chart-row :deep(.el-col) > .panel-card {
  flex: 1;
}

.panel-card {
  margin-bottom: 16px;
}

.card-header {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.card-title {
  font-size: 15px;
  font-weight: 600;
  color: #1f2d3d;
}

.card-extra {
  font-size: 13px;
  color: #909399;
}

/* 投递状态分布 */
.status-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.status-row {
  display: grid;
  grid-template-columns: 136px 1fr 56px;
  align-items: center;
  gap: 12px;
}

.status-row-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  min-width: 0;
}

.status-count {
  font-size: 14px;
  font-weight: 600;
  color: #1f2d3d;
}

.status-bar-track {
  height: 10px;
  overflow: hidden;
  background-color: #f0f2f5;
  border-radius: 5px;
}

.status-bar {
  height: 100%;
  min-width: 2px;
  background: linear-gradient(90deg, #79bbff, #409eff);
  border-radius: 5px;
  transition: width 0.3s;
}

.status-percent {
  font-size: 12px;
  color: #909399;
  text-align: right;
}

/* 转化率 */
.conversion-list {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.conversion-item {
  padding: 18px 20px;
  background-color: #f5f7fa;
  border: 1px solid #e4e7ed;
  border-radius: 6px;
}

.conversion-label {
  font-size: 13px;
  color: #909399;
}

.conversion-value {
  margin-top: 8px;
  font-size: 30px;
  font-weight: 600;
  line-height: 1.2;
  color: #409eff;
}

/* 近 7 天投递趋势 */
.trend-chart {
  display: flex;
  align-items: flex-end;
  gap: 12px;
  padding: 24px 8px 4px;
}

.trend-col {
  display: flex;
  flex: 1;
  flex-direction: column;
  align-items: center;
  min-width: 0;
}

.trend-bar-area {
  display: flex;
  align-items: flex-end;
  justify-content: center;
  width: 100%;
  height: 150px;
}

.trend-bar {
  position: relative;
  width: 36px;
  max-width: 70%;
  background: linear-gradient(180deg, #79bbff, #409eff);
  border-radius: 4px 4px 0 0;
  transition: height 0.3s;
}

.trend-value {
  position: absolute;
  top: -20px;
  left: 50%;
  font-size: 12px;
  color: #606266;
  white-space: nowrap;
  transform: translateX(-50%);
}

.trend-date {
  margin-top: 8px;
  font-size: 12px;
  color: #909399;
  white-space: nowrap;
}

/* AI 招聘分析 */
.insight-block {
  margin-bottom: 16px;
}

.insight-block:last-of-type {
  margin-bottom: 0;
}

.insight-subtitle {
  margin: 0 0 8px;
  font-size: 14px;
  font-weight: 600;
  color: #303133;
}

.insight-summary {
  margin: 0;
  padding: 14px 16px;
  font-size: 14px;
  line-height: 1.8;
  color: #303133;
  background-color: #f5f7fa;
  border: 1px solid #e4e7ed;
  border-radius: 6px;
}

.insight-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.insight-item {
  position: relative;
  padding: 10px 14px 10px 30px;
  font-size: 13px;
  line-height: 1.7;
  color: #303133;
  border-radius: 6px;
}

.insight-item::before {
  position: absolute;
  top: 18px;
  left: 14px;
  width: 6px;
  height: 6px;
  content: '';
  border-radius: 50%;
}

.insight-item-highlight {
  background-color: #f0f9eb;
}

.insight-item-highlight::before {
  background-color: #67c23a;
}

.insight-item-suggestion {
  background-color: #ecf5ff;
}

.insight-item-suggestion::before {
  background-color: #409eff;
}

.insight-hint {
  margin: 8px 0 0;
  font-size: 13px;
  color: #909399;
}

.insight-hint-error {
  color: #f56c6c;
}
</style>
