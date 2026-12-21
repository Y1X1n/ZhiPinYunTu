<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { showToast } from 'vant';
import { getMyApplications } from '../api';
import type { ApplicationListItem } from '../api';
import ZpyEmpty from '../components/ZpyEmpty.vue';
import {
  applicationStatusLabel,
  applicationStatusTagType,
  softTagTone,
} from '../utils/constants';
import { formatDateTime, getErrorMessage, toText } from '../utils/format';

/**
 * 投递记录（`/h5/applications`）：
 * GET /api/application/applications/mine?page=&pageSize=10 分页列表
 * （jobTitle、companyName、状态中文、投递时间）→ 点击进入 `/h5/applications/:id`；
 * 支持空态、加载失败重试、加载更多。
 */
const PAGE_SIZE = 10;

const router = useRouter();

const items = ref<ApplicationListItem[]>([]);
const total = ref(0);
const page = ref(1);
const loading = ref(true);
const loadingMore = ref(false);
const errorMessage = ref('');

const hasMore = computed(() => items.value.length < total.value);

async function loadFirstPage(): Promise<void> {
  loading.value = true;
  errorMessage.value = '';
  try {
    const result = await getMyApplications({ page: 1, pageSize: PAGE_SIZE });
    const list = Array.isArray(result.items) ? result.items : [];
    items.value = list;
    total.value = typeof result.total === 'number' ? result.total : list.length;
    page.value = typeof result.page === 'number' && result.page > 0 ? result.page : 1;
  } catch (err) {
    items.value = [];
    total.value = 0;
    errorMessage.value = getErrorMessage(err, '投递记录加载失败，请稍后重试');
    showToast(errorMessage.value);
  } finally {
    loading.value = false;
  }
}

async function loadMore(): Promise<void> {
  if (loading.value || loadingMore.value || !hasMore.value) {
    return;
  }
  loadingMore.value = true;
  const nextPage = page.value + 1;
  try {
    const result = await getMyApplications({ page: nextPage, pageSize: PAGE_SIZE });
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

function openDetail(item: ApplicationListItem): void {
  void router.push(`/h5/applications/${item.id}`);
}

function goJobs(): void {
  void router.push('/h5/jobs');
}

onMounted(() => {
  void loadFirstPage();
});
</script>

<template>
  <div class="page-shell applications-page">
    <header class="page-header">
      <h1 class="page-title zpy-display">投递记录</h1>
      <p v-if="!loading && !errorMessage && total > 0" class="page-subtitle">
        共 <span class="zpy-num">{{ total }}</span> 条投递记录
      </p>
    </header>

    <div v-if="loading" class="state-block">
      <van-loading size="24px" vertical>加载中…</van-loading>
    </div>

    <div v-else-if="errorMessage" class="state-block">
      <p class="error-text">{{ errorMessage }}</p>
      <van-button class="quiet-btn" size="small" plain type="primary" @click="loadFirstPage">
        重试
      </van-button>
    </div>

    <ZpyEmpty
      v-else-if="items.length === 0"
      description="还没有投递记录"
      tip="投出第一份简历后，招聘进展会在这里同步"
      action-text="去找工作"
      @action="goJobs"
    />

    <div v-else class="application-list">
      <article
        v-for="item in items"
        :key="item.id"
        class="app-card"
        role="button"
        tabindex="0"
        @click="openDetail(item)"
        @keyup.enter="openDetail(item)"
      >
        <div class="app-card-head">
          <h2 class="app-job-title">{{ item.jobTitle }}</h2>
          <span class="soft-tag" :class="softTagTone(applicationStatusTagType(item.status))">
            {{ applicationStatusLabel(item.status) }}
          </span>
        </div>
        <p class="app-company">{{ toText(item.companyName) || '企业名称待完善' }}</p>
        <div class="app-card-foot">
          <span class="app-time">
            投递时间：<span class="zpy-num">{{ formatDateTime(item.createdAt) }}</span>
          </span>
          <van-icon name="arrow" class="app-arrow" />
        </div>
      </article>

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
.page-header {
  padding: 20px 20px 4px;
}

.application-list {
  padding: 16px 16px 4px;
}

.app-card {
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
  .app-card:hover {
    background-color: var(--zpy-surface-2);
    border-color: var(--zpy-line-strong);
  }
}

.app-card:active {
  background-color: var(--zpy-surface-3);
}

.app-card-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.app-job-title {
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

.app-company {
  margin: 8px 0 0;
  font-size: 13px;
  line-height: 1.5;
  color: var(--zpy-ink-2);
}

.app-card-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-top: 12px;
}

.app-time {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.app-arrow {
  flex-shrink: 0;
  font-size: 14px;
  color: var(--zpy-ink-3);
}
</style>
