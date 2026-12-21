<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { ElMessage } from 'element-plus';
import {
  ApiError,
  exportAdminOverview,
  fetchAdminDashboard,
  fetchAdminForecast,
  fetchAdminInsight,
} from '../api';
import type { AdminDashboardStats, AnalyticsInsight, ForecastResponse } from '../api';
import StatCard from '../components/StatCard.vue';
import ZpyEmpty from '../components/ZpyEmpty.vue';
import { applicationStatusMeta } from '../utils/dict';
import type { TagMeta, TagType } from '../utils/dict';
import { formatNumber, formatPercent } from '../utils/format';

/**
 * 数据分析（PRD 8.3 / ADM-ANA-01 ~ ADM-ANA-03，M3_CONTRACTS §2、§6.3；M8_CONTRACTS §4.2、§4.3、§12.1）：
 * - GET /api/analytics/admin/dashboard 一次加载：核心指标卡片、申请状态分布（中文排行 + 细条）、
 *   近 7 天趋势（投递 / 新增职位两个系列，纯 CSS 柱状）；
 * - 「AI 运营分析」按钮 → POST /api/analytics/admin/insight（loading）→ 展示 summary / highlights / suggestions 卡片；
 * - 「AI 趋势预测」区域：「生成平台趋势预测」按钮 → POST /api/analytics/admin/forecast（不自动调用）→
 *   展示 summary、需求趋势 / 招聘难度等级标签与分数、预计到岗天数区间、供需缺口、风险与行动建议；
 * - 页头「导出汇总报表」→ GET /api/analytics/admin/export?type=overview（带 token fetch blob → 下载 CSV）；
 * - 刷新按钮；loading / 错误重试 / 空态。
 */

/** 投递状态展示顺序（数量相同时按流程顺序，其余未知状态排在末尾并按字母序） */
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

/* ------------------------------ 申请状态分布（排行列表 + 细条） ------------------------------ */

interface StatusRow {
  status: string;
  label: string;
  tone: TagType;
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
  // 排行：数量降序，数量相同时按投递流程顺序，再按状态字母序
  entries.sort(([a, aCount], [b, bCount]) => {
    if (bCount !== aCount) {
      return bCount - aCount;
    }
    const diff = statusRank(a) - statusRank(b);
    return diff !== 0 ? diff : a.localeCompare(b);
  });
  return entries.map(([status, count]) => {
    const ratio = base > 0 ? count / base : 0;
    const percent = Math.round(ratio * 1000) / 10;
    const barWidth = count > 0 ? Math.min(100, Math.max(2, percent)) : 0;
    const meta = applicationStatusMeta(status);
    return {
      status,
      label: meta.label,
      tone: meta.type,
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

interface TrendTick {
  value: number;
  label: string;
  bottom: number;
}

interface TrendModel {
  rows: TrendRow[];
  ticks: TrendTick[];
}

/** 柱高占绘图区比例（顶部预留 20% 给数值标签） */
const MAX_BAR_HEIGHT = 80;

/** 取「整齐」的刻度上限（1 / 1.2 / 1.5 / 2 / 2.5 / 3 / 4 / 5 / 6 / 8 / 10 × 10^n） */
function niceCeil(value: number): number {
  if (value <= 4) {
    return 4;
  }
  const exponent = Math.floor(Math.log10(value));
  const base = Math.pow(10, exponent);
  const fraction = value / base;
  const steps = [1, 1.2, 1.5, 2, 2.5, 3, 4, 5, 6, 8, 10];
  const niceFraction = steps.find((step) => fraction <= step) ?? 10;
  return Number((niceFraction * base).toPrecision(12));
}

function tickLabel(value: number): string {
  return Number.isInteger(value) ? String(value) : String(Math.round(value * 10) / 10);
}

const trendModel = computed<TrendModel>(() => {
  const trend = stats.value?.trend ?? [];
  if (trend.length === 0) {
    return { rows: [], ticks: [] };
  }
  const maxValue = Math.max(1, ...trend.map((item) => Math.max(item.applications, item.jobs)));
  const top = niceCeil(maxValue);
  const toHeight = (value: number): number => {
    if (value <= 0) {
      return 0;
    }
    return Math.min(MAX_BAR_HEIGHT, Math.max(2, Math.round((value / top) * MAX_BAR_HEIGHT)));
  };
  const rows: TrendRow[] = trend.map((item) => ({
    date: item.date,
    label: item.date.length >= 10 ? item.date.slice(5) : item.date,
    applications: item.applications,
    jobs: item.jobs,
    appHeight: toHeight(item.applications),
    jobHeight: toHeight(item.jobs),
  }));
  const ticks: TrendTick[] = [top, top / 2, 0].map((value) => ({
    value,
    label: tickLabel(value),
    bottom: (value / top) * MAX_BAR_HEIGHT,
  }));
  return { rows, ticks };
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

/* ------------------------------ AI 趋势预测 ------------------------------ */

const forecast = ref<ForecastResponse | null>(null);
const forecastLoading = ref(false);
const forecastError = ref('');

/** 需求趋势等级 → 中文标签 + 软色标签类型 */
function demandLevelMeta(level: string): TagMeta {
  switch (level) {
    case 'RISING':
      return { label: '上升', type: 'success' };
    case 'FALLING':
      return { label: '下降', type: 'warning' };
    case 'STABLE':
    default:
      return { label: '平稳', type: 'info' };
  }
}

/** 招聘难度等级 → 中文标签 + 软色标签类型 */
function difficultyLevelMeta(level: string): TagMeta {
  switch (level) {
    case 'HIGH':
      return { label: '高', type: 'danger' };
    case 'MEDIUM':
      return { label: '中', type: 'warning' };
    case 'LOW':
    default:
      return { label: '低', type: 'success' };
  }
}

/** 评分条宽度（0-100 钳制） */
function clampScore(score: number): number {
  if (typeof score !== 'number' || !Number.isFinite(score)) {
    return 0;
  }
  return Math.min(100, Math.max(0, score));
}

/** 供需比展示：null / 非法值显示 `—`，数值保留最多 2 位小数 */
function ratioText(ratio: number | null | undefined): string {
  if (typeof ratio !== 'number' || !Number.isFinite(ratio)) {
    return '—';
  }
  return String(Math.round(ratio * 100) / 100);
}

async function onGenerateForecast(): Promise<void> {
  if (forecastLoading.value) {
    return;
  }
  forecastLoading.value = true;
  forecastError.value = '';
  // 发起请求即清空上一次预测，避免失败后把旧结果误当作最新预测展示
  forecast.value = null;
  try {
    forecast.value = await fetchAdminForecast();
  } catch (err) {
    forecast.value = null;
    const message = errorMessage(err, '生成 AI 趋势预测失败，请稍后重试');
    forecastError.value = message;
    ElMessage.error(message);
  } finally {
    forecastLoading.value = false;
  }
}

/* ------------------------------ 导出汇总报表 ------------------------------ */

const exporting = ref(false);

async function onExportOverview(): Promise<void> {
  if (exporting.value) {
    return;
  }
  exporting.value = true;
  try {
    await exportAdminOverview();
    ElMessage.success('汇总报表已开始下载');
  } catch (err) {
    ElMessage.error(errorMessage(err, '导出汇总报表失败，请稍后重试'));
  } finally {
    exporting.value = false;
  }
}

onMounted(() => {
  void loadStats();
});
</script>

<template>
  <div class="admin-page analytics-page">
    <header class="page-head">
      <div class="page-head-main">
        <h1 class="page-head-title zpy-display">平台运营数据</h1>
        <p class="page-head-desc">核心指标、申请状态分布、近 7 天趋势、AI 运营分析与趋势预测</p>
      </div>
      <div class="page-head-actions">
        <el-button :loading="loading" @click="loadStats">刷新</el-button>
        <el-button :loading="exporting" @click="onExportOverview">导出汇总报表</el-button>
        <el-button type="primary" :loading="insightLoading" @click="onGenerateInsight">
          AI 运营分析
        </el-button>
      </div>
    </header>

    <!-- 加载中（首次加载） -->
    <section v-if="loading && !stats" class="zpy-card admin-panel">
      <el-skeleton :rows="8" />
    </section>

    <!-- 加载失败：错误提示 + 重试 -->
    <section v-else-if="error && !stats" class="zpy-card admin-panel">
      <ZpyEmpty title="数据加载失败" :description="error">
        <el-button type="primary" :loading="loading" @click="loadStats">重试</el-button>
      </ZpyEmpty>
    </section>

    <template v-else-if="stats">
      <!-- 核心指标卡片：3 宽（跨 4 列）+ 4 紧凑（跨 3 列） -->
      <section class="zpy-card admin-panel">
        <div class="panel-head">
          <h2 class="panel-title">核心指标</h2>
          <span class="panel-sub">数据来自平台实时统计</span>
        </div>
        <div class="stat-grid">
          <StatCard
            class="kpi kpi--wide"
            label="用户总数"
            :value="formatNumber(userTotal)"
            :hint="`求职者 ${formatNumber(stats.users.seekers)} · HR ${formatNumber(stats.users.hrs)} · 管理员 ${formatNumber(stats.users.admins)}`"
            tone="primary"
          />
          <StatCard
            class="kpi kpi--wide"
            label="企业总数"
            :value="formatNumber(stats.companies.total)"
            :hint="`已认证 ${formatNumber(stats.companies.approved)} · 审核中 ${formatNumber(stats.companies.reviewing)} · 已驳回 ${formatNumber(stats.companies.rejected)}`"
            tone="success"
          />
          <StatCard
            class="kpi kpi--wide"
            label="职位总数"
            :value="formatNumber(stats.jobs.total)"
            :hint="`招聘中 ${formatNumber(stats.jobs.published)} · 审核中 ${formatNumber(stats.jobs.reviewing)} · 暂停 ${formatNumber(stats.jobs.paused)} · 下线 ${formatNumber(stats.jobs.offline)}`"
            tone="primary"
          />
          <StatCard
            class="kpi kpi--compact"
            label="投递总数"
            :value="formatNumber(stats.applications.total)"
            hint="全部候选人投递记录"
            tone="default"
          />
          <StatCard
            class="kpi kpi--compact"
            label="面试完成"
            :value="formatNumber(stats.interviews.completed)"
            :hint="`面试总数 ${formatNumber(stats.interviews.total)}`"
            tone="default"
          />
          <StatCard
            class="kpi kpi--compact"
            label="Offer 已接受"
            :value="formatNumber(stats.offers.accepted)"
            :hint="`Offer ${formatNumber(stats.offers.total)} · 待接受 ${formatNumber(stats.offers.sent)} · 拒绝 ${formatNumber(stats.offers.declined)} · 过期 ${formatNumber(stats.offers.expired)}`"
            tone="success"
          />
          <StatCard
            class="kpi kpi--compact"
            label="中枢任务失败"
            :value="formatNumber(stats.hub.failed)"
            :hint="`失败率 ${formatPercent(stats.hub.failRate)} · 完成 ${formatNumber(stats.hub.done)} · 运行 ${formatNumber(stats.hub.running)} · 待处理 ${formatNumber(stats.hub.pending)}`"
            :tone="stats.hub.failed > 0 ? 'danger' : 'default'"
          />
        </div>
      </section>

      <div class="two-col">
        <!-- 申请状态分布：排行列表 + 细条 -->
        <section class="zpy-card admin-panel status-panel">
          <div class="panel-head">
            <h2 class="panel-title">申请状态分布</h2>
            <span class="panel-sub">
              投递总数 <span class="zpy-num">{{ formatNumber(stats.applications.total) }}</span>
            </span>
          </div>
          <ol v-if="statusRows.length > 0" class="status-list">
            <li v-for="row in statusRows" :key="row.status" class="status-row">
              <span class="status-name" :title="row.label">{{ row.label }}</span>
              <span class="status-track" aria-hidden="true">
                <span
                  class="status-fill"
                  :class="`status-fill--${row.tone}`"
                  :style="{ width: `${row.barWidth}%` }"
                />
              </span>
              <span class="status-count zpy-num">{{ formatNumber(row.count) }}</span>
              <span class="status-percent zpy-num">{{ row.percentText }}</span>
            </li>
          </ol>
          <ZpyEmpty v-else description="暂无投递状态数据" compact />
        </section>

        <!-- 近 7 天趋势：墨蓝主系列 + 中性第二系列 -->
        <section class="zpy-card admin-panel trend-panel">
          <div class="panel-head">
            <h2 class="panel-title">近 7 天趋势</h2>
            <div class="trend-legend">
              <span class="legend-item">
                <i class="legend-swatch legend-swatch--applications" aria-hidden="true" />投递数
              </span>
              <span class="legend-item">
                <i class="legend-swatch legend-swatch--jobs" aria-hidden="true" />新增职位
              </span>
            </div>
          </div>

          <div v-if="trendModel.rows.length > 0" class="trend-chart">
            <div class="trend-yaxis" aria-hidden="true">
              <span
                v-for="tick in trendModel.ticks"
                :key="`tick-${tick.value}`"
                class="trend-tick zpy-num"
                :style="{ bottom: `${tick.bottom}%` }"
              >
                {{ tick.label }}
              </span>
            </div>
            <div class="trend-plot">
              <div class="trend-bars-area">
                <div class="trend-gridlines" aria-hidden="true">
                  <span
                    v-for="tick in trendModel.ticks"
                    :key="`line-${tick.value}`"
                    class="trend-gridline"
                    :class="{ 'is-base': tick.value === 0 }"
                    :style="{ bottom: `${tick.bottom}%` }"
                  />
                </div>
                <div class="trend-groups">
                  <div v-for="row in trendModel.rows" :key="row.date" class="trend-group">
                    <div class="trend-bar-wrap">
                      <span class="trend-value zpy-num">{{ row.applications }}</span>
                      <span
                        class="trend-bar trend-bar--applications"
                        :style="{ height: `${row.appHeight}%` }"
                        :title="`${row.date} 投递：${row.applications}`"
                      />
                    </div>
                    <div class="trend-bar-wrap">
                      <span class="trend-value trend-value--secondary zpy-num">{{ row.jobs }}</span>
                      <span
                        class="trend-bar trend-bar--jobs"
                        :style="{ height: `${row.jobHeight}%` }"
                        :title="`${row.date} 新增职位：${row.jobs}`"
                      />
                    </div>
                  </div>
                </div>
              </div>
              <div class="trend-dates">
                <span v-for="row in trendModel.rows" :key="`date-${row.date}`" class="trend-date zpy-num">
                  {{ row.label }}
                </span>
              </div>
            </div>
          </div>
          <ZpyEmpty v-else description="暂无趋势数据" compact />
        </section>
      </div>

      <!-- AI 运营分析 -->
      <section class="zpy-card admin-panel">
        <div class="panel-head">
          <h2 class="panel-title">AI 运营分析</h2>
          <el-button type="primary" plain :loading="insightLoading" @click="onGenerateInsight">
            {{ insight ? '重新生成' : '生成分析' }}
          </el-button>
        </div>

        <el-skeleton v-if="insightLoading" :rows="4" />

        <template v-else-if="insight">
          <div class="insight-summary-block">
            <div class="insight-label">总体分析</div>
            <p class="insight-summary">{{ insight.summary || '暂无总体分析' }}</p>
          </div>
          <div class="insight-cols">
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
          </div>
        </template>

        <ZpyEmpty
          v-else
          compact
          :description="
            insightError
              ? `生成失败：${insightError}`
              : '点击「AI 运营分析」，基于当前平台统计数据生成运营洞察与建议。'
          "
        >
          <el-button
            v-if="insightError"
            type="primary"
            plain
            :loading="insightLoading"
            @click="onGenerateInsight"
          >
            重试
          </el-button>
        </ZpyEmpty>
      </section>

      <!-- AI 趋势预测（M8 §4.2，仅点击按钮时调用，不自动请求） -->
      <section class="zpy-card admin-panel forecast-panel">
        <div class="panel-head">
          <div>
            <h2 class="panel-title">AI 趋势预测</h2>
            <p class="panel-sub">
              基于平台实时统计预测未来需求趋势、招聘难度、预计到岗周期与供需缺口
            </p>
          </div>
          <el-button type="primary" plain :loading="forecastLoading" @click="onGenerateForecast">
            {{ forecast ? '重新生成' : '生成平台趋势预测' }}
          </el-button>
        </div>

        <el-skeleton v-if="forecastLoading" :rows="6" />

        <template v-else-if="forecast">
          <div class="insight-summary-block">
            <div class="insight-label">预测摘要</div>
            <p class="insight-summary">{{ forecast.summary || '暂无预测摘要' }}</p>
          </div>

          <div class="forecast-grid">
            <!-- 需求趋势 -->
            <div class="forecast-card">
              <div class="forecast-card-head">
                <span class="forecast-card-title">需求趋势</span>
                <el-tag :type="demandLevelMeta(forecast.demandTrend.level).type" effect="light">
                  {{ demandLevelMeta(forecast.demandTrend.level).label }}
                </el-tag>
              </div>
              <div class="forecast-score">
                <span class="forecast-score-value zpy-num">{{ forecast.demandTrend.score }}</span>
                <span class="forecast-score-unit">/ 100</span>
              </div>
              <div class="forecast-meter" aria-hidden="true">
                <span
                  class="forecast-meter-fill"
                  :style="{ width: `${clampScore(forecast.demandTrend.score)}%` }"
                />
              </div>
              <ul v-if="forecast.demandTrend.reasons.length > 0" class="insight-list">
                <li v-for="(item, idx) in forecast.demandTrend.reasons" :key="`demand-${idx}`">
                  {{ item }}
                </li>
              </ul>
              <p v-else class="muted-text">暂无判断依据</p>
            </div>

            <!-- 招聘难度 -->
            <div class="forecast-card">
              <div class="forecast-card-head">
                <span class="forecast-card-title">招聘难度</span>
                <el-tag
                  :type="difficultyLevelMeta(forecast.recruitmentDifficulty.level).type"
                  effect="light"
                >
                  {{ difficultyLevelMeta(forecast.recruitmentDifficulty.level).label }}
                </el-tag>
              </div>
              <div class="forecast-score">
                <span class="forecast-score-value zpy-num">
                  {{ forecast.recruitmentDifficulty.score }}
                </span>
                <span class="forecast-score-unit">/ 100</span>
              </div>
              <div class="forecast-meter" aria-hidden="true">
                <span
                  class="forecast-meter-fill forecast-meter-fill--difficulty"
                  :style="{ width: `${clampScore(forecast.recruitmentDifficulty.score)}%` }"
                />
              </div>
              <ul v-if="forecast.recruitmentDifficulty.reasons.length > 0" class="insight-list">
                <li
                  v-for="(item, idx) in forecast.recruitmentDifficulty.reasons"
                  :key="`difficulty-${idx}`"
                >
                  {{ item }}
                </li>
              </ul>
              <p v-else class="muted-text">暂无判断依据</p>
            </div>

            <!-- 预计到岗周期 -->
            <div class="forecast-card">
              <div class="forecast-card-head">
                <span class="forecast-card-title">预计到岗周期</span>
                <el-tag type="primary" effect="light">
                  区间 {{ forecast.timeToHire.rangeMin }}–{{ forecast.timeToHire.rangeMax }} 天
                </el-tag>
              </div>
              <div class="forecast-metric-line">
                <span class="forecast-metric-value zpy-num">
                  {{ forecast.timeToHire.estimatedDays }}
                </span>
                <span class="forecast-metric-unit">天（预计到岗）</span>
              </div>
              <p class="forecast-basis">{{ forecast.timeToHire.basis || '暂无测算依据' }}</p>
            </div>

            <!-- 供需缺口 -->
            <div class="forecast-card">
              <div class="forecast-card-head">
                <span class="forecast-card-title">供需缺口</span>
              </div>
              <div class="forecast-metric-line">
                <span class="forecast-metric-value zpy-num">
                  {{ ratioText(forecast.supplyGap.ratio) }}
                </span>
                <span class="forecast-metric-unit">
                  供需比{{ forecast.supplyGap.ratio === null ? '（暂无数据）' : '' }}
                </span>
              </div>
              <p class="forecast-basis">{{ forecast.supplyGap.conclusion || '暂无供需缺口结论' }}</p>
            </div>
          </div>

          <div class="insight-cols">
            <div class="insight-block">
              <div class="insight-label">风险提示</div>
              <ul v-if="forecast.risks.length > 0" class="insight-list">
                <li v-for="(item, idx) in forecast.risks" :key="`risk-${idx}`">{{ item }}</li>
              </ul>
              <p v-else class="muted-text">暂无风险提示</p>
            </div>
            <div class="insight-block">
              <div class="insight-label">行动建议</div>
              <ul v-if="forecast.actions.length > 0" class="insight-list">
                <li v-for="(item, idx) in forecast.actions" :key="`action-${idx}`">{{ item }}</li>
              </ul>
              <p v-else class="muted-text">暂无行动建议</p>
            </div>
          </div>
        </template>

        <ZpyEmpty
          v-else
          compact
          :description="
            forecastError
              ? `生成失败：${forecastError}`
              : '点击「生成平台趋势预测」，基于平台实时统计数据生成需求趋势、招聘难度与到岗周期预测。'
          "
        >
          <el-button
            v-if="forecastError"
            type="primary"
            plain
            :loading="forecastLoading"
            @click="onGenerateForecast"
          >
            重试
          </el-button>
        </ZpyEmpty>
      </section>
    </template>

    <!-- 空态 -->
    <section v-else class="zpy-card admin-panel">
      <ZpyEmpty description="暂无统计数据">
        <el-button type="primary" @click="loadStats">重新加载</el-button>
      </ZpyEmpty>
    </section>
  </div>
</template>

<style scoped>
.degrade-block {
  padding: 8px 0;
}

/* ---------- 核心指标：不等宽栅格 ---------- */
.stat-grid {
  display: grid;
  grid-template-columns: repeat(12, minmax(0, 1fr));
  gap: 16px;
}

.kpi {
  min-width: 0;
}

.kpi--wide {
  grid-column: span 4;
  --stat-value-size: 30px;
}

.kpi--compact {
  grid-column: span 3;
  --stat-value-size: 28px;
}

/* ---------- 双列：状态分布 + 趋势 ---------- */
.two-col {
  display: grid;
  grid-template-columns: minmax(0, 0.96fr) minmax(0, 1.04fr);
  gap: 20px;
  align-items: stretch;
}

.status-panel,
.trend-panel {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

/* 申请状态分布：排行列表 + 细条 */
.status-list {
  display: flex;
  flex-direction: column;
  margin: 0;
  padding: 0;
  list-style: none;
}

.status-row {
  display: grid;
  grid-template-columns: 92px minmax(0, 1fr) 44px 52px;
  gap: 12px;
  align-items: center;
  padding: 7px 0;
}

.status-row + .status-row {
  border-top: 1px solid var(--zpy-line);
}

.status-name {
  overflow: hidden;
  font-size: 13px;
  color: var(--zpy-ink-2);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.status-track {
  display: block;
  height: 6px;
  overflow: hidden;
  background-color: var(--zpy-surface-3);
  border-radius: 3px;
}

.status-fill {
  display: block;
  height: 100%;
  border-radius: 3px;
}

.status-fill--primary {
  background-color: var(--zpy-accent);
}

.status-fill--success {
  background-color: var(--zpy-success);
}

.status-fill--warning {
  background-color: var(--zpy-warning);
}

.status-fill--danger {
  background-color: var(--zpy-danger);
}

.status-fill--info {
  background-color: var(--zpy-ink-3);
}

.status-count {
  font-size: 13px;
  color: var(--zpy-ink);
  text-align: right;
}

.status-percent {
  font-size: 12px;
  color: var(--zpy-ink-3);
  text-align: right;
}

/* 近 7 天趋势 */
.trend-legend {
  display: inline-flex;
  align-items: center;
  gap: 14px;
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.legend-item {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.legend-swatch {
  display: inline-block;
  width: 8px;
  height: 8px;
  border-radius: 2px;
}

.legend-swatch--applications {
  background-color: var(--zpy-accent);
}

.legend-swatch--jobs {
  background-color: var(--zpy-ink-3);
}

.trend-chart {
  display: flex;
  flex: 1;
  gap: 8px;
  min-height: 280px;
  padding-top: 8px;
}

.trend-yaxis {
  position: relative;
  flex: none;
  width: 28px;
  margin-bottom: 24px;
}

.trend-tick {
  position: absolute;
  right: 0;
  font-size: 11px;
  line-height: 1;
  color: var(--zpy-ink-3);
  transform: translateY(50%);
}

.trend-plot {
  display: flex;
  flex: 1;
  flex-direction: column;
  min-width: 0;
}

.trend-bars-area {
  position: relative;
  flex: 1;
  min-height: 200px;
}

.trend-gridlines {
  position: absolute;
  inset: 0;
  pointer-events: none;
}

.trend-gridline {
  position: absolute;
  right: 0;
  left: 0;
  height: 1px;
  background-color: var(--zpy-line);
}

.trend-gridline.is-base {
  background-color: var(--zpy-line-strong);
}

.trend-groups {
  position: absolute;
  inset: 0;
  display: flex;
  gap: 8px;
}

.trend-group {
  display: flex;
  flex: 1;
  justify-content: center;
  min-width: 0;
  gap: 6px;
}

.trend-bar-wrap {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: flex-end;
  width: 18px;
  height: 100%;
}

.trend-value {
  margin-bottom: 4px;
  font-size: 11px;
  line-height: 1;
  color: var(--zpy-ink);
}

.trend-value--secondary {
  color: var(--zpy-ink-2);
}

.trend-bar {
  display: block;
  width: 100%;
  border-radius: 3px 3px 0 0;
}

.trend-bar--applications {
  background-color: var(--zpy-accent);
}

.trend-bar--jobs {
  background-color: var(--zpy-ink-3);
}

.trend-dates {
  display: flex;
  gap: 8px;
  height: 24px;
}

.trend-date {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  font-size: 11px;
  line-height: 24px;
  color: var(--zpy-ink-3);
  text-align: center;
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* AI 运营分析 */
.insight-label {
  margin-bottom: 8px;
  font-size: 13px;
  font-weight: 500;
  color: var(--zpy-ink-2);
}

.insight-summary {
  margin: 0;
  padding: 16px 20px;
  font-size: 13px;
  line-height: 1.8;
  color: var(--zpy-ink);
  white-space: pre-wrap;
  word-break: break-word;
  background-color: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.insight-cols {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 20px 32px;
  margin-top: 20px;
}

.insight-block {
  min-width: 0;
}

.insight-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin: 0;
  padding: 0;
  font-size: 13px;
  line-height: 1.7;
  color: var(--zpy-ink-2);
  list-style: none;
  word-break: break-word;
}

.insight-list li {
  position: relative;
  padding-left: 14px;
}

.insight-list li::before {
  position: absolute;
  top: 0.66em;
  left: 0;
  width: 5px;
  height: 5px;
  content: '';
  background-color: var(--zpy-accent);
  border-radius: 50%;
  opacity: 0.55;
}

/* AI 趋势预测 */
.forecast-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 16px;
  margin-top: 20px;
}

.forecast-card {
  min-width: 0;
  padding: 16px 18px;
  background-color: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.forecast-card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 10px;
}

.forecast-card-title {
  font-size: 13px;
  font-weight: 500;
  color: var(--zpy-ink-2);
}

.forecast-score {
  display: flex;
  align-items: baseline;
  gap: 6px;
}

.forecast-score-value {
  font-size: 28px;
  font-weight: 500;
  line-height: 1.1;
  color: var(--zpy-ink);
}

.forecast-score-unit {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.forecast-meter {
  height: 6px;
  margin: 10px 0 12px;
  overflow: hidden;
  background-color: var(--zpy-surface-3);
  border-radius: 3px;
}

.forecast-meter-fill {
  display: block;
  height: 100%;
  background-color: var(--zpy-accent);
  border-radius: 3px;
  transition: width var(--zpy-dur) var(--zpy-ease);
}

.forecast-meter-fill--difficulty {
  background-color: var(--zpy-warning);
}

.forecast-metric-line {
  display: flex;
  align-items: baseline;
  gap: 6px;
  margin: 2px 0 10px;
}

.forecast-metric-value {
  font-size: 26px;
  font-weight: 500;
  line-height: 1.1;
  color: var(--zpy-ink);
}

.forecast-metric-unit {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.forecast-basis {
  margin: 0;
  font-size: 13px;
  line-height: 1.7;
  color: var(--zpy-ink-2);
  word-break: break-word;
}

@media (max-width: 1280px) {
  .kpi--compact {
    grid-column: span 6;
  }
}

@media (max-width: 1180px) {
  .kpi--wide {
    grid-column: span 6;
  }

  .two-col {
    grid-template-columns: minmax(0, 1fr);
  }
}

@media (max-width: 960px) {
  .forecast-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}

@media (max-width: 720px) {
  .kpi--wide,
  .kpi--compact {
    grid-column: span 12;
  }

  .insight-cols {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
