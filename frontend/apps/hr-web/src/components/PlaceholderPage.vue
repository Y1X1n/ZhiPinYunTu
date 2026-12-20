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
    <el-card shadow="never" class="placeholder-card">
      <el-tag type="info" effect="plain">页面建设中</el-tag>
      <h2 class="placeholder-title">{{ title }}</h2>
      <p class="placeholder-req">对应 PRD 需求：{{ requirement }}</p>
      <p class="placeholder-tip">当前为 M0 前端骨架占位页，业务功能将在后续里程碑按需求实现并接入真实接口。</p>
    </el-card>
  </section>
</template>

<style scoped>
.placeholder-page {
  display: flex;
  justify-content: center;
  padding-top: 24px;
}

.placeholder-card {
  width: 100%;
  max-width: 720px;
  padding: 24px 8px;
  text-align: center;
}

.placeholder-title {
  margin: 16px 0 8px;
  font-size: 22px;
  font-weight: 600;
  color: #303133;
}

.placeholder-req {
  margin: 0;
  font-size: 14px;
  color: #606266;
}

.placeholder-tip {
  margin: 12px 0 0;
  font-size: 13px;
  color: #909399;
}
</style>
