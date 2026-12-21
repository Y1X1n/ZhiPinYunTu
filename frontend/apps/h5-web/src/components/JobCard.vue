<script setup lang="ts">
import { computed } from 'vue';
import type { JobCard } from '../api';
import { formatSalary, formatWorkType, toText } from '../utils/format';

/**
 * 职位卡片（首页推荐 / 职位搜索共用）：
 * 展示 title、companyName、city、薪资区间、experience / education / workType 标签。
 */
const props = defineProps<{
  job: JobCard;
}>();

const emit = defineEmits<{
  (e: 'click'): void;
}>();

const salaryText = computed(() =>
  formatSalary(props.job.salaryMin, props.job.salaryMax, props.job.salaryNegotiable),
);

const companyName = computed(() => toText(props.job.companyName) || '企业名称待完善');

const metaTags = computed(() => {
  const tags = [toText(props.job.experience), toText(props.job.education), formatWorkType(props.job.workType)];
  return tags.filter((tag) => tag.length > 0);
});

function onClick(): void {
  emit('click');
}
</script>

<template>
  <article class="job-card" role="button" tabindex="0" @click="onClick" @keyup.enter="onClick">
    <div class="job-card-head">
      <h3 class="job-card-title">{{ job.title }}</h3>
      <span class="job-card-salary zpy-num">{{ salaryText }}</span>
    </div>
    <p class="job-card-company">
      <span class="job-card-company-name">{{ companyName }}</span>
      <span v-if="toText(job.city)" class="job-card-city">{{ job.city }}</span>
    </p>
    <div v-if="metaTags.length > 0" class="job-card-tags">
      <span v-for="tag in metaTags" :key="tag" class="outline-tag">{{ tag }}</span>
    </div>
  </article>
</template>

<style scoped>
.job-card {
  margin-bottom: 12px;
  padding: 16px 20px;
  cursor: pointer;
  background-color: var(--zpy-surface);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius-lg);
  transition:
    background-color var(--zpy-dur-fast) var(--zpy-ease),
    border-color var(--zpy-dur-fast) var(--zpy-ease);
}

@media (hover: hover) {
  .job-card:hover {
    background-color: var(--zpy-surface-2);
    border-color: var(--zpy-line-strong);
  }
}

.job-card:active {
  background-color: var(--zpy-surface-3);
}

.job-card-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.job-card-title {
  flex: 1;
  min-width: 0;
  margin: 0;
  overflow: hidden;
  font-size: 16px;
  font-weight: 600;
  line-height: 1.4;
  color: var(--zpy-ink);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.job-card-salary {
  flex-shrink: 0;
  font-size: 15px;
  font-weight: 600;
  line-height: 1.5;
  color: var(--zpy-accent);
  text-align: right;
}

.job-card-company {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 8px 0 0;
  font-size: 13px;
  line-height: 1.5;
  color: var(--zpy-ink-2);
}

.job-card-company-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.job-card-city {
  flex-shrink: 0;
  color: var(--zpy-ink-3);
}

.job-card-city::before {
  margin-right: 8px;
  color: var(--zpy-ink-3);
  content: '·';
}

.job-card-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 12px;
}
</style>
