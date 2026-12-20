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
      <span class="job-card-salary">{{ salaryText }}</span>
    </div>
    <p class="job-card-company">
      <span class="job-card-company-name">{{ companyName }}</span>
      <span v-if="toText(job.city)" class="job-card-city">{{ job.city }}</span>
    </p>
    <div v-if="metaTags.length > 0" class="job-card-tags">
      <van-tag v-for="tag in metaTags" :key="tag" plain type="primary" size="medium">
        {{ tag }}
      </van-tag>
    </div>
  </article>
</template>

<style scoped>
.job-card {
  margin-bottom: 10px;
  padding: 14px;
  background-color: #ffffff;
  border-radius: 10px;
  cursor: pointer;
}

.job-card:active {
  background-color: #f7f8fa;
}

.job-card-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
}

.job-card-title {
  flex: 1;
  min-width: 0;
  margin: 0;
  overflow: hidden;
  font-size: 16px;
  font-weight: 600;
  line-height: 1.4;
  color: #323233;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.job-card-salary {
  flex-shrink: 0;
  font-size: 16px;
  font-weight: 600;
  line-height: 1.4;
  color: #ff6b00;
}

.job-card-company {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 8px 0 0;
  font-size: 13px;
  color: #646566;
}

.job-card-company-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.job-card-city {
  flex-shrink: 0;
  color: #969799;
}

.job-card-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 10px;
}
</style>
