<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { showToast } from 'vant';
import { ApiError } from '@zpy/shared';
import {
  getInterviewSession,
  startInterview,
  submitInterviewAnswer,
  synthesizeSpeech,
  transcribeInterviewAudio,
} from '../api';
import type { InterviewSessionView } from '../api';
import { formatDateTime, getErrorMessage, toText } from '../utils/format';
import { goBackOr } from '../utils/navigation';
import { convertBlobToWav16k, MAX_AUDIO_SECONDS } from '../utils/wav';

/**
 * AI 面试房间（`/h5/interviews/:id/session`，M2_CONTRACTS §4.2）：
 * - 进入先 POST /api/application/interviews/{id}/start（断点恢复、幂等）；
 *   40043 → 题目准备中 + 重试；40042 → 邀约已过期 + 返回；40041/40044/40040 → 展示 message + 返回；
 * - 作答：进度（第 currentIndex+1 / total 题）、维度标签、题目文本；追问阶段额外显示追问文本（「追问」标记），
 *   主问题原文可折叠查看，提交时 isFollowup=true；
 * - 提交 POST .../answers {questionIndex, text, isFollowup}：
 *   FOLLOW_UP → 展示 followupQuestion 并切到追问作答；completed=true → 完成页；NEXT → 下一题；
 * - 可选语音作答：浏览器支持 MediaRecorder 时显示录音按钮，录完在本地转成 16 kHz 16-bit PCM WAV 后
 *   POST .../transcribe 填入文字（DeepSeek ASR 仅接收 WAV / Ogg Opus，最长 120 秒自动停止）；
 *   失败提示「语音识别失败，可改用文字作答」；卸载时停止录音并释放麦克风；
 * - 语音播报（TTS，开关式，JS-INT-04）：开关偏好存 localStorage；开启后题目 / 追问变化时自动调用
 *   POST /api/ai/voice/tts 合成并播放，自动播放被拦截或播完可点击「播放题目」；失败静默降级不影响作答。
 */
type Phase = 'loading' | 'answering' | 'completed' | 'notReady' | 'expired' | 'error';
type TtsStatus = 'idle' | 'loading' | 'playing' | 'ready' | 'error';

const INVITE_EXPIRED_CODE = 40042;
const INTERVIEW_NOT_READY_CODE = 40043;
/** 40040 不存在 / 40041 邀约状态不可操作 / 40044 面试不可作答：展示 message + 返回 */
const NON_RETRYABLE_CODES = [40040, 40041, 40044];
const MAX_ANSWER_LENGTH = 5000;
const MAX_AUDIO_BYTES = 5 * 1024 * 1024;
const TTS_PREF_KEY = 'zpy_h5_interview_tts_enabled';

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
const ttsEnabled = ref(readTtsPreference());
const ttsStatus = ref<TtsStatus>('idle');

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
const speechText = computed(() => (isFollowup.value ? followupText.value : mainText.value).trim());
const ttsButtonText = computed(() => {
  switch (ttsStatus.value) {
    case 'loading':
      return '合成中…';
    case 'playing':
      return '停止播放';
    case 'ready':
      return '播放题目';
    case 'error':
      return '重试播报';
    default:
      return '朗读题目';
  }
});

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

/* ============================== 语音播报（TTS，开关式 JS-INT-04） ============================== */

function readTtsPreference(): boolean {
  try {
    return window.localStorage.getItem(TTS_PREF_KEY) === '1';
  } catch {
    return false;
  }
}

let ttsAudio: HTMLAudioElement | null = null;
let ttsObjectUrl: string | null = null;
let ttsAbort: AbortController | null = null;
let ttsSeq = 0;

function isAbortError(err: unknown): boolean {
  return (
    (err instanceof DOMException && err.name === 'AbortError') ||
    (typeof err === 'object' && err !== null && (err as { name?: unknown }).name === 'AbortError')
  );
}

function releaseTtsAudio(): void {
  if (ttsAudio) {
    ttsAudio.onended = null;
    ttsAudio.onerror = null;
    ttsAudio.pause();
    ttsAudio = null;
  }
  if (ttsObjectUrl) {
    URL.revokeObjectURL(ttsObjectUrl);
    ttsObjectUrl = null;
  }
}

/** 停止合成 / 播放并释放音频（不改变开关偏好） */
function stopTts(): void {
  ttsSeq += 1;
  if (ttsAbort) {
    ttsAbort.abort();
    ttsAbort = null;
  }
  releaseTtsAudio();
  ttsStatus.value = 'idle';
}

async function startTts(autoPlay: boolean): Promise<void> {
  const text = speechText.value;
  if (disposed || !ttsEnabled.value || !text || phase.value !== 'answering') {
    return;
  }
  stopTts();
  const seq = ttsSeq;
  const abort = new AbortController();
  ttsAbort = abort;
  ttsStatus.value = 'loading';
  try {
    const blob = await synthesizeSpeech(text, { signal: abort.signal });
    if (disposed || seq !== ttsSeq) {
      return;
    }
    ttsAbort = null;
    ttsObjectUrl = URL.createObjectURL(blob);
    const audio = new Audio(ttsObjectUrl);
    ttsAudio = audio;
    audio.onended = () => {
      if (seq !== ttsSeq) {
        return;
      }
      try {
        audio.currentTime = 0;
      } catch {
        // 忽略重置失败
      }
      ttsStatus.value = 'ready';
    };
    audio.onerror = () => {
      if (seq !== ttsSeq) {
        return;
      }
      releaseTtsAudio();
      ttsStatus.value = 'error';
    };
    if (!autoPlay) {
      ttsStatus.value = 'ready';
      return;
    }
    try {
      await audio.play();
      if (seq === ttsSeq) {
        ttsStatus.value = 'playing';
      }
    } catch (err) {
      if (seq === ttsSeq && !isAbortError(err)) {
        // 浏览器拦截自动播放：保留已合成音频，等待用户点击「播放题目」
        ttsStatus.value = 'ready';
      }
    }
  } catch (err) {
    if (disposed || seq !== ttsSeq || isAbortError(err)) {
      return;
    }
    ttsAbort = null;
    releaseTtsAudio();
    ttsStatus.value = 'error';
  }
}

function toggleTtsPlayback(): void {
  if (!ttsEnabled.value || ttsStatus.value === 'loading') {
    return;
  }
  if (ttsStatus.value === 'playing') {
    if (ttsAudio) {
      ttsAudio.pause();
      try {
        ttsAudio.currentTime = 0;
      } catch {
        // 忽略重置失败
      }
    }
    ttsStatus.value = 'ready';
    return;
  }
  if (ttsStatus.value === 'ready' && ttsAudio) {
    const audio = ttsAudio;
    ttsStatus.value = 'playing';
    void audio.play().catch((err) => {
      if (!isAbortError(err)) {
        ttsStatus.value = 'ready';
      }
    });
    return;
  }
  void startTts(true);
}

watch([() => phase.value, () => currentIndex.value, speechText, ttsEnabled], () => {
  if (phase.value === 'answering' && ttsEnabled.value && speechText.value) {
    void startTts(true);
  } else {
    stopTts();
  }
});

watch(ttsEnabled, (enabled) => {
  try {
    window.localStorage.setItem(TTS_PREF_KEY, enabled ? '1' : '0');
  } catch {
    // 忽略存储不可用
  }
});

/* ============================== 语音作答（可选，支持则显示） ============================== */

function detectRecorderSupport(): boolean {
  if (typeof window === 'undefined' || typeof navigator === 'undefined') {
    return false;
  }
  if (typeof MediaRecorder === 'undefined') {
    return false;
  }
  const audioCtx =
    window.AudioContext ||
    (window as unknown as { webkitAudioContext?: typeof AudioContext }).webkitAudioContext;
  if (!audioCtx || typeof OfflineAudioContext === 'undefined') {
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

const canRecord = detectRecorderSupport();

let mediaRecorder: MediaRecorder | null = null;
let mediaStream: MediaStream | null = null;
let recordedChunks: Blob[] = [];
let recordLimitTimer: ReturnType<typeof setTimeout> | null = null;
let disposed = false;

function stopStreamTracks(): void {
  if (mediaStream) {
    mediaStream.getTracks().forEach((track) => track.stop());
    mediaStream = null;
  }
}

function clearRecordLimit(): void {
  if (recordLimitTimer !== null) {
    clearTimeout(recordLimitTimer);
    recordLimitTimer = null;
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
  transcribing.value = true;
  try {
    let wav: Blob;
    try {
      wav = await convertBlobToWav16k(blob);
    } catch {
      if (!disposed) {
        showToast('语音处理失败，请重试或改用文字作答');
      }
      return;
    }
    if (disposed) {
      return;
    }
    if (wav.size > MAX_AUDIO_BYTES) {
      showToast('录音文件过大，请缩短录音时长后重试');
      return;
    }
    const result = await transcribeInterviewAudio(
      inviteId.value,
      wav,
      `answer-${Date.now()}.wav`,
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
    // 录音前停止正在播放的题目语音，避免被麦克风录入
    stopTts();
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
      clearRecordLimit();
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
      clearRecordLimit();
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
    recordLimitTimer = setTimeout(() => {
      recordLimitTimer = null;
      if (mediaRecorder === recorder && recording.value) {
        showToast(`录音已达 ${MAX_AUDIO_SECONDS} 秒上限，自动停止并识别`);
        stopRecording();
      }
    }, MAX_AUDIO_SECONDS * 1000);
  } catch {
    clearRecordLimit();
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
  clearRecordLimit();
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
  clearRecordLimit();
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
  stopTts();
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
      <span class="zpy-mark state-mark" aria-hidden="true"></span>
      <p class="state-title">题目准备中，请稍后重试</p>
      <p class="muted-text state-desc">企业确认邀约后 AI 正在为您生成面试题目，通常只需片刻。</p>
      <div class="state-actions">
        <van-button class="state-btn" size="small" type="primary" @click="enterRoom">重试</van-button>
        <van-button class="state-btn quiet-btn" size="small" plain @click="backToInterviews">
          返回邀约列表
        </van-button>
      </div>
    </div>

    <!-- 邀约已过期（40042） -->
    <div v-else-if="phase === 'expired'" class="state-block">
      <span class="zpy-mark state-mark" aria-hidden="true"></span>
      <p class="state-title">邀约已过期</p>
      <p class="muted-text state-desc">本次面试邀约已超过作答截止时间，无法继续作答。</p>
      <van-button class="state-btn" size="small" type="primary" @click="backToInterviews">
        返回邀约列表
      </van-button>
    </div>

    <!-- 其他错误（40041 / 40044 / 网络异常等） -->
    <div v-else-if="phase === 'error'" class="state-block">
      <span class="zpy-mark state-mark" aria-hidden="true"></span>
      <p class="error-text">{{ fatalMessage }}</p>
      <div class="state-actions">
        <van-button v-if="retryable" class="state-btn" size="small" type="primary" @click="enterRoom">
          重试
        </van-button>
        <van-button class="state-btn quiet-btn" size="small" plain @click="backToInterviews">
          返回邀约列表
        </van-button>
      </div>
    </div>

    <!-- 面试完成 -->
    <section v-else-if="phase === 'completed'" class="card completed-card">
      <span class="zpy-mark completed-mark" aria-hidden="true"></span>
      <h2 class="completed-title">面试已完成，等待企业评估</h2>
      <p class="completed-tip">
        您的作答已提交，企业将结合 AI 面试评估报告进行综合判断，请留意消息通知。
      </p>
      <p v-if="completedAtText" class="completed-time">
        完成时间：<span class="zpy-num">{{ completedAtText }}</span>
      </p>
      <van-button class="completed-btn" block type="primary" @click="backToInterviews">
        返回面试邀约
      </van-button>
    </section>

    <!-- 作答视图 -->
    <template v-else-if="phase === 'answering'">
      <section class="card question-card">
        <div class="question-meta">
          <span class="progress-text">{{ progressText }}</span>
          <span v-if="dimension" class="soft-tag soft-tag--primary">{{ dimension }}</span>
        </div>
        <div
          class="progress-track"
          role="progressbar"
          :aria-valuenow="progressPercent"
          aria-valuemin="0"
          aria-valuemax="100"
        >
          <div class="progress-fill" :style="{ width: `${progressPercent}%` }"></div>
        </div>

        <template v-if="isFollowup">
          <div class="followup-block">
            <div class="followup-head">
              <span class="soft-tag soft-tag--warning">追问</span>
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

        <div class="tts-row">
          <label class="tts-toggle">
            <van-switch v-model="ttsEnabled" size="16px" />
            <span>语音播报</span>
          </label>
          <van-button
            v-if="ttsEnabled"
            class="tts-btn"
            size="mini"
            plain
            type="primary"
            :loading="ttsStatus === 'loading'"
            loading-text="合成中…"
            :disabled="ttsStatus === 'loading'"
            @click="toggleTtsPlayback"
          >
            {{ ttsButtonText }}
          </van-button>
        </div>
        <p v-if="ttsStatus === 'error'" class="tts-error">语音播报暂不可用，可直接查看文字</p>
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
          <span class="answer-count zpy-num">{{ answerLength }}/{{ MAX_ANSWER_LENGTH }}</span>
        </div>

        <div v-if="canRecord" class="voice-row">
          <van-button
            v-if="!recording"
            class="voice-btn"
            size="small"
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
            class="voice-btn"
            size="small"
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
.interview-session-page {
  padding-bottom: 24px;
}

.state-title {
  margin: 0;
  font-size: 16px;
  font-weight: 600;
  line-height: 1.5;
  color: var(--zpy-ink);
}

.state-desc {
  max-width: 280px;
}

.state-actions {
  display: flex;
  align-items: center;
  justify-content: center;
  flex-wrap: wrap;
  gap: 12px;
}

.state-btn.van-button {
  height: 32px;
  margin-left: 0;
  padding: 0 12px;
  font-size: 12px;
  border-radius: var(--van-radius-md);
}

/* 题目卡：进度细条 + 维度小标签 + 大号题目 */
.question-card {
  padding: 20px;
}

.question-meta {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.progress-text {
  font-size: 13px;
  font-weight: 600;
  color: var(--zpy-ink-2);
  letter-spacing: 0.02em;
  font-variant-numeric: tabular-nums;
}

.progress-track {
  height: 4px;
  margin-top: 12px;
  overflow: hidden;
  background-color: var(--zpy-surface-3);
  border-radius: var(--zpy-radius-sm);
}

.progress-fill {
  height: 100%;
  background-color: var(--zpy-accent);
  border-radius: var(--zpy-radius-sm);
}

.question-text {
  margin: 16px 0 0;
  font-size: 18px;
  font-weight: 600;
  line-height: 1.65;
  color: var(--zpy-ink);
  white-space: pre-wrap;
  word-break: break-word;
}

.followup-block {
  margin-top: 0;
}

.followup-head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 16px;
}

.followup-head + .question-text {
  margin-top: 12px;
}

.followup-tip {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.main-collapse {
  margin-top: 16px;
  padding-top: 12px;
  border-top: 1px dashed var(--zpy-line-strong);
}

.collapse-toggle {
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
  padding: 0;
  font-family: inherit;
  font-size: 13px;
  color: var(--zpy-accent);
  cursor: pointer;
  background: transparent;
  border: none;
}

.main-question-text {
  margin: 8px 0 0;
  font-size: 14px;
  line-height: 1.7;
  color: var(--zpy-ink-2);
  white-space: pre-wrap;
  word-break: break-word;
}

/* 语音播报（TTS）开关与播放控制 */
.tts-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-top: 16px;
  padding-top: 12px;
  border-top: 1px solid var(--zpy-line);
}

.tts-toggle {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  font-size: 13px;
  color: var(--zpy-ink-2);
}

.tts-btn.van-button {
  height: 28px;
  margin-left: 0;
  padding: 0 12px;
  font-size: 12px;
  border-radius: var(--van-radius-md);
}

.tts-error {
  margin: 8px 0 0;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

/* 安静输入区 */
.answer-card {
  padding: 20px;
}

.answer-input {
  display: block;
  width: 100%;
  min-height: 132px;
  padding: 12px;
  font-family: inherit;
  font-size: 14px;
  line-height: 1.7;
  color: var(--zpy-ink);
  background-color: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--van-radius-md);
  outline: none;
  resize: vertical;
  transition: border-color var(--zpy-dur-fast) var(--zpy-ease);
}

.answer-input::placeholder {
  color: var(--zpy-ink-3);
}

.answer-input:focus {
  border-color: var(--zpy-accent-line);
}

.answer-input:disabled {
  color: var(--zpy-ink-3);
}

.answer-foot {
  display: flex;
  justify-content: flex-end;
  margin-top: 8px;
}

.answer-count {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.voice-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 12px;
  margin-top: 8px;
}

.voice-btn.van-button {
  height: 32px;
  margin-left: 0;
  padding: 0 12px;
  font-size: 12px;
  border-radius: var(--van-radius-md);
}

.voice-tip {
  flex: 1;
  min-width: 160px;
  font-size: 12px;
  line-height: 1.5;
  color: var(--zpy-ink-3);
}

.submit-btn.van-button {
  height: 44px;
  margin-top: 16px;
  font-size: 15px;
  border-radius: var(--van-radius-md);
}

.completed-card {
  display: flex;
  flex-direction: column;
  align-items: center;
  margin-top: 24px;
  padding: 32px 20px 24px;
  text-align: center;
}

.completed-mark {
  font-size: 40px;
  color: var(--zpy-accent);
  opacity: 0.35;
}

.completed-title {
  margin: 16px 0 0;
  font-size: 16px;
  font-weight: 600;
  line-height: 1.5;
  color: var(--zpy-ink);
}

.completed-tip {
  margin: 8px 0 0;
  font-size: 13px;
  line-height: 1.7;
  color: var(--zpy-ink-2);
}

.completed-time {
  margin: 12px 0 20px;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.completed-btn.van-button {
  height: 44px;
  font-size: 15px;
  border-radius: var(--van-radius-md);
}
</style>
