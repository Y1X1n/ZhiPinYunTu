<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import type { LocationQueryRaw } from 'vue-router';
import { showToast } from 'vant';
import { searchJobs } from '../api';
import type { EntityId, JobCard, JobSort } from '../api';
import JobCardItem from '../components/JobCard.vue';
import ZpyEmpty from '../components/ZpyEmpty.vue';
import { getErrorMessage } from '../utils/format';

/**
 * 职位搜索（`/h5/jobs`）：
 * - 搜索栏：关键词 + 城市 + 搜索按钮（支持路由 query：`?keyword=&city=`）；
 * - 排序 chip：最新 latest / 相关 relevance；
 * - GET /api/job/jobs/search?keyword=&city=&sort=&page=&pageSize=10 分页 + 加载更多；
 * - 卡片点击进入 `/h5/jobs/:id`。
 */
const PAGE_SIZE = 10;
const SORT_OPTIONS: { value: JobSort; label: string }[] = [
  { value: 'latest', label: '最新' },
  { value: 'relevance', label: '相关' },
];

const route = useRoute();
const router = useRouter();

const keyword = ref('');
const city = ref('');
const sort = ref<JobSort>('latest');

const items = ref<JobCard[]>([]);
const total = ref(0);
const page = ref(1);
const loading = ref(true);
const loadingMore = ref(false);
const errorMessage = ref('');

/** 请求序号：仅采纳最新一次搜索的响应，避免旧请求覆盖新结果 */
let searchSeq = 0;

const hasMore = computed(() => items.value.length < total.value);

function queryText(value: unknown): string {
  if (typeof value === 'string') {
    return value;
  }
  if (Array.isArray(value) && typeof value[0] === 'string') {
    return value[0];
  }
  return '';
}

function buildQuery(): { keyword?: string; city?: string } {
  const query: { keyword?: string; city?: string } = {};
  const kw = keyword.value.trim();
  const ct = city.value.trim();
  if (kw) {
    query.keyword = kw;
  }
  if (ct) {
    query.city = ct;
  }
  return query;
}

function isCurrentRouteQuery(query: { keyword?: string; city?: string }): boolean {
  return (
    queryText(route.query.keyword) === (query.keyword ?? '') &&
    queryText(route.query.city) === (query.city ?? '')
  );
}

async function performSearch(): Promise<void> {
  const seq = ++searchSeq;
  loading.value = true;
  errorMessage.value = '';
  try {
    const result = await searchJobs({
      keyword: keyword.value,
      city: city.value,
      sort: sort.value,
      page: 1,
      pageSize: PAGE_SIZE,
    });
    if (seq !== searchSeq) {
      return;
    }
    const list = Array.isArray(result.items) ? result.items : [];
    items.value = list;
    total.value = typeof result.total === 'number' ? result.total : list.length;
    page.value = typeof result.page === 'number' && result.page > 0 ? result.page : 1;
  } catch (err) {
    if (seq !== searchSeq) {
      return;
    }
    items.value = [];
    total.value = 0;
    errorMessage.value = getErrorMessage(err, '职位搜索失败，请稍后重试');
    showToast(errorMessage.value);
  } finally {
    if (seq === searchSeq) {
      loading.value = false;
    }
  }
}

async function loadMore(): Promise<void> {
  if (loading.value || loadingMore.value || !hasMore.value) {
    return;
  }
  loadingMore.value = true;
  const nextPage = page.value + 1;
  try {
    const result = await searchJobs({
      keyword: keyword.value,
      city: city.value,
      sort: sort.value,
      page: nextPage,
      pageSize: PAGE_SIZE,
    });
    const list = Array.isArray(result.items) ? result.items : [];
    items.value = [...items.value, ...list];
    total.value = typeof result.total === 'number' ? result.total : items.value.length;
    page.value = typeof result.page === 'number' && result.page > 0 ? result.page : nextPage;
  } catch (err) {
    showToast(getErrorMessage(err, '加载更多失败，请稍后重试'));
  } finally {
    loadingMore.value = false;
  }
}

function onSearch(): void {
  const query = buildQuery();
  if (isCurrentRouteQuery(query)) {
    void performSearch();
    return;
  }
  const next: LocationQueryRaw = {};
  if (query.keyword) {
    next.keyword = query.keyword;
  }
  if (query.city) {
    next.city = query.city;
  }
  void router.replace({ path: '/h5/jobs', query: next });
}

function changeSort(next: JobSort): void {
  if (sort.value === next && !loading.value) {
    return;
  }
  sort.value = next;
  void performSearch();
}

function openJob(id: EntityId): void {
  void router.push(`/h5/jobs/${id}`);
}

watch(
  () => [route.query.keyword, route.query.city] as const,
  () => {
    keyword.value = queryText(route.query.keyword);
    city.value = queryText(route.query.city);
    void performSearch();
  },
);

onMounted(() => {
  keyword.value = queryText(route.query.keyword);
  city.value = queryText(route.query.city);
  void performSearch();
});
</script>

<template>
  <div class="page-shell jobs-page">
    <header class="jobs-header">
      <h1 class="page-title zpy-display jobs-title">职位搜索</h1>
      <form class="jobs-search-bar" action="/h5/jobs" @submit.prevent="onSearch">
        <div class="jobs-search-inputs">
          <van-field
            v-model="keyword"
            class="jobs-search-field"
            left-icon="search"
            placeholder="搜索职位、公司或关键词"
            maxlength="50"
            clearable
            :border="false"
          />
          <van-field
            v-model="city"
            class="jobs-search-field jobs-city-field"
            left-icon="location-o"
            placeholder="城市"
            maxlength="20"
            clearable
            :border="false"
          />
        </div>
        <van-button
          class="jobs-search-btn"
          type="primary"
          size="small"
          native-type="submit"
        >
          搜索
        </van-button>
      </form>

      <div class="jobs-filters">
        <span class="jobs-filter-label">排序</span>
        <button
          v-for="option in SORT_OPTIONS"
          :key="option.value"
          type="button"
          class="jobs-chip"
          :class="{ active: sort === option.value }"
          @click="changeSort(option.value)"
        >
          {{ option.label }}
        </button>
        <span v-if="!loading && !errorMessage && total > 0" class="jobs-total">
          共 <span class="zpy-num">{{ total }}</span> 个职位
        </span>
      </div>
    </header>

    <div v-if="loading" class="state-block">
      <van-loading size="24px" vertical>正在搜索职位…</van-loading>
    </div>

    <div v-else-if="errorMessage" class="state-block">
      <p class="error-text">{{ errorMessage }}</p>
      <van-button class="quiet-btn" size="small" plain type="primary" @click="performSearch">
        重试
      </van-button>
    </div>

    <ZpyEmpty
      v-else-if="items.length === 0"
      description="没有找到符合条件的职位"
      tip="试试更换关键词或城市"
    />

    <div v-else class="jobs-list">
      <JobCardItem
        v-for="(job, index) in items"
        :key="`${job.id}-${index}`"
        :job="job"
        @click="openJob(job.id)"
      />
      <div class="list-more">
        <van-button
          v-if="hasMore"
          class="quiet-btn"
          size="small"
          plain
          :loading="loadingMore"
          loading-text="加载中..."
          @click="loadMore"
        >
          加载更多
        </van-button>
        <span v-else class="list-more-end">没有更多了</span>
      </div>
    </div>
  </div>
</template>

<style scoped>
.jobs-header {
  position: sticky;
  top: 0;
  z-index: 5;
  padding: 20px 20px 12px;
  background-color: var(--zpy-paper);
  border-bottom: 1px solid var(--zpy-line);
}

.jobs-title {
  margin-bottom: 12px;
}

.jobs-search-bar {
  display: flex;
  align-items: center;
  gap: 8px;
}

.jobs-search-inputs {
  display: flex;
  flex: 1;
  min-width: 0;
  align-items: center;
  background-color: var(--zpy-surface);
  border: 1px solid var(--zpy-line);
  border-radius: var(--van-radius-md);
  transition: border-color var(--zpy-dur-fast) var(--zpy-ease);
}

.jobs-search-inputs:focus-within {
  border-color: var(--zpy-accent-line);
}

.jobs-search-field {
  flex: 1;
  min-width: 0;
  padding: 8px 12px;
  background-color: transparent;
}

.jobs-city-field {
  flex: 0 0 92px;
  border-left: 1px solid var(--zpy-line);
}

.jobs-search-field :deep(.van-field__left-icon) {
  margin-right: 4px;
  font-size: 14px;
  color: var(--zpy-ink-3);
}

.jobs-search-field :deep(.van-field__control) {
  font-size: 13px;
  line-height: 20px;
  color: var(--zpy-ink);
}

.jobs-search-btn.van-button {
  flex-shrink: 0;
  height: 38px;
  min-width: 56px;
  margin-left: 0;
  padding: 0 14px;
  font-size: 13px;
  border-radius: var(--van-radius-md);
}

.jobs-filters {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 12px;
}

.jobs-filter-label {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.jobs-chip {
  height: 28px;
  padding: 0 12px;
  font-family: inherit;
  font-size: 12px;
  color: var(--zpy-ink-2);
  cursor: pointer;
  background-color: var(--zpy-surface);
  border: 1px solid var(--zpy-line);
  border-radius: var(--van-radius-md);
  transition:
    color var(--zpy-dur-fast) var(--zpy-ease),
    background-color var(--zpy-dur-fast) var(--zpy-ease),
    border-color var(--zpy-dur-fast) var(--zpy-ease);
}

.jobs-chip.active {
  font-weight: 600;
  color: var(--zpy-accent);
  background-color: var(--zpy-accent-soft);
  border-color: var(--zpy-accent-line);
}

.jobs-total {
  margin-left: auto;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.jobs-list {
  padding: 16px 16px 4px;
}
</style>
