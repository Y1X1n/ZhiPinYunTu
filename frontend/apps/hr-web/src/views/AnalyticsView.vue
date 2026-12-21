<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { ElMessage } from 'element-plus';
import { fetchHrDashboard, generateHrForecast, generateHrInsight } from '../api';
import type {
  ApplicationStatus,
  ForecastResponse,
  HrDashboard,
  HrInsightResult,
  HrTrendPoint,
} from '../api';
import ZpyEmpty from '../components/ZpyEmpty.vue';
import {
  APPLICATION_STATUS_LABEL,
  applicationStatusLabel,
  applicationStatusTag,
  forecastDifficultyLabel,
  forecastDifficultyTag,
  forecastTrendLabel,
  forecastTrendTag,
  type TagType,
} from '../constants/labels';
import { getErrorMessage } from '../utils/format';

/**
 * 招聘数据看板（HR-ANA-01 / HR-ANA-02 / HR-ANA-03，见 docs/M3_CONTRACTS.md §2、§6.2，docs/M8_CONTRACTS.md §4.2）：
 * - GET  /api/analytics/hr/dashboard  指标卡片 / 投递状态分布 / 近 7 天投递趋势 / 转化率；
 * - POST /api/analytics/hr/insight    生成 AI 招聘分析（summary / highlights / suggestions），
 *   失败时 ElMessage 展示 ApiError.message 并保留旧结果，支持重新生成；
 * - POST /api/analytics/hr/forecast   生成 AI 趋势预测（summary / 需求趋势 / 招聘难度 / 预计到岗天数 /
 *   供需缺口 / 风险 / 建议），仅手动点击触发、不自动调用；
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

const forecast = ref<ForecastResponse | null>(null);
const forecastLoading = ref(false);
const forecastError = ref<string | null>(null);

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

/** 生成 AI 趋势预测（仅手动点击触发，不自动调用；失败保留旧结果并提示） */
async function onGenerateForecast(): Promise<void> {
  if (forecastLoading.value) {
    return;
  }
  forecastLoading.value = true;
  forecastError.value = null;
  try {
    forecast.value = await generateHrForecast();
  } catch (err) {
    const message = getErrorMessage(err, 'AI 趋势预测生成失败，请稍后重试');
    forecastError.value = message;
    ElMessage.error(message);
  } finally {
    forecastLoading.value = false;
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

/** 排行展示：按数量降序（仅展示层排序，数据口径不变） */
const statusRanking = computed<StatusDistItem[]>(() =>
  [...statusDistribution.value].sort((a, b) => b.count - a.count),
);

const trendItems = computed<HrTrendPoint[]>(() => dashboard.value?.trend ?? []);
const trendMax = computed(() =>
  trendItems.value.reduce((max, point) => Math.max(max, point.applications ?? 0), 0),
);
const trendTotal = computed(() =>
  trendItems.value.reduce((sum, point) => sum + (point.applications ?? 0), 0),
);

/** 趋势纵轴上限：向上取整到 4 的倍数，便于 0 / 25 / 50 / 75 / 100% 的等宽刻度 */
const trendAxisMax = computed(() => {
  if (trendMax.value <= 0) {
    return 0;
  }
  const step = Math.max(1, Math.ceil(trendMax.value / 4));
  return step * 4;
});

const trendTicks = computed<number[]>(() => {
  const max = trendAxisMax.value;
  if (max <= 0) {
    return [];
  }
  return [max, Math.round(max * 0.75), Math.round(max * 0.5), Math.round(max * 0.25), 0];
});

/** 柱高按纵轴上限归一（非 0 值至少 3% 保证可见） */
function trendBarHeight(value: number): string {
  const count = typeof value === 'number' && !Number.isNaN(value) ? value : 0;
  if (trendAxisMax.value <= 0 || count <= 0) {
    return '0%';
  }
  return `${Math.max((count / trendAxisMax.value) * 100, 3)}%`;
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

/** 供需比展示：null → 暂无；整数原样，其余保留最多两位小数 */
function formatRatio(value: number | null | undefined): string {
  if (typeof value !== 'number' || Number.isNaN(value)) {
    return '暂无';
  }
  return Number.isInteger(value) ? String(value) : String(Math.round(value * 100) / 100);
}

onMounted(() => {
  void loadDashboard();
});
</script>

<template>
  <div class="analytics-page">
    <div class="page-head">
      <div class="page-head-main">
        <h2 class="page-head-title zpy-display">招聘数据</h2>
        <p class="page-head-desc">本企业职位、投递、面试与 Offer 全流程数据概览，支持 AI 招聘分析</p>
      </div>
      <div class="page-head-actions">
        <el-button :loading="loading" @click="loadDashboard">刷新</el-button>
      </div>
    </div>

    <!-- 初始加载骨架 -->
    <div v-if="loading && !dashboard" class="zpy-card state-card">
      <el-skeleton :rows="10" animated />
    </div>

    <!-- 首次加载失败：错误状态与重试 -->
    <div v-else-if="error && !dashboard" class="zpy-card state-card">
      <ZpyEmpty title="招聘数据加载失败" :description="error">
        <el-button type="primary" :loading="loading" @click="loadDashboard">重试</el-button>
      </ZpyEmpty>
    </div>

    <div v-else-if="dashboard" v-loading="loading" class="dashboard-body">
      <!-- KPI 指标：2 大 + 3 小，不等宽栅格 -->
      <div class="metric-grid">
        <div class="metric-card zpy-card is-major">
          <div class="metric-label">职位总数</div>
          <div class="metric-value zpy-num">{{ dashboard.jobs.total }}</div>
          <div class="metric-sub">招聘中 {{ dashboard.jobs.published }}</div>
        </div>
        <div class="metric-card zpy-card is-major">
          <div class="metric-label">投递总数</div>
          <div class="metric-value zpy-num">{{ dashboard.applications.total }}</div>
          <div class="metric-sub">匹配评估完成 {{ dashboard.applications.matchDone }}</div>
        </div>
        <div class="metric-card zpy-card">
          <div class="metric-label">平均匹配分</div>
          <div
            class="metric-value zpy-num"
            :class="{ 'is-empty': dashboard.applications.avgMatchScore === null }"
          >
            {{ formatScore(dashboard.applications.avgMatchScore) }}
          </div>
          <div class="metric-sub">基于已完成匹配评估的投递</div>
        </div>
        <div class="metric-card zpy-card">
          <div class="metric-label">面试完成</div>
          <div class="metric-value zpy-num">{{ dashboard.interviews.completed }}</div>
          <div class="metric-sub">共发起 {{ dashboard.interviews.total }}</div>
        </div>
        <div class="metric-card zpy-card">
          <div class="metric-label">Offer 总数</div>
          <div class="metric-value zpy-num">{{ dashboard.offers.total }}</div>
          <div class="metric-sub">已接受 {{ dashboard.offers.accepted }}</div>
        </div>
      </div>

      <div class="chart-grid">
        <!-- 投递状态分布：排行列表 + 细条 -->
        <section class="zpy-card panel-card status-panel">
          <header class="panel-head">
            <span class="card-title">投递状态分布</span>
            <span class="card-extra">共 {{ dashboard.applications.total }} 条投递</span>
          </header>
          <div class="panel-body">
            <ZpyEmpty
              v-if="statusRanking.length === 0"
              compact
              description="暂无投递数据"
              :size="36"
            />
            <div v-else class="dist-list">
              <div v-for="(item, index) in statusRanking" :key="item.status" class="dist-row">
                <div class="dist-head">
                  <span class="dist-rank zpy-num">{{ String(index + 1).padStart(2, '0') }}</span>
                  <span class="dist-label">{{ item.label }}</span>
                  <span class="dist-count zpy-num">{{ item.count }}</span>
                  <span class="dist-percent zpy-num">{{ item.percent.toFixed(1) }}%</span>
                </div>
                <div class="dist-track">
                  <div
                    class="dist-bar"
                    :class="`is-${item.tag}`"
                    :style="{ width: `${item.percent}%` }"
                  ></div>
                </div>
              </div>
            </div>
          </div>
        </section>

        <!-- 转化率：两个数字块 -->
        <section class="zpy-card panel-card conversion-panel">
          <header class="panel-head">
            <span class="card-title">转化率</span>
            <span class="card-extra">投递 → 面试 → Offer</span>
          </header>
          <div class="panel-body conversion-grid">
            <div class="conversion-block">
              <div class="conversion-label">投递 → 面试</div>
              <div class="conversion-value zpy-num">
                {{ formatPercent(dashboard.conversion.applyToInterviewRate) }}
              </div>
              <div class="conversion-desc">进入面试环节的投递占比</div>
            </div>
            <div class="conversion-block">
              <div class="conversion-label">面试 → Offer</div>
              <div class="conversion-value zpy-num">
                {{ formatPercent(dashboard.conversion.interviewToOfferRate) }}
              </div>
              <div class="conversion-desc">面试完成后获得 Offer 的比例</div>
            </div>
          </div>
        </section>
      </div>

      <!-- 近 7 天投递趋势：墨蓝单系列柱 + 极淡基线 + 等宽刻度 -->
      <section class="zpy-card panel-card trend-panel">
        <header class="panel-head">
          <span class="card-title">近 7 天投递趋势</span>
          <span class="card-extra">合计 {{ trendTotal }} 条投递</span>
        </header>
        <div class="panel-body">
          <ZpyEmpty
            v-if="trendItems.length === 0 || trendTotal === 0"
            compact
            description="近 7 天暂无投递数据"
            :size="36"
          />
          <div v-else class="trend-chart">
            <div class="trend-axis" aria-hidden="true">
              <span v-for="tick in trendTicks" :key="tick" class="trend-tick zpy-num">
                {{ tick }}
              </span>
            </div>
            <div class="trend-plot">
              <div class="trend-grid" aria-hidden="true">
                <span v-for="line in 5" :key="line" class="trend-grid-line"></span>
              </div>
              <div class="trend-cols">
                <div
                  v-for="point in trendItems"
                  :key="point.date"
                  class="trend-col"
                  :title="`${point.date}：${point.applications ?? 0} 条投递`"
                >
                  <div class="trend-bar-area">
                    <div class="trend-bar" :style="{ height: trendBarHeight(point.applications) }">
                      <span class="trend-value zpy-num">{{ point.applications ?? 0 }}</span>
                    </div>
                  </div>
                  <div class="trend-date zpy-num">{{ shortDate(point.date) }}</div>
                </div>
              </div>
            </div>
          </div>
        </div>
      </section>

      <!-- AI 招聘分析 -->
      <section class="zpy-card panel-card insight-panel">
        <header class="panel-head">
          <div>
            <div class="card-title">AI 招聘分析</div>
            <div class="card-extra">结合本企业招聘数据生成概览、亮点与优化建议</div>
          </div>
          <el-button type="primary" :loading="insightLoading" @click="onGenerateInsight">
            {{ insight ? '重新生成' : '生成 AI 招聘分析' }}
          </el-button>
        </header>

        <div class="panel-body">
          <el-skeleton v-if="insightLoading && !insight" :rows="4" animated />

          <template v-else-if="insight">
            <div class="insight-block">
              <h4 class="insight-subtitle">总体概览</h4>
              <p class="insight-summary">{{ insight.summary }}</p>
            </div>
            <div class="insight-block">
              <h4 class="insight-subtitle">亮点</h4>
              <ZpyEmpty
                v-if="!insight.highlights || insight.highlights.length === 0"
                compact
                description="暂无亮点"
                :size="32"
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
              <ZpyEmpty
                v-if="!insight.suggestions || insight.suggestions.length === 0"
                compact
                description="暂无建议"
                :size="32"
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
            <p v-if="insightError" class="insight-hint insight-hint-error">{{ insightError }}</p>
            <ZpyEmpty description="尚未生成 AI 招聘分析">
              <el-button type="primary" :loading="insightLoading" @click="onGenerateInsight">
                生成 AI 招聘分析
              </el-button>
            </ZpyEmpty>
          </template>
        </div>
      </section>

      <!-- AI 趋势预测（M8 HR-ANA-03 / AI-ANL-02，仅手动点击触发） -->
      <section class="zpy-card panel-card forecast-panel">
        <header class="panel-head">
          <div>
            <div class="card-title">AI 趋势预测</div>
            <div class="card-extra">
              结合本企业真实招聘数据，预测需求趋势、招聘难度、预计到岗周期与供需缺口
            </div>
          </div>
          <el-button type="primary" :loading="forecastLoading" @click="onGenerateForecast">
            生成招聘趋势预测
          </el-button>
        </header>

        <div class="panel-body">
          <el-skeleton v-if="forecastLoading && !forecast" :rows="6" animated />

          <template v-else-if="forecast">
            <div class="forecast-block">
              <h4 class="insight-subtitle">总体判断</h4>
              <p class="insight-summary">{{ forecast.summary }}</p>
            </div>

            <div class="forecast-grid">
              <div class="forecast-tile">
                <div class="forecast-tile-head">
                  <span class="forecast-tile-label">需求趋势</span>
                  <el-tag :type="forecastTrendTag(forecast.demandTrend.level)" effect="light">
                    {{ forecastTrendLabel(forecast.demandTrend.level) }}
                  </el-tag>
                  <span class="forecast-score zpy-num">
                    得分 {{ formatScore(forecast.demandTrend.score) }}
                  </span>
                </div>
                <ul v-if="forecast.demandTrend.reasons?.length" class="insight-list">
                  <li
                    v-for="(reason, index) in forecast.demandTrend.reasons"
                    :key="`trend-reason-${index}`"
                    class="insight-item forecast-neutral-item"
                  >
                    {{ reason }}
                  </li>
                </ul>
                <ZpyEmpty v-else compact description="暂无趋势依据" :size="30" />
              </div>

              <div class="forecast-tile">
                <div class="forecast-tile-head">
                  <span class="forecast-tile-label">招聘难度</span>
                  <el-tag
                    :type="forecastDifficultyTag(forecast.recruitmentDifficulty.level)"
                    effect="light"
                  >
                    {{ forecastDifficultyLabel(forecast.recruitmentDifficulty.level) }}
                  </el-tag>
                  <span class="forecast-score zpy-num">
                    得分 {{ formatScore(forecast.recruitmentDifficulty.score) }}
                  </span>
                </div>
                <ul v-if="forecast.recruitmentDifficulty.reasons?.length" class="insight-list">
                  <li
                    v-for="(reason, index) in forecast.recruitmentDifficulty.reasons"
                    :key="`difficulty-reason-${index}`"
                    class="insight-item forecast-neutral-item"
                  >
                    {{ reason }}
                  </li>
                </ul>
                <ZpyEmpty v-else compact description="暂无难度依据" :size="30" />
              </div>
            </div>

            <div class="forecast-grid">
              <div class="forecast-tile">
                <div class="forecast-tile-label">预计到岗天数</div>
                <div class="forecast-metric">
                  <span class="forecast-metric-value zpy-num">
                    {{ formatScore(forecast.timeToHire.estimatedDays) }}
                  </span>
                  <span class="forecast-metric-unit">天</span>
                  <span class="forecast-metric-range zpy-num">
                    区间 {{ forecast.timeToHire.rangeMin }}–{{ forecast.timeToHire.rangeMax }} 天
                  </span>
                </div>
                <p class="forecast-basis">{{ forecast.timeToHire.basis || '暂无测算依据' }}</p>
              </div>

              <div class="forecast-tile">
                <div class="forecast-tile-label">供需缺口</div>
                <div class="forecast-metric">
                  <template v-if="typeof forecast.supplyGap.ratio === 'number'">
                    <span class="forecast-metric-value zpy-num">
                      {{ formatRatio(forecast.supplyGap.ratio) }}
                    </span>
                    <span class="forecast-metric-unit">供需比</span>
                  </template>
                  <span v-else class="forecast-metric-muted">供需比暂无法估算</span>
                </div>
                <p class="forecast-basis">{{ forecast.supplyGap.conclusion || '暂无供需缺口结论' }}</p>
              </div>
            </div>

            <div class="forecast-grid forecast-grid-split">
              <div class="forecast-block forecast-block-flush">
                <h4 class="insight-subtitle">潜在风险</h4>
                <ZpyEmpty
                  v-if="!forecast.risks || forecast.risks.length === 0"
                  compact
                  description="暂无风险提示"
                  :size="30"
                />
                <ul v-else class="insight-list">
                  <li
                    v-for="(risk, index) in forecast.risks"
                    :key="`risk-${index}`"
                    class="insight-item forecast-risk-item"
                  >
                    {{ risk }}
                  </li>
                </ul>
              </div>
              <div class="forecast-block forecast-block-flush">
                <h4 class="insight-subtitle">建议行动</h4>
                <ZpyEmpty
                  v-if="!forecast.actions || forecast.actions.length === 0"
                  compact
                  description="暂无行动建议"
                  :size="30"
                />
                <ul v-else class="insight-list">
                  <li
                    v-for="(action, index) in forecast.actions"
                    :key="`action-${index}`"
                    class="insight-item forecast-action-item"
                  >
                    {{ action }}
                  </li>
                </ul>
              </div>
            </div>

            <p v-if="forecastError" class="insight-hint insight-hint-error">
              最近一次生成失败：{{ forecastError }}（已保留上次预测结果）
            </p>
          </template>

          <template v-else>
            <p v-if="forecastError" class="insight-hint insight-hint-error">{{ forecastError }}</p>
            <ZpyEmpty description="尚未生成 AI 趋势预测">
              <el-button type="primary" :loading="forecastLoading" @click="onGenerateForecast">
                生成招聘趋势预测
              </el-button>
            </ZpyEmpty>
          </template>
        </div>
      </section>
    </div>
  </div>
</template>

<style scoped>
.state-card {
  padding: 24px;
}

/* ---------- KPI ---------- */
.metric-grid {
  display: grid;
  grid-template-columns: 1.2fr 1.2fr 1fr 1fr 1fr;
  gap: 16px;
  margin-bottom: 16px;
}

.metric-card {
  min-height: 124px;
  padding: 20px 24px;
}

.metric-label {
  font-size: 13px;
  color: var(--zpy-ink-3);
}

.metric-value {
  margin-top: 12px;
  font-size: 28px;
  font-weight: 500;
  line-height: 1.1;
  color: var(--zpy-ink);
}

.metric-card.is-major .metric-value {
  font-size: 32px;
}

.metric-value.is-empty {
  font-size: 20px;
  line-height: 1.6;
  color: var(--zpy-ink-3);
}

.metric-sub {
  margin-top: 10px;
  overflow: hidden;
  font-size: 12px;
  line-height: 1.5;
  color: var(--zpy-ink-3);
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* ---------- 面板 ---------- */
.chart-grid {
  display: grid;
  grid-template-columns: minmax(0, 1.35fr) minmax(0, 1fr);
  gap: 16px;
  margin-bottom: 16px;
}

.panel-card {
  overflow: hidden;
}

.trend-panel {
  margin-bottom: 16px;
}

.panel-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px 12px;
  padding: 16px 24px;
  border-bottom: 1px solid var(--zpy-line);
}

.panel-body {
  padding: 20px 24px;
}

/* ---------- 投递状态分布 ---------- */
.dist-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.dist-row {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.dist-head {
  display: flex;
  align-items: baseline;
  gap: 10px;
}

.dist-rank {
  flex: none;
  width: 20px;
  font-size: 11px;
  color: var(--zpy-ink-3);
}

.dist-label {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  font-size: 13px;
  color: var(--zpy-ink);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.dist-count {
  flex: none;
  font-size: 13px;
  font-weight: 500;
  color: var(--zpy-ink);
}

.dist-percent {
  flex: none;
  width: 48px;
  font-size: 12px;
  color: var(--zpy-ink-3);
  text-align: right;
}

.dist-track {
  height: 4px;
  margin-left: 30px;
  overflow: hidden;
  background-color: var(--zpy-surface-3);
  border-radius: 2px;
}

.dist-bar {
  height: 100%;
  min-width: 4px;
  background-color: var(--zpy-accent);
  border-radius: 2px;
}

.dist-bar.is-primary {
  background-color: var(--zpy-accent);
}

.dist-bar.is-success {
  background-color: var(--zpy-success);
}

.dist-bar.is-warning {
  background-color: var(--zpy-warning);
}

.dist-bar.is-danger {
  background-color: var(--zpy-danger);
}

.dist-bar.is-info {
  background-color: var(--zpy-ink-3);
}

/* ---------- 转化率 ---------- */
.conversion-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  padding-top: 24px;
  padding-bottom: 24px;
}

.conversion-block {
  min-width: 0;
}

.conversion-block + .conversion-block {
  padding-left: 24px;
  border-left: 1px solid var(--zpy-line);
}

.conversion-label {
  font-size: 13px;
  color: var(--zpy-ink-2);
}

.conversion-value {
  margin-top: 10px;
  font-size: 32px;
  font-weight: 500;
  line-height: 1.1;
  color: var(--zpy-accent);
}

.conversion-desc {
  margin-top: 8px;
  font-size: 12px;
  line-height: 1.5;
  color: var(--zpy-ink-3);
}

/* ---------- 近 7 天投递趋势 ---------- */
.trend-chart {
  display: flex;
  gap: 12px;
  padding-top: 24px;
}

.trend-axis {
  display: flex;
  flex: none;
  flex-direction: column;
  justify-content: space-between;
  width: 24px;
  height: 180px;
}

.trend-tick {
  font-size: 11px;
  line-height: 1;
  color: var(--zpy-ink-3);
  text-align: right;
}

.trend-plot {
  position: relative;
  flex: 1;
  min-width: 0;
}

.trend-grid {
  position: absolute;
  top: 0;
  right: 0;
  left: 0;
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  height: 180px;
  pointer-events: none;
}

.trend-grid-line {
  height: 1px;
  background-color: var(--zpy-line);
}

.trend-grid-line:last-child {
  background-color: var(--zpy-line-strong);
}

.trend-cols {
  position: relative;
  z-index: 1;
  display: flex;
  gap: 8px;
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
  height: 180px;
}

.trend-bar {
  position: relative;
  width: 28px;
  max-width: 56%;
  background-color: var(--zpy-accent);
  border-radius: 3px 3px 0 0;
  transition: background-color var(--zpy-dur-fast) var(--zpy-ease);
}

.trend-col:hover .trend-bar {
  background-color: var(--zpy-accent-strong);
}

.trend-value {
  position: absolute;
  bottom: 100%;
  left: 50%;
  padding-bottom: 4px;
  font-size: 12px;
  line-height: 1.4;
  color: var(--zpy-ink-2);
  white-space: nowrap;
  transform: translateX(-50%);
}

.trend-date {
  margin-top: 8px;
  font-size: 11px;
  line-height: 1.4;
  color: var(--zpy-ink-3);
  white-space: nowrap;
}

/* ---------- AI 招聘分析 ---------- */
.insight-block {
  margin-bottom: 20px;
}

.insight-block:last-of-type {
  margin-bottom: 0;
}

.insight-subtitle {
  margin: 0 0 10px;
  font-size: 13px;
  font-weight: 500;
  color: var(--zpy-ink-2);
}

.insight-summary {
  padding: 16px 20px;
  margin: 0;
  font-size: 13px;
  line-height: 1.9;
  color: var(--zpy-ink);
  white-space: pre-wrap;
  background-color: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.insight-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 0;
  margin: 0;
  list-style: none;
}

.insight-item {
  position: relative;
  padding: 10px 16px 10px 32px;
  font-size: 13px;
  line-height: 1.75;
  color: var(--zpy-ink-2);
  background-color: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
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

.insight-item-highlight::before {
  background-color: var(--zpy-success);
}

.insight-item-suggestion::before {
  background-color: var(--zpy-accent);
}

.insight-hint {
  margin: 0 0 8px;
  font-size: 13px;
  line-height: 1.6;
  color: var(--zpy-ink-3);
}

.insight-hint-error {
  color: var(--zpy-danger);
}

/* ---------- AI 趋势预测 ---------- */
.forecast-panel {
  margin-top: 16px;
}

.forecast-block {
  margin-bottom: 20px;
}

.forecast-block-flush {
  margin-bottom: 0;
}

.forecast-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 14px;
  margin-bottom: 16px;
}

.forecast-grid-split {
  margin-bottom: 20px;
}

.forecast-tile {
  min-width: 0;
  padding: 16px 18px;
  background-color: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.forecast-tile-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
}

.forecast-tile-label {
  font-size: 13px;
  font-weight: 500;
  line-height: 1.5;
  color: var(--zpy-ink-2);
}

.forecast-score {
  margin-left: auto;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.forecast-metric {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 6px;
  margin: 10px 0 10px;
}

.forecast-metric-value {
  font-size: 30px;
  font-weight: 500;
  line-height: 1.1;
  color: var(--zpy-accent);
}

.forecast-metric-unit {
  font-size: 13px;
  color: var(--zpy-ink-2);
}

.forecast-metric-range {
  margin-left: 10px;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.forecast-metric-muted {
  font-size: 13px;
  line-height: 1.6;
  color: var(--zpy-ink-3);
}

.forecast-basis {
  margin: 0;
  font-size: 13px;
  line-height: 1.75;
  color: var(--zpy-ink-2);
  white-space: pre-wrap;
}

.forecast-risk-item::before {
  background-color: var(--zpy-warning);
}

.forecast-action-item::before {
  background-color: var(--zpy-accent);
}

.forecast-neutral-item::before {
  background-color: var(--zpy-ink-3);
}

@media (max-width: 1366px) {
  .metric-grid {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}

@media (max-width: 1100px) {
  .chart-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}

@media (max-width: 760px) {
  .metric-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .conversion-grid {
    grid-template-columns: minmax(0, 1fr);
    gap: 20px;
  }

  .conversion-block + .conversion-block {
    padding-left: 0;
    border-left: none;
  }

  .forecast-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
