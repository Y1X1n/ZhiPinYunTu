<script setup lang="ts">
/**
 * 通用占位页：仅展示「页面建设中」+ 页面名，不放任何假数据或假业务界面。
 * requirement 入参保留以兼容路由 props，不在界面展示内部需求编号。
 */
defineProps<{
  /** 页面名称 */
  title: string;
  /** 对应 PRD 需求编号（保留兼容，不在界面展示） */
  requirement: string;
}>();
</script>

<template>
  <div class="placeholder-page">
    <div class="page-head">
      <div class="page-head-main">
        <h2 class="page-head-title zpy-display">{{ title }}</h2>
        <p class="page-head-desc">该功能正在规划中，后续版本开放</p>
      </div>
    </div>

    <div class="zpy-card placeholder-card">
      <span class="zpy-mark placeholder-mark" aria-hidden="true"></span>
      <p class="placeholder-title">页面建设中</p>
      <p class="placeholder-tip">「{{ title }}」暂未开放使用，后续版本将提供完整功能。</p>
    </div>
  </div>
</template>

<style scoped>
.placeholder-card {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  padding: 56px 24px;
  text-align: center;
}

.placeholder-mark {
  margin-bottom: 8px;
  font-size: 44px;
  color: var(--zpy-accent);
  opacity: 0.35;
}

.placeholder-title {
  margin: 0;
  font-size: 15px;
  font-weight: 500;
  color: var(--zpy-ink);
}

.placeholder-tip {
  max-width: 420px;
  margin: 0;
  font-size: 13px;
  line-height: 1.7;
  color: var(--zpy-ink-3);
}
</style>
