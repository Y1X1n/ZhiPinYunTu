<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { showToast } from 'vant';
import { getMyFavorites } from '../api';
import type { FavoriteJobItem } from '../api';
import { jobStatusLabel } from '../utils/constants';
import {
  formatDateTime,
  formatSalary,
  formatWorkType,
  getErrorMessage,
  toText,
} from '../utils/format';
import { goBackOr } from '../utils/navigation';

/**
 * 我的收藏（`/h5/favorites`，M4_CONTRACTS §1、§5.1）：
 * - GET /api/job/favorites/mine?page=&pageSize=10：本人收藏列表（按收藏时间倒序，含已下线职位）；
 * - 卡片：标题 / 公司 / 城市 / 薪资 / 经验 / 学历；status !== 'PUBLISHED' 时置灰并标注
 *   （PAUSED 已暂停 / OFFLINE 已下线 / 其他原状态），点击仍可进入详情（详情页会提示已下线）；
 * - 点击正常卡片 → `/h5/jobs/:id`；支持加载更多、空态（「还没有收藏的职位」+ 去逛职位）、错误重试。
 */
const PAGE_SIZE = 10;

const router = useRouter();

const items = ref<FavoriteJobItem[]>([]);
const total = ref(0);
const page = ref(1);
const loading = ref(true);
const loadingMore = ref(false);
const errorMessage = ref('');

const hasMore = computed(() => items.value.length < total.value);

/** 职位状态（去空白并大写；空值视为未知） */
function statusKey(item: FavoriteJobItem): string {
  return toText(item.status).toUpperCase();
}

/** 是否在招（仅 PUBLISHED 可投递；其余置灰并标注） */
function isPublished(item: FavoriteJobItem): boolean {
  return statusKey(item) === 'PUBLISHED';
}

/** 非 PUBLISHED 状态标签：PAUSED 已暂停 / OFFLINE 已下线 / 其他原状态 */
function inactiveLabel(item: FavoriteJobItem): string {
  if (isPublished(item)) {
    return '';
  }
  return jobStatusLabel(statusKey(item)) || '不可投递';
}

function inactiveTagType(item: FavoriteJobItem): 'warning' | 'default' {
  return statusKey(item) === 'PAUSED' ? 'warning' : 'default';
}

function salaryTextOf(item: FavoriteJobItem): string {
  return formatSalary(item.salaryMin, item.salaryMax, item.salaryNegotiable);
}

function metaTagsOf(item: FavoriteJobItem): string[] {
  return [
    toText(item.experience),
    toText(item.education),
    formatWorkType(item.workType),
  ].filter((tag) => tag.length > 0);
}

function companyNameOf(item: FavoriteJobItem): string {
  return toText(item.companyName) || '企业名称待完善';
}

async function loadFirstPage(): Promise<void> {
  loading.value = true;
  errorMessage.value = '';
  try {
    const result = await getMyFavorites({ page: 1, pageSize: PAGE_SIZE });
    const list = Array.isArray(result?.items) ? result.items : [];
    items.value = list;
    total.value = typeof result?.total === 'number' ? result.total : list.length;
    page.value = typeof result?.page === 'number' && result.page > 0 ? result.page : 1;
  } catch (err) {
    items.value = [];
    total.value = 0;
    errorMessage.value = getErrorMessage(err, '收藏列表加载失败，请稍后重试');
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
    const result = await getMyFavorites({ page: nextPage, pageSize: PAGE_SIZE });
    const list = Array.isArray(result?.items) ? result.items : [];
    items.value = [...items.value, ...list];
    total.value = typeof result?.total === 'number' ? result.total : items.value.length;
    page.value = typeof result?.page === 'number' && result.page > 0 ? result.page : nextPage;
  } catch (err) {
    showToast(getErrorMessage(err, '加载更多失败，请稍后重试'));
  } finally {
    loadingMore.value = false;
  }
}

function openJob(item: FavoriteJobItem): void {
  void router.push(`/h5/jobs/${item.id}`);
}

function goJobs(): void {
  void router.push('/h5/jobs');
}

function goBack(): void {
  goBackOr(router, '/h5/me');
}

onMounted(() => {
  void loadFirstPage();
});
</script>

<template>
  <div class="page-shell favorites-page">
    <van-nav-bar title="我的收藏" left-arrow safe-area-inset-top @click-left="goBack" />

    <div v-if="loading" class="state-block">
      <van-loading size="24px" vertical>收藏加载中…</van-loading>
    </div>

    <div v-else-if="errorMessage" class="state-block">
      <p class="error-text">{{ errorMessage }}</p>
      <van-button size="small" round type="primary" plain @click="loadFirstPage">重试</van-button>
    </div>

    <van-empty v-else-if="items.length === 0" description="还没有收藏的职位">
      <p class="favorites-empty-tip">看到心仪的职位点击「收藏」，方便随时回来查看</p>
      <van-button round type="primary" size="small" @click="goJobs">去逛职位</van-button>
    </van-empty>

    <div v-else class="favorites-list">
      <article
        v-for="item in items"
        :key="String(item.id)"
        class="favorite-card"
        :class="{ 'is-inactive': !isPublished(item) }"
        role="button"
        tabindex="0"
        @click="openJob(item)"
        @keyup.enter="openJob(item)"
      >
        <div class="favorite-card-head">
          <h2 class="favorite-title">{{ item.title }}</h2>
          <span class="favorite-salary">{{ salaryTextOf(item) }}</span>
        </div>
        <p class="favorite-company">
          <span class="favorite-company-name">{{ companyNameOf(item) }}</span>
          <span v-if="toText(item.city)" class="favorite-city">{{ item.city }}</span>
        </p>
        <div v-if="!isPublished(item) || metaTagsOf(item).length > 0" class="favorite-tags">
          <van-tag
            v-if="!isPublished(item)"
            :type="inactiveTagType(item)"
            round
            class="favorite-status-tag"
          >
            {{ inactiveLabel(item) }}
          </van-tag>
          <van-tag
            v-for="tag in metaTagsOf(item)"
            :key="tag"
            plain
            type="primary"
            size="medium"
          >
            {{ tag }}
          </van-tag>
        </div>
        <div class="favorite-card-foot">
          <span class="favorite-time">
            {{ item.favoritedAt ? `收藏于 ${formatDateTime(item.favoritedAt)}` : '' }}
          </span>
          <van-icon name="arrow" class="favorite-arrow" />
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
.favorites-page {
  padding-bottom: 12px;
}

.favorites-empty-tip {
  margin: 0 0 4px;
  font-size: 12px;
  color: #969799;
}

.favorites-list {
  padding: 12px 12px 4px;
}

.favorite-card {
  margin-bottom: 10px;
  padding: 14px;
  background-color: #ffffff;
  border-radius: 10px;
  cursor: pointer;
}

.favorite-card:active {
  background-color: #f7f8fa;
}

.favorite-card.is-inactive {
  background-color: #f4f5f6;
}

.favorite-card.is-inactive:active {
  background-color: #eef0f2;
}

.favorite-card.is-inactive .favorite-title,
.favorite-card.is-inactive .favorite-salary {
  color: #969799;
}

.favorite-card.is-inactive .favorite-company,
.favorite-card.is-inactive .favorite-tags :deep(.van-tag--primary) {
  color: #c8c9cc;
  border-color: #e5e6eb;
}

.favorite-card-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
}

.favorite-title {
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

.favorite-salary {
  flex-shrink: 0;
  font-size: 16px;
  font-weight: 600;
  line-height: 1.4;
  color: #ff6b00;
}

.favorite-company {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 8px 0 0;
  font-size: 13px;
  color: #646566;
}

.favorite-company-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.favorite-city {
  flex-shrink: 0;
  color: #969799;
}

.favorite-tags {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  margin-top: 10px;
}

.favorite-status-tag {
  flex-shrink: 0;
}

.favorite-card-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: 10px;
}

.favorite-time {
  min-height: 1em;
  font-size: 12px;
  color: #969799;
}

.favorite-arrow {
  color: #c8c9cc;
}
</style>
