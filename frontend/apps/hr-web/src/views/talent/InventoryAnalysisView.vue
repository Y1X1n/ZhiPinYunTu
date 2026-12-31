<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import type { InventoryBatch } from '../../api/inventory';
import {
  exportInventoryCsv,
  generateInventoryInsights,
  getInventoryBatch,
  getInventoryInsights,
  getInventoryStats,
} from '../../api/inventory';
import { useTalentStore } from '../../stores/talent';
import InventoryBatchHeader from '../../components/talent/inventory/InventoryBatchHeader.vue';
import NineBoxGrid from '../../components/talent/inventory/NineBoxGrid.vue';
import {
  asArray,
  asRecord,
  asText,
  errText,
  fmtDateTime,
  fmtPct,
  readinessLabel,
  gapStatusMeta,
  normalizeBatch,
  numOrNull,
  parseInventoryStats,
  pendingStatusMeta,
  shortHash,
} from '../../components/talent/inventory/inventoryMeta';
import type { InventoryMode, InventoryStatsData, PyramidLevel } from '../../components/talent/inventory/inventoryMeta';

const route = useRoute();
const router = useRouter();
const talentStore = useTalentStore();

const batchId = computed(() => Number(route.params.id));
const batch = ref<InventoryBatch | null>(null);
const batchLoading = ref(false);
const batchError = ref('');

const mode = ref<InventoryMode>('RAW');
const stats = ref<InventoryStatsData | null>(null);
const statsLoading = ref(false);
const statsError = ref('');

const exporting = ref(false);
const exportError = ref('');

const canCalibrate = computed(() => talentStore.hasPerm('inv:calibrate'));
const canExport = computed(() => talentStore.hasPerm('inv:export'));
const isApproved = computed(() => batch.value?.status === 'APPROVED');

async function loadBatch(): Promise<InventoryBatch | null> {
  if (!Number.isFinite(batchId.value) || batchId.value <= 0) {
    batchError.value = '无效的批次 ID';
    return null;
  }
  batchLoading.value = true;
  batchError.value = '';
  try {
    const raw = asRecord(await getInventoryBatch(batchId.value));
    const b = normalizeBatch(raw);
    if (!b.id) b.id = batchId.value;
    batch.value = b;
    if (mode.value === 'OFFICIAL' && b.status !== 'APPROVED') {
      mode.value = 'RAW';
    }
    return b;
  } catch (err) {
    batchError.value = errText(err);
    batch.value = null;
    return null;
  } finally {
    batchLoading.value = false;
  }
}

const modeNames: Record<InventoryMode, string> = {
  RAW: '原始材料', DEDUP_PREVIEW: '去重预览', CALIBRATION_DRAFT: '校准草案', OFFICIAL: '正式生效',
};
let statsRequest = 0;

async function initRetry(): Promise<void> {
  const b = await loadBatch();
  if (b) {
    await Promise.all([loadStats(), loadInsights()]);
  }
}

function gapTagType(status: string) {
  return gapStatusMeta(status).tagType;
}

async function loadStats(): Promise<void> {
  if (!Number.isFinite(batchId.value) || batchId.value <= 0) return;
  const request = ++statsRequest;
  const selected = mode.value;
  statsLoading.value = true;
  statsError.value = '';
  stats.value = null;
  try {
    const raw = asRecord(await getInventoryStats(batchId.value, selected));
    if (request !== statsRequest) return;
    const parsed = parseInventoryStats(raw);
    if (parsed.mode !== selected) throw new Error('返回的统计口径与选项不一致，请刷新批次');
    stats.value = parsed;
  } catch (err) {
    if (request === statsRequest) statsError.value = errText(err);
  } finally {
    if (request === statsRequest) statsLoading.value = false;
  }
}

function onModeChange(val: string | number | boolean | undefined): void {
  if (val === 'OFFICIAL' && !isApproved.value) {
    mode.value = 'RAW';
    return;
  }
  void loadStats();
}

function goImport(): void {
  void router.push(`/talent/inventory/${batchId.value}/import`);
}

// ---------------- 导出 ----------------
const EXPORT_LABELS: Record<string, string> = {
  issues: '异常明细',
  reconcile: '人数对账',
  distribution: '分布统计',
  official: '正式评价',
};

async function onExportCommand(command: string | number | object): Promise<void> {
  const type = String(command);
  exportError.value = '';
  exporting.value = true;
  try {
    await exportInventoryCsv(batchId.value, type);
    ElMessage.success(`${EXPORT_LABELS[type] || '数据'} CSV 已开始下载（已做公式中和处理）`);
  } catch (err) {
    exportError.value = errText(err);
  } finally {
    exporting.value = false;
  }
}

// ---------------- 分布派生数据 ----------------
const potentialHighItem = computed(
  () => stats.value?.potentialDist.find((item) => item.key.toUpperCase() === 'HIGH') ?? null,
);

function barWidth(pct: number | null): string {
  if (pct === null || pct === undefined) return '0%';
  return `${Math.min(100, Math.max(0, pct))}%`;
}

function sortedLevels(levels: PyramidLevel[]): PyramidLevel[] {
  return [...levels].sort((a, b) => b.levelRank - a.levelRank);
}

function familyMaxCount(levels: PyramidLevel[]): number {
  return Math.max(1, ...levels.map((lv) => lv.count));
}

function pyramidWidth(lv: PyramidLevel, levels: PyramidLevel[]): string {
  if (lv.count <= 0) return '0%';
  const pct = (lv.count / familyMaxCount(levels)) * 100;
  return `${Math.max(3, Math.min(100, pct))}%`;
}

// ---------------- AI 洞察与轮询 ----------------
const insights = ref<Record<string, unknown> | null>(null);
const insightsLoading = ref(false);
const insightsError = ref('');
const generateTriggerError = ref('');
const generating = ref(false);
const pollTimedOut = ref(false);

let pollTimer: number | null = null;
let pollAttempts = 0;
const MAX_POLL_ATTEMPTS = 60;
const POLL_INTERVAL = 2500;

const insightStatus = computed(() => asText(insights.value?.insightStatus).toUpperCase());
const insightLabels: Record<string, string> = {
  DONE: '已生成', PENDING: '排队中', RUNNING: '生成中', NONE: '尚未生成', FAILED: '生成失败',
};
const summarySource = computed(() => asText(insights.value?.summarySource, 'RULE_TEMPLATE').toUpperCase() || 'RULE_TEMPLATE');
const factsSummaryText = computed(() => asText(insights.value?.factsSummaryText).replace(/OPEN 状态/g, '待处理').trim());
const dataFacts = computed(() => asRecord(insights.value?.dataFacts));
const guardReport = computed(() => asRecord(insights.value?.guardReport));
const hasGuardInfo = computed(() => Object.keys(guardReport.value).length > 0);

const FACT_LABELS: Record<string, string> = {
  openBlockerCount: '未解决阻断问题',
  openWarningCount: '待说明提示',
  headcount: '总人数',
  highPotentialPct: '高潜占比',
  perfAboveAPct: '绩效 S+A 占比',
  keyPositionCount: '关键岗位数',
  noSuccessorCount: '无后备关键岗位数',
  openIssueCount: '未处理异常数',
  distinctEmployeeCount: '去重工号数',
  blockerCount: '阻断问题数',
  warningCount: '提示问题数',
};

function formatFactValue(key: string, value: unknown): string {
  if (value === null || value === undefined || value === '') return 'N/A';
  if (key.endsWith('Pct')) {
    const n = numOrNull(value);
    return n === null ? asText(value) : `${n.toFixed(1)}%`;
  }
  return asText(value);
}

const dataFactRows = computed<Array<{ key: string; label: string; text: string }>>(() => {
  return Object.entries(dataFacts.value)
    .filter(([, v]) => v === null || v === undefined || typeof v !== 'object')
    .map(([key, v]) => ({
      key,
      label: FACT_LABELS[key] || key,
      text: formatFactValue(key, v),
    }));
});

interface ClueView {
  index: number;
  title: string;
  detail: string;
  inferenceBasis: string;
  factRefs: string[];
}

const hiddenClueIndexes = ref<number[]>([]);

const allClues = computed<ClueView[]>(() => {
  return asArray<Record<string, unknown>>(insights.value?.analysisClues).map((item, index) => ({
    index,
    title: asText(item.title, '未命名线索'),
    detail: asText(item.detail),
    inferenceBasis: asText(item.inferenceBasis),
    factRefs: asArray(item.factRefs).map((r) => asText(r)).filter(Boolean),
  }));
});

const visibleClues = computed(() => allClues.value.filter((item) => !hiddenClueIndexes.value.includes(item.index)));

const pendingItems = computed(() =>
  asArray<Record<string, unknown>>(insights.value?.pendingVerification).map((item, index) => {
    const meta = pendingStatusMeta(asText(item.status));
    return {
      key: asText(item.pendingItemId) || String(index),
      pendingItemId: asText(item.pendingItemId),
      label: asText(item.label) || `待核实事项 ${index + 1}`,
      questionToVerify: asText(item.questionToVerify, '-'),
      statusLabel: meta.label,
      statusTag: meta.tagType,
    };
  }),
);

interface OutlineEntry {
  key: string;
  title: string;
  factRefs: string[];
}

const discussionOutline = ref<OutlineEntry[]>([]);

function addToOutline(clue: ClueView): void {
  if (discussionOutline.value.some((entry) => entry.title === clue.title)) {
    ElMessage.info('该线索已在本地沟通提纲中');
    return;
  }
  discussionOutline.value.push({
    key: `${Date.now()}-${clue.index}`,
    title: clue.title,
    factRefs: clue.factRefs,
  });
  ElMessage.success('已加入本地沟通提纲（仅本次页面收集，不写入正式评价）');
}

function removeOutlineEntry(key: string): void {
  discussionOutline.value = discussionOutline.value.filter((entry) => entry.key !== key);
}

function hideClue(index: number): void {
  if (!hiddenClueIndexes.value.includes(index)) {
    hiddenClueIndexes.value = [...hiddenClueIndexes.value, index];
  }
}

function restoreClues(): void {
  hiddenClueIndexes.value = [];
}

function clearPollTimer(): void {
  if (pollTimer !== null) {
    window.clearTimeout(pollTimer);
    pollTimer = null;
  }
}

function stopPolling(): void {
  clearPollTimer();
  generating.value = false;
}

async function loadInsights(silent = false): Promise<Record<string, unknown> | null> {
  if (!Number.isFinite(batchId.value) || batchId.value <= 0) return null;
  if (!silent) insightsLoading.value = true;
  try {
    const data = asRecord(await getInventoryInsights(batchId.value));
    insights.value = data;
    insightsError.value = '';
    return data;
  } catch (err) {
    insightsError.value = errText(err);
    return null;
  } finally {
    if (!silent) insightsLoading.value = false;
  }
}

async function pollOnce(): Promise<void> {
  pollTimer = null;
  const data = await loadInsights(true);
  const status = asText(data?.insightStatus).toUpperCase();
  if (status === 'DONE') {
    generating.value = false;
    pollTimedOut.value = false;
    ElMessage.success('AI 盘点解读已生成（仅供参考，不修改任何正式评价）');
    return;
  }
  if (status === 'FAILED') {
    generating.value = false;
    pollTimedOut.value = false;
    return;
  }
  pollAttempts += 1;
  if (pollAttempts >= MAX_POLL_ATTEMPTS) {
    generating.value = false;
    pollTimedOut.value = true;
    return;
  }
  pollTimer = window.setTimeout(() => void pollOnce(), POLL_INTERVAL);
}

function schedulePolling(resetAttempts = false): void {
  clearPollTimer();
  if (resetAttempts) pollAttempts = 0;
  generating.value = true;
  pollTimer = window.setTimeout(() => void pollOnce(), POLL_INTERVAL);
}

async function triggerGenerate(): Promise<void> {
  if (!canCalibrate.value || generating.value) return;
  generateTriggerError.value = '';
  pollTimedOut.value = false;
  generating.value = true;
  hiddenClueIndexes.value = [];
  const force = insightStatus.value === 'DONE';
  try {
    await generateInventoryInsights(batchId.value, force);
    const latest = await loadInsights(true);
    const status = asText(latest?.insightStatus).toUpperCase();
    if (status === 'DONE' || status === 'FAILED') {
      generating.value = false;
      if (status === 'DONE') ElMessage.success('AI 盘点解读已生成');
      return;
    }
    schedulePolling(true);
  } catch (err) {
    generateTriggerError.value = errText(err);
    const latest = await loadInsights(true);
    const status = asText(latest?.insightStatus).toUpperCase();
    if (status === 'PENDING' || status === 'RUNNING') {
      schedulePolling(true);
    } else {
      generating.value = false;
    }
  }
}

function manualRefreshInsights(): void {
  void loadInsights().then((data) => {
    const status = asText(data?.insightStatus).toUpperCase();
    if (status === 'PENDING' || status === 'RUNNING') {
      schedulePolling(false);
    } else {
      stopPolling();
    }
  });
}

// ---------------- 事实引用定位 ----------------
const factRefDialogVisible = ref(false);
const activeFactRef = ref('');

function openFactRef(refId: string): void {
  activeFactRef.value = refId;
  factRefDialogVisible.value = true;
}

// Insight links use catalog IDs, while the facts payload uses metric names.
const metricKeys: Record<string, string> = {
  f_headcount: 'headcount', f_high_potential_pct: 'highPotentialPct', f_perf_above_a_pct: 'perfAboveAPct',
  f_key_positions: 'keyPositionCount', f_no_successor: 'noSuccessorCount', f_open_issues: 'openIssueCount',
  f_blocker_issues: 'openBlockerCount', f_warning_issues: 'openWarningCount',
};
function factLabel(id: string) {
  return FACT_LABELS[metricKeys[id] || id] || pendingItems.value.find(item => item.pendingItemId === id)?.label || '查看统计依据';
}

const factRefDetail = computed(() => {
  const refId = metricKeys[activeFactRef.value] || activeFactRef.value;
  const facts = dataFacts.value;
  if (refId && facts[refId] !== undefined) {
    return { label: FACT_LABELS[refId] || refId, value: formatFactValue(refId, facts[refId]) };
  }
  return null;
});

function resolveTargetId(refId: string): { id: string; label: string } {
  const lower = refId.toLowerCase();
  if (lower.includes('succ') || lower.includes('position') || lower.includes('key_pos')) {
    if (mode.value !== 'OFFICIAL') return { id: 'analysis-facts', label: '数据事实' };
    return { id: 'analysis-succession-card', label: '关键岗位后备与继任覆盖' };
  }
  if (lower.includes('level') || lower.includes('pipeline') || lower.includes('pyramid')) {
    return { id: 'analysis-pyramid-card', label: '职级梯队结构' };
  }
  if (lower.includes('potential') || lower.includes('perf') || lower.includes('ratio')) {
    return { id: 'analysis-dist-card', label: '绩效与潜力分布' };
  }
  if (lower.includes('nine') || lower.includes('grid')) {
    return { id: 'analysis-ninebox-card', label: '绩效 × 潜力九宫格' };
  }
  return { id: 'analysis-mode-bar', label: '顶部统计口径条' };
}

function locateFactTarget(): void {
  const target = resolveTargetId(activeFactRef.value);
  factRefDialogVisible.value = false;
  window.setTimeout(() => {
    document.getElementById(target.id)?.scrollIntoView({ behavior: 'smooth', block: 'start' });
  }, 80);
}

onMounted(async () => {
  await talentStore.load();
  const b = await loadBatch();
  if (b) {
    await Promise.all([loadStats(), loadInsights()]);
    if (insightStatus.value === 'PENDING' || insightStatus.value === 'RUNNING') {
      schedulePolling(true);
    }
  }
});

onBeforeUnmount(() => {
  clearPollTimer();
});
</script>

<template>
  <div class="inventory-analysis-page page-stage">
    <InventoryBatchHeader
      :batch="batch"
      :batch-id="batchId"
      active="analysis"
      :refreshing="batchLoading || statsLoading"
      @refresh="initRetry"
    />

    <div v-if="batchError" class="section-gap">
      <el-alert type="error" :title="batchError" :closable="false" show-icon data-testid="analysis-batch-error">
        <el-button size="small" type="danger" plain data-testid="retry-batch-btn" @click="initRetry">
          重试加载
        </el-button>
      </el-alert>
    </div>

    <template v-else>
      <!-- 口径切换与导出条 -->
      <section id="analysis-mode-bar" class="zpy-card section-card mode-bar-card">
        <div class="mode-bar-main">
          <div class="mode-switch-block">
            <span class="mode-label">统计口径</span>
            <el-radio-group v-model="mode" class="mode-radio-group" @change="onModeChange">
              <el-radio-button value="RAW" data-testid="mode-raw">原始材料分布</el-radio-button>
              <el-radio-button value="DEDUP_PREVIEW" data-testid="mode-dedup">按工号去重预览</el-radio-button>
              <el-radio-button value="CALIBRATION_DRAFT" data-testid="mode-draft">校准草案预览（未生效）</el-radio-button>
              <el-radio-button value="OFFICIAL" :disabled="!isApproved" data-testid="mode-official">
                正式生效分布
              </el-radio-button>
            </el-radio-group>
            <span v-if="!isApproved" class="zpy-eyebrow">正式生效分布仅在批次审批通过后开放</span>
          </div>

          <div class="export-block">
            <el-dropdown v-if="canExport" trigger="click" @command="onExportCommand">
              <el-button :loading="exporting" class="export-csv-btn" data-testid="export-csv-btn">
                导出 CSV <span class="dropdown-arrow">▾</span>
              </el-button>
              <template #dropdown>
                <el-dropdown-menu>
                  <el-dropdown-item command="issues" data-testid="export-issues">导出异常明细 CSV</el-dropdown-item>
                  <el-dropdown-item command="reconcile" data-testid="export-reconcile">导出人数对账 CSV</el-dropdown-item>
                  <el-dropdown-item command="distribution" data-testid="export-distribution">导出原始分布 CSV</el-dropdown-item>
                  <el-dropdown-item command="official" :disabled="!isApproved" data-testid="export-official">
                    导出正式评价 CSV（仅已审批）
                  </el-dropdown-item>
                </el-dropdown-menu>
              </template>
            </el-dropdown>
            <el-button size="default" plain @click="goImport">查看异常问题</el-button>
          </div>
        </div>

        <div class="scope-bar">
          <span class="scope-desc">{{ stats?.scopeDescription || modeNames[mode] }}</span>
          <div class="scope-metrics">
            <span class="scope-chip">当前行数 <b class="zpy-num">{{ stats ? stats.headcount : '—' }}</b></span>
            <span class="scope-chip">去重工号 <b class="zpy-num">{{ stats?.distinctEmployeeCount ?? '—' }}</b></span>
            <span class="scope-chip">有效绩效分母 <b class="zpy-num">{{ stats?.validPerfDenominator ?? '—' }}</b></span>
            <span class="scope-chip">九宫格分母 <b class="zpy-num">{{ stats?.nineBoxDenominator ?? '—' }}</b></span>
            <span v-if="stats?.ruleVersion" class="scope-chip">规则版本 <b class="zpy-num">{{ stats.ruleVersion }}</b></span>
            <span v-if="stats?.dataHash" class="scope-chip" :title="stats.dataHash">
              数据核对码 <b class="zpy-num">{{ shortHash(stats.dataHash, 10) }}</b>
            </span>
          </div>
        </div>
        <div class="export-caption zpy-eyebrow">导出的 CSV 可用 Excel 打开。每分钟最多导出 10 次，系统会记录导出操作。</div>

        <el-alert
          v-if="exportError"
          type="error"
          :title="exportError"
          :closable="true"
          show-icon
          class="section-gap-top"
          data-testid="export-error-alert"
          @close="exportError = ''"
        />

        <el-alert
          v-if="mode === 'DEDUP_PREVIEW' && stats" type="warning" show-icon :closable="false"
          data-testid="dedup-warning" class="section-gap-top"
          title="仅供预览，正式提交前须消除重复"
          :description="`原表 ${stats.rawRowCount} 行。每个工号保留首次出现的记录，排除 ${stats.duplicateRowCount} 条重复行和 ${stats.missingEmployeeNoCount} 条空工号行。原始材料、审批和分布导出均不受影响。`"
        />
        <el-alert
          v-if="stats?.nineBoxExcludedCount" type="warning" show-icon :closable="false"
          data-testid="ninebox-exclusions" class="section-gap-top"
          :title="`当前口径有 ${stats.nineBoxExcludedCount} 行缺少工号或绩效、潜力无效，已从九宫格人数和分母同步排除。`"
        />

        <!-- 校准草案横幅 -->
        <div v-if="mode === 'CALIBRATION_DRAFT'" class="draft-banner" data-testid="draft-banner">
          <el-alert
            type="warning"
            :closable="false"
            show-icon
            title="校准草案 · 未生效"
            description="当前视图已将本批次校准草稿中的拟调整绩效/潜力应用到内存副本重新计算，仅供校准讨论预览；尚未写入正式评价快照，员工正式结果仍以审批生效为准。"
          />
        </div>
      </section>

      <!-- 统计加载 / 错误态 -->
      <div v-if="statsLoading && !stats" class="zpy-card section-card skeleton-card">
        <el-skeleton animated :rows="8" />
      </div>

      <div v-if="statsError" class="section-card">
        <el-alert type="error" :title="statsError" :closable="false" show-icon data-testid="stats-error-alert">
          <el-button size="small" type="danger" plain data-testid="retry-stats-btn" @click="loadStats">重试加载统计</el-button>
        </el-alert>
        <div v-if="!stats" class="zpy-card empty-holder">
          <el-empty description="统计分布加载失败，点击上方「重试加载统计」重新获取；下方 AI 数据事实栏不受影响" :image-size="88" />
        </div>
      </div>

      <!-- 可视化四区块 -->
      <div v-if="stats" v-loading="statsLoading" class="viz-area">
        <el-alert
          v-if="stats.headcount === 0"
          type="info"
          :closable="false"
          show-icon
          class="section-card"
          title="当前口径下员工底表统计人数为 0"
          description="请先在「材料与规则检查」页上传员工底表并运行规则，分布图将在导入后自动更新。"
        />

        <div class="viz-top-grid">
          <!-- 九宫格 -->
          <section id="analysis-ninebox-card" class="zpy-card viz-card ninebox-card">
            <div class="card-header viz-header">
              <div>
                <h3 class="card-title">绩效 × 潜力九宫格</h3>
                <p class="card-sub-desc">点击格子查看员工工号。各格占比均以当前口径下的有效入格行数为分母。</p>
              </div>
              <el-tag size="small" effect="plain" type="info" class="mode-badge">
                {{ modeNames[mode] }}
              </el-tag>
            </div>
            <NineBoxGrid
              :cells="stats.nineBoxCells"
              :mode="mode"
              :moved-count="stats.movedCount"
              :loading="false"
            />
          </section>

          <!-- 绩效与潜力分布 -->
          <section id="analysis-dist-card" class="zpy-card viz-card dist-card">
            <div class="card-header viz-header">
              <div>
                <h3 class="card-title">绩效与潜力分布</h3>
                <p class="card-sub-desc">所有比例统一展示「百分比（分子/分母）」，分母为 0 显示 N/A。</p>
              </div>
            </div>

            <div class="dist-sub-block">
              <div class="dist-sub-title">绩效五档分布</div>
              <template v-if="stats.perfDist.length > 0">
                <div v-for="item in stats.perfDist" :key="item.key" class="dist-bar-row">
                  <div class="dist-bar-meta">
                    <span class="dist-label">{{ item.label || item.key }}</span>
                    <span class="dist-nums zpy-num">
                      <b class="pct-num">{{ fmtPct(item.pct) }}</b>
                      <span class="frac-text">（{{ item.numerator ?? item.count }}/{{ item.denominator ?? 0 }}）</span>
                    </span>
                  </div>
                  <div class="bar-track">
                    <div class="bar-fill" :style="{ width: barWidth(item.pct) }"></div>
                  </div>
                </div>
              </template>
              <el-empty v-else description="暂无绩效分布数据" :image-size="56" />
            </div>

            <div class="dist-sub-block">
              <div class="dist-sub-title">潜力三档分布</div>
              <template v-if="stats.potentialDist.length > 0">
                <div v-for="item in stats.potentialDist" :key="item.key" class="dist-bar-row">
                  <div class="dist-bar-meta">
                    <span class="dist-label">{{ item.label || item.key }}</span>
                    <span class="dist-nums zpy-num">
                      <b class="pct-num">{{ fmtPct(item.pct) }}</b>
                      <span class="frac-text">（{{ item.numerator ?? item.count }}/{{ item.denominator ?? 0 }}）</span>
                    </span>
                  </div>
                  <div class="bar-track">
                    <div class="bar-fill is-potential" :style="{ width: barWidth(item.pct) }"></div>
                  </div>
                </div>
              </template>
              <el-empty v-else description="暂无潜力分布数据" :image-size="56" />
            </div>

            <div class="ref-threshold-note">
              参考阈值来自规则配置（默认参考上限：高潜占比 20%、绩效 S+A 占比 30%）；越界情况以规则校验异常（R07）为准。
            </div>
          </section>
        </div>

        <!-- 职级梯队 -->
        <section id="analysis-pyramid-card" class="zpy-card viz-card pyramid-card">
          <div class="card-header viz-header">
            <div>
              <h3 class="card-title">职级梯队结构</h3>
              <p class="card-sub-desc">按序列与职级排序展示人数与占比；条形长度按序列内各职级人数比例绘制。</p>
            </div>
          </div>

          <template v-if="stats.levelPyramid.length > 0">
            <div class="pyramid-groups">
              <div v-for="group in stats.levelPyramid" :key="group.jobFamily" class="pyramid-group">
                <div class="pyramid-family-title">
                  <span>{{ group.jobFamily }}</span>
                  <span class="family-total zpy-num">共 {{ group.levels.reduce((sum, lv) => sum + lv.count, 0) }} 人</span>
                </div>
                <div class="pyramid-levels">
                  <div v-for="lv in sortedLevels(group.levels)" :key="lv.levelCode" class="pyramid-row">
                    <div class="pyramid-level-label">
                      <span class="level-name">{{ lv.levelName || lv.levelCode }}</span>
                      <span class="level-code zpy-num">{{ lv.levelCode }}</span>
                    </div>
                    <div class="pyramid-bar-track">
                      <div class="pyramid-bar-fill" :style="{ width: pyramidWidth(lv, group.levels) }"></div>
                    </div>
                    <div class="pyramid-value zpy-num">
                      <b>{{ lv.count }}</b> 人 · {{ fmtPct(lv.pct) }}
                    </div>
                  </div>
                </div>
              </div>
            </div>
          </template>
          <el-empty v-else description="暂无职级梯队分布数据（需员工底表填写有效职级）" :image-size="80" />
        </section>

        <!-- 关键岗位后备 -->
        <section v-if="mode === 'OFFICIAL'" id="analysis-succession-card" class="zpy-card viz-card succession-card">
          <h3 class="card-title">关键岗位后备与继任覆盖</h3>
          <el-alert type="info" show-icon :closable="false" data-testid="official-no-nominations"
            title="正式评价仅保存个人结果，无法据此判断岗位后备缺口。请切换到原始材料分布查看提名记录。" />
        </section>
        <section v-else id="analysis-succession-card" class="zpy-card viz-card succession-card">
          <div class="card-header viz-header">
            <div>
              <h3 class="card-title">关键岗位后备与继任覆盖</h3>
              <p class="card-sub-desc">后备缺口与准备度分布；展开任意岗位行可查看具体后备提名人名单。</p>
            </div>
          </div>

          <template v-if="stats.successionSummary">
            <div class="succ-kpi-grid">
              <div class="succ-kpi-item">
                <div class="zpy-eyebrow">关键岗位总数</div>
                <div class="succ-kpi-value zpy-num">{{ stats.successionSummary.keyPositionCount }}</div>
              </div>
              <div class="succ-kpi-item">
                <div class="zpy-eyebrow">后备覆盖达标岗位数</div>
                <div class="succ-kpi-value zpy-num">{{ stats.successionSummary.coveredCount }}</div>
              </div>
              <div class="succ-kpi-item">
                <div class="zpy-eyebrow">后备覆盖达标率</div>
                <div class="succ-kpi-value zpy-num">{{ fmtPct(stats.successionSummary.coveragePct) }}</div>
              </div>
              <div class="succ-kpi-item">
                <div class="zpy-eyebrow">无后备岗位数</div>
                <div class="succ-kpi-value zpy-num" :class="{ 'text-danger': stats.successionSummary.noSuccessorCount > 0 }">
                  {{ stats.successionSummary.noSuccessorCount }}
                </div>
              </div>
              <div class="succ-kpi-item">
                <div class="zpy-eyebrow">即战后备缺口岗位数</div>
                <div class="succ-kpi-value zpy-num" :class="{ 'text-warning': stats.successionSummary.readyNowGapCount > 0 }">
                  {{ stats.successionSummary.readyNowGapCount }}
                </div>
              </div>
            </div>
          </template>

          <el-table :data="stats.successionRows" class="succession-table" data-testid="succession-table">
            <template #empty>
              <el-empty description="暂无关键岗位后备统计数据" :image-size="72" />
            </template>

            <el-table-column type="expand" width="40">
              <template #default="{ row }">
                <div class="nominee-expand">
                  <div class="nominee-title">后备提名人明细（{{ row.nominees.length }} 人）</div>
                  <el-table v-if="row.nominees.length > 0" :data="row.nominees" size="small" class="nominee-table">
                    <el-table-column label="后备工号" width="120">
                      <template #default="{ row: n }"><span class="zpy-num">{{ n.employeeNo }}</span></template>
                    </el-table-column>
                    <el-table-column prop="displayName" label="姓名/代号" width="120" />
                    <el-table-column prop="jobLevel" label="现职级" width="100" />
                    <el-table-column label="准备度" width="170">
                      <template #default="{ row: n }">
                        <el-tag size="small" :type="n.readiness === 'READY_NOW' ? 'success' : 'info'" effect="plain">
                          {{ readinessLabel(n.readiness) }}
                        </el-tag>
                      </template>
                    </el-table-column>
                    <el-table-column label="现职级任职月数" width="130" align="right">
                      <template #default="{ row: n }">
                        <span class="zpy-num">{{ n.levelTenureMonths ?? '-' }}</span>
                      </template>
                    </el-table-column>
                    <el-table-column prop="currentPositionName" label="当前岗位" min-width="150" show-overflow-tooltip />
                  </el-table>
                  <el-empty v-else description="该岗位暂无后备提名人记录" :image-size="48" />
                </div>
              </template>
            </el-table-column>

            <el-table-column label="岗位" min-width="180">
              <template #default="{ row }">
                <div>{{ row.positionName }}</div>
                <div class="cell-sub zpy-num">{{ row.positionCode }}</div>
              </template>
            </el-table-column>
            <el-table-column prop="orgName" label="所属部门" min-width="130" show-overflow-tooltip />
            <el-table-column label="编制" width="76" align="right">
              <template #default="{ row }"><span class="zpy-num">{{ row.authorizedHeadcount ?? '-' }}</span></template>
            </el-table-column>
            <el-table-column label="在岗" width="76" align="right">
              <template #default="{ row }"><span class="zpy-num">{{ row.incumbentCount ?? '-' }}</span></template>
            </el-table-column>
            <el-table-column label="后备总数" width="88" align="right">
              <template #default="{ row }"><b class="zpy-num">{{ row.nomineeCount ?? '-' }}</b></template>
            </el-table-column>
            <el-table-column label="即战 / 1年 / 2年" width="136" align="center">
              <template #default="{ row }">
                <span class="zpy-num">{{ row.readyNowCount ?? 0 }} / {{ row.ready1YCount ?? 0 }} / {{ row.ready2YCount ?? 0 }}</span>
              </template>
            </el-table-column>
            <el-table-column label="最低要求" width="88" align="right">
              <template #default="{ row }"><span class="zpy-num">{{ row.minSuccessors ?? '-' }}</span></template>
            </el-table-column>
            <el-table-column label="缺口状态" width="132">
              <template #default="{ row }">
                <el-tag size="small" effect="light" :type="gapTagType(row.gapStatus)">{{ gapStatusMeta(row.gapStatus).label }}</el-tag>
              </template>
            </el-table-column>
          </el-table>
        </section>
      </div>

      <div v-if="!stats && !statsLoading && !statsError" class="zpy-card section-card empty-holder">
        <el-empty description="暂无分布统计数据，请先导入员工底表" :image-size="88">
          <el-button type="primary" @click="loadStats">重新加载统计</el-button>
        </el-empty>
      </div>

      <!-- AI 三分类解读 -->
      <section class="zpy-card ai-insight-section">
        <div class="ai-section-head">
          <div>
            <div class="ai-title-row">
              <h3 class="ai-section-title zpy-display">AI 辅助盘点解读</h3>
              <el-tag size="small" type="info" effect="plain">仅供参考，不修改任何正式评价</el-tag>
              <el-tag
                v-if="insightStatus"
                size="small"
                :type="insightStatus === 'DONE' ? 'success' : insightStatus === 'FAILED' ? 'danger' : insightStatus === 'NONE' ? 'info' : 'warning'"
                effect="light"
                class="insight-status-tag"
                data-testid="insight-status"
              >
                {{ insightLabels[insightStatus] || '请刷新状态' }}
              </el-tag>
            </div>
            <p class="card-sub-desc">先核对统计结果，再结合分析线索查看待核实事项。</p>
          </div>
          <div class="ai-actions">
            <el-button :loading="insightsLoading" size="small" data-testid="refresh-insights-btn" @click="manualRefreshInsights">
              刷新洞察状态
            </el-button>
            <el-button
              v-if="canCalibrate"
              type="primary"
              :loading="generating"
              class="generate-insights-btn"
              data-testid="generate-insights-btn"
              @click="triggerGenerate"
            >
              {{ insightStatus === 'DONE' ? '重新生成 AI 洞察' : insightStatus === 'FAILED' ? '重试生成 AI 洞察' : generating ? 'AI 生成中…' : '生成 AI 洞察' }}
            </el-button>
          </div>
        </div>

        <el-alert
          v-if="insightStatus === 'PENDING' || insightStatus === 'RUNNING' || generating"
          type="info"
          :closable="false"
          show-icon
          class="ai-status-alert"
          title="AI 洞察正在生成中（正在准备事实快照 → 模型生成 → 数字与引用守卫校验）"
          description="页面每 2.5 秒自动查询一次生成状态；生成期间下方数据事实与统计图表均可正常使用。"
          data-testid="insights-generating-alert"
        />

        <el-alert
          v-else-if="pollTimedOut"
          type="warning"
          :closable="false"
          show-icon
          class="ai-status-alert"
          title="AI 洞察生成耗时较长，自动轮询已暂停"
          description="后台任务可能仍在执行，您可稍后点击右上角「刷新洞察状态」获取最新结果。"
        />

        <el-alert
          v-else-if="insightStatus === 'FAILED'"
          type="error"
          :closable="false"
          show-icon
          class="ai-status-alert"
          title="AI 洞察生成失败，不影响上方数据事实与统计图表"
          description="可点击「重试生成 AI 洞察」重新触发；下方「① 数据事实」始终由规则引擎统计直接渲染。"
          data-testid="insights-failed-alert"
        />

        <el-alert
          v-else-if="insights && insightStatus !== 'DONE' && insightStatus !== 'PENDING' && insightStatus !== 'RUNNING'"
          type="info"
          :closable="false"
          show-icon
          class="ai-status-alert"
          title="尚未生成 AI 解读"
          description="点击右上角「生成 AI 洞察」触发生成；即使不生成，数据事实、九宫格、梯队与后备表均完整可用。"
        />

        <el-alert
          v-if="insightsError"
          type="warning"
          :closable="true"
          show-icon
          class="ai-status-alert"
          :title="`AI 洞察接口读取失败：${insightsError}`"
          data-testid="insights-error-alert"
          @close="insightsError = ''"
        >
          <el-button size="small" plain @click="loadInsights()">重试获取洞察</el-button>
        </el-alert>

        <el-alert
          v-if="generateTriggerError"
          type="error"
          :closable="true"
          show-icon
          class="ai-status-alert"
          :title="`触发 AI 洞察生成失败：${generateTriggerError}`"
          data-testid="generate-error-alert"
          @close="generateTriggerError = ''"
        />

        <div v-loading="insightsLoading && !insights" class="ai-three-col">
          <!-- ① 数据事实 -->
          <div id="analysis-facts" class="ai-card ai-fact-card" data-testid="ai-fact-card">
            <div class="ai-card-head">
              <div class="ai-card-title-row">
                <span class="ai-index-badge badge-blue">①</span>
                <h4 class="ai-card-title">数据事实</h4>
                <el-tag size="small" type="primary" effect="light">规则引擎计算</el-tag>
              </div>
              <div class="summary-source-line">
                <el-tag
                  size="small"
                  :type="summarySource === 'AI' ? 'success' : 'info'"
                  effect="plain"
                  class="summary-source-tag" data-testid="summary-source"
                >
                  {{ summarySource === 'AI' ? 'AI 摘要（已过数字校验）' : '规则模板摘要' }}
                </el-tag>
              </div>
            </div>

            <p v-if="mode !== 'RAW'" class="card-sub-desc">本栏依据原始材料快照生成。切换回原始材料分布可对照源数据。</p>
            <div v-else class="fact-stats-box">
              <div class="box-caption">直接取自规则引擎计算的确定性统计结果</div>
              <template v-if="stats">
                <div class="fact-kv-grid">
                  <div class="fact-kv">
                    <span class="fact-k">统计人数</span>
                    <b class="fact-v zpy-num">{{ stats.headcount }} 人</b>
                  </div>
                  <div class="fact-kv">
                    <span class="fact-k">去重工号人数</span>
                    <b class="fact-v zpy-num">{{ stats.distinctEmployeeCount ?? '—' }}</b>
                  </div>
                  <div class="fact-kv">
                    <span class="fact-k">有效绩效分母</span>
                    <b class="fact-v zpy-num">{{ stats.validPerfDenominator ?? '—' }}</b>
                  </div>
                  <div class="fact-kv">
                    <span class="fact-k">高潜占比</span>
                    <b class="fact-v zpy-num">
                      {{ potentialHighItem ? fmtPct(potentialHighItem.pct) : 'N/A' }}
                      <span v-if="potentialHighItem" class="fact-frac">
                        （{{ potentialHighItem.numerator ?? potentialHighItem.count }}/{{ potentialHighItem.denominator ?? 0 }}）
                      </span>
                    </b>
                  </div>
                </div>
                <div v-if="stats.perfDist.length > 0" class="fact-perf-list">
                  <div v-for="item in stats.perfDist" :key="item.key" class="fact-perf-row">
                    <span>{{ item.label || item.key }}</span>
                    <span class="zpy-num">
                      {{ fmtPct(item.pct) }}（{{ item.numerator ?? item.count }}/{{ item.denominator ?? 0 }}）
                    </span>
                  </div>
                </div>
                <div v-if="stats.successionSummary" class="fact-succ-line zpy-num">
                  关键岗位 {{ stats.successionSummary.keyPositionCount }} 个 · 无后备 {{ stats.successionSummary.noSuccessorCount }} 个 · 即战缺口 {{ stats.successionSummary.readyNowGapCount }} 个
                </div>
              </template>
              <el-empty v-else description="统计数据尚未加载，AI 数据事实指标暂缺" :image-size="56" />
            </div>

            <div v-if="dataFactRows.length > 0" class="data-facts-box">
              <div class="box-caption">生成分析时的统计数据</div>
              <div class="df-chip-list">
                <span v-for="row in dataFactRows" :key="row.key" class="df-chip" :title="row.label">
                  {{ row.label.split('（')[0] }} <b class="zpy-num">{{ row.text }}</b>
                </span>
              </div>
            </div>

            <div class="facts-summary-block">
              <div class="box-caption">统计摘要</div>
              <p v-if="factsSummaryText" class="facts-summary-text" data-testid="facts-summary-text">{{ factsSummaryText }}</p>
              <p v-else class="facts-summary-empty">暂无事实摘要文字（AI 未生成或摘要为空时，上方统计数字仍然完整准确，不编造描述）。</p>
            </div>

            <div v-if="hasGuardInfo" class="guard-info-box">
              <div class="zpy-eyebrow">引用与数字检查</div>
              <div v-if="guardReport.droppedClues !== undefined" class="guard-line zpy-num">
                因引用不合规剔除线索：{{ guardReport.droppedClues }} 条
              </div>
              <div v-if="guardReport.retried !== undefined" class="guard-line zpy-num">
                {{ guardReport.retried ? '已重新核对统计数字' : '无需重新核对统计数字' }}
              </div>
              <div v-if="Array.isArray(guardReport.warnings) && guardReport.warnings.length" class="guard-line">
                检查提示 {{ (guardReport.warnings as unknown[]).map((w) => asText(w)).join('；') }}
              </div>
            </div>

            <div class="ai-card-foot zpy-eyebrow">
              <span v-if="insights?.generatedAt">生成时间：{{ fmtDateTime(insights.generatedAt) }}</span>
            </div>
          </div>

          <!-- ② 分析线索 -->
          <div class="ai-card ai-clue-card" data-testid="ai-clue-card">
            <div class="ai-card-head">
              <div class="ai-card-title-row">
                <span class="ai-index-badge badge-amber">②</span>
                <h4 class="ai-card-title">分析线索</h4>
                <el-tag size="small" type="warning" effect="light" data-testid="ai-inference-tag">{{ summarySource === 'AI' ? 'AI 推断' : '规则提示' }} · 待核实</el-tag>
              </div>
              <p class="ai-card-disclaimer">
                以下是根据统计结果提出的可能解释，需人工核实，不会改变员工评价。
              </p>
            </div>

            <div v-if="discussionOutline.length > 0" class="outline-collector">
              <div class="outline-head">
                <span>本地沟通提纲收集器（{{ discussionOutline.length }} 条，不写正式评价）</span>
                <el-button size="small" link type="primary" @click="discussionOutline = []">清空</el-button>
              </div>
              <div v-for="entry in discussionOutline" :key="entry.key" class="outline-item">
                <span class="outline-text">{{ entry.title }}</span>
                <el-button size="small" link type="danger" @click="removeOutlineEntry(entry.key)">移除</el-button>
              </div>
            </div>

            <template v-if="visibleClues.length > 0">
              <div v-for="clue in visibleClues" :key="clue.index" class="clue-item" :data-testid="`clue-item-${clue.index}`">
                <div class="clue-item-head">
                  <b class="clue-title">{{ clue.title }}</b>
                  <el-tag size="small" type="warning" effect="plain">推断 · 待核实</el-tag>
                </div>
                <p v-if="clue.detail" class="clue-detail">{{ clue.detail }}</p>
                <div v-if="clue.inferenceBasis" class="clue-basis">
                  <span class="basis-label">推断依据：</span>{{ clue.inferenceBasis }}
                </div>
                <div v-if="clue.factRefs.length > 0" class="fact-refs-row">
                  <span class="fact-refs-label">事实引用：</span>
                  <button
                    v-for="refId in clue.factRefs"
                    :key="refId"
                    type="button"
                    class="fact-ref-chip zpy-num"
                    :data-testid="`fact-ref-${refId}`"
                    @click="openFactRef(refId)"
                  >
                    {{ factLabel(refId) }}
                  </button>
                </div>
                <div class="clue-actions">
                  <el-button size="small" link type="primary" @click="addToOutline(clue)">加入沟通提纲</el-button>
                  <el-button size="small" link @click="hideClue(clue.index)">忽略（本次收起）</el-button>
                </div>
              </div>
            </template>
            <div v-else class="clue-empty-wrap">
              <el-empty
                :description="allClues.length > 0
                  ? '本次线索均已收起'
                  : insightStatus === 'DONE'
                    ? '本次未保留通过事实引用守卫校验的分析线索（或模型未给出充分依据）'
                    : '尚未生成分析线索（AI 未生成或生成失败时不编造线索）'"
                :image-size="72"
                data-testid="clues-empty"
              >
                <el-button v-if="allClues.length > 0" size="small" @click="restoreClues">恢复显示已收起线索</el-button>
              </el-empty>
            </div>
          </div>

          <!-- ③ 待核实事项 -->
          <div class="ai-card ai-pending-card" data-testid="ai-pending-card">
            <div class="ai-card-head">
              <div class="ai-card-title-row">
                <span class="ai-index-badge badge-ochre">③</span>
                <h4 class="ai-card-title">待核实事项</h4>
                <span class="zpy-eyebrow">共 {{ pendingItems.length }} 项</span>
              </div>
              <p class="ai-card-disclaimer">
                处理状态与材料检查同步。已说明的事项可回看核实记录。
              </p>
            </div>

            <div v-if="pendingItems.length > 0" class="pending-list">
              <div v-for="item in pendingItems" :key="item.key" class="pending-item" :data-testid="`pending-item-${item.key}`">
                <div class="pending-item-head">
                  <b class="pending-label">{{ item.label }}</b>
                  <el-tag size="small" :type="item.statusTag" effect="plain">{{ item.statusLabel }}</el-tag>
                </div>
                <div class="pending-question-box">
                  <div class="question-caption">建议向部门负责人核实：</div>
                  <p class="pending-question">{{ item.questionToVerify }}</p>
                </div>
              </div>
            </div>
            <el-empty v-else description="当前暂无待核实事项（或尚未拉取到基线异常清单）" :image-size="72" data-testid="pending-empty" />
          </div>
        </div>
      </section>

      <!-- 事实引用定位弹窗 -->
      <el-dialog append-to-body v-model="factRefDialogVisible" title="核对统计依据" width="min(480px, 94vw)" data-testid="fact-ref-dialog">
        <div class="fact-ref-dialog-body">
          <div v-if="factRefDetail" class="soft-panel fact-ref-matched">
            <div>{{ factRefDetail.label }}</div>
            <b class="zpy-num">{{ factRefDetail.value }}</b>
          </div>
          <p v-else class="fact-ref-tip">
            请到对应统计区块核对原始数据。
          </p>
          <div class="fact-ref-target-tip zpy-eyebrow">
            对应统计区块：{{ resolveTargetId(activeFactRef).label }}
          </div>
        </div>
        <template #footer>
          <el-button @click="factRefDialogVisible = false">关闭</el-button>
          <el-button type="primary" data-testid="locate-fact-btn" @click="locateFactTarget">定位到对应统计区块</el-button>
        </template>
      </el-dialog>
    </template>
  </div>
</template>

<style scoped>
.section-card {
  margin-bottom: 16px;
}

.section-gap-top {
  margin-top: 12px;
}

.mode-bar-card {
  padding: 18px 22px;
}

.mode-bar-main {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
}

.mode-switch-block {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
}

.mode-label {
  font-size: 13px;
  font-weight: 500;
  color: var(--zpy-ink-2);
}

.export-block {
  display: flex;
  align-items: center;
  gap: 10px;
}

.dropdown-arrow {
  margin-left: 4px;
  font-size: 11px;
}

.scope-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-top: 14px;
  padding: 10px 14px;
  background: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: 8px;
}

.scope-desc {
  font-size: 12px;
  color: var(--zpy-ink-2);
  line-height: 1.5;
  flex: 1;
  min-width: 240px;
}

.scope-metrics {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
}

.scope-chip {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.scope-chip b {
  color: var(--zpy-ink);
}

.export-caption {
  margin-top: 8px;
}

.draft-banner {
  margin-top: 12px;
}

.draft-banner :deep(.el-alert) {
  border: 2px dashed var(--zpy-warning);
}

.draft-banner :deep(.el-alert__title) {
  font-size: 16px;
  font-weight: 700;
  letter-spacing: 0.04em;
}

.skeleton-card {
  padding: 24px;
}

.empty-holder {
  padding: 16px;
}

.viz-area {
  margin-bottom: 4px;
}

.viz-top-grid {
  display: grid;
  grid-template-columns: minmax(0, 1.12fr) minmax(0, 1fr);
  gap: 16px;
  margin-bottom: 16px;
}

.viz-card {
  padding: 20px 22px;
  margin-bottom: 16px;
}

.viz-top-grid .viz-card {
  margin-bottom: 0;
}

.viz-header {
  margin-bottom: 14px;
}

.card-sub-desc {
  margin: 5px 0 0;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.dist-sub-block {
  margin-bottom: 18px;
}

.dist-sub-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--zpy-ink);
  margin-bottom: 10px;
}

.dist-bar-row {
  margin-bottom: 11px;
}

.dist-bar-meta {
  display: flex;
  justify-content: space-between;
  align-items: baseline;
  margin-bottom: 5px;
}

.dist-label {
  font-size: 13px;
  color: var(--zpy-ink-2);
}

.dist-nums {
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.pct-num {
  color: var(--zpy-ink);
  font-weight: 600;
  margin-right: 4px;
}

.frac-text {
  color: var(--zpy-ink-3);
  font-size: 11px;
}

.bar-track {
  height: 8px;
  background: var(--zpy-surface-3);
  border-radius: 4px;
  overflow: hidden;
}

.bar-fill {
  height: 100%;
  background: var(--zpy-accent);
  border-radius: 4px;
  transition: width var(--zpy-dur) var(--zpy-ease);
}

.bar-fill.is-potential {
  background: rgba(41, 70, 196, 0.72);
}

.ref-threshold-note {
  padding: 10px 12px;
  background: var(--zpy-surface-2);
  border-radius: 8px;
  font-size: 12px;
  color: var(--zpy-ink-3);
  line-height: 1.5;
}

.pyramid-groups {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(340px, 1fr));
  gap: 16px 24px;
}

.pyramid-group {
  padding: 14px 16px;
  background: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: 10px;
}

.pyramid-family-title {
  display: flex;
  justify-content: space-between;
  align-items: center;
  font-size: 14px;
  font-weight: 600;
  color: var(--zpy-ink);
  margin-bottom: 12px;
}

.family-total {
  font-size: 12px;
  font-weight: 400;
  color: var(--zpy-ink-3);
}

.pyramid-row {
  display: grid;
  grid-template-columns: 110px minmax(0, 1fr) 128px;
  align-items: center;
  gap: 10px;
  margin-bottom: 9px;
}

.pyramid-level-label {
  display: flex;
  align-items: baseline;
  gap: 6px;
  min-width: 0;
}

.level-name {
  font-size: 13px;
  color: var(--zpy-ink);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.level-code {
  font-size: 11px;
  color: var(--zpy-ink-3);
}

.pyramid-bar-track {
  height: 10px;
  background: var(--zpy-surface);
  border-radius: 5px;
  overflow: hidden;
}

.pyramid-bar-fill {
  height: 100%;
  background: var(--zpy-accent);
  opacity: 0.85;
  border-radius: 5px;
}

.pyramid-value {
  font-size: 12px;
  color: var(--zpy-ink-2);
  text-align: right;
}

.pyramid-value b {
  color: var(--zpy-ink);
}

.succ-kpi-grid {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 16px;
}

.succ-kpi-item {
  padding: 12px 14px;
  background: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: 10px;
}

.succ-kpi-value {
  margin-top: 4px;
  font-size: 24px;
  font-weight: 700;
  color: var(--zpy-ink);
}

.text-danger {
  color: var(--zpy-danger) !important;
}

.text-warning {
  color: var(--zpy-warning) !important;
}

.cell-sub {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.nominee-expand {
  padding: 10px 16px 10px 48px;
  background: var(--zpy-surface-2);
}

.nominee-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--zpy-ink-2);
  margin-bottom: 8px;
}

/* AI 三栏 */
.ai-insight-section {
  padding: 22px 24px 24px;
  margin-top: 16px;
}

.ai-section-head {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-start;
  justify-content: space-between;
  gap: 14px;
  margin-bottom: 14px;
}

.ai-title-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}

.ai-section-title {
  margin: 0;
  font-size: 20px;
  color: var(--zpy-ink);
}

.ai-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
}

.ai-actions .el-button + .el-button {
  margin-left: 0;
}

.ai-status-alert {
  margin-bottom: 12px;
}

.ai-three-col {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 16px;
  min-height: 240px;
  align-items: start;
}

.ai-card {
  border: 1px solid var(--zpy-line-strong);
  border-radius: 12px;
  background: var(--zpy-surface);
  overflow: hidden;
}

.ai-fact-card {
  border-top: 4px solid var(--zpy-accent);
}

.ai-clue-card {
  border-top: 4px solid var(--zpy-warning);
}

.ai-pending-card {
  border-top: 4px solid var(--zpy-danger);
}

.ai-card-head {
  padding: 14px 16px 12px;
  background: var(--zpy-surface-2);
  border-bottom: 1px solid var(--zpy-line);
}

.ai-card-title-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.ai-index-badge {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 22px;
  height: 22px;
  border-radius: 6px;
  font-size: 12px;
  font-weight: 700;
}

.badge-blue {
  background: var(--zpy-accent-soft);
  color: var(--zpy-accent);
}

.badge-amber {
  background: var(--zpy-warning-soft);
  color: var(--zpy-warning);
}

.badge-ochre {
  background: var(--zpy-danger-soft);
  color: var(--zpy-danger);
}

.ai-card-title {
  margin: 0;
  font-size: 16px;
  font-weight: 600;
  color: var(--zpy-ink);
}

.summary-source-line {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-top: 10px;
}

.source-code {
  font-size: 11px;
  color: var(--zpy-ink-3);
}

.ai-card-disclaimer {
  margin: 8px 0 0;
  font-size: 12px;
  color: var(--zpy-ink-3);
  line-height: 1.5;
}

.fact-stats-box,
.data-facts-box,
.facts-summary-block,
.guard-info-box {
  margin: 12px 14px 0;
  padding: 12px;
  border: 1px solid var(--zpy-line);
  border-radius: 8px;
  background: var(--zpy-surface-2);
}

.box-caption {
  font-size: 11px;
  color: var(--zpy-ink-3);
  margin-bottom: 8px;
}

.fact-kv-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 10px 12px;
}

.fact-kv {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.fact-k {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.fact-v {
  font-size: 14px;
  color: var(--zpy-ink);
}

.fact-frac {
  font-size: 11px;
  font-weight: 400;
  color: var(--zpy-ink-2);
}

.fact-perf-list {
  margin-top: 10px;
  padding-top: 8px;
  border-top: 1px dashed var(--zpy-line-strong);
  display: flex;
  flex-direction: column;
  gap: 4px;
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.fact-perf-row {
  display: flex;
  justify-content: space-between;
}

.fact-succ-line {
  margin-top: 10px;
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.df-chip-list {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.df-chip {
  padding: 2px 8px;
  background: var(--zpy-surface);
  border: 1px solid var(--zpy-line);
  border-radius: 6px;
  font-size: 11px;
  color: var(--zpy-ink-2);
}

.df-chip b {
  color: var(--zpy-ink);
}

.facts-summary-text {
  margin: 0;
  font-size: 13px;
  line-height: 1.75;
  color: var(--zpy-ink);
  white-space: pre-wrap;
  word-break: break-word;
}

.facts-summary-empty {
  margin: 0;
  font-size: 12px;
  color: var(--zpy-ink-3);
  line-height: 1.6;
}

.guard-line {
  font-size: 12px;
  color: var(--zpy-ink-2);
  line-height: 1.7;
  word-break: break-word;
}

.ai-card-foot {
  display: flex;
  flex-wrap: wrap;
  justify-content: space-between;
  gap: 8px;
  padding: 12px 16px;
  margin-top: 12px;
}

.outline-collector {
  margin: 12px 14px 0;
  padding: 10px 12px;
  border: 1px dashed var(--zpy-warning);
  background: var(--zpy-warning-soft);
  border-radius: 8px;
  font-size: 12px;
}

.outline-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  color: var(--zpy-ink);
  font-weight: 500;
  margin-bottom: 4px;
}

.outline-item {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
  padding: 4px 0;
  border-top: 1px solid rgba(181, 118, 27, 0.16);
}

.outline-text {
  color: var(--zpy-ink-2);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.clue-item {
  margin: 12px 14px 0;
  padding: 12px 14px;
  border: 1px solid rgba(181, 118, 27, 0.24);
  background: #fffdf8;
  border-radius: 10px;
}

.clue-item-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.clue-title {
  font-size: 14px;
  color: var(--zpy-ink);
}

.clue-detail {
  margin: 8px 0 0;
  font-size: 13px;
  line-height: 1.65;
  color: var(--zpy-ink);
}

.clue-basis {
  margin-top: 8px;
  padding: 8px 10px;
  background: var(--zpy-surface-2);
  border-radius: 6px;
  font-size: 12px;
  color: var(--zpy-ink-2);
  line-height: 1.6;
}

.basis-label {
  font-weight: 500;
}

.fact-refs-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  margin-top: 10px;
}

.fact-refs-label {
  font-size: 11px;
  color: var(--zpy-ink-3);
}

.fact-ref-chip {
  appearance: none;
  padding: 2px 8px;
  font-size: 11px;
  color: var(--zpy-accent);
  background: var(--zpy-accent-soft);
  border: 1px solid transparent;
  border-radius: 6px;
  cursor: pointer;
}

.fact-ref-chip:hover {
  border-color: var(--zpy-accent-line);
}

.clue-actions {
  display: flex;
  justify-content: flex-end;
  gap: 10px;
  margin-top: 8px;
}

.clue-actions .el-button + .el-button {
  margin-left: 0;
}

.clue-empty-wrap {
  padding: 16px 0 24px;
}

.pending-list {
  padding-bottom: 14px;
}

.pending-item {
  margin: 12px 14px 0;
  padding: 12px 14px;
  border: 1px solid var(--zpy-line);
  border-radius: 10px;
  background: var(--zpy-surface);
}

.pending-item-head {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px;
}

.pending-label {
  font-size: 13px;
  color: var(--zpy-ink);
  line-height: 1.5;
}

.pending-id {
  margin-top: 3px;
  font-size: 11px;
  color: var(--zpy-ink-3);
}

.pending-question-box {
  margin-top: 8px;
  padding: 8px 10px;
  background: var(--zpy-surface-2);
  border-radius: 6px;
}

.question-caption {
  font-size: 11px;
  color: var(--zpy-ink-3);
}

.pending-question {
  margin: 4px 0 0;
  font-size: 12px;
  color: var(--zpy-ink-2);
  line-height: 1.65;
}

.fact-ref-dialog-body {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.fact-ref-id {
  font-size: 18px;
  font-weight: 600;
  color: var(--zpy-accent);
}

.fact-ref-matched {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.fact-ref-tip {
  margin: 0;
  font-size: 13px;
  color: var(--zpy-ink-2);
  line-height: 1.6;
}

@media (max-width: 1360px) {
  .ai-three-col {
    grid-template-columns: repeat(3, minmax(300px, 1fr));
    overflow-x: auto;
  }
}
</style>
