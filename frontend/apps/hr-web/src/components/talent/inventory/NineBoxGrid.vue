<script setup lang="ts">
import { computed, ref } from 'vue';
import type { NineBoxCell } from './inventoryMeta';
import { fmtPct, numOrZero, perfBandLabel, potentialBandLabel } from './inventoryMeta';

const props = withDefaults(
  defineProps<{
    cells?: NineBoxCell[];
    mode?: string;
    movedCount?: number | null;
    loading?: boolean;
  }>(),
  {
    cells: () => [],
    mode: 'RAW',
    movedCount: null,
    loading: false,
  },
);

const PERF_ROWS = [
  { band: 'HIGH', label: '高绩效', sub: 'S / A' },
  { band: 'MID', label: '中绩效', sub: 'B' },
  { band: 'LOW', label: '低绩效', sub: 'C / D' },
];

const POT_COLS = [
  { band: 'LOW', label: '低潜力', sub: 'LOW' },
  { band: 'MEDIUM', label: '中潜力', sub: 'MEDIUM' },
  { band: 'HIGH', label: '高潜力', sub: 'HIGH' },
];

function findCell(perfBand: string, potentialBand: string): NineBoxCell | undefined {
  return props.cells.find((cell) => {
    const pMatch = cell.perfBand === perfBand || (perfBand === 'MID' && cell.perfBand === 'MEDIUM');
    const qMatch = cell.potentialBand === potentialBand || (potentialBand === 'MEDIUM' && cell.potentialBand === 'MID');
    return pMatch && qMatch;
  });
}

function displayCell(perfBand: string, potentialBand: string): NineBoxCell {
  const found = findCell(perfBand, potentialBand);
  if (found) return found;
  return {
    perfBand,
    potentialBand,
    perfLabel: perfBandLabel(perfBand),
    potentialLabel: potentialBandLabel(potentialBand),
    count: 0,
    pct: null,
    numerator: 0,
    denominator: 0,
    employeeNos: [],
  };
}

const maxCount = computed(() => props.cells.reduce((max, cell) => Math.max(max, numOrZero(cell.count)), 0));

function heatClass(cell: NineBoxCell): string {
  if (!cell.count || cell.count <= 0 || maxCount.value <= 0) return 'heat-0';
  const ratio = cell.count / maxCount.value;
  if (ratio < 0.25) return 'heat-1';
  if (ratio < 0.6) return 'heat-2';
  return 'heat-3';
}

const drawerVisible = ref(false);
const activeCell = ref<NineBoxCell | null>(null);
const drawerKeyword = ref('');

const filteredEmployeeNos = computed(() => {
  const list = activeCell.value?.employeeNos ?? [];
  const kw = drawerKeyword.value.trim().toLowerCase();
  if (!kw) return list;
  return list.filter((no) => no.toLowerCase().includes(kw));
});

const employeeRows = computed(() => filteredEmployeeNos.value.map((employeeNo) => ({ employeeNo })));

function openCell(perfBand: string, potentialBand: string): void {
  activeCell.value = displayCell(perfBand, potentialBand);
  drawerKeyword.value = '';
  drawerVisible.value = true;
}
</script>

<template>
  <div class="nine-box-wrapper" :class="{ 'is-draft': mode === 'CALIBRATION_DRAFT' }" v-loading="loading">
    <div class="nine-box-toolbar">
      <div class="nine-box-legend">
        <span class="legend-dot legend-low"></span><span>人数较少</span>
        <span class="legend-dot legend-high"></span><span>人数集中</span>
        <span class="legend-tip">点击格位查看格内员工工号</span>
      </div>
      <div v-if="mode === 'CALIBRATION_DRAFT'" class="draft-meta-tags">
        <el-tag type="warning" effect="dark" size="small" class="draft-watermark-tag">校准草案 · 未生效</el-tag>
        <el-tag
          v-if="movedCount !== null && movedCount !== undefined"
          type="warning"
          effect="plain"
          size="small"
          class="moved-count-badge"
          data-testid="moved-count"
        >
          较原始材料移动 <span class="zpy-num">{{ movedCount }}</span> 人
        </el-tag>
      </div>
    </div>

    <div class="nine-box-grid" data-testid="nine-box-grid">
      <div class="axis-corner">
        <span>绩效</span>
        <span class="axis-corner-sep">╲</span>
        <span>潜力</span>
      </div>
      <div v-for="col in POT_COLS" :key="col.band" class="axis-col-header">
        <div class="axis-title">{{ col.label }}</div>
        <div class="axis-sub zpy-num">{{ col.sub }}</div>
      </div>

      <template v-for="row in PERF_ROWS" :key="row.band">
        <div class="axis-row-header">
          <div class="axis-title">{{ row.label }}</div>
          <div class="axis-sub zpy-num">{{ row.sub }}</div>
        </div>
        <button
          v-for="col in POT_COLS"
          :key="`${row.band}-${col.band}`"
          type="button"
          class="nine-cell"
          :class="[heatClass(displayCell(row.band, col.band)), { 'is-clickable': true }]"
          :data-testid="`nine-cell-${row.band}-${col.band}`"
          :data-perf-band="row.band"
          :data-potential-band="col.band"
          @click="openCell(row.band, col.band)"
        >
          <span class="cell-band-label">
            {{ displayCell(row.band, col.band).perfLabel || perfBandLabel(row.band) }} ×
            {{ displayCell(row.band, col.band).potentialLabel || potentialBandLabel(col.band) }}
          </span>
          <span class="cell-count-line">
            <b class="cell-count zpy-num">{{ displayCell(row.band, col.band).count }}</b>
            <span class="cell-unit">人</span>
          </span>
          <span class="cell-ratio-line zpy-num cell-pct">{{ fmtPct(displayCell(row.band, col.band).pct) }}</span>
          <span class="cell-frac-line zpy-num cell-numerator-denominator">
            {{ displayCell(row.band, col.band).numerator ?? displayCell(row.band, col.band).count }}/{{
              displayCell(row.band, col.band).denominator ?? 0
            }}
          </span>
        </button>
      </template>
    </div>

    <div class="nine-axis-footnote zpy-eyebrow">纵轴：绩效等级（高 S/A、中 B、低 C/D） · 横轴：潜力等级（低 → 高） · 分母为 0 时占比显示 N/A</div>

    <el-drawer
      v-model="drawerVisible"
      :title="activeCell ? `${activeCell.perfLabel || perfBandLabel(activeCell.perfBand)} × ${activeCell.potentialLabel || potentialBandLabel(activeCell.potentialBand)} · 格内员工` : '格内员工'"
      size="520px"
      class="nine-cell-drawer"
      data-testid="nine-cell-drawer"
    >
      <template v-if="activeCell">
        <div class="drawer-stat-grid">
          <div class="drawer-stat">
            <div class="zpy-eyebrow">人数</div>
            <div class="drawer-stat-value zpy-num">{{ activeCell.count }} 人</div>
          </div>
          <div class="drawer-stat">
            <div class="zpy-eyebrow">占比</div>
            <div class="drawer-stat-value zpy-num">{{ fmtPct(activeCell.pct) }}</div>
          </div>
          <div class="drawer-stat">
            <div class="zpy-eyebrow">分子 / 分母</div>
            <div class="drawer-stat-value zpy-num">
              {{ activeCell.numerator ?? activeCell.count }} / {{ activeCell.denominator ?? 0 }}
            </div>
          </div>
        </div>

        <div v-if="mode === 'CALIBRATION_DRAFT'" class="drawer-draft-note">
          <el-alert type="warning" :closable="false" show-icon title="校准草案 · 未生效，以下名单仅反映当前校准草稿预演结果" />
        </div>

        <el-input
          v-if="(activeCell.employeeNos?.length ?? 0) > 8"
          v-model="drawerKeyword"
          placeholder="按工号筛选当前格员工"
          clearable
          class="drawer-search"
          data-testid="nine-drawer-search"
        />

        <el-table
          v-if="employeeRows.length > 0"
          :data="employeeRows"
          size="small"
          max-height="60vh"
          row-key="employeeNo"
          data-testid="nine-cell-employee-table"
        >
          <el-table-column type="index" label="序号" width="64" />
          <el-table-column prop="employeeNo" label="员工工号" min-width="140">
            <template #default="{ row }">
              <span class="zpy-num employee-no-text">{{ row.employeeNo }}</span>
            </template>
          </el-table-column>
        </el-table>
        <el-empty v-else description="该格当前无员工工号明细" :image-size="72" />
      </template>
    </el-drawer>
  </div>
</template>

<style scoped>
.nine-box-wrapper {
  position: relative;
}

.nine-box-toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 12px;
  min-height: 24px;
}

.nine-box-legend {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.legend-dot {
  display: inline-block;
  width: 10px;
  height: 10px;
  border-radius: 3px;
  margin-left: 6px;
}

.legend-dot:first-child {
  margin-left: 0;
}

.legend-low {
  background: rgba(41, 70, 196, 0.08);
  border: 1px solid rgba(41, 70, 196, 0.2);
}

.legend-high {
  background: rgba(41, 70, 196, 0.28);
  border: 1px solid rgba(41, 70, 196, 0.35);
}

.legend-tip {
  margin-left: 8px;
}

.draft-meta-tags {
  display: flex;
  align-items: center;
  gap: 6px;
}

.nine-box-grid {
  display: grid;
  grid-template-columns: 76px repeat(3, minmax(0, 1fr));
  gap: 8px;
}

.axis-corner {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  font-size: 11px;
  line-height: 1.2;
  color: var(--zpy-ink-3);
  background: var(--zpy-surface-2);
  border-radius: 8px;
}

.axis-corner-sep {
  color: var(--zpy-line-strong);
}

.axis-col-header,
.axis-row-header {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  padding: 8px 4px;
  background: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: 8px;
}

.axis-row-header {
  padding: 6px;
}

.axis-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--zpy-ink);
}

.axis-sub {
  font-size: 11px;
  color: var(--zpy-ink-3);
  margin-top: 2px;
}

.nine-cell {
  appearance: none;
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  justify-content: space-between;
  gap: 4px;
  min-height: 116px;
  padding: 12px 14px;
  border: 1px solid var(--zpy-line-strong);
  border-radius: 10px;
  background: var(--zpy-surface);
  color: var(--zpy-ink);
  text-align: left;
  cursor: pointer;
  transition: transform var(--zpy-dur-fast) var(--zpy-ease), box-shadow var(--zpy-dur-fast) var(--zpy-ease),
    border-color var(--zpy-dur-fast) var(--zpy-ease);
}

.nine-cell:hover {
  transform: translateY(-1px);
  border-color: var(--zpy-accent-line);
  box-shadow: var(--zpy-shadow-sm);
}

.nine-cell.heat-1 {
  background: rgba(41, 70, 196, 0.05);
}

.nine-cell.heat-2 {
  background: rgba(41, 70, 196, 0.1);
}

.nine-cell.heat-3 {
  background: rgba(41, 70, 196, 0.16);
  border-color: rgba(41, 70, 196, 0.26);
}

.cell-band-label {
  font-size: 12px;
  color: var(--zpy-ink-2);
  line-height: 1.3;
}

.cell-count-line {
  display: flex;
  align-items: baseline;
  gap: 4px;
}

.cell-count {
  font-size: 28px;
  font-weight: 700;
  line-height: 1.1;
  color: var(--zpy-ink);
}

.cell-unit {
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.cell-ratio-line {
  font-size: 13px;
  font-weight: 600;
  color: var(--zpy-accent);
}

.cell-frac-line {
  font-size: 11px;
  color: var(--zpy-ink-3);
}

.nine-axis-footnote {
  margin-top: 10px;
}

.is-draft .nine-box-grid {
  position: relative;
}

.is-draft .nine-box-grid::after {
  content: '校准草案 · 未生效';
  position: absolute;
  inset: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 38px;
  font-weight: 700;
  letter-spacing: 0.12em;
  color: rgba(180, 60, 54, 0.1);
  pointer-events: none;
  transform: rotate(-12deg);
}

.drawer-stat-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 16px;
}

.drawer-stat {
  padding: 12px;
  background: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: 10px;
}

.drawer-stat-value {
  margin-top: 4px;
  font-size: 18px;
  font-weight: 600;
  color: var(--zpy-ink);
}

.drawer-draft-note {
  margin-bottom: 14px;
}

.drawer-search {
  margin-bottom: 12px;
}

.employee-no-text {
  color: var(--zpy-ink);
  font-weight: 500;
}
</style>
