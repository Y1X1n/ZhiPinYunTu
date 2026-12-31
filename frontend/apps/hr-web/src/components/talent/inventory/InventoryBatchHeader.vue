<script setup lang="ts">
import { computed } from 'vue';
import { useRouter } from 'vue-router';
import type { InventoryBatch } from '../../../api/inventory';
import { batchStatusLabel, batchStatusTag } from './inventoryMeta';

const props = withDefaults(
  defineProps<{
    batch: InventoryBatch | null;
    batchId: number;
    active: 'list' | 'import' | 'analysis' | 'calibration';
    refreshing?: boolean;
  }>(),
  {
    batch: null,
    refreshing: false,
  },
);

defineEmits<{
  refresh: [];
}>();

const router = useRouter();

interface NavTabItem {
  key: 'list' | 'import' | 'analysis' | 'calibration';
  label: string;
  testId: string;
  path: string;
}

const tabs = computed<NavTabItem[]>(() => [
  { key: 'list', label: '批次列表', testId: 'nav-inventory-list', path: '/talent/inventory' },
  { key: 'import', label: '材料与规则检查', testId: 'nav-inventory-import', path: `/talent/inventory/${props.batchId}/import` },
  { key: 'analysis', label: '分布与梯队分析', testId: 'nav-inventory-analysis', path: `/talent/inventory/${props.batchId}/analysis` },
  { key: 'calibration', label: '校准与审批', testId: 'nav-inventory-calibration', path: `/talent/inventory/${props.batchId}/calibration` },
]);

function go(tab: { key: string; path: string }): void {
  if (tab.key === props.active) return;
  void router.push(tab.path);
}

const scopeLabel = computed(() => {
  const b = props.batch;
  if (!b) return '';
  if (b.scopeOrgId === null || b.scopeOrgId === undefined) return '全公司';
  return b.scopeOrgName ? String(b.scopeOrgName) : `部门 #${b.scopeOrgId}`;
});
</script>

<template>
  <section class="inventory-batch-header zpy-card" :data-batch-id="batchId">
    <div class="batch-header-top">
      <div class="batch-title-block">
        <div class="zpy-eyebrow batch-eyebrow">国金人才盘点 · 批次工作台</div>
        <div class="batch-title-line">
          <h2 class="batch-title zpy-display">{{ batch ? batch.title : `盘点批次 #${batchId}` }}</h2>
          <el-tag
            v-if="batch"
            :type="batchStatusTag(batch.status)"
            effect="light"
            class="batch-status-tag"
            :data-testid="`batch-status-${batch.status}`"
          >
            {{ batchStatusLabel(batch.status) }}
          </el-tag>
        </div>
        <div class="batch-meta-line">
          <span v-if="batch" class="meta-item">批次号 <span class="zpy-num mono-text">{{ batch.batchNo || '-' }}</span></span>
          <el-tag v-if="batch" size="small" :type="batch.scopeOrgId == null ? 'primary' : 'info'" effect="plain" class="scope-tag">
            {{ scopeLabel }}
          </el-tag>
          <span v-if="batch" class="meta-item">周期 <span class="mono-text">{{ batch.periodLabel || '-' }}</span></span>
          <span v-if="batch?.currentRevision" class="revision-pill">材料第 {{ batch.currentRevision }} 版</span>
          <template v-if="batch">
            <span class="count-chip" :class="{ 'is-danger': (batch.blockerCount ?? 0) > 0 }">
              阻断 <b class="zpy-num">{{ batch.blockerCount ?? 0 }}</b>
            </span>
            <span class="count-chip" :class="{ 'is-warning': (batch.warningCount ?? 0) > 0 }">
              提示 <b class="zpy-num">{{ batch.warningCount ?? 0 }}</b>
            </span>
            <span class="count-chip" :class="{ 'is-warning': (batch.openWarningCount ?? 0) > 0 }">
              未说明 <b class="zpy-num">{{ batch.openWarningCount ?? 0 }}</b>
            </span>
          </template>
        </div>
      </div>
      <div class="batch-header-actions">
        <el-button size="small" :loading="refreshing" data-testid="refresh-batch-btn" class="refresh-batch-btn" @click="$emit('refresh')">
          刷新批次
        </el-button>
      </div>
    </div>

    <nav class="batch-nav-tabs" aria-label="盘点批次页面导航">
      <button
        v-for="tab in tabs"
        :key="tab.key"
        type="button"
        class="batch-nav-tab"
        :class="{ 'is-active': active === tab.key, [`nav-tab-${tab.key}`]: true }"
        :data-testid="tab.testId"
        :aria-current="active === tab.key ? 'page' : undefined"
        @click="go(tab)"
      >
        {{ tab.label }}
      </button>
    </nav>
  </section>
</template>

<style scoped>
.inventory-batch-header {
  padding: 18px 22px 0;
  margin-bottom: 16px;
}

.batch-header-top {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
}

.batch-title-block {
  min-width: 0;
}

.batch-eyebrow {
  margin-bottom: 4px;
}

.batch-title-line {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}

.batch-title {
  margin: 0;
  font-size: 21px;
  line-height: 1.35;
  color: var(--zpy-ink);
}

.batch-meta-line {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  margin-top: 10px;
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.meta-item {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.mono-text {
  color: var(--zpy-ink);
}

.revision-pill {
  padding: 1px 8px;
  font-size: 12px;
  font-weight: 600;
  color: var(--zpy-accent);
  background: var(--zpy-accent-soft);
  border-radius: 6px;
}

.version-muted {
  color: var(--zpy-ink-3);
}

.count-chip {
  padding: 1px 8px;
  background: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: 6px;
  color: var(--zpy-ink-2);
}

.count-chip b {
  color: var(--zpy-ink);
  font-weight: 600;
}

.count-chip.is-danger {
  color: var(--zpy-danger);
  background: var(--zpy-danger-soft);
  border-color: transparent;
}

.count-chip.is-danger b {
  color: var(--zpy-danger);
}

.count-chip.is-warning {
  color: var(--zpy-warning);
  background: var(--zpy-warning-soft);
  border-color: transparent;
}

.count-chip.is-warning b {
  color: var(--zpy-warning);
}

.batch-nav-tabs {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 16px;
  border-top: 1px solid var(--zpy-line);
  padding-top: 4px;
}

.batch-nav-tab {
  appearance: none;
  border: none;
  border-bottom: 2px solid transparent;
  background: transparent;
  padding: 11px 16px 10px;
  font-size: 14px;
  font-weight: 500;
  color: var(--zpy-ink-2);
  cursor: pointer;
  transition: color var(--zpy-dur-fast) var(--zpy-ease), border-color var(--zpy-dur-fast) var(--zpy-ease);
  margin-bottom: -1px;
}

.batch-nav-tab:hover {
  color: var(--zpy-accent);
}

.batch-nav-tab.is-active {
  color: var(--zpy-accent);
  border-bottom-color: var(--zpy-accent);
}
@media (max-width: 680px) {
  .inventory-batch-header { padding: 12px 12px 0; margin-bottom: 10px; }
  .batch-header-top { gap: 6px; }
  .batch-eyebrow { display: none; }
  .batch-title { font-size: 17px; overflow-wrap: anywhere; }
  .batch-meta-line { gap: 6px; }
  .batch-nav-tabs { display: grid; grid-template-columns: 1fr 1fr; gap: 0; margin-top: 10px; }
  .batch-nav-tab { padding: 8px 0; }
}
</style>
