<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { showToast } from 'vant';
import { getMyFavorites } from '../api';
import type { FavoriteJobItem } from '../api';
import ZpyEmpty from '../components/ZpyEmpty.vue';
import { jobStatusLabel, softTagTone } from '../utils/constants';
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
      <van-button class="quiet-btn" size="small" plain type="primary" @click="loadFirstPage">
        重试
      </van-button>
    </div>

    <ZpyEmpty
      v-else-if="items.length === 0"
      description="还没有收藏的职位"
      tip="看到心仪的职位点击「收藏」，方便随时回来查看"
      action-text="去逛职位"
      @action="goJobs"
    />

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
          <span class="favorite-salary zpy-num">{{ salaryTextOf(item) }}</span>
        </div>
        <p class="favorite-company">
          <span class="favorite-company-name">{{ companyNameOf(item) }}</span>
          <span v-if="toText(item.city)" class="favorite-city">{{ item.city }}</span>
        </p>
        <div v-if="!isPublished(item) || metaTagsOf(item).length > 0" class="favorite-tags">
          <span
            v-if="!isPublished(item)"
            class="soft-tag"
            :class="softTagTone(inactiveTagType(item))"
          >
            {{ inactiveLabel(item) }}
          </span>
          <span v-for="tag in metaTagsOf(item)" :key="tag" class="outline-tag">{{ tag }}</span>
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
.favorites-page {
  padding-bottom: 12px;
}

.favorites-list {
  padding: 16px 16px 4px;
}

.favorite-card {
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
  .favorite-card:hover {
    background-color: var(--zpy-surface-2);
    border-color: var(--zpy-line-strong);
  }
}

.favorite-card:active {
  background-color: var(--zpy-surface-3);
}

.favorite-card.is-inactive {
  background-color: var(--zpy-surface-2);
}

.favorite-card.is-inactive .favorite-title,
.favorite-card.is-inactive .favorite-salary {
  color: var(--zpy-ink-3);
}

.favorite-card.is-inactive .favorite-company,
.favorite-card.is-inactive .favorite-city {
  color: var(--zpy-ink-3);
}

.favorite-card.is-inactive .outline-tag {
  color: var(--zpy-ink-3);
  background-color: transparent;
  border-color: var(--zpy-line);
}

.favorite-card-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.favorite-title {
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

.favorite-salary {
  flex-shrink: 0;
  font-size: 15px;
  font-weight: 600;
  line-height: 1.5;
  color: var(--zpy-accent);
  text-align: right;
}

.favorite-company {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 8px 0 0;
  font-size: 13px;
  line-height: 1.5;
  color: var(--zpy-ink-2);
}

.favorite-company-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.favorite-city {
  flex-shrink: 0;
  color: var(--zpy-ink-3);
}

.favorite-city::before {
  margin-right: 8px;
  color: var(--zpy-ink-3);
  content: '·';
}

.favorite-tags {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-top: 12px;
}

.favorite-card-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-top: 12px;
}

.favorite-time {
  min-height: 1em;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.favorite-arrow {
  flex-shrink: 0;
  font-size: 14px;
  color: var(--zpy-ink-3);
}
</style>
