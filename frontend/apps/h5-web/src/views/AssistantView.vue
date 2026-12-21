<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { showToast } from 'vant';
import { chatWithAssistant } from '../api';
import type { QaChatMessage, QaRole } from '../api';
import {
  QA_DEFAULT_SUGGESTIONS,
  QA_ERROR_REPLY,
  QA_MAX_MESSAGE_LENGTH,
  QA_MAX_REQUEST_MESSAGES,
  QA_MAX_STORED_MESSAGES,
  QA_STORAGE_KEY,
  QA_WELCOME_MESSAGE,
} from '../utils/constants';
import { goBackOr } from '../utils/navigation';

/**
 * 求职助手（`/h5/assistant`，M3_CONTRACTS §5 AI-QA-01/02、§6.1）：
 * - 顶部 van-nav-bar：标题「求职助手」+ 右侧「清空」（清空消息、重置欢迎语与快捷问题、清 localStorage）；
 * - 消息气泡：user 右侧主色 / assistant 左侧白底；无历史时展示欢迎语，快捷问题 chips 显示在最新回复下方，
 *   接口返回 `suggestions` 时替换 chips；
 * - 发送：把 user 消息追加到列表 → POST /api/ai/qa/chat {messages: 最近 20 条历史（含本条）,
 *   context: {page:'assistant'}} → 追加 `reply` 为 assistant 消息；发送中展示「正在思考…」占位气泡；
 *   失败追加 assistant 错误提示「网络开小差了，请稍后重试」并保留输入可重试（不丢用户消息）；
 * - 持久化：消息列表（仅 role/content，最多最近 40 条）存 localStorage `zpy_qa_messages_v1`，
 *   进入页面恢复历史；错误提示气泡不持久化、不作为历史发送给接口。
 */
interface AssistantMessage {
  id: number;
  role: QaRole;
  content: string;
  /** 本地错误提示气泡：不持久化、不作为历史发送给接口 */
  error?: boolean;
}

const router = useRouter();

const messages = ref<AssistantMessage[]>([]);
const suggestions = ref<string[]>([...QA_DEFAULT_SUGGESTIONS]);
const draft = ref('');
const sending = ref(false);
const bodyRef = ref<HTMLElement | null>(null);

let nextId = 1;
/** 会话序号：清空会话后丢弃仍在途请求的响应 */
let sessionSeq = 0;
let disposed = false;

const canSend = computed(() => !sending.value && draft.value.trim().length > 0);

function newMessage(role: QaRole, content: string, error = false): AssistantMessage {
  const message: AssistantMessage = { id: nextId++, role, content };
  if (error) {
    message.error = true;
  }
  return message;
}

function createWelcome(): AssistantMessage {
  return newMessage('assistant', QA_WELCOME_MESSAGE);
}

/* ============================== localStorage 持久化 ============================== */

function getStorage(): Storage | null {
  try {
    if (typeof localStorage === 'undefined') {
      return null;
    }
    return localStorage;
  } catch {
    // 某些沙箱 / 隐私模式下访问 localStorage 本身会抛异常
    return null;
  }
}

/** 校验并清洗存储中的消息：仅保留合法 role 与非空 content，最多最近 40 条 */
function sanitizeStored(raw: unknown): QaChatMessage[] {
  if (!Array.isArray(raw)) {
    return [];
  }
  const result: QaChatMessage[] = [];
  for (const item of raw) {
    if (!item || typeof item !== 'object') {
      continue;
    }
    const record = item as Record<string, unknown>;
    const role = record.role;
    const content = typeof record.content === 'string' ? record.content : '';
    if ((role === 'user' || role === 'assistant') && content.trim().length > 0) {
      result.push({ role, content });
    }
  }
  return result.slice(-QA_MAX_STORED_MESSAGES);
}

function loadStoredMessages(): QaChatMessage[] {
  const storage = getStorage();
  if (!storage) {
    return [];
  }
  try {
    const raw = storage.getItem(QA_STORAGE_KEY);
    if (!raw) {
      return [];
    }
    return sanitizeStored(JSON.parse(raw));
  } catch {
    return [];
  }
}

/** 仅保存 role/content 数组（排除本地错误提示气泡），最多最近 40 条 */
function persistMessages(): void {
  const storage = getStorage();
  if (!storage) {
    return;
  }
  try {
    const payload: QaChatMessage[] = messages.value
      .filter((message) => !message.error)
      .map((message) => ({ role: message.role, content: message.content }))
      .slice(-QA_MAX_STORED_MESSAGES);
    storage.setItem(QA_STORAGE_KEY, JSON.stringify(payload));
  } catch {
    // 存储不可用 / 配额不足：忽略，仅影响刷新后恢复
  }
}

function clearStoredMessages(): void {
  const storage = getStorage();
  if (!storage) {
    return;
  }
  try {
    storage.removeItem(QA_STORAGE_KEY);
  } catch {
    // 忽略
  }
}

/* ============================== 会话交互 ============================== */

async function scrollToBottom(): Promise<void> {
  await nextTick();
  const el = bodyRef.value;
  if (el) {
    el.scrollTop = el.scrollHeight;
  }
}

/**
 * 组装请求历史：仅取有效的 user/assistant 消息，截取最近 20 条；
 * 若截断后首条为 assistant（含欢迎语）则丢弃，保证对话从用户消息开始，末条为本条用户消息。
 */
function buildRequestMessages(): QaChatMessage[] {
  const history: QaChatMessage[] = messages.value
    .filter((message) => !message.error)
    .map((message) => ({ role: message.role, content: message.content }))
    .slice(-QA_MAX_REQUEST_MESSAGES);
  while (history.length > 1 && history[0]?.role !== 'user') {
    history.shift();
  }
  return history;
}

function applySuggestions(raw: unknown): void {
  if (!Array.isArray(raw)) {
    return;
  }
  suggestions.value = raw
    .map((item) => (typeof item === 'string' ? item.trim() : ''))
    .filter((item) => item.length > 0);
}

async function sendQuestion(rawText: string): Promise<void> {
  const content = rawText.trim();
  if (!content || sending.value) {
    return;
  }
  if (content.length > QA_MAX_MESSAGE_LENGTH) {
    showToast(`问题内容不能超过 ${QA_MAX_MESSAGE_LENGTH} 字`);
    return;
  }
  const seq = sessionSeq;
  sending.value = true;
  messages.value.push(newMessage('user', content));
  persistMessages();
  void scrollToBottom();
  try {
    const result = await chatWithAssistant({
      messages: buildRequestMessages(),
      context: { page: 'assistant' },
    });
    if (disposed || seq !== sessionSeq) {
      return;
    }
    const reply = typeof result?.reply === 'string' ? result.reply.trim() : '';
    if (!reply) {
      throw new Error('empty reply');
    }
    messages.value.push(newMessage('assistant', reply));
    applySuggestions(result.suggestions);
    persistMessages();
  } catch {
    if (disposed || seq !== sessionSeq) {
      return;
    }
    // 错误提示气泡仅本地展示；用户消息保留在列表中，输入框内容保留以便重试
    messages.value.push(newMessage('assistant', QA_ERROR_REPLY, true));
    if (!draft.value.trim()) {
      draft.value = content;
    }
  } finally {
    if (!disposed && seq === sessionSeq) {
      sending.value = false;
      void scrollToBottom();
    }
  }
}

function onSend(): void {
  if (!canSend.value) {
    return;
  }
  const content = draft.value.trim();
  if (!content) {
    return;
  }
  draft.value = '';
  void sendQuestion(content);
}

function onSuggestionClick(text: string): void {
  if (sending.value) {
    return;
  }
  void sendQuestion(text);
}

function onClear(): void {
  sessionSeq += 1;
  sending.value = false;
  messages.value = [createWelcome()];
  suggestions.value = [...QA_DEFAULT_SUGGESTIONS];
  clearStoredMessages();
  showToast('已清空对话');
  void scrollToBottom();
}

function goBack(): void {
  goBackOr(router, '/h5/me');
}

onMounted(() => {
  const stored = loadStoredMessages();
  if (stored.length > 0) {
    messages.value = stored.map((item) => newMessage(item.role, item.content));
  } else {
    messages.value = [createWelcome()];
  }
  suggestions.value = [...QA_DEFAULT_SUGGESTIONS];
  void scrollToBottom();
});

onBeforeUnmount(() => {
  disposed = true;
});
</script>

<template>
  <div class="assistant-page">
    <van-nav-bar
      title="求职助手"
      left-arrow
      right-text="清空"
      safe-area-inset-top
      @click-left="goBack"
      @click-right="onClear"
    />

    <div ref="bodyRef" class="assistant-body">
      <div class="qa-list">
        <div
          v-for="message in messages"
          :key="message.id"
          class="qa-row"
          :class="message.role === 'user' ? 'qa-row-user' : 'qa-row-assistant'"
        >
          <div class="qa-bubble" :class="{ 'qa-bubble-error': message.error }">
            {{ message.content }}
          </div>
        </div>

        <div v-if="sending" class="qa-row qa-row-assistant">
          <div class="qa-bubble qa-bubble-thinking">正在思考…</div>
        </div>

        <div v-if="!sending && suggestions.length > 0" class="qa-suggestions">
          <button
            v-for="(item, index) in suggestions"
            :key="`${item}-${index}`"
            type="button"
            class="qa-chip"
            :disabled="sending"
            @click="onSuggestionClick(item)"
          >
            {{ item }}
          </button>
        </div>
      </div>
    </div>

    <div class="assistant-input-bar">
      <van-field
        v-model="draft"
        class="assistant-field"
        placeholder="输入你的问题…"
        :maxlength="QA_MAX_MESSAGE_LENGTH"
        :border="false"
        clearable
        @keyup.enter="onSend"
      />
      <van-button
        class="assistant-send-btn"
        size="small"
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
.assistant-page {
  display: flex;
  flex-direction: column;
  /* 刘海屏：tabbar 高度 = 50px + 安全区，输入栏紧贴 tabbar 上方 */
  height: calc(100vh - max(72px, calc(50px + env(safe-area-inset-bottom))));
  min-height: 0;
  background-color: var(--zpy-paper);
}

.assistant-page > .van-nav-bar {
  flex-shrink: 0;
}

.assistant-body {
  flex: 1;
  min-height: 0;
  padding: 16px;
  overflow-y: auto;
  -webkit-overflow-scrolling: touch;
}

.qa-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.qa-row {
  display: flex;
}

.qa-row-user {
  justify-content: flex-end;
}

.qa-row-assistant {
  justify-content: flex-start;
}

/* 气泡：用户墨蓝 soft 底深墨字；助手白底发丝线 */
.qa-bubble {
  max-width: 80%;
  padding: 10px 12px;
  font-size: 14px;
  line-height: 1.6;
  white-space: pre-wrap;
  word-break: break-word;
  border-radius: var(--zpy-radius-lg);
}

.qa-row-user .qa-bubble {
  color: var(--zpy-ink);
  background-color: var(--zpy-accent-soft);
}

.qa-row-assistant .qa-bubble {
  color: var(--zpy-ink);
  background-color: var(--zpy-surface);
  border: 1px solid var(--zpy-line);
}

.qa-row-assistant .qa-bubble.qa-bubble-error {
  color: var(--zpy-danger);
  background-color: var(--zpy-danger-soft);
  border-color: transparent;
}

.qa-bubble-thinking {
  color: var(--zpy-ink-3);
}

.qa-suggestions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  padding-top: 4px;
}

.qa-chip {
  padding: 8px 12px;
  font-family: inherit;
  font-size: 13px;
  line-height: 1.4;
  color: var(--zpy-ink-2);
  cursor: pointer;
  background-color: var(--zpy-surface);
  border: 1px solid var(--zpy-line-strong);
  border-radius: var(--van-radius-md);
  transition:
    color var(--zpy-dur-fast) var(--zpy-ease),
    background-color var(--zpy-dur-fast) var(--zpy-ease),
    border-color var(--zpy-dur-fast) var(--zpy-ease);
}

@media (hover: hover) {
  .qa-chip:hover {
    color: var(--zpy-accent);
    border-color: var(--zpy-accent-line);
  }
}

.qa-chip:active {
  color: var(--zpy-accent);
  background-color: var(--zpy-accent-soft);
  border-color: var(--zpy-accent-line);
}

.qa-chip:disabled {
  cursor: not-allowed;
  opacity: 0.5;
}

.assistant-input-bar {
  display: flex;
  flex-shrink: 0;
  align-items: center;
  gap: 8px;
  padding: 8px 12px;
  background-color: var(--zpy-surface);
  border-top: 1px solid var(--zpy-line);
}

.assistant-field {
  flex: 1;
  min-width: 0;
  padding: 8px 12px;
  background-color: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--van-radius-md);
  transition: border-color var(--zpy-dur-fast) var(--zpy-ease);
}

.assistant-field:focus-within {
  border-color: var(--zpy-accent-line);
}

.assistant-field :deep(.van-field__control) {
  font-size: 14px;
  color: var(--zpy-ink);
}

.assistant-send-btn.van-button {
  flex-shrink: 0;
  height: 38px;
  margin-left: 0;
  padding: 0 16px;
  font-size: 13px;
  border-radius: var(--van-radius-md);
}
</style>
