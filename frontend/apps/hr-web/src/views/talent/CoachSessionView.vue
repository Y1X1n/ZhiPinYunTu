<script setup lang="ts">
import { useUnsavedChanges } from '../../components/talent/useUnsavedChanges';
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import type { ComponentPublicInstance } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage, ElMessageBox, type InputInstance } from 'element-plus';
import {
  abortCoachSession,
  fetchCoachAudio,
  fetchCoachTts,
  finishCoachSession,
  getCoachSession,
  startCoachSession,
  submitCoachTurn,
  transcribeCoachAudio,
} from '../../api/coach';
import { useTalentStore } from '../../stores/talent';
import ResumeSnapshotView from '../../components/talent/coach/ResumeSnapshotView.vue';
import { useWavRecorder, MAX_AUDIO_SECONDS, type WavRecordingResult } from '../../components/talent/coach/useWavRecorder';
import {
  BOUNDARY_NOTICE,
  SESSION_BOUNDARY_BANNER,
  STAR_STAGES,
  asArray,
  asRecord,
  createUuid,
  errMessage,
  apiErrorCode,
  formatDateTime,
  modeLabel,
  normalizeTurn,
  normalizeTurns,
  sessionStatusLabel,
  sessionStatusTag,
  starStageCodeOfTag,
  starTagLabel,
  toNum,
  toStr,
  type CoachTurn,
} from '../../components/talent/coach/coachShared';

const AUTO_TTS_STORAGE_KEY = 'zpy_coach_auto_tts';

function readAutoTtsPreference(): boolean {
  try {
    return window.localStorage.getItem(AUTO_TTS_STORAGE_KEY) === 'true';
  } catch {
    return false;
  }
}

const route = useRoute();
const router = useRouter();
const talentStore = useTalentStore();

const sessionId = computed(() => {
  const raw = Array.isArray(route.params.id) ? route.params.id[0] : route.params.id;
  return Number(raw);
});

const loading = ref(true);
const loadError = ref('');
const permissionDenied = ref(false);
const permissionReason = ref('');
const sessionDetail = ref<Record<string, unknown> | null>(null);

const status = ref('READY');
const reportStatus = ref('NONE');
const mode = ref('FREE');
const turnCount = ref(0);
const maxTurns = ref(24);
const version = ref(0);
const scenarioName = ref('');
const candidateLabel = ref('');
const positionTitle = ref('');
const expectedCompetencyBrief = ref<string[]>([]);
const publicResume = ref<Record<string, unknown>>({});
const unlockedFactKeys = ref<string[]>([]);
const overallScore = ref<number | null>(null);
const sessionErrorMessage = ref('');
const turns = ref<CoachTurn[]>([]);

const draftText = ref('');
const clientTurnId = ref(createUuid());
const sending = ref(false);
const sendError = ref('');
const rawAsrTextDraft = ref<string | null>(null);
const audioKeyDraft = ref<string | null>(null);
const audioChannel = ref<'TEXT' | 'VOICE'>('TEXT');
const lastAudioDurationMs = ref<number | null>(null);

const transcribing = ref(false);
const transcribeError = ref('');
const lastRecordedBlob = ref<Blob | null>(null);
const voiceError = ref('');
const voiceNotice = ref('');

const ruleHint = ref<string | null>(null);
const autoTts = ref(readAutoTtsPreference());
const ttsLoadingTurnNo = ref<number | null>(null);
const ttsPlayingTurnNo = ref<number | null>(null);
const ttsError = ref('');
let activeTtsAudio: HTMLAudioElement | null = null;
let activeTtsUrl: string | null = null;

const recordedLoadingTurnNo = ref<number | null>(null);
const activeRecordedAudio = ref<{ turnNo: number; url: string } | null>(null);
const recordedAudioRef = ref<HTMLAudioElement | null>(null);
const recordedError = ref('');

const finishing = ref(false);
const aborting = ref(false);
const actionError = ref('');

const turnsContainerRef = ref<HTMLElement | null>(null);
const questionInputRef = ref<InputInstance | null>(null);
const boundaryCollapseActive = ref<string[]>(['boundary']);
const resumeCollapseActive = ref<string[]>(['publicResume']);

watch(autoTts, (enabled) => {
  try {
    window.localStorage.setItem(AUTO_TTS_STORAGE_KEY, enabled ? 'true' : 'false');
  } catch {
    // 本地存储不可用时仅本次会话生效
  }
});

const isActiveStatus = computed(() => status.value === 'READY' || status.value === 'IN_PROGRESS');
const canOperate = computed(() =>
  Boolean(sessionDetail.value) && isActiveStatus.value && !permissionDenied.value && !loadError.value,
);

const { isRecording, elapsedSeconds, startRecording, stopRecording, cancelRecording } = useWavRecorder({
  maxSeconds: MAX_AUDIO_SECONDS,
  onComplete: (result) => {
    void handleRecordingComplete(result);
  },
  onError: (error) => {
    voiceError.value = error.message;
    voiceNotice.value = '';
  },
});
const canDiscardQuestion = useUnsavedChanges(
  () => !!draftText.value.trim() || !!lastRecordedBlob.value || isRecording.value,
  () => sending.value || transcribing.value || finishing.value || aborting.value,
  '本轮还有未发送的提问或录音，继续会丢失这些内容。',
);
const canSend = computed(() =>
  canOperate.value &&
  !sending.value &&
  !transcribing.value &&
  !isRecording.value &&
  draftText.value.trim().length > 0 &&
  draftText.value.trim().length <= 2000 &&
  turnCount.value < maxTurns.value,
);
const canFinish = computed(() => canOperate.value && turnCount.value >= 2 && !finishing.value && !sending.value && !isRecording.value && !transcribing.value);
const finishDisabledReason = computed(() => {
  if (turnCount.value < 2) return `至少完成 2 轮有效提问后才能生成反馈报告（当前 ${turnCount.value} 轮），不足 2 轮可选择放弃对练`;
  if (turnCount.value >= maxTurns.value && isActiveStatus.value) return '已达最大轮次';
  return '';
});
const asrCorrected = computed(() =>
  rawAsrTextDraft.value !== null && draftText.value.trim() !== rawAsrTextDraft.value.trim(),
);
const remainingTurns = computed(() => Math.max(0, maxTurns.value - turnCount.value));
const turnProgressPct = computed(() => Math.min(100, Math.round((turnCount.value / Math.max(1, maxTurns.value)) * 100)));
const latestTurn = computed(() => turns.value[turns.value.length - 1] ?? null);
const latestComplianceHits = computed(() => latestTurn.value?.complianceHits ?? []);

const questionStats = computed(() => {
  let openCount = 0;
  let closedCount = 0;
  let totalChars = 0;
  const closedRegex = /^(是不是|是否|有没有|能否|能不能|可不可以|会不会|行不行|对吗|对吧)|吗[?？。]*$/;
  const openRegex = /(为什么|怎么|如何|哪些|什么|请介绍|请谈谈|谈谈|描述|讲讲|展开)/;
  for (const turn of turns.value) {
    totalChars += turn.text.length;
    const sentences = turn.text.split(/[?？。\n]/).map((s) => s.trim()).filter(Boolean);
    for (const sentence of sentences) {
      if (openRegex.test(sentence)) openCount += 1;
      else if (closedRegex.test(sentence)) closedCount += 1;
      else openCount += 1;
    }
  }
  return { openCount, closedCount, totalChars };
});

const starStageStats = computed(() => {
  const targetTurns = Math.max(1, Math.min(4, maxTurns.value || 4));
  return STAR_STAGES.map((stage) => {
    const hitTurnNos = new Set<number>();
    const tags = new Set<string>();
    for (const turn of turns.value) {
      const candidates = [...turn.starStageHits, ...turn.ruleTags];
      if (candidates.some((tag) => starStageCodeOfTag(tag) === stage.code)) {
        hitTurnNos.add(turn.turnNo);
      }
      for (const tag of candidates) {
        if (starStageCodeOfTag(tag) === stage.code) tags.add(tag);
      }
    }
    const count = hitTurnNos.size;
    return {
      code: stage.code,
      name: stage.name,
      triggerTag: stage.triggerTag,
      count,
      tags: Array.from(tags),
      percent: count > 0 ? Math.min(100, Math.round((count / targetTurns) * 100)) : 0,
    };
  });
});

const guidedHintDisplay = computed(() => {
  if (ruleHint.value && ruleHint.value.trim()) return ruleHint.value;
  const unhit = starStageStats.value.find((item) => item.count === 0);
  if (unhit) {
    return `「${unhit.code} · ${unhit.name}」环节尚未出现明确触发标签的提问。可结合候选人公开简历中的项目，围绕${unhit.name}补一个开放式问题。`;
  }
  return 'S / T / A / R 四个环节均已有触发记录，可进一步追问方案取舍（为什么这样选、评估过什么风险）或回应候选人的反问。';
});

function setRecordedAudioEl(el: Element | ComponentPublicInstance | null): void {
  recordedAudioRef.value = el instanceof HTMLAudioElement ? el : null;
}

function stopRecordedAudio(): void {
  if (recordedAudioRef.value) {
    recordedAudioRef.value.pause();
  }
  if (activeRecordedAudio.value) {
    URL.revokeObjectURL(activeRecordedAudio.value.url);
    activeRecordedAudio.value = null;
  }
  recordedAudioRef.value = null;
}

function stopTtsPlayback(): void {
  if (activeTtsAudio) {
    activeTtsAudio.pause();
    activeTtsAudio.onended = null;
    activeTtsAudio.onerror = null;
    activeTtsAudio = null;
  }
  if (activeTtsUrl) {
    URL.revokeObjectURL(activeTtsUrl);
    activeTtsUrl = null;
  }
  ttsPlayingTurnNo.value = null;
}

onBeforeUnmount(() => {
  stopTtsPlayback();
  stopRecordedAudio();
});

function applyMetaFromDetail(detail: Record<string, unknown>): void {
  status.value = toStr(detail.status, status.value);
  reportStatus.value = toStr(detail.reportStatus, reportStatus.value);
  version.value = toNum(detail.version) ?? version.value;
  const parsedTurns = normalizeTurns(detail.turns);
  turnCount.value = toNum(detail.turnCount) ?? (parsedTurns.length || turnCount.value);
  maxTurns.value = toNum(detail.maxTurns) ?? toNum(asRecord(detail.scenarioSnapshot)?.maxTurns) ?? maxTurns.value;
  unlockedFactKeys.value = asArray(detail.unlockedFactKeys).map((v) => toStr(v)).filter(Boolean);
  overallScore.value = toNum(detail.overallScore);
  sessionErrorMessage.value = toStr(detail.errorMessage);
}

function applySessionDetail(detail: Record<string, unknown>): void {
  sessionDetail.value = detail;
  mode.value = toStr(detail.mode, 'FREE') === 'GUIDED' ? 'GUIDED' : 'FREE';
  scenarioName.value = toStr(detail.scenarioName) || toStr(asRecord(detail.scenarioSnapshot)?.scenarioName) || `情境 #${toStr(detail.scenarioId, '—')}`;
  candidateLabel.value = toStr(detail.candidateLabel, 'AI 候选人');
  positionTitle.value = toStr(detail.positionTitle) || toStr(asRecord(detail.publicResume)?.targetPosition);
  expectedCompetencyBrief.value = asArray(detail.expectedCompetencyBrief)
    .map((item) => (typeof item === 'string' ? item : toStr(asRecord(item)?.title) || toStr(asRecord(item)?.content)))
    .filter(Boolean);
  publicResume.value = asRecord(detail.publicResume) ?? asRecord(detail.resumeSnapshot) ?? {};
  if (typeof detail.ruleHint === 'string') ruleHint.value = detail.ruleHint;
  const serverTurns = normalizeTurns(detail.turns);
  turns.value = serverTurns;
  applyMetaFromDetail(detail);
  turnCount.value = Math.max(turnCount.value, turns.value.length);

  const ownerId = toNum(detail.interviewerUserId ?? detail.interviewer_user_id);
  const currentUid = talentStore.context?.userId ?? null;
  permissionDenied.value = false;
  permissionReason.value = '';
  if (ownerId !== null && currentUid !== null && ownerId !== currentUid) {
    permissionDenied.value = true;
    permissionReason.value = `本场对练发起人为用户 #${ownerId}，与您当前登录身份（#${currentUid}）不一致。进行中的对练室仅本人可进入，管理者可查看已完成报告。`;
  }
  if (!talentStore.hasPerm('coach:practice')) {
    permissionDenied.value = true;
    permissionReason.value = '当前账号缺少 coach:practice 权限，无法参与模拟对练提问。';
  }
}

async function loadSession(initial = true): Promise<void> {
  if (!Number.isFinite(sessionId.value) || sessionId.value <= 0) {
    loading.value = false;
    loadError.value = '对练会话编号不合法，请从大厅重新进入';
    return;
  }
  if (initial) loading.value = true;
  loadError.value = '';
  try {
    let detail: Record<string, unknown>;
    try {
      const started = await startCoachSession(sessionId.value);
      detail = started && typeof started === 'object' ? started : await getCoachSession(sessionId.value);
      try {
        detail = await getCoachSession(sessionId.value);
      } catch {
        // start 已返回完整会话视图时，兼容保留 start 结果
      }
    } catch (startErr) {
      try {
        detail = await getCoachSession(sessionId.value);
      } catch (getErr) {
        throw getErr instanceof Error ? getErr : startErr;
      }
    }
    applySessionDetail(detail);
  } catch (err) {
    loadError.value = errMessage(err);
  } finally {
    if (initial) loading.value = false;
  }
}

async function refreshSessionMeta(): Promise<void> {
  try {
    const detail = await getCoachSession(sessionId.value);
    applyMetaFromDetail(detail);
    const serverTurns = normalizeTurns(detail.turns);
    if (serverTurns.length >= turns.value.length) turns.value = serverTurns;
  } catch {
    // 本地已追加成功轮次，元数据下次提交前还会重新拉取
  }
}

async function freshVersion(): Promise<number> {
  try {
    const detail = await getCoachSession(sessionId.value);
    const v = toNum(detail.version);
    if (v !== null) version.value = v;
    const tc = toNum(detail.turnCount);
    if (tc !== null) turnCount.value = tc;
    return version.value;
  } catch {
    return version.value;
  }
}

function upsertTurn(turn: CoachTurn): void {
  const index = turns.value.findIndex(
    (item) => item.turnNo === turn.turnNo || (turn.clientTurnId && item.clientTurnId === turn.clientTurnId),
  );
  if (index >= 0) turns.value[index] = turn;
  else turns.value.push(turn);
  turns.value = [...turns.value].sort((a, b) => a.turnNo - b.turnNo);
}

function scrollTurnsToBottom(): void {
  void nextTick(() => {
    const el = turnsContainerRef.value;
    if (el) el.scrollTo({ top: el.scrollHeight, behavior: 'smooth' });
  });
}

function buildTurnFromSubmitResponse(resp: Record<string, unknown>, sentText: string, sentChannel: 'TEXT' | 'VOICE', sentRawAsr: string | null, sentAudioKey: string | null, sentClientTurnId: string): CoachTurn {
  const turnObj = asRecord(resp.turn);
  if (turnObj) {
    const normalized = normalizeTurn(turnObj, turnCount.value);
    return {
      ...normalized,
      text: normalized.text || sentText,
      rawAsrText: normalized.rawAsrText ?? sentRawAsr,
      audioKey: normalized.audioKey ?? sentAudioKey,
      channel: normalized.channel || sentChannel,
      clientTurnId: normalized.clientTurnId || sentClientTurnId,
      turnNo: toNum(turnObj.turnNo ?? resp.turnNo) ?? turnCount.value + 1,
      asrCorrected: normalized.rawAsrText !== null
        ? normalized.asrCorrected
        : sentRawAsr !== null && sentRawAsr.trim() !== sentText,
    };
  }
  const candidateObj = asRecord(resp.candidate);
  const ruleSignals = asRecord(resp.ruleSignals);
  return normalizeTurn(
    {
      turnNo: resp.turnNo ?? turnCount.value + 1,
      clientTurnId: sentClientTurnId,
      channel: sentChannel,
      text: sentText,
      rawAsrText: sentRawAsr,
      audioKey: sentAudioKey,
      candidateText: toStr(candidateObj?.text) || toStr(resp.candidateText) || toStr(resp.answerText),
      candidateQuestion: candidateObj?.question ?? resp.candidateQuestion ?? null,
      ttsAvailable: candidateObj?.ttsAvailable ?? true,
      starStageHits: ruleSignals?.starStageHits ?? [],
      ruleTags: ruleSignals?.ruleTags ?? [],
      complianceHits: ruleSignals?.complianceHits ?? [],
      responseSource: ruleSignals?.responseSource ?? 'LLM',
    },
    turnCount.value,
  );
}

async function handleTurnConflict(submittedClientTurnId: string): Promise<void> {
  try {
    const detail = await getCoachSession(sessionId.value);
    const serverTurns = normalizeTurns(detail.turns);
    turns.value = serverTurns;
    applyMetaFromDetail(detail);
    const committed = serverTurns.find((item) => item.clientTurnId === submittedClientTurnId);
    if (committed) {
      draftText.value = '';
      rawAsrTextDraft.value = null;
      audioKeyDraft.value = null;
      audioChannel.value = 'TEXT';
      lastAudioDurationMs.value = null;
      lastRecordedBlob.value = null;
      clientTurnId.value = createUuid();
      sendError.value = '';
      ElMessage.info('该轮已在服务端提交成功，已同步最新对话记录');
      return;
    }
    ElMessage.warning('会话轮次已被并发更新，已刷新本地进度；您的输入已保留，请点击重试');
  } catch {
    ElMessage.warning('检测到会话版本冲突（44004），已保留您的输入，请刷新后重试');
  }
}

async function submitCurrentTurn(): Promise<void> {
  if (!canSend.value) return;
  sending.value = true;
  sendError.value = '';
  ttsError.value = '';

  const textToSend = draftText.value.trim();
  const channel = audioChannel.value === 'VOICE' ? 'VOICE' : 'TEXT';
  const rawAsr = rawAsrTextDraft.value;
  const audioKey = audioKeyDraft.value;
  const turnClientId = clientTurnId.value;

  try {
    const resp = await submitCoachTurn(sessionId.value, {
      clientTurnId: turnClientId,
      text: textToSend,
      channel,
      rawAsrText: rawAsr,
      audioKey,
      expectedTurnCount: turnCount.value,
    });

    const newTurn = buildTurnFromSubmitResponse(resp, textToSend, channel, rawAsr, audioKey, turnClientId);
    upsertTurn(newTurn);
    turnCount.value = toNum(resp.turnCount) ?? Math.max(turnCount.value + 1, turns.value.length);
    version.value = toNum(resp.version) ?? version.value + 1;
    status.value = toStr(resp.sessionStatus, status.value === 'READY' ? 'IN_PROGRESS' : status.value);
    reportStatus.value = toStr(resp.reportStatus, reportStatus.value);
    if (typeof resp.ruleHint === 'string') ruleHint.value = resp.ruleHint;
    if (Array.isArray(resp.unlockedFactKeys)) {
      unlockedFactKeys.value = resp.unlockedFactKeys.map((v) => toStr(v)).filter(Boolean);
    }

    draftText.value = '';
    rawAsrTextDraft.value = null;
    audioKeyDraft.value = null;
    audioChannel.value = 'TEXT';
    lastAudioDurationMs.value = null;
    lastRecordedBlob.value = null;
    transcribeError.value = '';
    voiceNotice.value = '';
    clientTurnId.value = createUuid();

    scrollTurnsToBottom();
    if (autoTts.value && newTurn.candidateText && newTurn.ttsAvailable) {
      void playTts(newTurn.turnNo);
    }

    if (status.value === 'GENERATING_REPORT' || status.value === 'COMPLETED') {
      ElMessage.info('已达到本场最大轮次，正在生成反馈报告');
      router.push(`/talent/coach/${sessionId.value}/report`);
    } else {
      void refreshSessionMeta();
    }
  } catch (err) {
    sendError.value = errMessage(err);
    if (apiErrorCode(err) === 44004) {
      await handleTurnConflict(turnClientId);
    }
  } finally {
    sending.value = false;
  }
}

async function playTts(turnNo: number): Promise<void> {
  if (ttsLoadingTurnNo.value !== null) return;
  stopTtsPlayback();
  ttsError.value = '';
  ttsLoadingTurnNo.value = turnNo;
  try {
    const blob = await fetchCoachTts(sessionId.value, turnNo);
    const url = URL.createObjectURL(blob);
    const audio = new Audio(url);
    activeTtsAudio = audio;
    activeTtsUrl = url;
    ttsPlayingTurnNo.value = turnNo;
    const cleanup = () => {
      if (activeTtsAudio === audio) stopTtsPlayback();
    };
    audio.onended = cleanup;
    audio.onerror = () => {
      if (activeTtsAudio === audio) {
        ttsError.value = `第 ${turnNo} 轮语音播放失败，已保留文字回答供阅读`;
        stopTtsPlayback();
      }
    };
    await audio.play();
  } catch (err) {
    stopTtsPlayback();
    ttsError.value = `TTS 语音朗读暂不可用：${errMessage(err)}（不影响文字问答与评分）`;
  } finally {
    ttsLoadingTurnNo.value = null;
  }
}

async function playRecordedAudio(turn: CoachTurn): Promise<void> {
  if (!turn.audioKey || recordedLoadingTurnNo.value !== null) return;
  recordedError.value = '';
  recordedLoadingTurnNo.value = turn.turnNo;
  stopRecordedAudio();
  try {
    const blob = await fetchCoachAudio(sessionId.value, turn.audioKey);
    const url = URL.createObjectURL(blob);
    activeRecordedAudio.value = { turnNo: turn.turnNo, url };
    await nextTick();
    if (recordedAudioRef.value) {
      await recordedAudioRef.value.play().catch(() => undefined);
    }
  } catch (err) {
    stopRecordedAudio();
    recordedError.value = `第 ${turn.turnNo} 轮原声加载失败：${errMessage(err)}`;
  } finally {
    recordedLoadingTurnNo.value = null;
  }
}

async function handleRecordingComplete(result: WavRecordingResult): Promise<void> {
  lastRecordedBlob.value = result.blob;
  lastAudioDurationMs.value = result.durationMs;
  voiceNotice.value = result.autoStopped
    ? `已达到 120 秒录音上限自动停止（时长 ${(result.durationMs / 1000).toFixed(1)} 秒），正在转写`
    : `录音完成（时长 ${(result.durationMs / 1000).toFixed(1)} 秒），正在转写为文字`;
  await transcribeRecordedAudio();
}

async function startVoiceRecording(): Promise<void> {
  if (isRecording.value || !await canDiscardQuestion()) return;
  voiceError.value = '';
  voiceNotice.value = '';
  transcribeError.value = '';
  try {
    await startRecording();
    audioKeyDraft.value = null;
    rawAsrTextDraft.value = null;
    audioChannel.value = 'TEXT';
    lastRecordedBlob.value = null;
    lastAudioDurationMs.value = null;
  } catch (err) {
    voiceError.value = errMessage(err);
  }
}

async function stopVoiceRecording(): Promise<void> {
  await stopRecording();
}

async function cancelVoiceRecording(): Promise<void> {
  await cancelRecording();
  voiceNotice.value = '已取消本次录音，未上传任何音频';
  voiceError.value = '';
}

async function transcribeRecordedAudio(): Promise<void> {
  const blob = lastRecordedBlob.value;
  if (!blob || transcribing.value) return;
  transcribing.value = true;
  transcribeError.value = '';
  voiceError.value = '';
  try {
    const res = await transcribeCoachAudio(sessionId.value, blob, 'question.wav');
    const rawAsr = toStr(res.rawAsrText);
    draftText.value = rawAsr;
    rawAsrTextDraft.value = rawAsr;
    audioKeyDraft.value = res.audioKey ?? null;
    audioChannel.value = 'VOICE';
    if (res.durationMs) lastAudioDurationMs.value = res.durationMs;
    voiceNotice.value = 'ASR 转写已填入输入框：请核对或修改后点击「发送」，未发送前不会计入对练轮次';
    await nextTick();
    questionInputRef.value?.focus();
  } catch (err) {
    transcribeError.value = errMessage(err);
    voiceNotice.value = '';
    audioChannel.value = rawAsrTextDraft.value !== null ? 'VOICE' : 'TEXT';
  } finally {
    transcribing.value = false;
  }
}

function restoreRawAsr(): void {
  if (rawAsrTextDraft.value !== null) draftText.value = rawAsrTextDraft.value;
}

async function finishSession(): Promise<void> {
  if (!canFinish.value || !await canDiscardQuestion()) return;
  finishing.value = true;
  actionError.value = '';
  try {
    const expectedVersion = await freshVersion();
    try {
      await finishCoachSession(sessionId.value, expectedVersion);
    } catch (err) {
      const code = apiErrorCode(err);
      if (code === 40004 || code === 44004) {
        const retryVersion = await freshVersion();
        await finishCoachSession(sessionId.value, retryVersion);
      } else {
        throw err;
      }
    }
    draftText.value = '';
    lastRecordedBlob.value = null;
    router.push(`/talent/coach/${sessionId.value}/report`);
  } catch (err) {
    actionError.value = errMessage(err);
  } finally {
    finishing.value = false;
  }
}

async function abortSession(): Promise<void> {
  if (aborting.value || sending.value || finishing.value || transcribing.value || isRecording.value) return;
  try {
    await ElMessageBox.confirm(
      '放弃后本场对练将丢失未发送的提问，不会生成评分报告，已产生的文字与录音仅保留备查且不计分。确认放弃本场对练？',
      '放弃对练确认',
      {
        type: 'warning',
        confirmButtonText: '确认放弃',
        cancelButtonText: '继续对练',
        distinguishCancelAndClose: true,
      },
    );
  } catch {
    return;
  }

  aborting.value = true;
  actionError.value = '';
  try {
    const expectedVersion = await freshVersion();
    try {
      await abortCoachSession(sessionId.value, expectedVersion);
    } catch (err) {
      if (apiErrorCode(err) === 40004) {
        const retryVersion = await freshVersion();
        await abortCoachSession(sessionId.value, retryVersion);
      } else {
        throw err;
      }
    }
    draftText.value = '';
    lastRecordedBlob.value = null;
    ElMessage.info('已放弃本场对练（不评分）');
    router.push('/talent/coach');
  } catch (err) {
    actionError.value = errMessage(err);
  } finally {
    aborting.value = false;
  }
}

function goReport(): void {
  router.push(`/talent/coach/${sessionId.value}/report`);
}

function goHall(): void {
  router.push('/talent/coach');
}

function focusInputForQuestion(): void {
  questionInputRef.value?.focus();
}

onMounted(() => {
  void loadSession(true);
});
</script>

<template>
  <section class="coach-session-page talent-view-root" data-testid="coach-session-view">
    <header class="session-topbar zpy-card">
      <div class="session-topbar-main">
        <el-button link class="back-link" @click="goHall">← 返回对练大厅</el-button>
        <div class="session-title-group">
          <h1 class="zpy-display session-page-title">{{ scenarioName || '模拟面试对练室' }}</h1>
          <div class="session-meta-line">
            <span>候选人：{{ candidateLabel || 'AI 候选人' }}</span>
            <span class="meta-sep">·</span>
            <span>{{ modeLabel(mode) }}</span>
            <el-tag size="small" :type="sessionStatusTag(status)">{{ sessionStatusLabel(status) }}</el-tag>
            <span class="meta-sep">·</span>
            <span>轮次 <strong class="zpy-num">{{ turnCount }}</strong> / <span class="zpy-num">{{ maxTurns }}</span></span>
          </div>
        </div>
      </div>

      <div class="session-topbar-actions">
        <div class="auto-tts-switch">
          <span class="switch-label">自动语音播报</span>
          <el-switch v-model="autoTts" data-testid="auto-tts-switch" />
        </div>
        <div class="finish-action-wrap">
          <el-button
            type="primary"
            :disabled="!canFinish"
            :loading="finishing"
            class="finish-session-btn"
            data-testid="finish-coach-session"
            @click="finishSession"
          >
            结束并生成反馈
          </el-button>
          <span v-if="finishDisabledReason" class="finish-disabled-reason">{{ finishDisabledReason }}</span>
        </div>
        <el-button
          type="danger"
          plain
          :disabled="!canOperate || aborting"
          :loading="aborting"
          data-testid="abort-coach-session"
          @click="abortSession"
        >
          放弃对练
        </el-button>
      </div>
    </header>

    <div v-if="actionError" class="session-action-alert">
      <el-alert type="error" :title="actionError" show-icon closable @close="actionError = ''" />
    </div>

    <div v-if="loading" class="session-loading zpy-card" v-loading="true" element-loading-text="正在初始化对练会话并加载公开简历…">
      <el-skeleton :rows="8" animated />
    </div>

    <div v-else-if="loadError" class="session-state-panel zpy-card">
      <el-alert
        type="error"
        :title="loadError"
        show-icon
        :closable="false"
        class="session-block-alert"
        data-testid="session-load-error"
      />
      <div class="state-actions">
        <el-button type="primary" @click="loadSession(true)">重试加载对练</el-button>
        <el-button @click="goHall">返回大厅</el-button>
        <el-button link type="primary" @click="goReport">尝试查看报告页</el-button>
      </div>
    </div>

    <div v-else-if="permissionDenied" class="session-state-panel zpy-card" data-testid="session-access-denied">
      <el-alert
        type="error"
        title="无权进入本场对练室"
        :description="permissionReason"
        show-icon
        :closable="false"
        class="session-block-alert"
      />
      <div class="state-actions">
        <el-button type="primary" @click="goReport">查看反馈报告（如已生成）</el-button>
        <el-button @click="goHall">返回对练大厅</el-button>
      </div>
    </div>

    <div v-else-if="!isActiveStatus" class="session-state-panel zpy-card" data-testid="session-non-active-state">
      <template v-if="status === 'COMPLETED'">
        <el-result icon="success" title="本场对练已完成" :sub-title="`已完成 ${turnCount} 轮问答${overallScore !== null ? `，综合参考分 ${overallScore}` : ''}。反馈报告可在报告页查看或复核。`">
          <template #extra>
            <el-button type="primary" @click="goReport">查看反馈与回放报告</el-button>
            <el-button @click="goHall">返回大厅</el-button>
          </template>
        </el-result>
      </template>
      <template v-else-if="status === 'GENERATING_REPORT'">
        <el-result icon="info" title="反馈报告正在生成中" sub-title="候选人提问轮次已封存，异步评估完成后即可查看五维锚点反馈与隐藏事实复盘。">
          <template #extra>
            <el-button type="primary" @click="goReport">查看报告生成进度</el-button>
            <el-button @click="goHall">返回大厅</el-button>
          </template>
        </el-result>
      </template>
      <template v-else-if="status === 'REPORT_FAILED'">
        <el-result icon="warning" title="报告生成失败" :sub-title="sessionErrorMessage || '已产生的问答轮次仍保留，可在报告页选择重新生成报告或返回继续对练。'">
          <template #extra>
            <el-button type="primary" @click="goReport">前往报告页处理</el-button>
            <el-button @click="goHall">返回大厅</el-button>
          </template>
        </el-result>
      </template>
      <template v-else>
        <el-empty :description="status === 'ABORTED' ? '本场对练已放弃，不生成评分报告' : `当前会话状态（${status}）不可在实时对练室提问`">
          <el-button type="primary" @click="goHall">返回对练大厅</el-button>
        </el-empty>
      </template>
    </div>

    <template v-else>
      <div class="session-columns">
        <!-- 左栏：岗位标准 + 公开简历 + 边界折叠卡 -->
        <aside class="session-left-col">
          <section class="zpy-card side-panel">
            <div class="panel-head">
              <span class="zpy-eyebrow">岗位与情境摘要</span>
              <el-tag size="small" effect="plain" type="primary">{{ mode }}</el-tag>
            </div>
            <h2 class="panel-title zpy-display">{{ positionTitle || '目标岗位未单独标注' }}</h2>
            <p class="panel-sub-line">最多 {{ maxTurns }} 轮 · 当前已进行 {{ turnCount }} 轮</p>
            <div v-if="expectedCompetencyBrief.length" class="competency-list">
              <div v-for="(brief, idx) in expectedCompetencyBrief" :key="idx" class="competency-item">
                {{ brief }}
              </div>
            </div>
            <el-empty v-else description="暂无岗位标准摘要字段" :image-size="44" />
          </section>

          <section class="zpy-card side-panel">
            <div class="panel-head">
              <span class="zpy-eyebrow">候选人公开简历</span>
              <el-tag size="small" type="success" effect="plain">公开可见</el-tag>
            </div>
            <el-collapse v-model="resumeCollapseActive" class="resume-collapse">
              <el-collapse-item title="展开 / 收起公开简历快照" name="publicResume">
                <ResumeSnapshotView :resume="publicResume" :compact="true" :max-collapsed="6" />
              </el-collapse-item>
            </el-collapse>
            <p class="no-spoiler-note">隐藏事实层不在此下发；只有命中触发规则的提问才会让候选人自然释放细节。</p>
          </section>

          <section class="zpy-card side-panel boundary-panel">
            <el-collapse v-model="boundaryCollapseActive" class="boundary-collapse">
              <el-collapse-item title="语音/情绪/非语言边界说明" name="boundary">
                <p class="boundary-text">{{ BOUNDARY_NOTICE }}</p>
                <ul class="boundary-mini-list">
                  <li>录音仅做 ASR 转写，确认文本与原始 ASR 分开保留。</li>
                  <li>候选人语音为 TTS 合成朗读（TTS_SYNTHESIZED），非真人语气。</li>
                  <li>不申请摄像头权限，不识别声纹、表情、微表情、眼神或姿态。</li>
                  <li>字数、轮数等统计为描述性参考，不直接等同沟通能力定性结论。</li>
                </ul>
              </el-collapse-item>
            </el-collapse>
          </section>
        </aside>

        <!-- 中栏：常驻边界横幅 + 对话流 + 输入区 -->
        <main class="session-center-col">
          <div class="session-boundary-banner" data-testid="coach-boundary-banner" role="note">
            <span class="banner-badge">边界提示</span>
            <p>{{ SESSION_BOUNDARY_BANNER }}</p>
          </div>

          <el-alert
            v-if="ttsError"
            type="warning"
            :title="ttsError"
            show-icon
            closable
            class="session-inline-alert"
            @close="ttsError = ''"
          />
          <el-alert
            v-if="recordedError"
            type="warning"
            :title="recordedError"
            show-icon
            closable
            class="session-inline-alert"
            @close="recordedError = ''"
          />

          <div ref="turnsContainerRef" class="turns-scroll-area zpy-card" data-testid="turns-container">
            <el-empty
              v-if="!turns.length && !sending"
              description="尚未开始提问。建议先请候选人介绍一段公开项目背景，再逐步追问任务目标、个人行动与量化结果。"
              :image-size="76"
            />

            <div class="turn-list">
              <div v-for="turn in turns" :key="`${turn.turnNo}-${turn.clientTurnId}`" class="turn-block" :id="`turn-${turn.turnNo}`">
                <!-- 面试官 -->
                <div class="turn-row interviewer-row">
                  <div class="turn-bubble interviewer-bubble">
                    <div class="bubble-meta">
                      <span class="speaker-name">我 · 面试官</span>
                      <el-tag size="small" effect="plain" :type="turn.channel === 'VOICE' ? 'warning' : 'info'">
                        {{ turn.channel === 'VOICE' ? '语音提问' : '文字提问' }}
                      </el-tag>
                      <span class="bubble-time zpy-num">{{ formatDateTime(turn.occurredAt) }}</span>
                    </div>
                    <p class="turn-text">{{ turn.text }}</p>

                    <div v-if="turn.rawAsrText !== null" class="asr-compare-inline">
                      <div class="asr-compare-head">
                        <span>原始 ASR 转写</span>
                        <el-tag size="small" :type="turn.asrCorrected ? 'warning' : 'success'" effect="plain">
                          {{ turn.asrCorrected ? '已人工修订（asrCorrected=true）' : '未修订' }}
                        </el-tag>
                      </div>
                      <p class="raw-asr-line">{{ turn.rawAsrText }}</p>
                    </div>

                    <div v-if="turn.audioKey" class="audio-action-line">
                      <el-button
                        size="small"
                        link
                        type="primary"
                        :loading="recordedLoadingTurnNo === turn.turnNo"
                        @click="playRecordedAudio(turn)"
                      >
                        播放我的原声（RECORDED）
                      </el-button>
                    </div>
                  </div>
                </div>

                <!-- AI 候选人 -->
                <div class="turn-row candidate-row">
                  <div class="turn-bubble candidate-bubble">
                    <div class="bubble-meta">
                      <span class="speaker-name">AI 模拟候选人</span>
                      <el-tag v-if="turn.responseSource === 'RULE_TEMPLATE'" size="small" type="warning" effect="plain">
                        规则模板应答（离线）
                      </el-tag>
                      <el-tag v-else size="small" type="primary" effect="plain">文字与合成语音</el-tag>
                      <span class="bubble-turn-no zpy-num">第 {{ turn.turnNo }} 轮</span>
                    </div>
                    <p class="turn-text">{{ turn.candidateText || '（候选人本轮未返回文本回答）' }}</p>

                    <div v-if="turn.candidateQuestion" class="candidate-question-card" :data-testid="`candidate-question-${turn.turnNo}`">
                      <div class="question-card-head">
                        <strong>候选人反问</strong>
                        <el-button size="small" link type="primary" @click="focusInputForQuestion">去回应</el-button>
                      </div>
                      <p>{{ turn.candidateQuestion }}</p>
                      <span class="question-card-hint">回应时请基于已发布吸引政策与事实口径，避免夸大或承诺保底晋升/薪酬。</span>
                    </div>

                    <div class="bubble-actions-row">
                      <el-button
                        size="small"
                        plain
                        :loading="ttsLoadingTurnNo === turn.turnNo"
                        :type="ttsPlayingTurnNo === turn.turnNo ? 'primary' : 'default'"
                        class="tts-play-btn"
                        :data-testid="`tts-play-${turn.turnNo}`"
                        @click="playTts(turn.turnNo)"
                      >
                        语音播报
                      </el-button>
                      <span class="tts-origin-label">AI 合成朗读，仅供参考</span>
                    </div>

                    <div v-if="turn.starStageHits.length || turn.ruleTags.length || turn.complianceHits.length" class="turn-tags-row">
                      <el-tag v-for="tag in turn.starStageHits" :key="`star-${turn.turnNo}-${tag}`" size="small" type="primary" effect="plain">
                        {{ starTagLabel(tag) }}
                      </el-tag>
                      <el-tag
                        v-for="tag in turn.ruleTags.filter((t) => !turn.starStageHits.includes(t))"
                        :key="`rule-${turn.turnNo}-${tag}`"
                        size="small"
                        type="info"
                        effect="plain"
                      >
                        {{ tag }}
                      </el-tag>
                      <el-tag v-for="tag in turn.complianceHits" :key="`comp-${turn.turnNo}-${tag}`" size="small" type="danger">
                        合规提醒：{{ tag }}
                      </el-tag>
                    </div>
                  </div>
                </div>
              </div>

              <div v-if="sending" class="turn-row candidate-row" data-testid="turn-sending-indicator">
                <div class="turn-bubble candidate-bubble is-pending">
                  <div class="bubble-meta">
                    <span class="speaker-name">AI 模拟候选人</span>
                    <el-tag size="small" type="info">生成中</el-tag>
                  </div>
                  <p class="pending-text">候选人正在结合已解锁事实组织回答，并进行事实与数字白名单守卫校验…</p>
                </div>
              </div>
            </div>
          </div>

          <!-- 原声播放器（单实例，切换或卸载时 revoke） -->
          <div v-if="activeRecordedAudio" class="recorded-player-bar zpy-card">
            <span class="recorded-player-label">第 {{ activeRecordedAudio.turnNo }} 轮面试官原声（RECORDED）</span>
            <audio
              :key="activeRecordedAudio.url"
              :ref="setRecordedAudioEl"
              :src="activeRecordedAudio.url"
              controls
              class="inline-audio"
            />
            <el-button size="small" link @click="stopRecordedAudio">关闭播放器</el-button>
          </div>

          <!-- 发送失败保留草稿重试条 -->
          <el-alert
            v-if="sendError"
            type="warning"
            :title="`AI 候选人应答暂不可用：${sendError}`"
            show-icon
            :closable="false"
            class="session-inline-alert send-error-alert"
            data-testid="turn-send-error"
          >
            <template #default>
              <p class="send-error-desc">您输入的问题尚未确认提交，原文与同一 clientTurnId 已保留，可直接点击重试。</p>
              <el-button size="small" type="primary" :loading="sending" data-testid="retry-turn-btn" @click="submitCurrentTurn">
                重试发送本轮
              </el-button>
            </template>
          </el-alert>

          <!-- 输入区 -->
          <section class="zpy-card input-composer" data-testid="question-composer">
            <div v-if="rawAsrTextDraft !== null" class="raw-asr-draft-box" data-testid="raw-asr-compare">
              <div class="raw-asr-draft-head">
                <strong>核对语音识别原文</strong>
                <div class="raw-asr-draft-tags">
                  <el-tag size="small" :type="asrCorrected ? 'warning' : 'success'" effect="plain">
                    {{ asrCorrected ? '已修订（asrCorrected=true）' : '未修订（asrCorrected=false）' }}
                  </el-tag>
                  <el-button size="small" link type="primary" :disabled="!asrCorrected" @click="restoreRawAsr">恢复原始转写</el-button>
                </div>
              </div>
              <p class="raw-asr-draft-text">{{ rawAsrTextDraft || '（本次转写为空，请补充文字）' }}</p>
              <p class="raw-asr-draft-foot">
                原声时长 {{ lastAudioDurationMs !== null ? `${(lastAudioDurationMs / 1000).toFixed(1)} 秒` : '—' }}；只有点击「发送」后才作为正式提问轮次提交，评分证据只基于确认文本。
              </p>
            </div>

            <el-input
              ref="questionInputRef"
              v-model="draftText"
              type="textarea"
              :rows="3"
              maxlength="2000"
              show-word-limit
              resize="vertical"
              :disabled="!canOperate || sending || transcribing || isRecording || finishing || aborting"
              placeholder="输入您的面试提问（Ctrl + Enter 发送）；也可点击右侧麦克风录音，转写确认后再发送…"
              data-testid="coach-question-input"
              @keydown.ctrl.enter.prevent="submitCurrentTurn"
              @keydown.meta.enter.prevent="submitCurrentTurn"
            />

            <div v-if="isRecording" class="recording-status-bar" data-testid="recording-status-bar">
              <div class="recording-top">
                <span class="recording-pulse" />
                <strong>正在录音（仅采集麦克风音频，不开启摄像头）</strong>
                <span class="recording-seconds zpy-num">{{ elapsedSeconds.toFixed(1) }}s / {{ MAX_AUDIO_SECONDS }}s</span>
              </div>
              <el-progress :percentage="Math.min(100, (elapsedSeconds / MAX_AUDIO_SECONDS) * 100)" :stroke-width="6" :show-text="false" />
              <p class="recording-hint">录音满 120 秒会自动停止。</p>
            </div>

            <el-alert v-if="voiceError" type="error" :title="voiceError" show-icon closable class="composer-alert" @close="voiceError = ''" />
            <el-alert
              v-if="transcribeError"
              type="error"
              :title="`语音转写失败：${transcribeError}`"
              show-icon
              :closable="false"
              class="composer-alert"
              data-testid="transcribe-error"
            >
              <template #default>
                <el-button size="small" type="primary" plain :loading="transcribing" @click="transcribeRecordedAudio">重试转写这段录音</el-button>
                <span class="composer-alert-hint">也可直接在下方文本框修改或重新输入后发送</span>
              </template>
            </el-alert>
            <p v-if="voiceNotice && !transcribeError" class="voice-notice-line">{{ voiceNotice }}</p>

            <div class="composer-actions">
              <div class="composer-left-actions">
                <el-button
                  v-if="!isRecording"
                  :type="transcribing ? 'info' : 'default'"
                  :disabled="!canOperate || sending || transcribing || turnCount >= maxTurns"
                  class="record-audio-btn"
                  data-testid="record-audio-btn"
                  @click="startVoiceRecording"
                >
                  {{ transcribing ? '正在转写…' : '开始录音' }}
                </el-button>
                <template v-else>
                  <el-button type="danger" class="record-stop-btn" data-testid="stop-audio-btn" @click="stopVoiceRecording">
                    停止录音
                  </el-button>
                  <el-button link type="info" @click="cancelVoiceRecording">取消本次录音</el-button>
                </template>
                <span class="composer-mode-hint">语音提问 ≤120s，停止后自动转写确认</span>
                <span class="composer-mode-hint">
                  当前发送通道：{{ audioChannel === 'VOICE' ? 'VOICE（语音转写确认）' : 'TEXT（文字）' }}
                </span>
              </div>

              <div class="composer-right-actions">
                <span v-if="turnCount >= maxTurns" class="max-turns-warning">已达本场轮次上限</span>
                <el-button
                  type="primary"
                  :disabled="!canSend"
                  :loading="sending"
                  data-testid="send-turn-btn"
                  class="send-turn-btn"
                  @click="submitCurrentTurn"
                >
                  {{ sendError ? '重试发送' : '发送' }}
                </el-button>
              </div>
            </div>
          </section>
        </main>

        <!-- 右栏：规则进度与 STAR chips -->
        <aside class="session-right-col">
          <section class="zpy-card side-panel">
            <div class="panel-head">
              <span class="zpy-eyebrow">规则进度（客观参考）</span>
              <el-tag size="small" effect="plain">{{ mode }}</el-tag>
            </div>
            <div class="progress-block">
              <div class="progress-label-line">
                <span>已进行轮次</span>
                <strong class="zpy-num">{{ turnCount }} / {{ maxTurns }}</strong>
              </div>
              <el-progress :percentage="turnProgressPct" :stroke-width="8" :show-text="false" />
              <p class="muted-small">剩余可提问 {{ remainingTurns }} 轮；解锁事实层累计 {{ unlockedFactKeys.length }} 个（仅计数）</p>
            </div>

            <div class="stat-mini-grid">
              <div class="stat-mini-cell">
                <span class="zpy-num">{{ questionStats.openCount }}</span>
                <small>开放问句参考</small>
              </div>
              <div class="stat-mini-cell">
                <span class="zpy-num">{{ questionStats.closedCount }}</span>
                <small>封闭问句参考</small>
              </div>
              <div class="stat-mini-cell">
                <span class="zpy-num">{{ questionStats.totalChars }}</span>
                <small>确认提问总字数</small>
              </div>
            </div>
            <p class="muted-small">描述性统计，仅作复盘参考，不单独构成沟通能力定性结论。</p>
          </section>

          <section class="zpy-card side-panel">
            <div class="panel-head">
              <span class="zpy-eyebrow">STAR 触发进度</span>
              <el-tag size="small" type="info" effect="plain">不含隐藏内容</el-tag>
            </div>
            <div class="star-progress-list">
              <div v-for="stage in starStageStats" :key="stage.code" class="star-stage-item">
                <div class="star-stage-head">
                  <strong><span class="star-code zpy-num">{{ stage.code }}</span> {{ stage.name }}</strong>
                  <el-tag size="small" :type="stage.count > 0 ? 'success' : 'info'" effect="plain">
                    {{ stage.count > 0 ? `命中 ${stage.count} 轮` : '未命中' }}
                  </el-tag>
                </div>
                <el-progress :percentage="stage.percent" :stroke-width="6" :show-text="false" />
                <div v-if="stage.tags.length" class="star-chip-row">
                  <el-tag v-for="tag in stage.tags" :key="`${stage.code}-${tag}`" size="small" effect="plain" type="primary" class="star-code-chip">
                    {{ tag }}
                  </el-tag>
                </div>
              </div>
            </div>
          </section>

          <section class="zpy-card side-panel">
            <div class="panel-head">
              <span class="zpy-eyebrow">合规提醒</span>
            </div>
            <el-alert
              v-if="latestComplianceHits.length"
              type="warning"
              title="刚才的问题涉及敏感个人信息或禁问词规则，正式面试中应避免；候选人已作回避处理"
              :closable="false"
              show-icon
            />
            <div v-if="latestComplianceHits.length" class="star-chip-row compliance-chip-list">
              <el-tag v-for="(tag, idx) in latestComplianceHits" :key="idx" size="small" type="danger">{{ tag }}</el-tag>
            </div>
            <p v-else class="muted-small">最近一轮未命中配置的敏感禁问词规则；规则未命中不等于人工合规判断替代。</p>
          </section>

          <section v-if="mode === 'GUIDED'" class="zpy-card side-panel guided-hint-panel" data-testid="rule-hint-panel">
            <div class="panel-head">
              <span class="zpy-eyebrow">建议关注方向</span>
              <el-tag size="small" type="primary">规则提示</el-tag>
            </div>
            <p class="guided-hint-text" data-testid="rule-hint-text">{{ guidedHintDisplay }}</p>
            <p class="muted-small">提示仅基于已锁定岗位知识与触发规则方向，不展示隐藏事实的具体数值答案。</p>
          </section>
          <section v-else class="zpy-card side-panel free-mode-note">
            <p class="muted-small">当前为自由对练模式：右侧只展示客观进度与 STAR 命中情况，不显示实时引导提示。</p>
          </section>
        </aside>
      </div>
    </template>
  </section>
</template>

<style scoped>
.coach-session-page {
  min-width: 0;
}

.session-topbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 16px 20px;
  margin-bottom: 14px;
}

.session-topbar-main {
  display: flex;
  align-items: center;
  gap: 16px;
  min-width: 0;
}

.back-link {
  flex: none;
  font-size: 13px;
}

.session-page-title {
  margin: 0 0 4px;
  font-size: 20px;
  color: var(--zpy-ink);
}

.session-meta-line {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.meta-sep {
  color: var(--zpy-ink-3);
}

.session-topbar-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
}

.auto-tts-switch {
  display: flex;
  align-items: center;
  gap: 8px;
  padding-right: 8px;
  border-right: 1px solid var(--zpy-line);
}

.switch-label {
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.finish-action-wrap {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 3px;
}

.finish-disabled-reason {
  font-size: 11px;
  color: var(--zpy-ink-3);
  max-width: 260px;
  line-height: 1.4;
}

.session-action-alert,
.session-inline-alert {
  margin-bottom: 12px;
}

.session-loading {
  padding: 28px;
  min-height: 320px;
}

.session-state-panel {
  padding: 32px;
}

.session-block-alert {
  margin-bottom: 18px;
}

.state-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
}

.state-actions .el-button + .el-button {
  margin-left: 0;
}

.session-columns {
  display: grid;
  grid-template-columns: 236px minmax(360px, 1fr) 232px;
  gap: 14px;
  align-items: start;
}

@media (min-width: 1500px) {
  .session-columns {
    grid-template-columns: 272px minmax(480px, 1fr) 260px;
    gap: 18px;
  }
}

.session-left-col,
.session-right-col {
  display: flex;
  flex-direction: column;
  gap: 14px;
  min-width: 0;
}

.side-panel {
  padding: 16px 18px;
}

.panel-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 10px;
}

.panel-title {
  margin: 0 0 6px;
  font-size: 16px;
  color: var(--zpy-ink);
}

.panel-sub-line {
  margin: 0 0 12px;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.competency-list {
  display: flex;
  flex-direction: column;
  gap: 7px;
}

.competency-item {
  padding: 7px 10px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--zpy-ink-2);
  background: var(--zpy-surface-2);
  border-left: 2px solid var(--zpy-accent-line);
  border-radius: 0 4px 4px 0;
}

.resume-collapse :deep(.el-collapse-item__header) {
  font-size: 13px;
  color: var(--zpy-ink);
}

.no-spoiler-note {
  margin: 10px 0 0;
  font-size: 11px;
  line-height: 1.6;
  color: var(--zpy-ink-3);
}

.boundary-panel {
  border-color: rgba(181, 118, 27, 0.28);
  background: #fdfbf6;
}

.boundary-collapse :deep(.el-collapse-item__header) {
  font-size: 13px;
  font-weight: 600;
  color: var(--zpy-warning);
}

.boundary-text {
  margin: 0 0 10px;
  font-size: 12px;
  line-height: 1.8;
  color: var(--zpy-ink);
}

.boundary-mini-list {
  margin: 0;
  padding-left: 16px;
  font-size: 11px;
  line-height: 1.7;
  color: var(--zpy-ink-2);
}

.session-center-col {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.session-boundary-banner {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 11px 14px;
  margin-bottom: 12px;
  background: var(--zpy-accent-soft);
  border: 1px solid var(--zpy-accent-line);
  border-radius: var(--zpy-radius);
  position: sticky;
  top: 0;
  z-index: 6;
}

.banner-badge {
  flex: none;
  padding: 1px 8px;
  font-size: 11px;
  font-weight: 600;
  color: #ffffff;
  background: var(--zpy-accent);
  border-radius: 4px;
  line-height: 1.8;
}

.session-boundary-banner p {
  margin: 0;
  font-size: 12px;
  line-height: 1.7;
  color: var(--zpy-ink);
}

.turns-scroll-area {
  max-height: 560px;
  min-height: 320px;
  overflow-y: auto;
  padding: 18px 20px;
}

.turn-list {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.turn-block {
  display: flex;
  flex-direction: column;
  gap: 10px;
  scroll-margin-top: 90px;
}

.turn-row {
  display: flex;
  width: 100%;
}

.interviewer-row {
  justify-content: flex-end;
}

.candidate-row {
  justify-content: flex-start;
}

.turn-bubble {
  max-width: 88%;
  padding: 12px 15px;
  border-radius: var(--zpy-radius);
  font-size: 13px;
  line-height: 1.7;
}

.interviewer-bubble {
  background: var(--zpy-accent-soft);
  border: 1px solid rgba(41, 70, 196, 0.16);
}

.candidate-bubble {
  background: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
}

.candidate-bubble.is-pending {
  border-style: dashed;
}

.bubble-meta {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 7px;
  margin-bottom: 7px;
}

.speaker-name {
  font-size: 12px;
  font-weight: 600;
  color: var(--zpy-ink);
}

.bubble-time,
.bubble-turn-no {
  font-size: 11px;
  color: var(--zpy-ink-3);
}

.turn-text {
  margin: 0;
  color: var(--zpy-ink);
  white-space: pre-wrap;
  word-break: break-word;
}

.pending-text {
  margin: 0;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.asr-compare-inline {
  margin-top: 9px;
  padding: 8px 10px;
  background: rgba(255, 255, 255, 0.7);
  border-radius: 6px;
  border: 1px dashed var(--zpy-line-strong);
}

.asr-compare-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 11px;
  color: var(--zpy-ink-3);
  margin-bottom: 4px;
}

.raw-asr-line {
  margin: 0;
  font-size: 12px;
  color: var(--zpy-ink-2);
  white-space: pre-wrap;
}

.audio-action-line {
  margin-top: 6px;
}

.candidate-question-card {
  margin-top: 11px;
  padding: 11px 13px;
  background: #fff8eb;
  border: 1px solid rgba(181, 118, 27, 0.36);
  border-left: 3px solid var(--zpy-warning);
  border-radius: var(--zpy-radius-sm);
}

.question-card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 13px;
  color: #8a5610;
  margin-bottom: 5px;
}

.candidate-question-card p {
  margin: 0 0 6px;
  font-size: 13px;
  font-weight: 500;
  color: var(--zpy-ink);
  white-space: pre-wrap;
}

.question-card-hint {
  font-size: 11px;
  color: var(--zpy-ink-2);
}

.bubble-actions-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-top: 10px;
}

.tts-origin-label {
  font-size: 11px;
  color: var(--zpy-ink-3);
}

.turn-tags-row {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 10px;
}

.recorded-player-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  padding: 10px 14px;
  margin-top: 10px;
}

.recorded-player-label {
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.inline-audio {
  height: 34px;
  max-width: 100%;
}

.send-error-alert :deep(.el-alert__content) {
  width: 100%;
}

.send-error-desc {
  margin: 0 0 8px;
  font-size: 12px;
}

.input-composer {
  margin-top: 12px;
  padding: 14px 16px;
}

.raw-asr-draft-box {
  margin-bottom: 10px;
  padding: 10px 12px;
  background: var(--zpy-warning-soft);
  border: 1px solid rgba(181, 118, 27, 0.26);
  border-radius: var(--zpy-radius-sm);
}

.raw-asr-draft-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 12px;
  color: var(--zpy-ink);
}

.raw-asr-draft-tags {
  display: flex;
  align-items: center;
  gap: 8px;
}

.raw-asr-draft-text {
  margin: 8px 0 6px;
  padding: 8px 10px;
  font-size: 12px;
  color: var(--zpy-ink-2);
  background: rgba(255, 255, 255, 0.78);
  border-radius: 4px;
  white-space: pre-wrap;
}

.raw-asr-draft-foot {
  margin: 0;
  font-size: 11px;
  color: var(--zpy-ink-2);
}

.recording-status-bar {
  margin-top: 10px;
  padding: 10px 12px;
  background: var(--zpy-danger-soft);
  border: 1px solid rgba(180, 60, 54, 0.22);
  border-radius: var(--zpy-radius-sm);
}

.recording-top {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 6px;
  font-size: 12px;
  color: var(--zpy-danger);
}

.recording-pulse {
  width: 8px;
  height: 8px;
  background: var(--zpy-danger);
  border-radius: 50%;
}

.recording-seconds {
  margin-left: auto;
  font-weight: 600;
}

.recording-hint {
  margin: 5px 0 0;
  font-size: 11px;
  color: var(--zpy-ink-2);
}

.composer-alert {
  margin-top: 10px;
}

.composer-alert-hint {
  margin-left: 8px;
  font-size: 11px;
  color: var(--zpy-ink-2);
}

.voice-notice-line {
  margin: 8px 0 0;
  font-size: 12px;
  color: var(--zpy-success);
}

.composer-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-top: 12px;
}

.composer-left-actions,
.composer-right-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}

.composer-left-actions .el-button + .el-button,
.composer-right-actions .el-button + .el-button {
  margin-left: 0;
}

.composer-mode-hint {
  font-size: 11px;
  color: var(--zpy-ink-3);
}

.max-turns-warning {
  font-size: 12px;
  color: var(--zpy-warning);
}

.progress-block {
  margin-bottom: 14px;
}

.progress-label-line {
  display: flex;
  justify-content: space-between;
  font-size: 12px;
  margin-bottom: 6px;
  color: var(--zpy-ink-2);
}

.muted-small {
  margin: 8px 0 0;
  font-size: 11px;
  line-height: 1.65;
  color: var(--zpy-ink-3);
}

.stat-mini-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 6px;
  margin: 10px 0 4px;
}

.stat-mini-cell {
  padding: 8px 4px;
  text-align: center;
  background: var(--zpy-surface-2);
  border-radius: var(--zpy-radius-sm);
}

.stat-mini-cell span {
  display: block;
  font-size: 18px;
  font-weight: 600;
  color: var(--zpy-ink);
}

.stat-mini-cell small {
  font-size: 10px;
  color: var(--zpy-ink-3);
}

.star-progress-list {
  display: flex;
  flex-direction: column;
  gap: 13px;
}

.star-stage-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 6px;
  font-size: 12px;
  color: var(--zpy-ink);
}

.star-code {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 20px;
  height: 20px;
  margin-right: 4px;
  font-size: 11px;
  color: var(--zpy-accent);
  background: var(--zpy-accent-soft);
  border-radius: 4px;
}

.star-chip-row {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
  margin-top: 6px;
}

.star-code-chip {
  font-size: 10px;
}

.compliance-chip-list {
  margin-top: 8px;
}

.guided-hint-panel {
  border-color: var(--zpy-accent-line);
  background: linear-gradient(180deg, var(--zpy-accent-soft) 0%, var(--zpy-surface) 100%);
}

.guided-hint-text {
  margin: 0;
  font-size: 13px;
  line-height: 1.8;
  color: var(--zpy-ink);
}
</style>
