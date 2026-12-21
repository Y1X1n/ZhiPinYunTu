<script setup lang="ts">
/**
 * 通用占位页：展示「建设中」+ 页面名 + 对应 PRD 需求编号，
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
  <div class="admin-page placeholder-page">
    <section class="zpy-card placeholder-card">
      <span class="zpy-mark placeholder-mark" aria-hidden="true" />
      <span class="zpy-eyebrow">建设中</span>
      <h1 class="placeholder-title zpy-display">{{ title }}</h1>
      <p class="placeholder-req">对应需求：{{ requirement }}</p>
      <p class="placeholder-tip">该页面尚未开放，业务功能将按需求逐步接入真实接口。</p>
    </section>
  </div>
</template>

<style scoped>
.placeholder-page {
  align-items: center;
  padding-top: 24px;
}

.placeholder-card {
  display: flex;
  flex-direction: column;
  align-items: center;
  width: 100%;
  max-width: 640px;
  padding: 40px 32px;
  text-align: center;
}

.placeholder-mark {
  margin-bottom: 12px;
  font-size: 44px;
  line-height: 1;
  color: var(--zpy-accent);
  opacity: 0.35;
}

.placeholder-title {
  margin: 8px 0 0;
  font-size: 22px;
  line-height: 1.3;
  color: var(--zpy-ink);
}

.placeholder-req {
  margin: 12px 0 0;
  font-size: 13px;
  color: var(--zpy-ink-2);
}

.placeholder-tip {
  margin: 8px 0 0;
  font-size: 13px;
  color: var(--zpy-ink-3);
}
</style>
