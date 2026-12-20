<script setup lang="ts">
/**
 * 通用占位页（M0 骨架）：仅展示「页面建设中」+ 页面名 + 对应 PRD 需求编号，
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
    <van-tag plain type="primary">页面建设中</van-tag>
    <h2 class="placeholder-title">{{ title }}</h2>
    <p class="placeholder-req">对应 PRD 需求：{{ requirement }}</p>
    <p class="placeholder-tip">当前为 M0 前端骨架占位页，业务功能将在后续里程碑按需求实现并接入真实接口。</p>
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
  color: #323233;
}

.placeholder-req {
  margin: 0;
  font-size: 13px;
  line-height: 1.6;
  color: #646566;
}

.placeholder-tip {
  margin: 12px 0 0;
  font-size: 12px;
  line-height: 1.6;
  color: #969799;
}
</style>
