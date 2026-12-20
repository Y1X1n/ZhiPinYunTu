<script setup lang="ts">
/**
 * 统计指标卡片（数据总览 / 数据分析复用）：
 * 展示指标名称、数值与可选补充说明；不内置任何假数据。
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
    <div class="stat-value">{{ value }}</div>
    <div v-if="hint" class="stat-hint" :title="hint">{{ hint }}</div>
  </div>
</template>

<style scoped>
.stat-card {
  position: relative;
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
  padding: 16px 18px;
  overflow: hidden;
  background-color: #ffffff;
  border: 1px solid #e4e7ed;
  border-radius: 6px;
}

.stat-card::before {
  position: absolute;
  top: 0;
  bottom: 0;
  left: 0;
  width: 3px;
  content: '';
  background-color: #dcdfe6;
}

.stat-card--primary::before {
  background-color: #409eff;
}

.stat-card--success::before {
  background-color: #67c23a;
}

.stat-card--warning::before {
  background-color: #e6a23c;
}

.stat-card--danger::before {
  background-color: #f56c6c;
}

.stat-label {
  overflow: hidden;
  font-size: 13px;
  color: #909399;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.stat-value {
  font-size: 26px;
  font-weight: 600;
  line-height: 1.2;
  color: #1f2d3d;
  word-break: break-all;
}

.stat-hint {
  overflow: hidden;
  font-size: 12px;
  color: #909399;
  text-overflow: ellipsis;
  white-space: nowrap;
}
</style>
