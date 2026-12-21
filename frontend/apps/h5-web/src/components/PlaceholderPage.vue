<script setup lang="ts">
/**
 * 通用占位页：仅展示「页面建设中」+ 页面名 + 对应 PRD 需求编号，
 * 不放任何假数据或假业务界面（DEV_STANDARDS §7）。
 */
defineProps<{
  /** 页面名称 */
  title: string;
  /** 对应 PRD 需求编号（多个用 / 分隔） */
  requirement: string;
}>();
</script>

<template>
  <section class="placeholder-page">
    <span class="soft-tag soft-tag--primary">页面建设中</span>
    <h2 class="placeholder-title zpy-display">{{ title }}</h2>
    <p class="placeholder-req">对应 PRD 需求：{{ requirement }}</p>
    <p class="placeholder-tip">当前页面正在建设中，业务功能将按需求逐步实现并接入真实接口。</p>
  </section>
</template>

<style scoped>
.placeholder-page {
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 64px 24px 24px;
  text-align: center;
}

.placeholder-title {
  margin: 16px 0 8px;
  font-size: 20px;
  font-weight: 600;
  color: var(--zpy-ink);
}

.placeholder-req {
  margin: 0;
  font-size: 13px;
  line-height: 1.6;
  color: var(--zpy-ink-2);
}

.placeholder-tip {
  margin: 12px 0 0;
  font-size: 12px;
  line-height: 1.6;
  color: var(--zpy-ink-3);
}
</style>
