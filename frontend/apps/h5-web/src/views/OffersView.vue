<script setup lang="ts">
import { onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { showToast } from 'vant';
import { ApiError } from '@zpy/shared';
import { getMyOffers } from '../api';
import type { OfferDetail } from '../api';
import { offerStatusLabel, offerStatusTagType } from '../utils/constants';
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
  <div class="offers-page">
    <van-nav-bar title="我的 Offer" left-arrow @click-left="router.push('/h5/me')" />

    <div v-if="loading" class="state-box">
      <van-loading size="24">加载中...</van-loading>
    </div>
    <div v-else-if="errorMessage" class="state-box">
      <p class="state-text">{{ errorMessage }}</p>
      <van-button size="small" type="primary" @click="load(true)">重试</van-button>
    </div>
    <van-empty v-else-if="items.length === 0" description="暂无 Offer" />
    <template v-else>
      <van-list
        :loading="loadingMore"
        :finished="isFinished()"
        finished-text="没有更多了"
        @load="loadMore"
      >
        <div
          v-for="item in items"
          :key="String(item.id)"
          class="offer-card"
          @click="openDetail(item)"
        >
          <div class="offer-head">
            <span class="offer-position">{{ toText(item.position) }}</span>
            <van-tag :type="offerStatusTagType(item.status)" size="medium">
              {{ offerStatusLabel(item.status) }}
            </van-tag>
          </div>
          <p class="offer-company">{{ toText(item.companyName) }} · {{ toText(item.jobTitle) }}</p>
          <p class="offer-meta">有效期至：{{ formatDateTime(item.validUntil) }}</p>
          <p class="offer-meta">发放时间：{{ formatDateTime(item.sentAt) }}</p>
        </div>
      </van-list>
    </template>
  </div>
</template>

<style scoped>
.offers-page {
  min-height: 100%;
  background: var(--zpy-page-bg, #f7f8fa);
  padding-bottom: 24px;
}

.state-box {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12px;
  padding: 48px 16px;
}

.state-text {
  margin: 0;
  color: #969799;
  font-size: 14px;
}

.offer-card {
  background: #fff;
  margin: 12px 12px 0;
  padding: 14px;
  border-radius: 10px;
}

.offer-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.offer-position {
  font-size: 16px;
  font-weight: 600;
  color: #323233;
}

.offer-company {
  margin: 6px 0 4px;
  font-size: 13px;
  color: #646566;
}

.offer-meta {
  margin: 2px 0 0;
  font-size: 12px;
  color: #969799;
}
</style>
