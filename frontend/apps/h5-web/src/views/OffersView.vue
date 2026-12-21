<script setup lang="ts">
import { onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { showToast } from 'vant';
import { ApiError } from '@zpy/shared';
import { getMyOffers } from '../api';
import type { OfferDetail } from '../api';
import ZpyEmpty from '../components/ZpyEmpty.vue';
import { offerStatusLabel, offerStatusTagType, softTagTone } from '../utils/constants';
import { formatDateTime, getErrorMessage, toText } from '../utils/format';

/**
 * 我的 Offer 列表（`/h5/offers`，M2_CONTRACTS §1.4）：
 * 候选人查看本人全部 Offer 的入口页 —— GET /api/application/offers/mine，点击进入 `/h5/offers/:id`。
 */
const router = useRouter();

const items = ref<OfferDetail[]>([]);
const page = ref(1);
const pageSize = 10;
const total = ref(0);
const loading = ref(false);
const loadingMore = ref(false);
const errorMessage = ref('');

function isFinished(): boolean {
  return items.value.length >= total.value;
}

async function load(reset: boolean): Promise<void> {
  if (loading.value || loadingMore.value) {
    return;
  }
  if (reset) {
    page.value = 1;
    loading.value = true;
    errorMessage.value = '';
  } else {
    loadingMore.value = true;
  }
  try {
    const res = await getMyOffers({ page: page.value, pageSize });
    const list = res.items ?? [];
    total.value = res.total ?? 0;
    items.value = reset ? list : [...items.value, ...list];
  } catch (error) {
    const message = error instanceof ApiError ? error.message : getErrorMessage(error, '加载 Offer 失败');
    if (reset) {
      errorMessage.value = message;
    } else {
      showToast(message);
      page.value = Math.max(1, page.value - 1);
    }
  } finally {
    loading.value = false;
    loadingMore.value = false;
  }
}

function loadMore(): void {
  if (isFinished()) {
    return;
  }
  page.value += 1;
  void load(false);
}

function openDetail(item: OfferDetail): void {
  router.push(`/h5/offers/${item.id}`);
}

onMounted(() => {
  void load(true);
});
</script>

<template>
  <div class="page-shell offers-page">
    <van-nav-bar
      title="我的 Offer"
      left-arrow
      safe-area-inset-top
      @click-left="router.push('/h5/me')"
    />

    <div v-if="loading" class="state-block">
      <van-loading size="24px" vertical>加载中…</van-loading>
    </div>

    <div v-else-if="errorMessage" class="state-block">
      <p class="error-text">{{ errorMessage }}</p>
      <van-button class="quiet-btn" size="small" plain type="primary" @click="load(true)">
        重试
      </van-button>
    </div>

    <ZpyEmpty
      v-else-if="items.length === 0"
      description="暂无 Offer"
      tip="企业发放 Offer 后会显示在这里"
    />

    <template v-else>
      <van-list
        class="offers-list"
        :loading="loadingMore"
        :finished="isFinished()"
        finished-text="没有更多了"
        @load="loadMore"
      >
        <article
          v-for="item in items"
          :key="String(item.id)"
          class="offer-card"
          role="button"
          tabindex="0"
          @click="openDetail(item)"
          @keyup.enter="openDetail(item)"
        >
          <div class="offer-head">
            <span class="offer-position">{{ toText(item.position) }}</span>
            <span class="soft-tag" :class="softTagTone(offerStatusTagType(item.status))">
              {{ offerStatusLabel(item.status) }}
            </span>
          </div>
          <p class="offer-company">{{ toText(item.companyName) }} · {{ toText(item.jobTitle) }}</p>
          <p class="offer-meta">
            有效期至：<span class="zpy-num">{{ formatDateTime(item.validUntil) }}</span>
          </p>
          <p class="offer-meta">
            发放时间：<span class="zpy-num">{{ formatDateTime(item.sentAt) }}</span>
          </p>
        </article>
      </van-list>
    </template>
  </div>
</template>

<style scoped>
.offers-page {
  padding-bottom: 24px;
}

.offers-list {
  padding-top: 16px;
}

.offers-list :deep(.van-list__finished-text),
.offers-list :deep(.van-list__loading-text) {
  padding: 8px 0 12px;
}

.offer-card {
  margin: 0 16px 12px;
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
  .offer-card:hover {
    background-color: var(--zpy-surface-2);
    border-color: var(--zpy-line-strong);
  }
}

.offer-card:active {
  background-color: var(--zpy-surface-3);
}

.offer-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.offer-position {
  flex: 1;
  min-width: 0;
  font-size: 16px;
  font-weight: 600;
  line-height: 1.4;
  color: var(--zpy-ink);
  word-break: break-word;
}

.offer-company {
  margin: 8px 0 0;
  font-size: 13px;
  color: var(--zpy-ink-2);
}

.offer-meta {
  margin: 4px 0 0;
  font-size: 12px;
  line-height: 1.6;
  color: var(--zpy-ink-3);
}

.offer-meta:first-of-type {
  margin-top: 12px;
}
</style>
