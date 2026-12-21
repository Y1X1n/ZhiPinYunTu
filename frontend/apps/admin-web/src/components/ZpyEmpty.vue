<script setup lang="ts">
/**
 * 自绘空状态：云图坐标环淡印（.zpy-mark）+ 一句具体说明 + 可选操作按钮。
 * 替代默认 el-empty 插画；列表为空、加载失败降级、抽屉 / 面板空区块复用。
 */
withDefaults(
  defineProps<{
    /** 主文案（一句话说明） */
    description?: string;
    /** 可选标题（用于加载失败等需要强调的场景） */
    title?: string;
    /** 紧凑模式：用于表格空态 / 抽屉内小区块 */
    compact?: boolean;
  }>(),
  {
    description: '',
    title: '',
    compact: false,
  },
);
</script>

<template>
  <div class="zpy-empty" :class="{ 'zpy-empty--compact': compact }" role="status">
    <span class="zpy-mark zpy-empty-mark" aria-hidden="true" />
    <p v-if="title" class="zpy-empty-title">{{ title }}</p>
    <p v-if="description" class="zpy-empty-desc">{{ description }}</p>
    <div v-if="$slots.default" class="zpy-empty-action">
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
  padding: 36px 16px;
  text-align: center;
}

.zpy-empty--compact {
  gap: 6px;
  padding: 20px 12px;
}

.zpy-empty-mark {
  font-size: 44px;
  line-height: 1;
  color: var(--zpy-accent);
  opacity: 0.35;
}

.zpy-empty--compact .zpy-empty-mark {
  font-size: 34px;
}

.zpy-empty-title {
  margin: 4px 0 0;
  font-size: 14px;
  font-weight: 500;
  line-height: 1.5;
  color: var(--zpy-ink-2);
}

.zpy-empty-desc {
  max-width: 420px;
  margin: 0;
  font-size: 13px;
  line-height: 1.6;
  color: var(--zpy-ink-3);
  word-break: break-word;
}

.zpy-empty--compact .zpy-empty-desc {
  font-size: 12px;
}

.zpy-empty-action {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 8px;
  margin-top: 8px;
}
</style>
