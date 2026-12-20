<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { showToast } from 'vant';
import {
  getNotifications,
  getUnreadCount,
  markAllNotificationsRead,
  markNotificationRead,
} from '../api';
import type { NotificationItem } from '../api';
import { formatDateTime, getErrorMessage, toText } from '../utils/format';

/**
 * 消息中心（`/h5/messages`）：
 * - 顶部未读数（GET /api/notify/notifications/unread-count）+「全部已读」（POST read-all 后刷新）；
 * - 列表 GET /api/notify/notifications?page=&pageSize=20（标题、内容、时间、未读红点）；
 * - 点击单条 POST /api/notify/notifications/{id}/read 并标记已读。
 */
const PAGE_SIZE = 20;

const items = ref<NotificationItem[]>([]);
const total = ref(0);
const page = ref(1);
const unreadCount = ref(0);
const loading = ref(true);
const loadingMore = ref(false);
const markingAll = ref(false);
const errorMessage = ref('');

/** 正在提交已读的单条 id（避免重复点击） */
const readingIds = new Set<string>();

const hasMore = computed(() => items.value.length < total.value);

async function loadFirstPage(): Promise<void> {
  loading.value = true;
  errorMessage.value = '';
  try {
    const [listOutcome, countOutcome] = await Promise.allSettled([
      getNotifications({ page: 1, pageSize: PAGE_SIZE }),
      getUnreadCount(),
    ]);
    if (listOutcome.status === 'rejected') {
      throw listOutcome.reason;
    }
    const result = listOutcome.value;
    const list = Array.isArray(result.items) ? result.items : [];
    items.value = list;
    total.value = typeof result.total === 'number' ? result.total : list.length;
    page.value = typeof result.page === 'number' && result.page > 0 ? result.page : 1;
    if (countOutcome.status === 'fulfilled') {
      const count = countOutcome.value?.count;
      unreadCount.value = typeof count === 'number' ? count : 0;
    }
  } catch (err) {
    items.value = [];
    total.value = 0;
    errorMessage.value = getErrorMessage(err, '消息加载失败，请稍后重试');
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
    const result = await getNotifications({ page: nextPage, pageSize: PAGE_SIZE });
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

async function onNotificationClick(item: NotificationItem): Promise<void> {
  if (item.isRead) {
    return;
  }
  const key = String(item.id);
  if (readingIds.has(key)) {
    return;
  }
  readingIds.add(key);
  try {
    await markNotificationRead(item.id);
    const index = items.value.findIndex((entry) => String(entry.id) === key);
    if (index >= 0) {
      const target = items.value[index];
      if (target) {
        items.value[index] = { ...target, isRead: true };
      }
    }
    unreadCount.value = Math.max(0, unreadCount.value - 1);
  } catch (err) {
    showToast(getErrorMessage(err, '标记已读失败，请稍后重试'));
  } finally {
    readingIds.delete(key);
  }
}

async function onReadAll(): Promise<void> {
  if (markingAll.value) {
    return;
  }
  markingAll.value = true;
  try {
    await markAllNotificationsRead();
    showToast('已全部标为已读');
    // 重新拉取列表与未读数，保证与服务端状态一致
    await loadFirstPage();
  } catch (err) {
    showToast(getErrorMessage(err, '操作失败，请稍后重试'));
  } finally {
    markingAll.value = false;
  }
}

onMounted(() => {
  void loadFirstPage();
});
</script>

<template>
  <div class="page-shell messages-page">
    <header class="messages-header">
      <div class="messages-header-row">
        <h1 class="page-title">消息中心</h1>
        <van-button
          size="small"
          round
          plain
          type="primary"
          :loading="markingAll"
          :disabled="unreadCount === 0 || loading"
          @click="onReadAll"
        >
          全部已读
        </van-button>
      </div>
      <p class="messages-unread">
        未读消息 <span class="messages-unread-count">{{ unreadCount }}</span> 条
      </p>
    </header>

    <div v-if="loading" class="state-block">
      <van-loading size="24px" vertical>加载中…</van-loading>
    </div>

    <div v-else-if="errorMessage" class="state-block">
      <p class="error-text">{{ errorMessage }}</p>
      <van-button size="small" round type="primary" plain @click="loadFirstPage">重试</van-button>
    </div>

    <van-empty v-else-if="items.length === 0" description="暂无消息" />

    <div v-else class="message-list">
      <article
        v-for="item in items"
        :key="item.id"
        class="message-card"
        :class="{ unread: !item.isRead }"
        role="button"
        tabindex="0"
        @click="onNotificationClick(item)"
        @keyup.enter="onNotificationClick(item)"
      >
        <div class="message-head">
          <span class="message-dot" :class="{ visible: !item.isRead }" aria-hidden="true" />
          <h2 class="message-title">{{ item.title }}</h2>
          <span class="message-time">{{ formatDateTime(item.createdAt) }}</span>
        </div>
        <p v-if="toText(item.content)" class="message-content">{{ item.content }}</p>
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
.messages-header {
  padding: 16px 16px 12px;
  background-color: #ffffff;
  border-bottom: 1px solid #f2f3f5;
}

.messages-header-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.messages-unread {
  margin: 8px 0 0;
  font-size: 13px;
  color: #646566;
}

.messages-unread-count {
  font-weight: 700;
  color: #ee0a24;
}

.message-list {
  padding: 12px 12px 4px;
}

.message-card {
  margin-bottom: 10px;
  padding: 12px 14px;
  background-color: #ffffff;
  border-radius: 10px;
  cursor: pointer;
}

.message-card.unread {
  box-shadow: inset 3px 0 0 #ee0a24;
}

.message-card:active {
  background-color: #f7f8fa;
}

.message-head {
  display: flex;
  align-items: center;
  gap: 6px;
}

.message-dot {
  flex-shrink: 0;
  width: 8px;
  height: 8px;
  background-color: transparent;
  border-radius: 50%;
}

.message-dot.visible {
  background-color: #ee0a24;
}

.message-title {
  flex: 1;
  min-width: 0;
  margin: 0;
  overflow: hidden;
  font-size: 15px;
  font-weight: 400;
  color: #646566;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.message-card.unread .message-title {
  font-weight: 600;
  color: #323233;
}

.message-time {
  flex-shrink: 0;
  font-size: 12px;
  color: #969799;
}

.message-content {
  margin: 8px 0 0 14px;
  font-size: 13px;
  line-height: 1.6;
  color: #646566;
  white-space: pre-wrap;
  word-break: break-word;
}
</style>
