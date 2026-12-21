<script setup lang="ts">
/**
 * 统计指标卡片（数据总览 / 数据分析复用）：
 * 小标签（muted 13px）+ 大数字（.zpy-num 28–32px / 500）+ 一行说明（muted 12px）。
 * 不加迷你图 / 图标装饰 / 左色条；父级可通过 --stat-value-size 调整数字字号。
 * 不内置任何假数据。
 */
withDefaults(
  defineProps<{
    label: string;
    value: string | number;
    hint?: string;
    tone?: 'default' | 'primary' | 'success' | 'warning' | 'danger';
  }>(),
  {
    hint: '',
    tone: 'default',
  },
);
</script>

<template>
  <div class="stat-card" :class="`stat-card--${tone}`">
    <div class="stat-label">{{ label }}</div>
    <div class="stat-value zpy-num">{{ value }}</div>
    <div v-if="hint" class="stat-hint" :title="hint">{{ hint }}</div>
  </div>
</template>

<style scoped>
.stat-card {
  display: flex;
  flex-direction: column;
  gap: 8px;
  min-width: 0;
  padding: 20px;
  background-color: var(--zpy-surface);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius-lg);
  box-shadow: var(--zpy-shadow-xs);
}

.stat-label {
  overflow: hidden;
  font-size: 13px;
  line-height: 1.4;
  color: var(--zpy-ink-3);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.stat-value {
  font-size: var(--stat-value-size, 30px);
  font-weight: 500;
  line-height: 1.15;
  color: var(--zpy-ink);
  overflow-wrap: anywhere;
}

.stat-card--primary .stat-value {
  color: var(--zpy-accent);
}

.stat-card--danger .stat-value {
  color: var(--zpy-danger);
}

.stat-hint {
  overflow: hidden;
  font-size: 12px;
  line-height: 1.5;
  color: var(--zpy-ink-3);
  text-overflow: ellipsis;
  white-space: nowrap;
}
</style>
