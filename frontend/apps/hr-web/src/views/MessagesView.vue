<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import {
  fetchConversationMessages,
  fetchMyConversations,
  markConversationRead,
  sendConversationMessage,
} from '../api';
import type { ChatMessage, ConversationListItem } from '../api';
import ZpyEmpty from '../components/ZpyEmpty.vue';
import { formatCompactDateTime, formatDateTime, getErrorMessage } from '../utils/format';

/**
 * 消息 / 沟通页（HR-CAND-05）：
 * - 左：会话列表 GET /api/application/conversations/mine?page=1&pageSize=50（peerName / jobTitle /
 *   lastMessagePreview / 时间 / unreadCount 徽标），选中态高亮；
 * - 右：聊天窗：进入时 GET .../messages（无 afterId 取最近 50 条）→ 记录 latestId 并 POST .../read；
 *   每 3 秒按 afterId 增量轮询（无新消息不重复渲染），有新消息自动滚动到底并标已读；
 * - 底部输入框：Enter 发送 / Shift+Enter 换行，空内容禁止，发送中 loading；
 * - 支持 query conversationId 直达；切换会话重置轮询；组件卸载时清除定时器并丢弃在途响应。
 */
const POLL_INTERVAL_MS = 3000;
const PAGE_SIZE = 50;

const route = useRoute();
const router = useRouter();

const conversations = ref<ConversationListItem[]>([]);
const convLoading = ref(false);
const convLoaded = ref(false);
const convError = ref('');
const activeId = ref<number | null>(null);
const activeConversation = ref<ConversationListItem | null>(null);

const messages = ref<ChatMessage[]>([]);
const messagesLoading = ref(false);
const messagesError = ref('');
const latestId = ref<number | null>(null);
const messageListRef = ref<HTMLElement | null>(null);

const draft = ref('');
const sending = ref(false);

let pollTimer: ReturnType<typeof setInterval> | null = null;
let polling = false;
/** 会话切换 / 主动刷新 / 卸载时自增，用于丢弃过期异步响应 */
let sessionToken = 0;

const canSend = computed(() => draft.value.trim().length > 0 && !sending.value);

const chatTitle = computed(() => activeConversation.value?.peerName || '沟通对象');
const chatJobTitle = computed(() => activeConversation.value?.jobTitle || '');

function isHrMessage(message: ChatMessage): boolean {
  return String(message.senderRole || '').toUpperCase() === 'HR';
}

function parseConversationId(raw: unknown): number | null {
  const value = Array.isArray(raw) ? raw[0] : raw;
  if (typeof value !== 'string' && typeof value !== 'number') {
    return null;
  }
  const parsed = Number(value);
  return Number.isInteger(parsed) && parsed > 0 ? parsed : null;
}

function scrollToBottom(): void {
  const el = messageListRef.value;
  if (el) {
    el.scrollTop = el.scrollHeight;
  }
}

async function scrollToBottomAfterRender(): Promise<void> {
  await nextTick();
  scrollToBottom();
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
    void pollNewMessages();
  }, POLL_INTERVAL_MS);
}

function syncActiveConversation(): void {
  const id = activeId.value;
  if (id === null) {
    activeConversation.value = null;
    return;
  }
  const found = conversations.value.find((item) => item.id === id) ?? null;
  activeConversation.value =
    found ?? {
      id,
      applicationId: 0,
      jobTitle: null,
      peerName: null,
      lastMessagePreview: null,
      lastMessageAt: null,
      unreadCount: 0,
    };
}

/** 更新左侧会话预览与排序（新消息置顶），保持未读计数不变 */
function touchConversationPreview(conversationId: number, content: string, createdAt: string): void {
  const index = conversations.value.findIndex((item) => item.id === conversationId);
  if (index < 0) {
    return;
  }
  const updated: ConversationListItem = {
    ...conversations.value[index],
    lastMessagePreview: content.slice(0, 100),
    lastMessageAt: createdAt,
  };
  conversations.value.splice(index, 1);
  conversations.value.unshift(updated);
  if (activeId.value === conversationId) {
    activeConversation.value = updated;
  }
}

function clearUnreadLocally(conversationId: number): void {
  const target = conversations.value.find((item) => item.id === conversationId);
  if (target && target.unreadCount !== 0) {
    target.unreadCount = 0;
  }
  if (activeConversation.value?.id === conversationId && activeConversation.value.unreadCount !== 0) {
    activeConversation.value = { ...activeConversation.value, unreadCount: 0 };
  }
}

async function markReadSilently(conversationId: number, token: number): Promise<void> {
  try {
    await markConversationRead(conversationId);
    if (token !== sessionToken) {
      return;
    }
    clearUnreadLocally(conversationId);
  } catch {
    // 已读上报失败不阻塞聊天，收到新消息或下次进入会话时会再次上报
  }
}

async function loadConversations(silent = false): Promise<void> {
  if (!silent) {
    convLoading.value = true;
    convError.value = '';
  }
  try {
    const res = await fetchMyConversations({ page: 1, pageSize: PAGE_SIZE });
    conversations.value = Array.isArray(res.items) ? res.items : [];
    if (convError.value) {
      convError.value = '';
    }
    if (activeId.value !== null) {
      syncActiveConversation();
    }
  } catch (err) {
    if (!silent) {
      conversations.value = [];
      convError.value = getErrorMessage(err, '会话列表加载失败，请稍后重试');
      ElMessage.error(convError.value);
    }
  } finally {
    if (!silent) {
      convLoading.value = false;
      convLoaded.value = true;
    }
  }
}

async function reloadConversations(): Promise<void> {
  await loadConversations();
}

async function loadMessagesForActive(token: number): Promise<void> {
  const id = activeId.value;
  if (id === null) {
    return;
  }
  messagesLoading.value = true;
  messagesError.value = '';
  messages.value = [];
  latestId.value = null;
  try {
    const res = await fetchConversationMessages(id, { limit: PAGE_SIZE });
    if (token !== sessionToken) {
      return;
    }
    const items = Array.isArray(res.items) ? res.items : [];
    messages.value = items;
    const lastItemId = items.length > 0 ? items[items.length - 1].id : null;
    latestId.value = typeof res.latestId === 'number' ? res.latestId : lastItemId;
    await scrollToBottomAfterRender();
    if (token !== sessionToken) {
      return;
    }
    await markReadSilently(id, token);
  } catch (err) {
    if (token !== sessionToken) {
      return;
    }
    messagesError.value = getErrorMessage(err, '消息加载失败，请稍后重试');
    ElMessage.error(messagesError.value);
  } finally {
    if (token === sessionToken) {
      messagesLoading.value = false;
    }
  }
}

async function selectConversation(id: number): Promise<void> {
  if (activeId.value === id) {
    return;
  }
  sessionToken += 1;
  const token = sessionToken;
  stopPolling();
  polling = false;
  activeId.value = id;
  draft.value = '';
  syncActiveConversation();
  await loadMessagesForActive(token);
  if (token !== sessionToken) {
    return;
  }
  startPolling();
}

async function refreshActiveMessages(): Promise<void> {
  if (activeId.value === null) {
    return;
  }
  sessionToken += 1;
  const token = sessionToken;
  stopPolling();
  polling = false;
  await loadMessagesForActive(token);
  if (token !== sessionToken) {
    return;
  }
  startPolling();
}

async function pollNewMessages(): Promise<void> {
  const id = activeId.value;
  if (id === null || polling) {
    return;
  }
  const token = sessionToken;
  polling = true;
  try {
    const res = await fetchConversationMessages(id, {
      afterId: latestId.value ?? undefined,
      limit: PAGE_SIZE,
    });
    if (token !== sessionToken) {
      return;
    }
    const incoming = Array.isArray(res.items) ? res.items : [];
    const resLatest = typeof res.latestId === 'number' ? res.latestId : null;
    const known = new Set(messages.value.map((item) => item.id));
    const fresh = incoming.filter((item) => !known.has(item.id));
    if (fresh.length > 0) {
      messages.value = [...messages.value, ...fresh];
      const lastFresh = fresh[fresh.length - 1];
      latestId.value = Math.max(latestId.value ?? 0, resLatest ?? 0, lastFresh.id);
      touchConversationPreview(id, lastFresh.content, lastFresh.createdAt);
      await scrollToBottomAfterRender();
      if (token !== sessionToken) {
        return;
      }
      await markReadSilently(id, token);
    } else if (resLatest !== null && resLatest > (latestId.value ?? 0)) {
      latestId.value = resLatest;
    }
  } catch {
    // 轮询失败静默忽略，下一轮自动重试，避免每 3 秒弹出错误提示
  } finally {
    polling = false;
  }
}

function onSelectConversation(item: ConversationListItem): void {
  if (activeId.value === item.id) {
    return;
  }
  void selectConversation(item.id);
  void router.replace({ path: '/messages', query: { conversationId: String(item.id) } });
}

async function sendMessage(): Promise<void> {
  const id = activeId.value;
  const content = draft.value.trim();
  if (id === null || !content || sending.value) {
    return;
  }
  const token = sessionToken;
  sending.value = true;
  try {
    const created = await sendConversationMessage(id, content);
    touchConversationPreview(id, created.content, created.createdAt);
    if (token === sessionToken) {
      const known = new Set(messages.value.map((item) => item.id));
      if (!known.has(created.id)) {
        messages.value = [...messages.value, created];
      }
      latestId.value = Math.max(latestId.value ?? 0, created.id ?? 0);
      draft.value = '';
      await scrollToBottomAfterRender();
    }
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '消息发送失败，请稍后重试'));
  } finally {
    sending.value = false;
  }
}

function onInputKeydown(event: KeyboardEvent): void {
  if (event.key !== 'Enter' || event.shiftKey || event.isComposing) {
    return;
  }
  event.preventDefault();
  void sendMessage();
}

watch(
  () => route.query.conversationId,
  (value) => {
    const id = parseConversationId(value);
    if (id !== null && id !== activeId.value) {
      void selectConversation(id);
    }
  },
);

onMounted(async () => {
  await loadConversations();
  const queryId = parseConversationId(route.query.conversationId);
  if (queryId !== null) {
    await selectConversation(queryId);
  }
});

onBeforeUnmount(() => {
  sessionToken += 1;
  stopPolling();
  polling = false;
});
</script>

<template>
  <div class="messages-page">
    <div class="page-head">
      <div class="page-head-main">
        <h2 class="page-head-title zpy-display">消息沟通</h2>
        <p class="page-head-desc">与候选人沟通面试安排与招聘进展，新消息自动同步</p>
      </div>
    </div>

    <div class="chat-layout">
      <aside class="conversation-panel zpy-card">
        <div class="panel-header">
          <span class="panel-title">沟通会话</span>
          <el-button link type="primary" size="small" :loading="convLoading" @click="reloadConversations">
            刷新
          </el-button>
        </div>
        <div class="conversation-list" v-loading="convLoading">
          <div v-if="convError && !convLoading" class="list-state">
            <ZpyEmpty compact title="会话列表加载失败" :size="32">
              <el-button size="small" @click="reloadConversations">重新加载</el-button>
            </ZpyEmpty>
          </div>
          <ZpyEmpty
            v-else-if="convLoaded && conversations.length === 0"
            compact
            description="暂无沟通会话"
            :size="32"
          />
          <template v-else>
            <div
              v-for="item in conversations"
              :key="item.id"
              class="conversation-item"
              :class="{ 'is-active': item.id === activeId }"
              @click="onSelectConversation(item)"
            >
              <div class="conversation-top">
                <span class="conversation-peer" :title="item.peerName || ''">
                  {{ item.peerName || '未命名候选人' }}
                </span>
                <el-badge
                  v-if="item.unreadCount > 0"
                  :value="item.unreadCount"
                  :max="99"
                  class="unread-badge"
                />
              </div>
              <div class="conversation-job" :title="item.jobTitle || ''">
                {{ item.jobTitle || '未知职位' }}
              </div>
              <div class="conversation-bottom">
                <span class="conversation-preview">{{ item.lastMessagePreview || '暂无消息' }}</span>
                <span class="conversation-time">{{ formatCompactDateTime(item.lastMessageAt) }}</span>
              </div>
            </div>
          </template>
        </div>
      </aside>

      <section class="chat-panel zpy-card">
        <template v-if="activeId !== null">
          <div class="chat-header">
            <div class="chat-peer">
              <span class="chat-peer-name">{{ chatTitle }}</span>
              <span v-if="chatJobTitle" class="chat-job">{{ chatJobTitle }}</span>
            </div>
            <el-button link type="primary" size="small" @click="refreshActiveMessages">
              刷新消息
            </el-button>
          </div>

          <div ref="messageListRef" class="chat-messages" v-loading="messagesLoading">
            <div v-if="messagesError && !messagesLoading" class="chat-error">
              <ZpyEmpty compact title="消息加载失败" :description="messagesError" :size="36">
                <el-button type="primary" size="small" @click="refreshActiveMessages">
                  重新加载
                </el-button>
              </ZpyEmpty>
            </div>
            <template v-else>
              <ZpyEmpty
                v-if="messages.length === 0 && !messagesLoading"
                compact
                description="暂无消息，发送第一条消息开始沟通"
                :size="36"
              />
              <div
                v-for="msg in messages"
                :key="msg.id"
                class="message-row"
                :class="{ 'is-mine': isHrMessage(msg) }"
              >
                <div class="message-bubble">
                  <div class="message-content">{{ msg.content }}</div>
                  <div class="message-time zpy-num">{{ formatDateTime(msg.createdAt) }}</div>
                </div>
              </div>
            </template>
          </div>

          <div class="chat-input-area">
            <el-input
              v-model="draft"
              type="textarea"
              :rows="3"
              resize="none"
              maxlength="2000"
              placeholder="输入消息内容，Enter 发送，Shift+Enter 换行"
              @keydown="onInputKeydown"
            />
            <div class="chat-input-actions">
              <span class="input-hint">Enter 发送 · Shift+Enter 换行</span>
              <el-button type="primary" :loading="sending" :disabled="!canSend" @click="sendMessage">
                发送
              </el-button>
            </div>
          </div>
        </template>
        <div v-else class="chat-placeholder">
          <ZpyEmpty description="请选择左侧会话开始沟通" :size="40" />
        </div>
      </section>
    </div>
  </div>
</template>

<style scoped>
.messages-page {
  display: flex;
  flex-direction: column;
  gap: 20px;
  height: calc(100vh - 120px);
  min-height: 520px;
}

.messages-page .page-head {
  flex: none;
  margin-bottom: 0;
}

.chat-layout {
  display: flex;
  flex: 1;
  gap: 16px;
  min-height: 0;
}

.conversation-panel {
  display: flex;
  flex: none;
  flex-direction: column;
  width: 320px;
  overflow: hidden;
}

.panel-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 14px 16px;
  border-bottom: 1px solid var(--zpy-line);
}

.panel-title {
  font-size: 15px;
  font-weight: 500;
  color: var(--zpy-ink);
}

.conversation-list {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
}

.list-state {
  padding: 8px 0;
}

.conversation-item {
  padding: 12px 16px;
  cursor: pointer;
  border-bottom: 1px solid var(--zpy-line);
  border-left: 2px solid transparent;
  transition:
    background-color var(--zpy-dur-fast) var(--zpy-ease),
    border-color var(--zpy-dur-fast) var(--zpy-ease);
}

.conversation-item:last-child {
  border-bottom: none;
}

.conversation-item:hover {
  background-color: var(--zpy-surface-2);
}

.conversation-item.is-active {
  background-color: var(--zpy-accent-soft);
  border-left-color: var(--zpy-accent);
}

.conversation-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.conversation-peer {
  overflow: hidden;
  font-size: 14px;
  font-weight: 500;
  color: var(--zpy-ink);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.unread-badge {
  flex-shrink: 0;
}

.unread-badge :deep(.el-badge__content) {
  font-family: var(--zpy-font-mono);
  background-color: var(--zpy-accent);
  border: none;
}

.conversation-job {
  margin-top: 4px;
  overflow: hidden;
  font-size: 12px;
  color: var(--zpy-ink-3);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.conversation-bottom {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-top: 6px;
}

.conversation-preview {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  font-size: 12px;
  color: var(--zpy-ink-2);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.conversation-time {
  flex-shrink: 0;
  font-size: 11px;
  color: var(--zpy-ink-3);
}

.chat-panel {
  display: flex;
  flex: 1;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  overflow: hidden;
}

.chat-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 14px 16px;
  border-bottom: 1px solid var(--zpy-line);
}

.chat-peer {
  display: flex;
  align-items: baseline;
  gap: 10px;
  min-width: 0;
}

.chat-peer-name {
  font-size: 15px;
  font-weight: 500;
  color: var(--zpy-ink);
}

.chat-job {
  overflow: hidden;
  font-size: 12px;
  color: var(--zpy-ink-3);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.chat-messages {
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: 12px;
  min-height: 0;
  padding: 16px;
  overflow-y: auto;
  background-color: var(--zpy-surface-2);
}

.chat-error {
  padding: 8px 0;
}

.message-row {
  display: flex;
  justify-content: flex-start;
}

.message-row.is-mine {
  justify-content: flex-end;
}

.message-bubble {
  max-width: 70%;
  padding: 8px 12px;
  background-color: var(--zpy-surface);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.message-row.is-mine .message-bubble {
  background-color: var(--zpy-accent-soft);
  border-color: var(--zpy-accent-line);
}

.message-content {
  font-size: 13px;
  line-height: 1.7;
  color: var(--zpy-ink);
  white-space: pre-wrap;
  word-break: break-word;
}

.message-time {
  margin-top: 4px;
  font-size: 11px;
  color: var(--zpy-ink-3);
  text-align: right;
}

.chat-input-area {
  padding: 12px 16px;
  background-color: var(--zpy-surface);
  border-top: 1px solid var(--zpy-line);
}

.chat-input-actions {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-top: 8px;
}

.input-hint {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.chat-placeholder {
  display: flex;
  flex: 1;
  align-items: center;
  justify-content: center;
}

@media (max-width: 1100px) {
  .messages-page {
    height: calc(100vh - 108px);
  }
}
</style>
