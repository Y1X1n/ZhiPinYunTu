<script setup lang="ts">
/**
 * 自绘空态 / 提示态（全站统一，替代 el-empty 默认插画）：
 * 云图坐标环墨蓝淡印（.zpy-mark，opacity ~0.35）+ 一句具体说明 + 可选操作按钮（默认插槽）。
 */
withDefaults(
  defineProps<{
    /** 主标题（可选，用于错误态等需要两层文案的场景） */
    title?: string;
    /** 说明文案 */
    description?: string;
    /** 坐标环尺寸（px） */
    size?: number;
    /** 紧凑模式（表格内 / 面板内） */
    compact?: boolean;
  }>(),
  {
    title: '',
    description: '',
    size: 40,
    compact: false,
  },
);
</script>

<template>
  <div class="zpy-empty" :class="{ 'is-compact': compact }">
    <span class="zpy-mark zpy-empty-mark" :style="{ fontSize: `${size}px` }" aria-hidden="true"></span>
    <p v-if="title" class="zpy-empty-title">{{ title }}</p>
    <p v-if="description" class="zpy-empty-desc">{{ description }}</p>
    <div v-if="$slots.default" class="zpy-empty-actions">
      <slot />
    </div>
  </div>
</template>

<style scoped>
.zpy-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  padding: 40px 24px;
  text-align: center;
}

.zpy-empty.is-compact {
  padding: 24px 16px;
}

.zpy-empty-mark {
  margin-bottom: 4px;
  color: var(--zpy-accent);
  opacity: 0.35;
}

.zpy-empty-title {
  margin: 0;
  font-size: 14px;
  font-weight: 500;
  line-height: 1.5;
  color: var(--zpy-ink);
}

.zpy-empty-desc {
  max-width: 460px;
  margin: 0;
  font-size: 13px;
  line-height: 1.7;
  color: var(--zpy-ink-3);
  white-space: pre-wrap;
}

.zpy-empty-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: center;
  gap: 8px;
  margin-top: 8px;
}

.zpy-empty-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}
</style>
