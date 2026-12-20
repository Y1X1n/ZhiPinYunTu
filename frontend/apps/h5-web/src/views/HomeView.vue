<script setup lang="ts">
import { onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { showToast } from 'vant';
import { getRecommendJobs } from '../api';
import type { EntityId, JobCard } from '../api';
import JobCardItem from '../components/JobCard.vue';
import { recommendStrategyLabel } from '../utils/constants';
import { getErrorMessage } from '../utils/format';

/**
 * 应聘端首页（`/h5`）：
 * - 顶部搜索框：点击 / 回车跳转 `/h5/jobs?keyword=`；
 * - 「招聘会」入口卡片（M3）：跳转 `/h5/fairs`；
 * - 「为你推荐」：GET /api/job/jobs/recommend?limit=10，展示 strategy 标签 + 职位卡片；
 * - 加载失败展示错误信息 + 重试；卡片点击进入 `/h5/jobs/:id`。
 */
const RECOMMEND_LIMIT = 10;

const router = useRouter();

const keyword = ref('');
const loading = ref(true);
const errorMessage = ref('');
const jobs = ref<JobCard[]>([]);
const strategy = ref('');

async function loadRecommend(): Promise<void> {
  loading.value = true;
  errorMessage.value = '';
  try {
    const result = await getRecommendJobs(RECOMMEND_LIMIT);
    jobs.value = Array.isArray(result.items) ? result.items : [];
    strategy.value = result.strategy ?? '';
  } catch (err) {
    jobs.value = [];
    strategy.value = '';
    errorMessage.value = getErrorMessage(err, '推荐职位加载失败，请稍后重试');
    showToast(errorMessage.value);
  } finally {
    loading.value = false;
  }
}

function goSearch(): void {
  const kw = keyword.value.trim();
  void router.push({ path: '/h5/jobs', query: { keyword: kw } });
}

function goJobs(): void {
  void router.push('/h5/jobs');
}

function goFairs(): void {
  void router.push('/h5/fairs');
}

function openJob(id: EntityId): void {
  void router.push(`/h5/jobs/${id}`);
}

onMounted(() => {
  void loadRecommend();
});
</script>

<template>
  <div class="page-shell home-page">
    <header class="home-header">
      <div class="home-header-text">
        <h1 class="home-title">智聘云图</h1>
        <p class="home-subtitle">发现更适合你的工作机会</p>
      </div>
      <div class="home-search" role="search" @click="goSearch" @keyup.enter="goSearch">
        <van-search
          v-model="keyword"
          readonly
          shape="round"
          background="transparent"
          placeholder="搜索职位 / 公司"
          @search="goSearch"
        />
      </div>
    </header>

    <section
      class="home-fair-entry"
      role="button"
      tabindex="0"
      @click="goFairs"
      @keyup.enter="goFairs"
    >
      <div class="home-fair-icon" aria-hidden="true">
        <van-icon name="calendar-o" />
      </div>
      <div class="home-fair-text">
        <p class="home-fair-title">招聘会</p>
        <p class="home-fair-desc">校园招聘会 · 社会招聘会，集中浏览参展企业与职位</p>
      </div>
      <van-icon name="arrow" class="home-fair-arrow" />
    </section>

    <section class="home-section">
      <div class="home-section-head">
        <h2 class="home-section-title">为你推荐</h2>
        <van-tag
          v-if="strategy"
          :type="strategy === 'INTENT_MATCH' ? 'primary' : 'default'"
          plain
          round
        >
          {{ recommendStrategyLabel(strategy) }}
        </van-tag>
      </div>

      <div v-if="loading" class="state-block">
        <van-loading size="24px" vertical>正在加载推荐职位…</van-loading>
      </div>

      <div v-else-if="errorMessage" class="state-block">
        <p class="error-text">{{ errorMessage }}</p>
        <van-button size="small" round type="primary" plain @click="loadRecommend">重试</van-button>
      </div>

      <van-empty v-else-if="jobs.length === 0" description="暂无推荐职位，去职位列表看看吧">
        <van-button round type="primary" size="small" @click="goJobs">浏览全部职位</van-button>
      </van-empty>

      <div v-else class="home-job-list">
        <JobCardItem
          v-for="job in jobs"
          :key="job.id"
          :job="job"
          @click="openJob(job.id)"
        />
      </div>
    </section>
  </div>
</template>

<style scoped>
.home-header {
  padding: 16px 12px 12px;
  background: linear-gradient(160deg, #e8f3ff 0%, #f7f8fa 100%);
}

.home-header-text {
  padding: 0 4px 10px;
}

.home-title {
  margin: 0;
  font-size: 22px;
  font-weight: 700;
  color: #1c2b3a;
}

.home-subtitle {
  margin: 4px 0 0;
  font-size: 12px;
  color: #646566;
}

.home-search {
  cursor: pointer;
}

.home-search :deep(.van-search) {
  padding: 0;
}

.home-search :deep(.van-search__content) {
  background-color: #ffffff;
  box-shadow: 0 2px 8px rgba(25, 137, 250, 0.08);
}

.home-fair-entry {
  display: flex;
  align-items: center;
  gap: 12px;
  margin: 12px 12px 0;
  padding: 12px 14px;
  background: linear-gradient(135deg, #e8f3ff 0%, #ffffff 70%);
  border: 1px solid #d6e9ff;
  border-radius: 10px;
  cursor: pointer;
}

.home-fair-entry:active {
  background-color: #f2f8ff;
}

.home-fair-icon {
  display: flex;
  flex-shrink: 0;
  align-items: center;
  justify-content: center;
  width: 40px;
  height: 40px;
  font-size: 22px;
  color: #ffffff;
  background: linear-gradient(135deg, #1989fa 0%, #5aa9ff 100%);
  border-radius: 10px;
}

.home-fair-text {
  flex: 1;
  min-width: 0;
}

.home-fair-title {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
  color: #323233;
}

.home-fair-desc {
  margin: 2px 0 0;
  font-size: 12px;
  color: #646566;
}

.home-fair-arrow {
  flex-shrink: 0;
  color: #c8c9cc;
}

.home-section {
  padding: 14px 12px 4px;
}

.home-section-head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 10px;
}

.home-section-title {
  margin: 0;
  font-size: 18px;
  font-weight: 600;
  color: #323233;
}

.home-job-list {
  padding-bottom: 4px;
}
</style>
