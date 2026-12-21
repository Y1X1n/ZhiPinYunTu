<script setup lang="ts">
/**
 * 自绘空态（DESIGN_SYSTEM 通用规则）：
 * 云图坐标环淡印 + 一句具体说明 + 可选补充说明与主按钮；替换 Vant 默认空态插画。
 */
defineProps<{
  /** 主说明文案 */
  description: string;
  /** 补充说明（可选） */
  tip?: string;
  /** 主按钮文案（可选） */
  actionText?: string;
}>();

const emit = defineEmits<{
  (e: 'action'): void;
}>();
</script>

<template>
  <div class="zpy-empty">
    <span class="zpy-mark zpy-empty-mark" aria-hidden="true"></span>
    <p class="zpy-empty-desc">{{ description }}</p>
    <p v-if="tip" class="zpy-empty-tip">{{ tip }}</p>
    <button v-if="actionText" type="button" class="zpy-empty-action" @click="emit('action')">
      {{ actionText }}
    </button>
  </div>
</template>

<style scoped>
.zpy-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 48px 24px;
  text-align: center;
}

.zpy-empty-mark {
  font-size: 40px;
  color: var(--zpy-accent);
  opacity: 0.35;
}

.zpy-empty-desc {
  margin: 16px 0 0;
  font-size: 14px;
  font-weight: 500;
  line-height: 1.6;
  color: var(--zpy-ink-2);
}

.zpy-empty-tip {
  margin: 4px 0 0;
  font-size: 12px;
  line-height: 1.6;
  color: var(--zpy-ink-3);
}

.zpy-empty-action {
  height: 36px;
  margin-top: 20px;
  padding: 0 20px;
  font-family: inherit;
  font-size: 13px;
  font-weight: 500;
  color: var(--zpy-surface);
  cursor: pointer;
  background-color: var(--zpy-accent);
  border: 1px solid var(--zpy-accent);
  border-radius: var(--van-radius-md);
  transition:
    background-color var(--zpy-dur-fast) var(--zpy-ease),
    border-color var(--zpy-dur-fast) var(--zpy-ease);
}

.zpy-empty-action:active {
  background-color: var(--zpy-accent-strong);
  border-color: var(--zpy-accent-strong);
}
</style>
