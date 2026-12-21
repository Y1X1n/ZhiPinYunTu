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
import ZpyEmpty from '../components/ZpyEmpty.vue';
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
        <h1 class="page-title zpy-display">消息中心</h1>
        <van-button
          class="quiet-btn"
          size="small"
          plain
          :loading="markingAll"
          :disabled="unreadCount === 0 || loading"
          @click="onReadAll"
        >
          全部已读
        </van-button>
      </div>
      <p class="messages-unread">
        未读消息 <span class="messages-unread-count zpy-num">{{ unreadCount }}</span> 条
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
        <van-button class="quiet-btn" size="mini" plain type="primary" @click="loadConversations">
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
              <span class="conversation-time zpy-num">
                {{ conv.lastMessageAt ? formatDateTime(conv.lastMessageAt) : '' }}
              </span>
            </div>
            <p v-if="toText(conv.jobTitle)" class="conversation-job">{{ conv.jobTitle }}</p>
            <div class="conversation-foot">
              <span class="conversation-preview">
                {{ toText(conv.lastMessagePreview) || '暂无消息' }}
              </span>
              <span v-if="unreadOf(conv) > 0" class="conversation-unread zpy-num">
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
        <van-button class="quiet-btn" size="small" plain type="primary" @click="loadFirstPage">
          重试
        </van-button>
      </div>

      <ZpyEmpty
        v-else-if="items.length === 0"
        description="暂无消息"
        tip="系统通知与招聘进展会显示在这里"
      />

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
            <span class="message-time zpy-num">{{ formatDateTime(item.createdAt) }}</span>
          </div>
          <p v-if="toText(item.content)" class="message-content">{{ item.content }}</p>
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
    </section>
  </div>
</template>

<style scoped>
.messages-header {
  padding: 20px 20px 4px;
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
  color: var(--zpy-ink-2);
}

.messages-unread-count {
  font-size: 15px;
  font-weight: 600;
  color: var(--zpy-accent);
}

.section-heading {
  margin: 0 4px 12px;
  font-size: 16px;
  font-weight: 600;
  line-height: 1.4;
  color: var(--zpy-ink);
}

.conversation-section {
  padding: 16px 16px 0;
}

.conversation-state {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 12px;
  padding: 8px 0 16px;
  font-size: 13px;
  color: var(--zpy-ink-3);
}

.conversation-error {
  font-size: 13px;
  color: var(--zpy-danger);
}

.conversation-empty {
  margin: 0;
  padding: 8px 0 16px;
  font-size: 13px;
  color: var(--zpy-ink-3);
  text-align: center;
}

.conversation-card {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  margin-bottom: 12px;
  padding: 16px;
  cursor: pointer;
  background-color: var(--zpy-surface);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius-lg);
  transition:
    background-color var(--zpy-dur-fast) var(--zpy-ease),
    border-color var(--zpy-dur-fast) var(--zpy-ease);
}

@media (hover: hover) {
  .conversation-card:hover {
    background-color: var(--zpy-surface-2);
    border-color: var(--zpy-line-strong);
  }
}

.conversation-card:active {
  background-color: var(--zpy-surface-3);
}

.conversation-avatar {
  display: flex;
  flex-shrink: 0;
  align-items: center;
  justify-content: center;
  width: 40px;
  height: 40px;
  font-size: 15px;
  font-weight: 600;
  color: var(--zpy-accent);
  background-color: var(--zpy-accent-soft);
  border-radius: var(--zpy-radius);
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
  color: var(--zpy-ink);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.conversation-time {
  flex-shrink: 0;
  font-size: 11px;
  color: var(--zpy-ink-3);
}

.conversation-job {
  margin: 2px 0 0;
  overflow: hidden;
  font-size: 12px;
  color: var(--zpy-ink-3);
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
  color: var(--zpy-ink-2);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.conversation-unread {
  display: inline-flex;
  flex-shrink: 0;
  align-items: center;
  justify-content: center;
  min-width: 18px;
  height: 18px;
  padding: 0 5px;
  font-size: 11px;
  line-height: 1;
  color: var(--zpy-surface);
  text-align: center;
  background-color: var(--zpy-accent);
  border-radius: var(--zpy-radius-sm);
}

.notice-section {
  padding: 20px 16px 0;
}

.message-list {
  padding: 0;
}

.message-card {
  margin-bottom: 12px;
  padding: 16px;
  cursor: pointer;
  background-color: var(--zpy-surface);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius-lg);
  transition:
    background-color var(--zpy-dur-fast) var(--zpy-ease),
    border-color var(--zpy-dur-fast) var(--zpy-ease);
}

@media (hover: hover) {
  .message-card:hover {
    background-color: var(--zpy-surface-2);
    border-color: var(--zpy-line-strong);
  }
}

.message-card:active {
  background-color: var(--zpy-surface-3);
}

.message-head {
  display: flex;
  align-items: center;
  gap: 6px;
}

.message-dot {
  flex-shrink: 0;
  width: 6px;
  height: 6px;
  background-color: transparent;
  border-radius: 50%;
}

.message-dot.visible {
  background-color: var(--zpy-accent);
}

.message-title {
  flex: 1;
  min-width: 0;
  margin: 0;
  overflow: hidden;
  font-size: 15px;
  font-weight: 400;
  line-height: 1.5;
  color: var(--zpy-ink-2);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.message-card.unread .message-title {
  font-weight: 600;
  color: var(--zpy-ink);
}

.message-time {
  flex-shrink: 0;
  font-size: 11px;
  color: var(--zpy-ink-3);
}

.message-content {
  margin: 8px 0 0 12px;
  font-size: 13px;
  line-height: 1.6;
  color: var(--zpy-ink-2);
  white-space: pre-wrap;
  word-break: break-word;
}
</style>
