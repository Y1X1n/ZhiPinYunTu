<script setup lang="ts">
import { onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { showToast } from 'vant';
import { getRecommendJobs } from '../api';
import type { EntityId, JobCard } from '../api';
import JobCardItem from '../components/JobCard.vue';
import ZpyEmpty from '../components/ZpyEmpty.vue';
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
      <div class="home-brand">
        <span class="zpy-mark home-brand-mark" aria-hidden="true"></span>
        <span class="home-brand-name">智聘云图</span>
      </div>
      <h1 class="home-title zpy-display">发现更适合你的工作机会</h1>
      <p class="home-subtitle">AI 匹配推荐 · 在线简历 · 与 HR 直接沟通</p>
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

    <!-- 招聘会入口（Moment）：墨蓝描边 + 等高线小纹理 -->
    <section
      class="home-fair-entry zpy-contour"
      role="button"
      tabindex="0"
      @click="goFairs"
      @keyup.enter="goFairs"
    >
      <div class="home-fair-text">
        <p class="home-fair-title">招聘会</p>
        <p class="home-fair-desc">校园招聘会 · 社会招聘会，集中浏览参展企业与职位</p>
      </div>
      <span class="home-fair-go">
        <span>查看</span>
        <van-icon name="arrow" />
      </span>
    </section>

    <section class="home-section">
      <div class="home-section-head">
        <h2 class="home-section-title">为你推荐</h2>
        <span v-if="strategy" class="soft-tag soft-tag--primary">
          {{ recommendStrategyLabel(strategy) }}
        </span>
      </div>

      <div v-if="loading" class="state-block">
        <van-loading size="24px" vertical>正在加载推荐职位…</van-loading>
      </div>

      <div v-else-if="errorMessage" class="state-block">
        <p class="error-text">{{ errorMessage }}</p>
        <van-button class="quiet-btn" size="small" plain type="primary" @click="loadRecommend">
          重试
        </van-button>
      </div>

      <ZpyEmpty
        v-else-if="jobs.length === 0"
        description="暂无推荐职位"
        tip="去职位列表看看更多机会"
        action-text="浏览全部职位"
        @action="goJobs"
      />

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
  padding: 20px 20px 12px;
}

.home-brand {
  display: flex;
  align-items: center;
  gap: 8px;
  color: var(--zpy-accent);
}

.home-brand-mark {
  font-size: 16px;
}

.home-brand-name {
  font-size: 12px;
  font-weight: 500;
  line-height: 1.4;
  color: var(--zpy-ink-2);
  letter-spacing: 0.08em;
}

.home-title {
  margin: 8px 0 0;
  font-size: 22px;
  line-height: 1.4;
  color: var(--zpy-ink);
}

.home-subtitle {
  margin: 4px 0 0;
  font-size: 12px;
  line-height: 1.6;
  color: var(--zpy-ink-3);
}

.home-search {
  margin-top: 16px;
  cursor: pointer;
}

.home-search :deep(.van-search) {
  padding: 0;
  background: transparent;
}

.home-search :deep(.van-search__content) {
  align-items: center;
  padding: 0 16px;
  background-color: var(--zpy-surface);
  border: 1px solid var(--zpy-line);
  transition: border-color var(--zpy-dur-fast) var(--zpy-ease);
}

.home-search:active :deep(.van-search__content) {
  border-color: var(--zpy-line-strong);
}

.home-search :deep(.van-search__field) {
  background-color: transparent;
}

.home-search :deep(.van-field__left-icon) {
  margin-right: 8px;
  font-size: 16px;
  color: var(--zpy-ink-3);
}

.home-search :deep(.van-field__control) {
  font-size: 14px;
  color: var(--zpy-ink-2);
}

.home-fair-entry {
  display: flex;
  align-items: center;
  gap: 12px;
  margin: 12px 16px 0;
  padding: 16px 20px;
  cursor: pointer;
  background-color: var(--zpy-surface);
  background-position: 0 -140px;
  border: 1px solid var(--zpy-accent-line);
  border-radius: var(--zpy-radius-lg);
  transition:
    background-color var(--zpy-dur-fast) var(--zpy-ease),
    border-color var(--zpy-dur-fast) var(--zpy-ease);
}

@media (hover: hover) {
  .home-fair-entry:hover {
    border-color: var(--zpy-accent);
  }
}

.home-fair-entry:active {
  background-color: var(--zpy-accent-soft);
}

.home-fair-text {
  flex: 1;
  min-width: 0;
}

.home-fair-title {
  margin: 0;
  font-size: 16px;
  font-weight: 600;
  line-height: 1.4;
  color: var(--zpy-ink);
}

.home-fair-desc {
  margin: 4px 0 0;
  font-size: 12px;
  line-height: 1.5;
  color: var(--zpy-ink-2);
}

.home-fair-go {
  display: inline-flex;
  flex-shrink: 0;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  color: var(--zpy-accent);
}

.home-section {
  padding: 20px 16px 0;
}

.home-section-head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 0 4px 12px;
}

.home-section-title {
  margin: 0;
  font-size: 16px;
  font-weight: 600;
  line-height: 1.4;
  color: var(--zpy-ink);
}

.home-job-list {
  padding-bottom: 4px;
}
</style>
