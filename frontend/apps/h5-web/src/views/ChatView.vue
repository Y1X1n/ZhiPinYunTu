<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { showToast } from 'vant';
import { getUser } from '@zpy/shared';
import {
  getConversationMessages,
  markConversationRead,
  sendConversationMessage,
} from '../api';
import type { ChatMessage, EntityId } from '../api';
import { formatDateTime, getErrorMessage } from '../utils/format';
import { goBackOr } from '../utils/navigation';

/**
 * 沟通聊天（`/h5/chat/:conversationId`，M2_CONTRACTS §4.2）：
 * - GET /api/application/conversations/{id}/messages?limit=50 初始最近 50 条（升序）；
 * - 保存 latestId 后 POST .../read；每 3 秒轮询 GET .../messages?afterId={latestId} 增量追加，
 *   有新消息时滚动到底并再次 POST .../read；
 * - 底部输入框 + 发送：POST .../messages {content}（空禁止、发送中 loading）→ 追加消息、更新 latestId、滚动到底；
 * - 消息气泡按当前用户 id 与 senderId 比较区分自己 / 对方；组件卸载清理轮询定时器；
 * - 顶部标题取 query `peer`（对方名称），缺省显示「沟通」。
 */
const POLL_INTERVAL = 3000;
const MAX_MESSAGE_LENGTH = 2000;

const route = useRoute();
const router = useRouter();

const conversationId = computed(() => String(route.params.conversationId ?? ''));

/** 顶部对方名称：由列表页通过 query `peer` 传入 */
const peerName = computed(() => {
  const raw = route.query.peer;
  if (typeof raw === 'string') {
    return raw.trim();
  }
  if (Array.isArray(raw) && typeof raw[0] === 'string') {
    return raw[0].trim();
  }
  return '';
});
const pageTitle = computed(() => peerName.value || '沟通');

/** 当前登录用户 id（用于区分自己 / 对方的消息气泡） */
const myUserId = (() => {
  const user = getUser();
  return user ? String(user.id) : '';
})();

const messages = ref<ChatMessage[]>([]);
const loading = ref(true);
const loadError = ref('');
const draft = ref('');
const sending = ref(false);
const latestId = ref<EntityId | null>(null);
const listRef = ref<HTMLElement | null>(null);

/** 已渲染消息 id 集合（轮询 / 发送响应可能重叠，按 id 去重） */
const knownIds = new Set<string>();
let pollTimer: ReturnType<typeof setInterval> | null = null;
let polling = false;
let disposed = false;

const canSend = computed(
  () => !loading.value && !loadError.value && !sending.value && draft.value.trim().length > 0,
);

function isOwnMessage(message: ChatMessage): boolean {
  return myUserId.length > 0 && String(message.senderId) === myUserId;
}

function appendMessages(list: ChatMessage[]): boolean {
  let added = false;
  for (const message of list) {
    if (!message || typeof message !== 'object') {
      continue;
    }
    const key =
      message.id === null || message.id === undefined ? '' : String(message.id);
    if (key && knownIds.has(key)) {
      continue;
    }
    if (key) {
      knownIds.add(key);
    }
    messages.value.push(message);
    added = true;
  }
  return added;
}

/** 依据响应 latestId（缺省回退为列表最后一条 id）更新增量游标 */
function updateLatestId(responseLatest: EntityId | null | undefined, list: ChatMessage[]): void {
  if (responseLatest !== null && responseLatest !== undefined && String(responseLatest) !== '') {
    latestId.value = responseLatest;
    return;
  }
  const last = list.length > 0 ? list[list.length - 1] : null;
  if (last && last.id !== null && last.id !== undefined && String(last.id) !== '') {
    latestId.value = last.id;
  }
}

async function scrollToBottom(): Promise<void> {
  await nextTick();
  const el = listRef.value;
  if (el) {
    el.scrollTop = el.scrollHeight;
  }
}

async function markRead(): Promise<void> {
  try {
    await markConversationRead(conversationId.value);
  } catch {
    // 已读回执失败不打断聊天，下次进入 / 收到新消息时会再次尝试
  }
}

function stopPolling(): void {
  if (pollTimer !== null) {
    clearInterval(pollTimer);
    pollTimer = null;
  }
}

function startPolling(): void {
  stopPolling();
  pollTimer = setInterval(() => {
    void pollOnce();
  }, POLL_INTERVAL);
}

async function pollOnce(): Promise<void> {
  if (disposed || polling || loading.value || loadError.value || !conversationId.value) {
    return;
  }
  polling = true;
  try {
    const result = await getConversationMessages(conversationId.value, {
      afterId: latestId.value,
      limit: 50,
    });
    if (disposed) {
      return;
    }
    const list = Array.isArray(result?.items) ? result.items : [];
    const added = appendMessages(list);
    updateLatestId(result?.latestId, list);
    if (added) {
      await scrollToBottom();
      void markRead();
    }
  } catch {
    // 轮询失败静默处理，等待下一次轮询
  } finally {
    polling = false;
  }
}

async function loadInitial(): Promise<void> {
  loading.value = true;
  loadError.value = '';
  stopPolling();
  if (!conversationId.value) {
    loading.value = false;
    loadError.value = '会话不存在';
    return;
  }
  try {
    const result = await getConversationMessages(conversationId.value, { limit: 50 });
    if (disposed) {
      return;
    }
    const list = Array.isArray(result?.items) ? result.items : [];
    messages.value = [];
    knownIds.clear();
    latestId.value = null;
    appendMessages(list);
    updateLatestId(result?.latestId, list);
    loading.value = false;
    await scrollToBottom();
    void markRead();
    startPolling();
  } catch (err) {
    if (disposed) {
      return;
    }
    loading.value = false;
    loadError.value = getErrorMessage(err, '消息加载失败，请稍后重试');
    showToast(loadError.value);
  }
}

async function onSend(): Promise<void> {
  if (!canSend.value) {
    return;
  }
  const content = draft.value.trim();
  if (!content) {
    return;
  }
  if (content.length > MAX_MESSAGE_LENGTH) {
    showToast(`消息内容不能超过 ${MAX_MESSAGE_LENGTH} 字`);
    return;
  }
  sending.value = true;
  try {
    const created = await sendConversationMessage(conversationId.value, content);
    if (disposed) {
      return;
    }
    draft.value = '';
    if (
      created &&
      typeof created === 'object' &&
      created.id !== null &&
      created.id !== undefined &&
      String(created.id) !== ''
    ) {
      appendMessages([created]);
      latestId.value = created.id;
      await scrollToBottom();
    } else {
      // 响应缺少消息体时回源拉取增量
      await pollOnce();
    }
  } catch (err) {
    showToast(getErrorMessage(err, '发送失败，请稍后重试'));
  } finally {
    sending.value = false;
  }
}

function goBack(): void {
  goBackOr(router, '/h5/messages');
}

onMounted(() => {
  void loadInitial();
});

onBeforeUnmount(() => {
  disposed = true;
  stopPolling();
});
</script>

<template>
  <div class="page-shell chat-page">
    <van-nav-bar :title="pageTitle" left-arrow safe-area-inset-top @click-left="goBack" />

    <div ref="listRef" class="chat-list">
      <div v-if="loading" class="state-block">
        <van-loading size="24px" vertical>加载中…</van-loading>
      </div>

      <div v-else-if="loadError" class="state-block">
        <p class="error-text">{{ loadError }}</p>
        <van-button size="small" round type="primary" plain @click="loadInitial">重试</van-button>
      </div>

      <van-empty v-else-if="messages.length === 0" description="暂无消息">
        <p class="chat-empty-tip">发送第一条消息，和 HR 聊聊吧</p>
      </van-empty>

      <div v-else class="bubble-list">
        <div
          v-for="(message, index) in messages"
          :key="`${String(message.id)}-${index}`"
          class="bubble-row"
          :class="{ own: isOwnMessage(message) }"
        >
          <div class="bubble">
            <p class="bubble-content">{{ message.content }}</p>
            <span class="bubble-time">{{ formatDateTime(message.createdAt) }}</span>
          </div>
        </div>
      </div>
    </div>

    <div class="chat-input-bar">
      <input
        v-model="draft"
        class="chat-input"
        type="text"
        :maxlength="MAX_MESSAGE_LENGTH"
        placeholder="输入消息…"
        enterkeyhint="send"
        @keyup.enter="onSend"
      />
      <van-button
        class="chat-send-btn"
        size="small"
        round
        type="primary"
        :loading="sending"
        :disabled="!canSend"
        @click="onSend"
      >
        发送
      </van-button>
    </div>
  </div>
</template>

<style scoped>
.chat-page {
  display: flex;
  flex-direction: column;
  height: calc(100vh - 72px);
  /* 刘海屏：tabbar 高度 = 50px + 安全区，输入栏紧贴 tabbar 上方 */
  height: calc(100vh - max(72px, calc(50px + env(safe-area-inset-bottom))));
  min-height: 0;
  padding-bottom: 0;
  background-color: #f7f8fa;
}

.chat-page > .van-nav-bar {
  flex-shrink: 0;
}

.chat-list {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  padding: 12px;
  -webkit-overflow-scrolling: touch;
}

.chat-empty-tip {
  margin: 0;
  font-size: 12px;
  color: #969799;
}

.bubble-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.bubble-row {
  display: flex;
  justify-content: flex-start;
}

.bubble-row.own {
  justify-content: flex-end;
}

.bubble {
  max-width: 78%;
  padding: 8px 12px;
  background-color: #ffffff;
  border-radius: 12px;
  box-shadow: 0 1px 2px rgba(0, 0, 0, 0.04);
}

.bubble-row.own .bubble {
  background-color: #1989fa;
}

.bubble-content {
  margin: 0;
  font-size: 14px;
  line-height: 1.6;
  color: #323233;
  white-space: pre-wrap;
  word-break: break-word;
}

.bubble-row.own .bubble-content {
  color: #ffffff;
}

.bubble-time {
  display: block;
  margin-top: 4px;
  font-size: 11px;
  color: #969799;
  text-align: right;
}

.bubble-row.own .bubble-time {
  color: rgba(255, 255, 255, 0.8);
}

.chat-input-bar {
  display: flex;
  flex-shrink: 0;
  align-items: center;
  gap: 8px;
  padding: 8px 12px;
  background-color: #ffffff;
  border-top: 1px solid #ebedf0;
}

.chat-input {
  flex: 1;
  min-width: 0;
  height: 36px;
  padding: 0 12px;
  font-family: inherit;
  font-size: 14px;
  color: #323233;
  background-color: #f7f8fa;
  border: 1px solid #ebedf0;
  border-radius: 18px;
  outline: none;
}

.chat-input:focus {
  border-color: #1989fa;
}

.chat-send-btn {
  flex-shrink: 0;
}
</style>
