<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { showToast } from 'vant';
import { listFairs } from '../api';
import type { EntityId, FairListItem } from '../api';
import { fairTypeLabel, fairTypeTagType } from '../utils/constants';
import { formatDateTime, getErrorMessage, toText } from '../utils/format';
import { goBackOr } from '../utils/navigation';

/**
 * 招聘会列表（`/h5/fairs`，M3_CONTRACTS §1、§6.1）：
 * - GET /api/fair/fairs?page=&pageSize=10：公开分页列表（仅 PUBLISHED，按 startAt 倒序）；
 * - 卡片：标题、类型标签（CAMPUS 校园招聘会 / SOCIAL 社会招聘会）、时间（startAt ~ endAt）、
 *   地点或「线上」、companyCount「N 家参展企业」、description 摘要；
 * - 点击卡片进入 `/h5/fairs/:id`；支持加载更多、空态与错误重试。
 */
const PAGE_SIZE = 10;

const router = useRouter();

const items = ref<FairListItem[]>([]);
const total = ref(0);
const page = ref(1);
const loading = ref(true);
const loadingMore = ref(false);
const errorMessage = ref('');

const hasMore = computed(() => items.value.length < total.value);

function companyCountOf(fair: FairListItem): number {
  const count = fair.companyCount;
  return typeof count === 'number' && Number.isFinite(count) && count > 0 ? count : 0;
}

function isOnline(fair: FairListItem): boolean {
  return toText(fair.location).length === 0;
}

function venueOf(fair: FairListItem): string {
  return toText(fair.location) || '线上';
}

function timeRangeOf(fair: FairListItem): string {
  return `${formatDateTime(fair.startAt)} ~ ${formatDateTime(fair.endAt)}`;
}

async function loadFirstPage(): Promise<void> {
  loading.value = true;
  errorMessage.value = '';
  try {
    const result = await listFairs({ page: 1, pageSize: PAGE_SIZE });
    const list = Array.isArray(result.items) ? result.items : [];
    items.value = list;
    total.value = typeof result.total === 'number' ? result.total : list.length;
    page.value = typeof result.page === 'number' && result.page > 0 ? result.page : 1;
  } catch (err) {
    items.value = [];
    total.value = 0;
    errorMessage.value = getErrorMessage(err, '招聘会加载失败，请稍后重试');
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
    const result = await listFairs({ page: nextPage, pageSize: PAGE_SIZE });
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

function openFair(id: EntityId): void {
  void router.push(`/h5/fairs/${id}`);
}

function goBack(): void {
  goBackOr(router, '/h5');
}

onMounted(() => {
  void loadFirstPage();
});
</script>

<template>
  <div class="page-shell fairs-page">
    <van-nav-bar title="招聘会" left-arrow safe-area-inset-top @click-left="goBack" />

    <div v-if="loading" class="state-block">
      <van-loading size="24px" vertical>招聘会加载中…</van-loading>
    </div>

    <div v-else-if="errorMessage" class="state-block">
      <p class="error-text">{{ errorMessage }}</p>
      <van-button size="small" round type="primary" plain @click="loadFirstPage">重试</van-button>
    </div>

    <van-empty v-else-if="items.length === 0" description="暂无招聘会">
      <p class="fairs-empty-tip">平台发布招聘会后会在这里展示</p>
    </van-empty>

    <div v-else class="fairs-list">
      <article
        v-for="fair in items"
        :key="fair.id"
        class="fair-card"
        role="button"
        tabindex="0"
        @click="openFair(fair.id)"
        @keyup.enter="openFair(fair.id)"
      >
        <div class="fair-card-head">
          <h2 class="fair-card-title">{{ fair.title }}</h2>
          <van-tag :type="fairTypeTagType(fair.type)" plain round class="fair-card-type">
            {{ fairTypeLabel(fair.type) }}
          </van-tag>
        </div>
        <p class="fair-card-meta">
          <van-icon name="clock-o" class="fair-card-icon" />
          <span>{{ timeRangeOf(fair) }}</span>
        </p>
        <p class="fair-card-meta">
          <van-icon :name="isOnline(fair) ? 'desktop-o' : 'location-o'" class="fair-card-icon" />
          <span>{{ venueOf(fair) }}</span>
        </p>
        <p class="fair-card-meta">
          <van-icon name="shop-o" class="fair-card-icon" />
          <span>{{ companyCountOf(fair) }} 家参展企业</span>
        </p>
        <p v-if="toText(fair.description)" class="fair-card-desc">{{ fair.description }}</p>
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
.fairs-page {
  padding-bottom: 12px;
}

.fairs-empty-tip {
  margin: 0;
  font-size: 12px;
  color: #969799;
}

.fairs-list {
  padding: 12px 12px 4px;
}

.fair-card {
  margin-bottom: 10px;
  padding: 14px;
  background-color: #ffffff;
  border-radius: 10px;
  cursor: pointer;
}

.fair-card:active {
  background-color: #f7f8fa;
}

.fair-card-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px;
}

.fair-card-title {
  flex: 1;
  min-width: 0;
  margin: 0;
  font-size: 16px;
  font-weight: 600;
  line-height: 1.4;
  color: #323233;
  word-break: break-word;
}

.fair-card-type {
  flex-shrink: 0;
  margin-top: 2px;
}

.fair-card-meta {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  margin: 8px 0 0;
  font-size: 13px;
  line-height: 1.5;
  color: #646566;
  word-break: break-word;
}

.fair-card-icon {
  flex-shrink: 0;
  margin-top: 2px;
  font-size: 14px;
  color: #969799;
}

.fair-card-desc {
  display: -webkit-box;
  margin: 10px 0 0;
  overflow: hidden;
  font-size: 13px;
  line-height: 1.6;
  color: #646566;
  word-break: break-word;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
  line-clamp: 2;
}
</style>
