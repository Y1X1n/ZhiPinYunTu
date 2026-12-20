<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { showToast } from 'vant';
import { ApiError } from '@zpy/shared';
import {
  getInterviewSession,
  startInterview,
  submitInterviewAnswer,
  transcribeInterviewAudio,
} from '../api';
import type { InterviewSessionView } from '../api';
import { formatDateTime, getErrorMessage, toText } from '../utils/format';
import { goBackOr } from '../utils/navigation';

/**
 * AI 面试房间（`/h5/interviews/:id/session`，M2_CONTRACTS §4.2）：
 * - 进入先 POST /api/application/interviews/{id}/start（断点恢复、幂等）；
 *   40043 → 题目准备中 + 重试；40042 → 邀约已过期 + 返回；40041/40044/40040 → 展示 message + 返回；
 * - 作答：进度（第 currentIndex+1 / total 题）、维度标签、题目文本；追问阶段额外显示追问文本（「追问」标记），
 *   主问题原文可折叠查看，提交时 isFollowup=true；
 * - 提交 POST .../answers {questionIndex, text, isFollowup}：
 *   FOLLOW_UP → 展示 followupQuestion 并切到追问作答；completed=true → 完成页；NEXT → 下一题；
 * - 可选语音作答：浏览器支持 MediaRecorder（webm）时显示录音按钮，录完 POST .../transcribe 填入文字；
 *   失败提示「语音识别失败，可改用文字作答」；卸载时停止录音并释放麦克风。
 */
type Phase = 'loading' | 'answering' | 'completed' | 'notReady' | 'expired' | 'error';

const INVITE_EXPIRED_CODE = 40042;
const INTERVIEW_NOT_READY_CODE = 40043;
/** 40040 不存在 / 40041 邀约状态不可操作 / 40044 面试不可作答：展示 message + 返回 */
const NON_RETRYABLE_CODES = [40040, 40041, 40044];
const MAX_ANSWER_LENGTH = 5000;
const MAX_AUDIO_BYTES = 5 * 1024 * 1024;

const route = useRoute();
const router = useRouter();
const inviteId = computed(() => String(route.params.id ?? ''));

const phase = ref<Phase>('loading');
const fatalMessage = ref('');
const retryable = ref(false);

const total = ref(0);
const currentIndex = ref(0);
const dimension = ref('');
const mainText = ref('');
const followupText = ref('');
const answerText = ref('');
const showMainQuestion = ref(false);
const submitting = ref(false);
const recording = ref(false);
const transcribing = ref(false);
const completedAt = ref<string | null>(null);

const isFollowup = computed(() => followupText.value.length > 0);
const progressText = computed(() =>
  total.value > 0
    ? `第 ${currentIndex.value + 1} / ${total.value} 题`
    : `第 ${currentIndex.value + 1} 题`,
);
const progressPercent = computed(() => {
  if (total.value <= 0) {
    return 0;
  }
  const percent = Math.round(((currentIndex.value + 1) / total.value) * 100);
  return Math.min(100, Math.max(0, percent));
});
const answerLength = computed(() => answerText.value.trim().length);
const completedAtText = computed(() => (completedAt.value ? formatDateTime(completedAt.value) : ''));

/* ============================== 视图应用 / 进入房间 ============================== */

function applySessionView(view: InterviewSessionView): void {
  total.value = typeof view.total === 'number' && view.total > 0 ? view.total : 0;
  if (view.status === 'COMPLETED') {
    completedAt.value = view.completedAt ?? null;
    followupText.value = '';
    answerText.value = '';
    phase.value = 'completed';
    return;
  }
  if (view.status === 'EXPIRED') {
    fatalMessage.value = '邀约已过期';
    retryable.value = false;
    phase.value = 'expired';
    return;
  }
  const question = view.currentQuestion;
  if (!question || !toText(question.text)) {
    fatalMessage.value = '面试题目加载异常，请稍后重试';
    retryable.value = true;
    phase.value = 'error';
    return;
  }
  currentIndex.value =
    typeof view.currentIndex === 'number'
      ? view.currentIndex
      : typeof question.index === 'number'
        ? question.index
        : 0;
  dimension.value = toText(question.dimension);
  mainText.value = toText(question.text);
  followupText.value = toText(question.followupQuestion);
  showMainQuestion.value = false;
  answerText.value = '';
  phase.value = 'answering';
}

function handleEnterError(err: unknown): void {
  if (err instanceof ApiError) {
    if (err.code === INTERVIEW_NOT_READY_CODE) {
      fatalMessage.value = '题目准备中，请稍后重试';
      retryable.value = true;
      phase.value = 'notReady';
      return;
    }
    if (err.code === INVITE_EXPIRED_CODE) {
      fatalMessage.value = '邀约已过期';
      retryable.value = false;
      phase.value = 'expired';
      return;
    }
    if (NON_RETRYABLE_CODES.includes(err.code)) {
      fatalMessage.value = err.message || '当前状态不可进入面试';
      retryable.value = false;
      phase.value = 'error';
      return;
    }
    fatalMessage.value = err.message || '进入面试失败，请稍后重试';
    retryable.value = true;
    phase.value = 'error';
    return;
  }
  fatalMessage.value = '进入面试失败，请稍后重试';
  retryable.value = true;
  phase.value = 'error';
}

async function enterRoom(): Promise<void> {
  if (!inviteId.value) {
    fatalMessage.value = '面试邀约不存在';
    retryable.value = false;
    phase.value = 'error';
    return;
  }
  phase.value = 'loading';
  fatalMessage.value = '';
  retryable.value = false;
  try {
    const view = await startInterview(inviteId.value);
    applySessionView(view);
  } catch (err) {
    handleEnterError(err);
  }
}

/** 作答过程中状态异常（如 40044）时重新拉取会话视图同步最新状态 */
async function resyncFromServer(): Promise<void> {
  try {
    const view = await getInterviewSession(inviteId.value);
    applySessionView(view);
  } catch (err) {
    showToast(getErrorMessage(err, '面试状态同步失败，请稍后重试'));
    fatalMessage.value = getErrorMessage(err, '当前面试状态异常');
    retryable.value = false;
    phase.value = 'error';
  }
}

/* ============================== 作答提交 ============================== */

const canSubmit = computed(
  () =>
    phase.value === 'answering' &&
    answerLength.value > 0 &&
    !submitting.value &&
    !transcribing.value &&
    !recording.value,
);

function handleSubmitError(err: unknown): void {
  showToast(getErrorMessage(err, '提交失败，请稍后重试'));
  if (err instanceof ApiError) {
    if (err.code === INVITE_EXPIRED_CODE) {
      // 邀约已过期：退出房间回到邀约列表
      void router.replace('/h5/interviews');
      return;
    }
    if (err.code === 40044) {
      // 状态异常：尝试同步会话视图（可能已完成 / 已过期）
      void resyncFromServer();
    }
  }
}

async function onSubmit(): Promise<void> {
  if (!canSubmit.value || phase.value !== 'answering') {
    return;
  }
  const text = answerText.value.trim();
  if (!text) {
    showToast('请输入你的回答');
    return;
  }
  if (text.length > MAX_ANSWER_LENGTH) {
    showToast(`回答内容不能超过 ${MAX_ANSWER_LENGTH} 字`);
    return;
  }
  const wasFollowup = isFollowup.value;
  submitting.value = true;
  try {
    const result = await submitInterviewAnswer(inviteId.value, {
      questionIndex: currentIndex.value,
      text,
      isFollowup: wasFollowup,
    });
    if (typeof result.total === 'number' && result.total > 0) {
      total.value = result.total;
    }
    if (result.action === 'FOLLOW_UP' && toText(result.followupQuestion)) {
      // 进入追问作答态：保留主问题原文，提交时 isFollowup=true
      if (typeof result.currentIndex === 'number') {
        currentIndex.value = result.currentIndex;
      }
      followupText.value = toText(result.followupQuestion);
      showMainQuestion.value = false;
      answerText.value = '';
      return;
    }
    if (result.completed === true) {
      completedAt.value = new Date().toISOString();
      followupText.value = '';
      answerText.value = '';
      phase.value = 'completed';
      return;
    }
    if (result.action === 'NEXT') {
      const next = result.currentQuestion;
      if (next && toText(next.text)) {
        currentIndex.value =
          typeof next.index === 'number'
            ? next.index
            : typeof result.currentIndex === 'number'
              ? result.currentIndex
              : currentIndex.value + 1;
        dimension.value = toText(next.dimension);
        mainText.value = toText(next.text);
        followupText.value = toText(next.followupQuestion);
        showMainQuestion.value = false;
        answerText.value = '';
        return;
      }
    }
    // 响应缺少下一题信息时回源同步会话视图
    answerText.value = '';
    await resyncFromServer();
  } catch (err) {
    handleSubmitError(err);
  } finally {
    submitting.value = false;
  }
}

/* ============================== 语音作答（可选，支持则显示） ============================== */

function detectRecorderSupport(): boolean {
  if (typeof window === 'undefined' || typeof navigator === 'undefined') {
    return false;
  }
  if (typeof MediaRecorder === 'undefined') {
    return false;
  }
  if (!navigator.mediaDevices || typeof navigator.mediaDevices.getUserMedia !== 'function') {
    return false;
  }
  if (typeof MediaRecorder.isTypeSupported === 'function') {
    return ['audio/webm;codecs=opus', 'audio/webm'].some((type) =>
      MediaRecorder.isTypeSupported(type),
    );
  }
  return true;
}

function pickRecorderMimeType(): string {
  if (typeof MediaRecorder.isTypeSupported !== 'function') {
    return '';
  }
  const candidates = ['audio/webm;codecs=opus', 'audio/webm'];
  for (const type of candidates) {
    if (MediaRecorder.isTypeSupported(type)) {
      return type;
    }
  }
  return '';
}

function audioExtension(blob: Blob): string {
  const type = (blob.type || '').toLowerCase();
  if (type.includes('webm')) {
    return 'webm';
  }
  if (type.includes('mp4') || type.includes('m4a')) {
    return 'mp4';
  }
  if (type.includes('ogg')) {
    return 'ogg';
  }
  if (type.includes('wav')) {
    return 'wav';
  }
  if (type.includes('mpeg') || type.includes('mp3')) {
    return 'mp3';
  }
  return 'webm';
}

const canRecord = detectRecorderSupport();

let mediaRecorder: MediaRecorder | null = null;
let mediaStream: MediaStream | null = null;
let recordedChunks: Blob[] = [];
let disposed = false;

function stopStreamTracks(): void {
  if (mediaStream) {
    mediaStream.getTracks().forEach((track) => track.stop());
    mediaStream = null;
  }
}

async function transcribeBlob(blob: Blob): Promise<void> {
  if (disposed) {
    return;
  }
  if (blob.size <= 0) {
    showToast('未录制到有效语音，请重试或改用文字作答');
    return;
  }
  if (blob.size > MAX_AUDIO_BYTES) {
    showToast('录音文件过大，请缩短录音时长后重试');
    return;
  }
  transcribing.value = true;
  try {
    const result = await transcribeInterviewAudio(
      inviteId.value,
      blob,
      `answer-${Date.now()}.${audioExtension(blob)}`,
    );
    if (disposed) {
      return;
    }
    const text = toText(result?.text);
    if (text) {
      answerText.value = text;
      showToast('语音识别完成，已填入回答');
    } else {
      showToast('语音识别失败，可改用文字作答');
    }
  } catch {
    if (!disposed) {
      showToast('语音识别失败，可改用文字作答');
    }
  } finally {
    transcribing.value = false;
  }
}

async function startRecording(): Promise<void> {
  if (!canRecord || recording.value || transcribing.value || submitting.value) {
    return;
  }
  try {
    const stream = await navigator.mediaDevices.getUserMedia({ audio: true });
    if (disposed) {
      stream.getTracks().forEach((track) => track.stop());
      return;
    }
    mediaStream = stream;
    const mimeType = pickRecorderMimeType();
    const recorder = mimeType ? new MediaRecorder(stream, { mimeType }) : new MediaRecorder(stream);
    recordedChunks = [];
    mediaRecorder = recorder;
    recorder.ondataavailable = (event: BlobEvent) => {
      if (event.data && event.data.size > 0) {
        recordedChunks.push(event.data);
      }
    };
    recorder.onstop = () => {
      const chunks = recordedChunks;
      recordedChunks = [];
      stopStreamTracks();
      mediaRecorder = null;
      recording.value = false;
      if (disposed) {
        return;
      }
      void transcribeBlob(new Blob(chunks, { type: mimeType || 'audio/webm' }));
    };
    recorder.onerror = () => {
      recorder.onstop = null;
      recorder.ondataavailable = null;
      recordedChunks = [];
      stopStreamTracks();
      mediaRecorder = null;
      recording.value = false;
      if (!disposed) {
        showToast('录音失败，请重试或改用文字作答');
      }
    };
    recorder.start();
    recording.value = true;
  } catch {
    recordedChunks = [];
    stopStreamTracks();
    mediaRecorder = null;
    recording.value = false;
    if (!disposed) {
      showToast('无法使用麦克风，请检查权限或改用文字作答');
    }
  }
}

function stopRecording(): void {
  const recorder = mediaRecorder;
  if (!recorder || recorder.state === 'inactive') {
    stopStreamTracks();
    mediaRecorder = null;
    recording.value = false;
    return;
  }
  try {
    recorder.stop();
  } catch {
    stopStreamTracks();
    mediaRecorder = null;
    recording.value = false;
  }
}

function cleanupRecorder(): void {
  const recorder = mediaRecorder;
  if (recorder) {
    recorder.ondataavailable = null;
    recorder.onstop = null;
    recorder.onerror = null;
    if (recorder.state !== 'inactive') {
      try {
        recorder.stop();
      } catch {
        // 忽略停止异常
      }
    }
    mediaRecorder = null;
  }
  stopStreamTracks();
  recordedChunks = [];
  recording.value = false;
}

/* ============================== 导航 / 生命周期 ============================== */

function backToInterviews(): void {
  void router.replace('/h5/interviews');
}

function goBack(): void {
  goBackOr(router, '/h5/interviews');
}

onMounted(() => {
  void enterRoom();
});

onBeforeUnmount(() => {
  disposed = true;
  cleanupRecorder();
});
</script>

<template>
  <div class="page-shell interview-session-page">
    <van-nav-bar title="AI 面试房间" left-arrow safe-area-inset-top @click-left="goBack" />

    <!-- 进入中 -->
    <div v-if="phase === 'loading'" class="state-block">
      <van-loading size="24px" vertical>正在进入面试房间…</van-loading>
    </div>

    <!-- 题目准备中（40043）：可重试 -->
    <div v-else-if="phase === 'notReady'" class="state-block">
      <van-icon name="clock-o" size="48" color="#ff976a" />
      <p class="state-title">题目准备中，请稍后重试</p>
      <p class="muted-text">企业确认邀约后 AI 正在为您生成面试题目，通常只需片刻。</p>
      <div class="state-actions">
        <van-button size="small" round type="primary" @click="enterRoom">重试</van-button>
        <van-button size="small" round plain @click="backToInterviews">返回邀约列表</van-button>
      </div>
    </div>

    <!-- 邀约已过期（40042） -->
    <div v-else-if="phase === 'expired'" class="state-block">
      <van-icon name="warning-o" size="48" color="#ee0a24" />
      <p class="state-title">邀约已过期</p>
      <p class="muted-text">本次面试邀约已超过作答截止时间，无法继续作答。</p>
      <van-button size="small" round type="primary" @click="backToInterviews">返回邀约列表</van-button>
    </div>

    <!-- 其他错误（40041 / 40044 / 网络异常等） -->
    <div v-else-if="phase === 'error'" class="state-block">
      <p class="error-text">{{ fatalMessage }}</p>
      <div class="state-actions">
        <van-button v-if="retryable" size="small" round type="primary" @click="enterRoom">
          重试
        </van-button>
        <van-button size="small" round plain @click="backToInterviews">返回邀约列表</van-button>
      </div>
    </div>

    <!-- 面试完成 -->
    <section v-else-if="phase === 'completed'" class="card completed-card">
      <van-icon name="checked" size="56" color="#07c160" />
      <h2 class="completed-title">面试已完成，等待企业评估</h2>
      <p class="completed-tip">
        您的作答已提交，企业将结合 AI 面试评估报告进行综合判断，请留意消息通知。
      </p>
      <p v-if="completedAtText" class="completed-time">完成时间：{{ completedAtText }}</p>
      <van-button block round type="primary" @click="backToInterviews">返回面试邀约</van-button>
    </section>

    <!-- 作答视图 -->
    <template v-else-if="phase === 'answering'">
      <section class="card question-card">
        <div class="question-meta">
          <span class="progress-text">{{ progressText }}</span>
          <van-tag v-if="dimension" type="primary" plain round>{{ dimension }}</van-tag>
        </div>
        <van-progress
          class="question-progress"
          :percentage="progressPercent"
          :show-pivot="false"
          stroke-width="4"
          color="#1989fa"
          track-color="#ebedf0"
        />

        <template v-if="isFollowup">
          <div class="followup-block">
            <div class="followup-head">
              <van-tag type="warning" round>追问</van-tag>
              <span class="followup-tip">面试官针对你的回答发起追问</span>
            </div>
            <p class="question-text">{{ followupText }}</p>
          </div>
          <div class="main-collapse">
            <button
              type="button"
              class="collapse-toggle"
              @click="showMainQuestion = !showMainQuestion"
            >
              <span>{{ showMainQuestion ? '收起主问题' : '查看主问题' }}</span>
              <van-icon :name="showMainQuestion ? 'arrow-up' : 'arrow-down'" />
            </button>
            <p v-if="showMainQuestion" class="main-question-text">{{ mainText }}</p>
          </div>
        </template>
        <p v-else class="question-text">{{ mainText }}</p>
      </section>

      <section class="card answer-card">
        <textarea
          v-model="answerText"
          class="answer-input"
          rows="6"
          :maxlength="MAX_ANSWER_LENGTH"
          placeholder="请输入你的回答…"
          :disabled="submitting"
        />
        <div class="answer-foot">
          <span class="answer-count">{{ answerLength }}/{{ MAX_ANSWER_LENGTH }}</span>
        </div>

        <div v-if="canRecord" class="voice-row">
          <van-button
            v-if="!recording"
            size="small"
            round
            plain
            type="primary"
            :loading="transcribing"
            loading-text="识别中..."
            :disabled="submitting || transcribing"
            @click="startRecording"
          >
            语音作答
          </van-button>
          <van-button
            v-else
            size="small"
            round
            type="danger"
            :disabled="transcribing"
            @click="stopRecording"
          >
            停止录音
          </van-button>
          <span class="voice-tip">
            {{
              recording
                ? '正在录音，点击停止后自动识别并填入回答'
                : transcribing
                  ? '语音识别中，请稍候…'
                  : '也可录音后自动转为文字'
            }}
          </span>
        </div>

        <van-button
          class="submit-btn"
          block
          round
          type="primary"
          :loading="submitting"
          loading-text="提交中..."
          :disabled="!canSubmit"
          @click="onSubmit"
        >
          {{ isFollowup ? '提交追问回答' : '提交回答' }}
        </van-button>
      </section>
    </template>
  </div>
</template>

<style scoped>
.state-title {
  margin: 0;
  font-size: 16px;
  font-weight: 600;
  color: #323233;
}

.state-actions {
  display: flex;
  align-items: center;
  justify-content: center;
  flex-wrap: wrap;
  gap: 10px;
}

.question-card {
  margin-top: 10px;
}

.question-meta {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.progress-text {
  font-size: 14px;
  font-weight: 600;
  color: #323233;
}

.question-progress {
  margin: 10px 0 4px;
}

.question-text {
  margin: 12px 0 0;
  font-size: 16px;
  font-weight: 500;
  line-height: 1.7;
  color: #323233;
  white-space: pre-wrap;
  word-break: break-word;
}

.followup-block {
  margin-top: 2px;
}

.followup-head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 12px;
}

.followup-tip {
  font-size: 12px;
  color: #969799;
}

.main-collapse {
  margin-top: 12px;
  padding-top: 10px;
  border-top: 1px dashed #ebedf0;
}

.collapse-toggle {
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
  padding: 0;
  font-size: 13px;
  color: #1989fa;
  background: transparent;
  border: none;
  cursor: pointer;
}

.main-question-text {
  margin: 8px 0 0;
  font-size: 14px;
  line-height: 1.7;
  color: #646566;
  white-space: pre-wrap;
  word-break: break-word;
}

.answer-card {
  padding-bottom: 16px;
}

.answer-input {
  display: block;
  width: 100%;
  padding: 10px 12px;
  font-family: inherit;
  font-size: 14px;
  line-height: 1.7;
  color: #323233;
  background-color: #f7f8fa;
  border: 1px solid #ebedf0;
  border-radius: 8px;
  outline: none;
  resize: vertical;
}

.answer-input:focus {
  border-color: #1989fa;
}

.answer-input:disabled {
  color: #969799;
}

.answer-foot {
  display: flex;
  justify-content: flex-end;
  margin-top: 6px;
}

.answer-count {
  font-size: 12px;
  color: #969799;
}

.voice-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 10px;
  margin-top: 8px;
}

.voice-tip {
  flex: 1;
  min-width: 0;
  font-size: 12px;
  line-height: 1.5;
  color: #969799;
}

.submit-btn {
  margin-top: 14px;
}

.completed-card {
  display: flex;
  flex-direction: column;
  align-items: center;
  margin-top: 24px;
  padding: 32px 20px 24px;
  text-align: center;
}

.completed-title {
  margin: 16px 0 0;
  font-size: 18px;
  font-weight: 600;
  color: #323233;
}

.completed-tip {
  margin: 10px 0 0;
  font-size: 13px;
  line-height: 1.7;
  color: #646566;
}

.completed-time {
  margin: 8px 0 20px;
  font-size: 12px;
  color: #969799;
}

.completed-card .van-button {
  margin-top: 8px;
}
</style>
