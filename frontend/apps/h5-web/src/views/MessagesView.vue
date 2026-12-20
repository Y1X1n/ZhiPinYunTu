<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { showToast } from 'vant';
import {
  getMyConversations,
  getNotifications,
  getUnreadCount,
  markAllNotificationsRead,
  markNotificationRead,
} from '../api';
import type { ConversationItem, NotificationItem } from '../api';
import { formatDateTime, getErrorMessage, toText } from '../utils/format';

/**
 * 消息中心（`/h5/messages`）：
 * - M2 顶部「沟通会话」区：GET /api/application/conversations/mine?page=1&pageSize=20，
 *   展示 peerName、jobTitle、lastMessagePreview、时间、unreadCount 徽标，点击进入 `/h5/chat/:id`；
 * - 站内信（M1 原有）：顶部未读数（GET /api/notify/notifications/unread-count）+「全部已读」
 *   （POST read-all 后刷新）；列表 GET /api/notify/notifications?page=&pageSize=20；
 *   点击单条 POST /api/notify/notifications/{id}/read 并标记已读。
 */
const PAGE_SIZE = 20;
const CONVERSATION_PAGE_SIZE = 20;

const router = useRouter();

const conversations = ref<ConversationItem[]>([]);
const conversationsLoading = ref(true);
const conversationsError = ref('');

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

async function loadConversations(): Promise<void> {
  conversationsLoading.value = true;
  conversationsError.value = '';
  try {
    const result = await getMyConversations({ page: 1, pageSize: CONVERSATION_PAGE_SIZE });
    conversations.value = Array.isArray(result.items) ? result.items : [];
  } catch (err) {
    conversations.value = [];
    conversationsError.value = getErrorMessage(err, '沟通会话加载失败，请稍后重试');
    showToast(conversationsError.value);
  } finally {
    conversationsLoading.value = false;
  }
}

function conversationPeer(item: ConversationItem): string {
  return toText(item.peerName) || toText(item.companyName) || 'HR';
}

function unreadOf(item: ConversationItem): number {
  const count = item.unreadCount;
  return typeof count === 'number' && count > 0 ? count : 0;
}

function unreadBadge(count: number): string {
  return count > 99 ? '99+' : String(count);
}

function openChat(item: ConversationItem): void {
  const peer = toText(item.peerName) || toText(item.companyName);
  if (peer) {
    void router.push({ path: `/h5/chat/${item.id}`, query: { peer } });
  } else {
    void router.push(`/h5/chat/${item.id}`);
  }
}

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
  void loadConversations();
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

    <!-- M2 沟通会话区 -->
    <section class="conversation-section">
      <h2 class="section-heading">沟通会话</h2>

      <div v-if="conversationsLoading" class="conversation-state">
        <van-loading size="18px">加载中…</van-loading>
      </div>

      <div v-else-if="conversationsError" class="conversation-state">
        <span class="conversation-error">{{ conversationsError }}</span>
        <van-button size="mini" round plain type="primary" @click="loadConversations">
          重试
        </van-button>
      </div>

      <p v-else-if="conversations.length === 0" class="conversation-empty">暂无沟通会话</p>

      <div v-else class="conversation-list">
        <article
          v-for="conv in conversations"
          :key="conv.id"
          class="conversation-card"
          role="button"
          tabindex="0"
          @click="openChat(conv)"
          @keyup.enter="openChat(conv)"
        >
          <div class="conversation-avatar" aria-hidden="true">
            {{ conversationPeer(conv).slice(0, 1) }}
          </div>
          <div class="conversation-main">
            <div class="conversation-head">
              <span class="conversation-peer">{{ conversationPeer(conv) }}</span>
              <span class="conversation-time">
                {{ conv.lastMessageAt ? formatDateTime(conv.lastMessageAt) : '' }}
              </span>
            </div>
            <p v-if="toText(conv.jobTitle)" class="conversation-job">{{ conv.jobTitle }}</p>
            <div class="conversation-foot">
              <span class="conversation-preview">
                {{ toText(conv.lastMessagePreview) || '暂无消息' }}
              </span>
              <span v-if="unreadOf(conv) > 0" class="conversation-unread">
                {{ unreadBadge(unreadOf(conv)) }}
              </span>
            </div>
          </div>
        </article>
      </div>
    </section>

    <!-- 站内信列表（M1 原有） -->
    <section class="notice-section">
      <h2 class="section-heading notice-heading">站内信</h2>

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
    </section>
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

.section-heading {
  margin: 0 0 8px;
  font-size: 15px;
  font-weight: 600;
  color: #323233;
}

.conversation-section {
  padding: 12px 12px 2px;
}

.conversation-state {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 10px;
  padding: 12px 0 16px;
  font-size: 13px;
  color: #969799;
}

.conversation-error {
  font-size: 13px;
  color: #ee0a24;
}

.conversation-empty {
  margin: 0;
  padding: 12px 0 16px;
  font-size: 13px;
  color: #969799;
  text-align: center;
}

.conversation-card {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  margin-bottom: 8px;
  padding: 12px;
  background-color: #ffffff;
  border-radius: 10px;
  cursor: pointer;
}

.conversation-card:active {
  background-color: #f2f3f5;
}

.conversation-avatar {
  display: flex;
  flex-shrink: 0;
  align-items: center;
  justify-content: center;
  width: 38px;
  height: 38px;
  font-size: 16px;
  font-weight: 600;
  color: #ffffff;
  background: linear-gradient(135deg, #1989fa 0%, #5aa9ff 100%);
  border-radius: 50%;
}

.conversation-main {
  flex: 1;
  min-width: 0;
}

.conversation-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 8px;
}

.conversation-peer {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  font-size: 15px;
  font-weight: 600;
  color: #323233;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.conversation-time {
  flex-shrink: 0;
  font-size: 11px;
  color: #969799;
}

.conversation-job {
  margin: 3px 0 0;
  overflow: hidden;
  font-size: 12px;
  color: #969799;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.conversation-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-top: 4px;
}

.conversation-preview {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  font-size: 13px;
  color: #646566;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.conversation-unread {
  flex-shrink: 0;
  min-width: 18px;
  height: 18px;
  padding: 0 5px;
  font-size: 11px;
  line-height: 18px;
  color: #ffffff;
  text-align: center;
  background-color: #ee0a24;
  border-radius: 9px;
}

.notice-section {
  padding-top: 6px;
}

.notice-heading {
  padding: 6px 12px 0;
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
