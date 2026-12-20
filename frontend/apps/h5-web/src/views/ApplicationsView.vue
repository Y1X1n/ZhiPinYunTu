<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { showToast } from 'vant';
import { getMyApplications } from '../api';
import type { ApplicationListItem } from '../api';
import { applicationStatusLabel, applicationStatusTagType } from '../utils/constants';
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
      <h1 class="page-title">投递记录</h1>
    </header>

    <div v-if="loading" class="state-block">
      <van-loading size="24px" vertical>加载中…</van-loading>
    </div>

    <div v-else-if="errorMessage" class="state-block">
      <p class="error-text">{{ errorMessage }}</p>
      <van-button size="small" round type="primary" plain @click="loadFirstPage">重试</van-button>
    </div>

    <van-empty v-else-if="items.length === 0" description="还没有投递记录">
      <van-button round type="primary" size="small" @click="goJobs">去找工作</van-button>
    </van-empty>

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
          <van-tag :type="applicationStatusTagType(item.status)" plain round>
            {{ applicationStatusLabel(item.status) }}
          </van-tag>
        </div>
        <p class="app-company">{{ toText(item.companyName) || '企业名称待完善' }}</p>
        <div class="app-card-foot">
          <span class="app-time">投递时间：{{ formatDateTime(item.createdAt) }}</span>
          <van-icon name="arrow" class="app-arrow" />
        </div>
      </article>

      <div class="list-more">
        <van-button
          v-if="hasMore"
          size="small"
          round
          plain
          type="primary"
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
  padding: 16px 16px 4px;
  background-color: #ffffff;
  border-bottom: 1px solid #f2f3f5;
}

.application-list {
  padding: 12px 12px 4px;
}

.app-card {
  margin-bottom: 10px;
  padding: 14px;
  background-color: #ffffff;
  border-radius: 10px;
  cursor: pointer;
}

.app-card:active {
  background-color: #f7f8fa;
}

.app-card-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
}

.app-job-title {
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

.app-company {
  margin: 8px 0 0;
  font-size: 13px;
  color: #646566;
}

.app-card-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: 10px;
}

.app-time {
  font-size: 12px;
  color: #969799;
}

.app-arrow {
  color: #c8c9cc;
}
</style>
