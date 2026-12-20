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
    <div class="chat-layout">
      <aside class="conversation-panel">
        <div class="panel-header">
          <span class="panel-title">沟通会话</span>
          <el-button link type="primary" size="small" :loading="convLoading" @click="reloadConversations">
            刷新
          </el-button>
        </div>
        <div class="conversation-list" v-loading="convLoading">
          <div v-if="convError && !convLoading" class="list-state">
            <el-empty description="会话列表加载失败" :image-size="56" />
            <el-button size="small" @click="reloadConversations">重新加载</el-button>
          </div>
          <el-empty
            v-else-if="convLoaded && conversations.length === 0"
            description="暂无沟通会话"
            :image-size="56"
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

      <section class="chat-panel">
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
            <el-result
              v-if="messagesError && !messagesLoading"
              icon="error"
              title="消息加载失败"
              :sub-title="messagesError"
              class="chat-error"
            >
              <template #extra>
                <el-button type="primary" size="small" @click="refreshActiveMessages">
                  重新加载
                </el-button>
              </template>
            </el-result>
            <template v-else>
              <el-empty
                v-if="messages.length === 0 && !messagesLoading"
                description="暂无消息，发送第一条消息开始沟通"
                :image-size="64"
              />
              <div
                v-for="msg in messages"
                :key="msg.id"
                class="message-row"
                :class="{ 'is-mine': isHrMessage(msg) }"
              >
                <div class="message-bubble">
                  <div class="message-content">{{ msg.content }}</div>
                  <div class="message-time">{{ formatDateTime(msg.createdAt) }}</div>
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
          <el-empty description="请选择左侧会话开始沟通" :image-size="80" />
        </div>
      </section>
    </div>
  </div>
</template>

<style scoped>
.messages-page {
  height: calc(100vh - 96px);
  min-height: 480px;
}

.chat-layout {
  display: flex;
  gap: 16px;
  height: 100%;
  min-height: 0;
}

.conversation-panel {
  display: flex;
  flex-direction: column;
  flex-shrink: 0;
  width: 320px;
  overflow: hidden;
  background-color: #ffffff;
  border: 1px solid #e4e7ed;
  border-radius: 6px;
}

.panel-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 12px 16px;
  border-bottom: 1px solid #e4e7ed;
}

.panel-title {
  font-size: 15px;
  font-weight: 600;
  color: #1f2d3d;
}

.conversation-list {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
}

.list-state {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  padding: 24px 0;
}

.conversation-item {
  padding: 12px 16px;
  cursor: pointer;
  border-bottom: 1px solid #f0f2f5;
  border-left: 3px solid transparent;
  transition: background-color 0.15s ease;
}

.conversation-item:hover {
  background-color: #f5f7fa;
}

.conversation-item.is-active {
  background-color: #ecf5ff;
  border-left-color: #409eff;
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
  font-weight: 600;
  color: #1f2d3d;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.unread-badge {
  flex-shrink: 0;
}

.conversation-job {
  margin-top: 4px;
  overflow: hidden;
  font-size: 12px;
  color: #909399;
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
  color: #606266;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.conversation-time {
  flex-shrink: 0;
  font-size: 12px;
  color: #c0c4cc;
}

.chat-panel {
  display: flex;
  flex: 1;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  overflow: hidden;
  background-color: #ffffff;
  border: 1px solid #e4e7ed;
  border-radius: 6px;
}

.chat-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 12px 16px;
  border-bottom: 1px solid #e4e7ed;
}

.chat-peer {
  display: flex;
  align-items: baseline;
  gap: 10px;
  min-width: 0;
}

.chat-peer-name {
  font-size: 15px;
  font-weight: 600;
  color: #1f2d3d;
}

.chat-job {
  overflow: hidden;
  font-size: 12px;
  color: #909399;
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
  background-color: #f8f9fb;
}

.chat-error {
  padding: 16px 0;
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
  background-color: #ffffff;
  border: 1px solid #e4e7ed;
  border-radius: 6px;
}

.message-row.is-mine .message-bubble {
  background-color: #409eff;
  border-color: #409eff;
}

.message-content {
  font-size: 13px;
  line-height: 1.7;
  color: #303133;
  white-space: pre-wrap;
  word-break: break-word;
}

.message-row.is-mine .message-content {
  color: #ffffff;
}

.message-time {
  margin-top: 4px;
  font-size: 11px;
  color: #c0c4cc;
  text-align: right;
}

.message-row.is-mine .message-time {
  color: rgba(255, 255, 255, 0.78);
}

.chat-input-area {
  padding: 12px 16px;
  background-color: #ffffff;
  border-top: 1px solid #e4e7ed;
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
  color: #909399;
}

.chat-placeholder {
  display: flex;
  flex: 1;
  align-items: center;
  justify-content: center;
}
</style>
