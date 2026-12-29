<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue';
import type { ComponentPublicInstance } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import {
  addCoachReportReview,
  fetchCoachAudio,
  fetchCoachTts,
  getCoachReport,
  getCoachSession,
  resumeCoachSession,
  retryCoachReport,
} from '../../api/coach';
import { useTalentStore } from '../../stores/talent';
import {
  AI_HR_DECISION_NOTICE,
  BOUNDARY_NOTICE,
  DIMENSION_NAMES,
  apiErrorCode,
  asArray,
  asRecord,
  copyTextToClipboard,
  coverageMeta,
  dimensionLabel,
  errMessage,
  extractEvidence,
  formatDateTime,
  formatScore,
  modeLabel,
  normalizeTurns,
  reportStatusLabel,
  reportStatusTag,
  sessionStatusLabel,
  sessionStatusTag,
  starTagLabel,
  textList,
  toNum,
  toStr,
  type CoachTurn,
  type EvidenceRef,
} from '../../components/talent/coach/coachShared';

interface DimensionRow {
  code: string;
  name: string;
  weight: number;
  rawScore: number;
  adjustedScore: number;
  deduction: number;
  widthAdjusted: string;
  widthRaw: string;
}

interface CheckpointRow {
  code: string;
  dimensionCode: string;
  label: string;
  coverageStatus: string;
  anchorLevel: number | null;
  anchorScore: number | null;
  insufficientEvidence: boolean;
  strengths: string[];
  gaps: string[];
  evidence: EvidenceRef[];
  suggestedFollowUp: string;
}

interface ImprovementRow {
  key: string;
  title: string;
  detail: string;
  suggestedFollowUp: string;
  evidence: EvidenceRef[];
}

interface ReviewRow {
  key: string;
  reviewScope: string;
  dimensionCode: string;
  originalScore: number | null;
  reviewScore: number | null;
  comment: string;
  reviewerUserId: number | null;
  createdAt: string;
}

const MAX_POLLS = 40;
const POLL_INTERVAL_MS = 2500;

const route = useRoute();
const router = useRouter();
const talentStore = useTalentStore();

const sessionId = computed(() => {
  const raw = Array.isArray(route.params.id) ? route.params.id[0] : route.params.id;
  return Number(raw);
});

const initialLoading = ref(true);
const loadError = ref('');
const manualRefreshing = ref(false);
const reportData = ref<Record<string, unknown> | null>(null);
const sessionDetail = ref<Record<string, unknown> | null>(null);

const pollCount = ref(0);
const pollTimedOut = ref(false);
const pollingActive = ref(false);
const pollTransientError = ref('');

const reportActionError = ref('');
const retryingReport = ref(false);
const resumingSession = ref(false);

const turns = ref<CoachTurn[]>([]);
const replayError = ref('');
const replayLoading = ref(false);

const highlightedTurnNo = ref<number | null>(null);
let highlightTimer: number | null = null;
let pollTimer: number | null = null;
let reportRequestSeq = 0;
let unmounted = false;
let checkpointsInitialized = false;

const onlyEvidenceTurns = ref(false);
const jumpSelectValue = ref<number | undefined>(undefined);
const checkpointCollapseActive = ref<string[]>([]);
const guardCollapseActive = ref<string[]>([]);

const activeRecordedPlayer = ref<{ turnNo: number; url: string } | null>(null);
const recordedEl = ref<HTMLAudioElement | null>(null);
const recordedLoadingTurnNo = ref<number | null>(null);
const recordedPlayError = ref('');

const activeTtsPlayer = ref<{ turnNo: number; url: string } | null>(null);
const ttsEl = ref<HTMLAudioElement | null>(null);
const ttsLoadingTurnNo = ref<number | null>(null);
const ttsPlayError = ref('');

const reviewScope = ref<'OVERALL' | 'DIMENSION'>('OVERALL');
const reviewDimensionCode = ref('');
const reviewScore = ref<number | undefined>(undefined);
const reviewComment = ref('');
const reviewSubmitting = ref(false);
const reviewFormError = ref('');

const canReview = computed(() => talentStore.hasPerm('coach:review_feedback'));
const reportRoot = computed(() => asRecord(reportData.value?.report));
const statusText = computed(() => toStr(reportData.value?.status) || toStr(sessionDetail.value?.status));
const reportStatusText = computed(() =>
  toStr(reportData.value?.reportStatus) || toStr(sessionDetail.value?.reportStatus) || 'NONE',
);
const isReportReady = computed(() => {
  if (!reportRoot.value) return false;
  return (
    reportStatusText.value === 'DONE' ||
    statusText.value === 'COMPLETED' ||
    reportData.value?.reportStatus === undefined
  );
});
const isReportFailed = computed(
  () => statusText.value === 'REPORT_FAILED' || reportStatusText.value === 'FAILED',
);
const isGenerating = computed(
  () =>
    !isReportReady.value &&
    !isReportFailed.value &&
    (statusText.value === 'GENERATING_REPORT' ||
      reportStatusText.value === 'PENDING' ||
      reportStatusText.value === 'RUNNING'),
);

const overallScore = computed(() => toNum(reportData.value?.overallScore) ?? toNum(reportRoot.value?.overallScore));
const modelText = computed(() => toStr(reportData.value?.model) || toStr(reportRoot.value?.model) || '未标注模型');
const promptVersionText = computed(() => toStr(reportData.value?.promptVersion) || toStr(reportRoot.value?.promptVersion) || '—');
const traceIdText = computed(() => toStr(reportData.value?.traceId) || toStr(reportRoot.value?.traceId));
const reportErrorDetail = computed(() =>
  toStr(reportData.value?.errorMessage) || toStr(sessionDetail.value?.errorMessage) || '异步评估任务未成功完成，可重新生成或返回继续对练。',
);

const dimensionRows = computed<DimensionRow[]>(() => {
  const source = reportData.value?.dimensionScores ?? reportRoot.value?.dimensionScores;
  return asArray(source).map((item, index) => {
    const obj = asRecord(item) ?? {};
    const code = toStr(obj.dimensionCode, `DIM_${index + 1}`);
    const rawScore = toNum(obj.rawScore) ?? 0;
    const adjustedScore = toNum(obj.adjustedScore) ?? rawScore;
    const deduction = Math.max(0, Number((rawScore - adjustedScore).toFixed(2)));
    return {
      code,
      name: toStr(obj.dimensionName) || dimensionLabel(code),
      weight: toNum(obj.weight) ?? 0,
      rawScore,
      adjustedScore,
      deduction,
      widthAdjusted: `${Math.max(0, Math.min(100, adjustedScore))}%`,
      widthRaw: `${Math.max(0, Math.min(100, rawScore))}%`,
    };
  });
});

const totalWeight = computed(() => dimensionRows.value.reduce((sum, row) => sum + row.weight, 0));
const scoreEquation = computed(() => {
  const rows = dimensionRows.value;
  const weights = totalWeight.value;
  if (!rows.length || weights <= 0 || overallScore.value === null) return '';
  const terms = rows.map(row => String(row.adjustedScore) + ' × ' + row.weight).join(' + ');
  return '(' + terms + ') ÷ ' + Number(weights.toFixed(6)) + ' ≈ ' + formatScore(overallScore.value);
});

const checkpoints = computed<CheckpointRow[]>(() =>
  asArray(reportRoot.value?.checkpoints).map((item, index) => {
    const obj = asRecord(item) ?? {};
    const code = toStr(obj.checkpointCode, `CP_${index + 1}`);
    const dimCode = toStr(obj.dimensionCode);
    return {
      code,
      dimensionCode: dimCode,
      label: toStr(obj.label) || code,
      coverageStatus: toStr(obj.coverageStatus, 'MISSING'),
      anchorLevel: toNum(obj.anchorLevel),
      anchorScore: toNum(obj.anchorScore),
      insufficientEvidence: Boolean(obj.insufficientEvidence),
      strengths: textList(obj.strengths),
      gaps: textList(obj.gaps),
      evidence: extractEvidence(obj.evidence),
      suggestedFollowUp: toStr(obj.suggestedFollowUp),
    };
  }),
);

const missedGroups = computed(() => {
  const missing: Array<{ code: string; label: string; dimensionCode: string; itemCode: string; reason: string; suggestedQuestion: string }> = [];
  const shallow: typeof missing = [];
  for (const item of asArray(reportRoot.value?.missedCheckpoints)) {
    const obj = asRecord(item) ?? {};
    const rawType = toStr(obj.reasonType).toUpperCase();
    const status = toStr(obj.coverageStatus).toUpperCase();
    const reasonType = rawType === 'SHALLOW' || status === 'MENTIONED' ? 'SHALLOW' : 'MISSING';
    const label = toStr(obj.label) || toStr(obj.checkpointCode) || '未命名考察点';
    const entry = {
      code: toStr(obj.checkpointCode, label),
      label,
      dimensionCode: toStr(obj.dimensionCode),
      itemCode: toStr(obj.itemCode),
      reason: toStr(obj.reason) || toStr(obj.detail) || (reasonType === 'MISSING' ? '本场对练未触及该必考考察点' : '该考察点仅简单提及，未形成充分追问证据'),
      suggestedQuestion: toStr(obj.suggestedQuestion) || toStr(obj.suggestedFollowUp),
    };
    if (reasonType === 'SHALLOW') shallow.push(entry);
    else missing.push(entry);
  }
  return { missing, shallow };
});

const strengths = computed(() => textList(reportRoot.value?.strengths));

const improvements = computed<ImprovementRow[]>(() =>
  asArray(reportRoot.value?.improvementSuggestions).map((item, index) => {
    if (typeof item === 'string') {
      return { key: `imp-${index}`, title: `改进建议 ${index + 1}`, detail: item, suggestedFollowUp: '', evidence: [] };
    }
    const obj = asRecord(item) ?? {};
    return {
      key: `imp-${index}`,
      title: toStr(obj.title) || `改进建议 ${index + 1}`,
      detail: toStr(obj.detail) || toStr(obj.description) || toStr(obj.text) || toStr(obj.suggestion),
      suggestedFollowUp: toStr(obj.suggestedFollowUp) || toStr(obj.suggestedQuestion),
      evidence: extractEvidence(obj.evidence),
    };
  }),
);

const attractionInfo = computed(() => {
  const raw = reportRoot.value?.attractionFeedback;
  if (typeof raw === 'string') {
    return { summary: raw, answered: [] as string[], unanswered: [] as string[], extras: [] as Array<{ label: string; items: string[] }> };
  }
  const obj = asRecord(raw) ?? {};
  const extras: Array<{ label: string; items: string[] }> = [];
  const extraLabels: Record<string, string> = {
    complianceRisks: '合规风险线索',
    forbiddenPromises: '禁承诺命中',
    forbiddenPromiseHits: '禁承诺命中明细',
    sensitiveHits: '敏感提问命中',
    complianceNotes: '合规备注',
    suggestions: '沟通改进建议',
  };
  const consumed = new Set(['summary', 'comment', 'answeredConcerns', 'unansweredConcerns']);
  for (const [key, label] of Object.entries(extraLabels)) {
    consumed.add(key);
    const items = textList(obj[key]);
    if (items.length) extras.push({ label, items });
  }
  for (const [key, value] of Object.entries(obj)) {
    if (consumed.has(key)) continue;
    const items = textList(value);
    if (items.length) extras.push({ label: `补充反馈（${key}）`, items });
  }
  const complianceFindings = textList(reportRoot.value?.complianceFindings);
  if (complianceFindings.length) {
    extras.push({ label: '合规风险与禁承诺线索（complianceFindings）', items: complianceFindings });
  }
  return {
    summary: toStr(obj.summary) || toStr(obj.comment),
    answered: textList(obj.answeredConcerns),
    unanswered: textList(obj.unansweredConcerns),
    extras,
  };
});

const turnComplianceItems = computed(() =>
  turns.value
    .filter((turn) => turn.complianceHits.length > 0)
    .map((turn) => ({ turnNo: turn.turnNo, hits: turn.complianceHits, text: turn.text })),
);

const guardReportObj = computed(() => asRecord(reportData.value?.guardReport) ?? asRecord(reportRoot.value?.guardReport));
const ruleMetricsObj = computed(() => asRecord(reportData.value?.ruleMetrics));
const guardWarnings = computed(() => textList(guardReportObj.value?.warnings));
const visitedNodes = computed(() => asArray(guardReportObj.value?.visitedNodes).map((v) => toStr(v)).filter(Boolean));
const retrievalModeText = computed(
  () =>
    toStr(reportData.value?.retrievalMode) ||
    toStr(guardReportObj.value?.retrievalMode) ||
    toStr(ruleMetricsObj.value?.retrievalMode) ||
    '未单独标注（以服务端锁版本记录为准）',
);

const evidenceTurnNos = computed(() => {
  const set = new Set<number>();
  for (const cp of checkpoints.value) {
    for (const ev of cp.evidence) {
      const n = resolveEvidenceTurnNo(ev);
      if (n !== null) set.add(n);
    }
  }
  for (const imp of improvements.value) {
    for (const ev of imp.evidence) {
      const n = resolveEvidenceTurnNo(ev);
      if (n !== null) set.add(n);
    }
  }
  return set;
});

const allEvidenceLinks = computed(() => {
  const list: Array<{ key: string; turnNo: number; quote: string }> = [];
  const seen = new Set<string>();
  for (const cp of checkpoints.value) {
    for (const ev of cp.evidence) {
      const tn = resolveEvidenceTurnNo(ev);
      if (tn === null) continue;
      const key = `${tn}|${ev.quote}`;
      if (seen.has(key)) continue;
      seen.add(key);
      list.push({ key, turnNo: tn, quote: ev.quote });
    }
  }
  return list.slice(0, 24);
});

const visibleReplayTurns = computed(() => {
  if (!onlyEvidenceTurns.value) return turns.value;
  return turns.value.filter((turn) => evidenceTurnNos.value.has(turn.turnNo));
});

const revealedPlaybookRows = computed(() => {
  if (!isReportReady.value && statusText.value !== 'COMPLETED') return [];
  let source = asArray(reportData.value?.revealedPlaybook);
  if (!source.length && statusText.value === 'COMPLETED' && toStr(sessionDetail.value?.status) === 'COMPLETED') {
    source = asArray(sessionDetail.value?.revealedPlaybook);
  }
  return source.map((item) => {
    const obj = asRecord(item) ?? {};
    return {
      factKey: toStr(obj.factKey),
      layerText: toStr(obj.layerText),
      unlocked: Boolean(obj.unlocked),
      firstRevealedTurnNo: toNum(obj.firstRevealedTurnNo),
    };
  });
});

const reviews = computed<ReviewRow[]>(() => {
  const list = asArray(reportData.value?.reviews).map((item, index) => {
    const obj = asRecord(item) ?? {};
    return {
      key: toStr(obj.id, `review-${index}`),
      reviewScope: toStr(obj.reviewScope, 'OVERALL'),
      dimensionCode: toStr(obj.dimensionCode),
      originalScore: toNum(obj.originalScore),
      reviewScore: toNum(obj.reviewScore),
      comment: toStr(obj.comment),
      reviewerUserId: toNum(obj.reviewerUserId),
      createdAt: toStr(obj.createdAt),
    };
  });
  return list.sort((a, b) => {
    const ta = a.createdAt ? Date.parse(a.createdAt) : 0;
    const tb = b.createdAt ? Date.parse(b.createdAt) : 0;
    return (Number.isNaN(tb) ? 0 : tb) - (Number.isNaN(ta) ? 0 : ta);
  });
});

const latestReview = computed(() => reviews.value[0] ?? null);

const reviewDimensionOptions = computed(() => {
  if (dimensionRows.value.length) return dimensionRows.value.map((d) => ({ value: d.code, label: `${d.name}（${d.code}）` }));
  return Object.entries(DIMENSION_NAMES).map(([code, label]) => ({ value: code, label: `${label}（${code}）` }));
});

function resolveEvidenceTurnNo(ev: EvidenceRef): number | null {
  if (ev.turnNo !== null && ev.turnNo !== undefined) return ev.turnNo;
  const quote = ev.quote.trim();
  if (!quote) return null;
  const matched = turns.value.find((turn) => turn.text.includes(quote));
  return matched ? matched.turnNo : null;
}

function formatJsonPreview(value: unknown): string {
  try {
    const text = JSON.stringify(value, null, 2);
    if (text.length > 8000) return `${text.slice(0, 8000)}\n…（内容较长，已截断展示前 8000 字符）`;
    return text;
  } catch {
    return String(value);
  }
}

function clearPollTimer(): void {
  if (pollTimer !== null) {
    window.clearTimeout(pollTimer);
    pollTimer = null;
  }
}

function scheduleNextPoll(): void {
  clearPollTimer();
  if (unmounted) return;
  if (pollCount.value >= MAX_POLLS) {
    pollTimedOut.value = true;
    pollingActive.value = false;
    return;
  }
  pollingActive.value = true;
  pollTimer = window.setTimeout(() => {
    pollCount.value += 1;
    void fetchReportTick(false);
  }, POLL_INTERVAL_MS);
}

async function fetchSessionDetailAndTurns(force = false): Promise<void> {
  if (replayLoading.value && !force) return;
  replayLoading.value = true;
  replayError.value = '';
  try {
    const detail = await getCoachSession(sessionId.value);
    if (unmounted) return;
    sessionDetail.value = detail;
    const reportTurns = asArray(reportData.value?.turns);
    turns.value = normalizeTurns(reportTurns.length ? reportTurns : detail.turns);
  } catch (err) {
    if (!unmounted) replayError.value = errMessage(err);
  } finally {
    if (!unmounted) replayLoading.value = false;
  }
}

async function fetchReportTick(fromInitial: boolean): Promise<void> {
  const seq = ++reportRequestSeq;
  if (fromInitial) {
    loadError.value = '';
    manualRefreshing.value = true;
  }
  try {
    const data = await getCoachReport(sessionId.value);
    if (unmounted || seq !== reportRequestSeq) return;
    reportData.value = data;
    pollTransientError.value = '';

    const inlineTurns = asArray(data.turns);
    if (inlineTurns.length) turns.value = normalizeTurns(inlineTurns);

    if (isReportReady.value) {
      if (!checkpointsInitialized) {
        checkpointCollapseActive.value = checkpoints.value.map((cp) => cp.code);
        checkpointsInitialized = true;
      }
      clearPollTimer();
      pollingActive.value = false;
      pollTimedOut.value = false;
      await fetchSessionDetailAndTurns(true);
    } else if (isReportFailed.value) {
      clearPollTimer();
      pollingActive.value = false;
      if (!sessionDetail.value) await fetchSessionDetailAndTurns();
    } else if (isGenerating.value) {
      if (!sessionDetail.value && turns.value.length === 0) void fetchSessionDetailAndTurns();
      scheduleNextPoll();
    } else {
      clearPollTimer();
      pollingActive.value = false;
      if (!sessionDetail.value) void fetchSessionDetailAndTurns();
    }
  } catch (err) {
    if (unmounted || seq !== reportRequestSeq) return;
    const message = errMessage(err);
    if (fromInitial && !reportData.value) {
      loadError.value = message;
      pollingActive.value = false;
    } else {
      pollTransientError.value = message;
      if (isGenerating.value) scheduleNextPoll();
    }
  } finally {
    if (seq === reportRequestSeq && !unmounted) {
      manualRefreshing.value = false;
      if (fromInitial) initialLoading.value = false;
    }
  }
}

async function restartReportLoading(): Promise<void> {
  clearPollTimer();
  pollCount.value = 0;
  pollTimedOut.value = false;
  pollTransientError.value = '';
  reportActionError.value = '';
  if (!reportData.value) initialLoading.value = true;
  await fetchReportTick(true);
}

async function onRetryReport(): Promise<void> {
  if (retryingReport.value) return;
  retryingReport.value = true;
  reportActionError.value = '';
  try {
    await retryCoachReport(sessionId.value);
    ElMessage.success('已重新发起报告生成任务');
    await restartReportLoading();
  } catch (err) {
    reportActionError.value = errMessage(err);
  } finally {
    retryingReport.value = false;
  }
}

async function onResumeSession(): Promise<void> {
  if (resumingSession.value) return;
  resumingSession.value = true;
  reportActionError.value = '';
  try {
    let detail: Record<string, unknown> | null = null;
    try {
      detail = await getCoachSession(sessionId.value);
      sessionDetail.value = detail;
    } catch {
      detail = sessionDetail.value;
    }
    let expectedVersion = toNum(detail?.version) ?? toNum(reportData.value?.version) ?? 0;
    try {
      await resumeCoachSession(sessionId.value, expectedVersion);
    } catch (err) {
      if (apiErrorCode(err) === 40004) {
        const fresh = await getCoachSession(sessionId.value);
        expectedVersion = toNum(fresh.version) ?? expectedVersion;
        await resumeCoachSession(sessionId.value, expectedVersion);
      } else {
        throw err;
      }
    }
    router.push(`/talent/coach/${sessionId.value}/session`);
  } catch (err) {
    reportActionError.value = errMessage(err);
  } finally {
    resumingSession.value = false;
  }
}

function setRecordedEl(el: Element | ComponentPublicInstance | null): void {
  recordedEl.value = el instanceof HTMLAudioElement ? el : null;
}

function setTtsEl(el: Element | ComponentPublicInstance | null): void {
  ttsEl.value = el instanceof HTMLAudioElement ? el : null;
}

function stopRecordedPlayer(): void {
  if (recordedEl.value) {
    recordedEl.value.pause();
  }
  recordedEl.value = null;
  if (activeRecordedPlayer.value) {
    URL.revokeObjectURL(activeRecordedPlayer.value.url);
    activeRecordedPlayer.value = null;
  }
}

function stopTtsPlayer(): void {
  if (ttsEl.value) {
    ttsEl.value.pause();
  }
  ttsEl.value = null;
  if (activeTtsPlayer.value) {
    URL.revokeObjectURL(activeTtsPlayer.value.url);
    activeTtsPlayer.value = null;
  }
}

onBeforeUnmount(() => {
  unmounted = true;
  clearPollTimer();
  if (highlightTimer !== null) window.clearTimeout(highlightTimer);
  stopRecordedPlayer();
  stopTtsPlayer();
});

async function onPlayRecorded(turn: CoachTurn): Promise<void> {
  if (!turn.audioKey || recordedLoadingTurnNo.value !== null) return;
  stopRecordedPlayer();
  stopTtsPlayer();
  recordedPlayError.value = '';
  recordedLoadingTurnNo.value = turn.turnNo;
  try {
    const blob = await fetchCoachAudio(sessionId.value, turn.audioKey);
    if (unmounted) return;
    const url = URL.createObjectURL(blob);
    activeRecordedPlayer.value = { turnNo: turn.turnNo, url };
    await nextTick();
    if (recordedEl.value) await recordedEl.value.play().catch(() => undefined);
  } catch (err) {
    recordedPlayError.value = `第 ${turn.turnNo} 轮原声加载失败：${errMessage(err)}`;
  } finally {
    recordedLoadingTurnNo.value = null;
  }
}

async function onPlayTts(turn: CoachTurn): Promise<void> {
  if (ttsLoadingTurnNo.value !== null) return;
  stopTtsPlayer();
  stopRecordedPlayer();
  ttsPlayError.value = '';
  ttsLoadingTurnNo.value = turn.turnNo;
  try {
    const blob = await fetchCoachTts(sessionId.value, turn.turnNo);
    if (unmounted) return;
    const url = URL.createObjectURL(blob);
    activeTtsPlayer.value = { turnNo: turn.turnNo, url };
    await nextTick();
    if (ttsEl.value) await ttsEl.value.play().catch(() => undefined);
  } catch (err) {
    ttsPlayError.value = `第 ${turn.turnNo} 轮 TTS 朗读暂不可用：${errMessage(err)}（文字回答不受影响）`;
  } finally {
    ttsLoadingTurnNo.value = null;
  }
}

async function jumpToTurnNumber(turnNo: number | null): Promise<void> {
  if (turnNo === null || turnNo === undefined) {
    ElMessage.info('该条证据未标注具体轮次，请在下方回放列表按原话查阅');
    return;
  }
  if (onlyEvidenceTurns.value && !evidenceTurnNos.value.has(turnNo)) {
    onlyEvidenceTurns.value = false;
  }
  highlightedTurnNo.value = turnNo;
  if (highlightTimer !== null) window.clearTimeout(highlightTimer);
  highlightTimer = window.setTimeout(() => {
    if (highlightedTurnNo.value === turnNo) highlightedTurnNo.value = null;
  }, 3000);

  await nextTick();
  const target = document.getElementById(`turn-${turnNo}`);
  if (target) {
    target.scrollIntoView({ behavior: 'smooth', block: 'center' });
  } else {
    ElMessage.warning(`未找到第 ${turnNo} 轮回放卡片`);
  }
}

function onEvidenceClick(ev: EvidenceRef): void {
  void jumpToTurnNumber(resolveEvidenceTurnNo(ev));
}

function onJumpSelect(turnNo: number | undefined): void {
  if (!turnNo) return;
  void jumpToTurnNumber(turnNo);
  jumpSelectValue.value = undefined;
}

async function onCopyQuestion(text: string): Promise<void> {
  const ok = await copyTextToClipboard(text);
  if (ok) ElMessage.success('示范追问已复制到剪贴板');
  else ElMessage.warning('当前浏览器限制自动复制，请手动选中文字复制');
}

function dimensionNameOf(code: string): string {
  return dimensionRows.value.find((d) => d.code === code)?.name || dimensionLabel(code);
}

async function submitReview(): Promise<void> {
  reviewFormError.value = '';
  if (reviewScope.value === 'DIMENSION' && !reviewDimensionCode.value) {
    reviewFormError.value = '请选择需要复核的评分维度';
    return;
  }
  const comment = reviewComment.value.trim();
  if (comment.length < 5) {
    reviewFormError.value = '请填写至少 5 个字的复核理由或意见';
    return;
  }
  if (reviewScore.value !== undefined && reviewScore.value !== null && (reviewScore.value < 0 || reviewScore.value > 100)) {
    reviewFormError.value = '复核分数须在 0–100 之间';
    return;
  }

  reviewSubmitting.value = true;
  try {
    const isOverall = reviewScope.value === 'OVERALL';
    const originalScore = isOverall
      ? overallScore.value
      : dimensionRows.value.find((d) => d.code === reviewDimensionCode.value)?.adjustedScore ?? null;
    const versionValue = toNum(sessionDetail.value?.version) ?? toNum(reportData.value?.version);
    const body: Record<string, unknown> = {
      reviewScope: reviewScope.value,
      dimensionCode: isOverall ? null : reviewDimensionCode.value,
      reviewScore: reviewScore.value ?? null,
      originalScore,
      comment,
    };
    if (versionValue !== null) body.expectedVersion = versionValue;

    await addCoachReportReview(sessionId.value, body);
    ElMessage.success('人工复核意见已提交留痕，AI 原始报告保持不变');
    reviewComment.value = '';
    reviewScore.value = undefined;
    await restartReportLoading();
  } catch (err) {
    reviewFormError.value = errMessage(err);
    if (apiErrorCode(err) === 40004) {
      void fetchSessionDetailAndTurns(true);
    }
  } finally {
    reviewSubmitting.value = false;
  }
}

function goHall(): void {
  router.push('/talent/coach');
}

function goSessionDirect(): void {
  router.push(`/talent/coach/${sessionId.value}/session`);
}

onMounted(() => {
  if (!Number.isFinite(sessionId.value) || sessionId.value <= 0) {
    initialLoading.value = false;
    loadError.value = '报告会话编号不合法，请从大厅重新进入';
    return;
  }
  void restartReportLoading();
});
</script>

<template>
  <section class="coach-report-page talent-view-root" data-testid="coach-report-view">
    <header class="report-topbar zpy-card">
      <div class="report-topbar-main">
        <el-button link @click="goHall">← 返回对练大厅</el-button>
        <div>
          <p class="zpy-eyebrow">识人对练 · 反馈总览与证据回放（GJ-COA）</p>
          <h1 class="zpy-display report-title">
            {{ toStr(sessionDetail?.scenarioName) || toStr(reportData?.scenarioName) || '对练反馈报告' }}
            <span class="title-id zpy-num">#{{ sessionId }}</span>
          </h1>
          <div class="report-meta-line">
            <span v-if="toStr(sessionDetail?.candidateLabel)">候选人：{{ toStr(sessionDetail?.candidateLabel) }}</span>
            <el-tag size="small" effect="plain">{{ modeLabel(toStr(reportData?.mode || sessionDetail?.mode, 'FREE')) }}</el-tag>
            <el-tag v-if="statusText" size="small" :type="sessionStatusTag(statusText)">{{ sessionStatusLabel(statusText) }}</el-tag>
            <el-tag v-if="reportStatusText !== 'NONE'" size="small" effect="plain" :type="reportStatusTag(reportStatusText)">
              {{ reportStatusLabel(reportStatusText) }}
            </el-tag>
          </div>
        </div>
      </div>
      <div class="report-topbar-actions">
        <el-button
          v-if="statusText === 'IN_PROGRESS' || statusText === 'READY'"
          size="small"
          type="primary"
          plain
          @click="goSessionDirect"
        >
          返回继续对练
        </el-button>
        <el-button size="small" :loading="manualRefreshing" data-testid="refresh-coach-report" @click="restartReportLoading">
          刷新报告状态
        </el-button>
      </div>
    </header>

    <el-alert
      v-if="reportActionError"
      type="error"
      :title="reportActionError"
      show-icon
      closable
      class="report-block-alert"
      data-testid="report-action-error"
      @close="reportActionError = ''"
    />

    <div v-if="initialLoading" class="report-loading zpy-card" v-loading="true" element-loading-text="正在获取对练报告与状态…">
      <el-skeleton :rows="8" animated />
    </div>

    <div v-else-if="loadError" class="report-loading zpy-card" data-testid="report-load-error-panel">
      <el-alert type="error" :title="loadError" show-icon :closable="false" class="report-block-alert" data-testid="report-load-error" />
      <div class="button-row">
        <el-button type="primary" :loading="manualRefreshing" @click="restartReportLoading">重试加载报告</el-button>
        <el-button @click="goHall">返回对练大厅</el-button>
      </div>
    </div>

    <template v-else>
      <!-- 报告失败 -->
      <section v-if="isReportFailed" class="zpy-card failed-panel" data-testid="report-failed-panel">
        <el-alert
          type="error"
          title="对练反馈报告生成失败"
          :description="reportErrorDetail"
          show-icon
          :closable="false"
          class="report-block-alert"
        />
        <p class="panel-desc">您可以选择「重新生成报告」发起新一轮评估，或「返回继续对练」保留已有问答轮次并继续补充提问。</p>
        <div class="button-row">
          <el-button type="primary" :loading="retryingReport" data-testid="retry-coach-report" @click="onRetryReport">
            重新生成报告
          </el-button>
          <el-button type="warning" plain :loading="resumingSession" data-testid="resume-coach-session" @click="onResumeSession">
            返回继续对练
          </el-button>
          <el-button @click="restartReportLoading">刷新状态</el-button>
        </div>
      </section>

      <!-- 报告就绪 -->
      <template v-else-if="isReportReady">
        <div v-if="pollTransientError" class="report-block-alert">
          <el-alert type="warning" :title="`上次轮询出现临时错误：${pollTransientError}`" show-icon closable @close="pollTransientError = ''" />
        </div>

        <section class="overview-grid">
          <div class="zpy-card score-card" data-testid="overall-score-card">
            <p class="zpy-eyebrow">综合训练参考分（规则复算）</p>
            <div class="big-score-row">
              <span class="big-score zpy-num">{{ overallScore !== null ? formatScore(overallScore) : '—' }}</span>
              <span class="score-out-of zpy-num">/ 100</span>
            </div>
            <p class="score-formula-note">未触及的考察点按零分计。各维度扣分后按权重汇总，四舍五入至一位小数。</p>
            <el-alert v-if="dimensionRows.length !== 5" type="warning" :closable="false"
                      title="历史口径缺少完整五维记录，仅供回顾，无法按现规则比较。" />
            <details v-if="scoreEquation" class="score-math" data-testid="score-calculation">
              <summary>查看本次得分算式</summary>
              <p class="score-formula-detail">各维度调整分乘以权重，求和后除以总权重。</p>
              <div class="zpy-num">{{ scoreEquation }}</div>
            </details>
            <el-alert
              v-if="guardReportObj?.overallScoreRecalculated" type="warning" show-icon :closable="false"
              title="上报总分缺失或与复算分相差超过 0.1 分，已采用复算分。"
            />

            <div class="latest-review-strip">
              <div class="latest-review-title">
                <strong>最新人工复核意见</strong>
                <el-tag size="small" type="success" effect="plain">独立留痕，不覆盖原稿</el-tag>
              </div>
              <template v-if="latestReview">
                <div class="latest-review-line">
                  <el-tag size="small" type="primary">{{ latestReview.reviewScope === 'OVERALL' ? '整体复核' : `维度：${dimensionNameOf(latestReview.dimensionCode)}` }}</el-tag>
                  <span v-if="latestReview.reviewScore !== null" class="zpy-num review-score-inline">复核分 {{ formatScore(latestReview.reviewScore) }}</span>
                  <span v-else class="muted-inline">仅评语未改分</span>
                </div>
                <p class="latest-review-comment">{{ latestReview.comment }}</p>
              </template>
              <p v-else class="muted-inline">暂无人工复核意见。</p>
            </div>

            <div v-if="reportRoot?.summary" class="report-summary-box">
              <span class="summary-label">总体小结</span>
              <p>{{ toStr(reportRoot.summary) }}</p>
            </div>
          </div>

          <div class="zpy-card dimensions-card" data-testid="dimension-bars-card">
            <div class="card-head-row">
              <div>
                <p class="zpy-eyebrow">{{ dimensionRows.length }} 个维度的锚点得分与规则调整</p>
                <h2 class="card-title zpy-display">维度得分条形图</h2>
              </div>
              <div class="bar-legend">
                <span class="legend-item"><i class="legend-swatch swatch-adj" />调整后得分</span>
                <span class="legend-item"><i class="legend-swatch swatch-raw" />原始锚点分</span>
              </div>
            </div>

            <el-empty v-if="!dimensionRows.length" description="报告未返回维度分数数据" :image-size="64" />
            <div v-else class="dimension-bars-list">
              <div v-for="dim in dimensionRows" :key="dim.code" class="dimension-bar-item">
                <div class="dimension-bar-head">
                  <div class="dimension-name-wrap">
                    <strong>{{ dim.name }}</strong>
                    <span class="dimension-code-label">{{ dim.code }}</span>
                  </div>
                  <el-tag size="small" effect="plain" type="info">权重 <span class="zpy-num">{{ dim.weight }}</span>{{ totalWeight === 100 ? '%' : '' }}</el-tag>
                </div>
                <div class="bar-track-group">
                  <div class="bar-track bar-track-raw"><div class="bar-fill bar-fill-raw" :style="{ width: dim.widthRaw }" /></div>
                  <div class="bar-track bar-track-adj"><div class="bar-fill bar-fill-adj" :style="{ width: dim.widthAdjusted }" /></div>
                </div>
                <div class="dimension-values-row">
                  <span>原始分 <strong class="zpy-num">{{ formatScore(dim.rawScore) }}</strong></span>
                  <span>调整后 <strong class="zpy-num adjusted-strong">{{ formatScore(dim.adjustedScore) }}</strong></span>
                  <el-tag v-if="dim.deduction > 0" size="small" type="danger" effect="plain" class="zpy-num">规则调整 -{{ formatScore(dim.deduction) }}</el-tag>
                </div>
              </div>
            </div>
          </div>
        </section>

        <!-- 遗漏考察点 -->
        <section class="zpy-card report-section-card" data-testid="missed-checkpoints-card">
          <div class="card-head-row">
            <div>
              <p class="zpy-eyebrow">GJ-COA-07 · 遗漏与未深挖考察点</p>
              <h2 class="card-title zpy-display">遗漏考察点清单与示范追问</h2>
            </div>
            <span class="card-head-meta">MISSING 完全未触及 · SHALLOW 追问深度不足</span>
          </div>

          <el-empty
            v-if="!missedGroups.missing.length && !missedGroups.shallow.length"
            description="本场未发现完全未触及或追问不深的必考考察点"
            :image-size="68"
          />

          <div v-else class="missed-groups-grid">
            <div class="missed-group missing-group">
              <div class="missed-group-head">
                <el-tag type="danger" effect="dark" size="small">MISSING</el-tag>
                <strong>完全未触及（{{ missedGroups.missing.length }}）</strong>
              </div>
              <el-empty v-if="!missedGroups.missing.length" description="无完全未触及的考察点" :image-size="48" />
              <div v-else class="missed-item-list">
                <div v-for="item in missedGroups.missing" :key="item.code" class="missed-item">
                  <div class="missed-item-title">
                    <strong>{{ item.label }}</strong>
                    <el-tag v-if="item.dimensionCode" size="small" effect="plain" type="info">{{ dimensionLabel(item.dimensionCode) }}</el-tag>
                  </div>
                  <p class="missed-reason"><span>原因：</span>{{ item.reason }}</p>
                  <div v-if="item.suggestedQuestion" class="suggested-question-box">
                    <div class="suggested-tag-line">
                      <el-tag size="small" type="warning" effect="plain">参考问法，非唯一标准答案</el-tag>
                      <el-button size="small" link type="primary" @click="onCopyQuestion(item.suggestedQuestion)">一键复制</el-button>
                    </div>
                    <p>{{ item.suggestedQuestion }}</p>
                  </div>
                </div>
              </div>
            </div>

            <div class="missed-group shallow-group">
              <div class="missed-group-head">
                <el-tag type="warning" effect="dark" size="small">SHALLOW</el-tag>
                <strong>问了但没问透（{{ missedGroups.shallow.length }}）</strong>
              </div>
              <el-empty v-if="!missedGroups.shallow.length" description="无追问深度不足的考察点" :image-size="48" />
              <div v-else class="missed-item-list">
                <div v-for="item in missedGroups.shallow" :key="item.code" class="missed-item">
                  <div class="missed-item-title">
                    <strong>{{ item.label }}</strong>
                    <el-tag v-if="item.dimensionCode" size="small" effect="plain" type="info">{{ dimensionLabel(item.dimensionCode) }}</el-tag>
                  </div>
                  <p class="missed-reason"><span>原因：</span>{{ item.reason }}</p>
                  <div v-if="item.suggestedQuestion" class="suggested-question-box">
                    <div class="suggested-tag-line">
                      <el-tag size="small" type="warning" effect="plain">参考问法，非唯一标准答案</el-tag>
                      <el-button size="small" link type="primary" @click="onCopyQuestion(item.suggestedQuestion)">一键复制</el-button>
                    </div>
                    <p>{{ item.suggestedQuestion }}</p>
                  </div>
                </div>
              </div>
            </div>
          </div>
        </section>

        <!-- 优势与改进 -->
        <section class="two-col-feedback-grid">
          <div class="zpy-card report-section-card">
            <p class="zpy-eyebrow">表现亮点</p>
            <h2 class="card-title zpy-display">本场优势 strengths</h2>
            <el-empty v-if="!strengths.length" description="报告未列出突出优势项" :image-size="52" />
            <ul v-else class="feedback-list strengths-list">
              <li v-for="(item, index) in strengths" :key="index">{{ item }}</li>
            </ul>
          </div>

          <div class="zpy-card report-section-card" data-testid="improvement-card">
            <p class="zpy-eyebrow">针对性提升</p>
            <h2 class="card-title zpy-display">改进建议 improvementSuggestions</h2>
            <el-empty v-if="!improvements.length" description="报告未列出额外改进建议" :image-size="52" />
            <div v-else class="improvement-list">
              <div v-for="imp in improvements" :key="imp.key" class="improvement-item">
                <h3 class="improvement-title">{{ imp.title }}</h3>
                <p v-if="imp.detail" class="improvement-detail">{{ imp.detail }}</p>
                <div v-if="imp.suggestedFollowUp" class="suggested-question-box">
                  <div class="suggested-tag-line">
                    <el-tag size="small" type="warning" effect="plain">参考问法</el-tag>
                    <el-button size="small" link type="primary" @click="onCopyQuestion(imp.suggestedFollowUp)">一键复制</el-button>
                  </div>
                  <p>{{ imp.suggestedFollowUp }}</p>
                </div>
                <div v-if="imp.evidence.length" class="evidence-chip-row">
                  <button
                    v-for="(ev, idx) in imp.evidence"
                    :key="idx"
                    type="button"
                    class="evidence-quote-btn"
                    @click="onEvidenceClick(ev)"
                  >
                    第 {{ resolveEvidenceTurnNo(ev) ?? '?' }} 轮：「{{ ev.quote }}」
                  </button>
                </div>
              </div>
            </div>
          </div>
        </section>

        <!-- 吸引沟通与合规反馈 -->
        <section class="zpy-card report-section-card" data-testid="attraction-feedback-card">
          <p class="zpy-eyebrow">GJ-COA-05 / 07 · 反向提问回应与职业合规</p>
          <h2 class="card-title zpy-display">人才吸引沟通与合规反馈 attractionFeedback</h2>

          <div class="attraction-layout">
            <div class="attraction-main">
              <p v-if="attractionInfo.summary" class="attraction-summary">{{ attractionInfo.summary }}</p>
              <div class="attraction-concern-grid">
                <div class="concern-box concern-answered">
                  <h3>已回应的候选人顾虑（{{ attractionInfo.answered.length }}）</h3>
                  <ul v-if="attractionInfo.answered.length">
                    <li v-for="(item, idx) in attractionInfo.answered" :key="idx">{{ item }}</li>
                  </ul>
                  <p v-else class="muted-inline">未列出已回应顾虑项</p>
                </div>
                <div class="concern-box concern-unanswered">
                  <h3>未充分回应的候选人顾虑（{{ attractionInfo.unanswered.length }}）</h3>
                  <ul v-if="attractionInfo.unanswered.length">
                    <li v-for="(item, idx) in attractionInfo.unanswered" :key="idx">{{ item }}</li>
                  </ul>
                  <p v-else class="muted-inline">未列出未回应顾虑项</p>
                </div>
              </div>
              <div v-for="(extra, idx) in attractionInfo.extras" :key="idx" class="attraction-extra-block">
                <h3>{{ extra.label }}</h3>
                <ul>
                  <li v-for="(line, i) in extra.items" :key="i">{{ line }}</li>
                </ul>
              </div>
              <el-empty v-if="!attractionInfo.summary && !attractionInfo.answered.length && !attractionInfo.unanswered.length && !attractionInfo.extras.length" description="本场未返回独立的吸引沟通评估对象" :image-size="52" />
            </div>

            <div class="attraction-compliance-side">
              <h3>逐轮敏感提问规则命中汇总</h3>
              <p class="muted-small">规则命中仅来自确定性敏感词/禁问词匹配，供复盘自查。</p>
              <el-empty v-if="!turnComplianceItems.length" description="本场未命中敏感禁问词规则" :image-size="48" />
              <div v-for="item in turnComplianceItems" :key="item.turnNo" class="turn-compliance-item">
                <div class="turn-compliance-head">
                  <el-tag size="small" type="danger">第 {{ item.turnNo }} 轮</el-tag>
                  <button type="button" class="link-like-btn" @click="jumpToTurnNumber(item.turnNo)">定位回放</button>
                </div>
                <p class="turn-compliance-quote">提问：{{ item.text }}</p>
                <div class="tag-wrap">
                  <el-tag v-for="(tag, i) in item.hits" :key="i" size="small" type="warning">{{ tag }}</el-tag>
                </div>
              </div>
            </div>
          </div>
        </section>

        <!-- 逐项考察点与锚点证据 -->
        <section class="zpy-card report-section-card" data-testid="checkpoints-detail-card">
          <div class="card-head-row">
            <div>
              <p class="zpy-eyebrow">逐字证据定位</p>
              <h2 class="card-title zpy-display">各考察点锚点判定与证据 quote</h2>
            </div>
            <span class="card-head-meta">点击证据引文可平滑滚动到对应轮次并高亮</span>
          </div>
          <el-empty v-if="!checkpoints.length" description="报告未返回逐项 checkpoints 明细" :image-size="56" />
          <el-collapse v-else v-model="checkpointCollapseActive" class="checkpoint-collapse">
            <el-collapse-item v-for="cp in checkpoints" :key="cp.code" :name="cp.code">
              <template #title>
                <div class="checkpoint-title-bar">
                  <el-tag size="small" :type="coverageMeta(cp.coverageStatus).type">{{ coverageMeta(cp.coverageStatus).label }}</el-tag>
                  <strong>{{ cp.label }}</strong>
                  <span class="checkpoint-dim-name">{{ dimensionLabel(cp.dimensionCode) }}</span>
                  <span class="zpy-num anchor-level-label">锚点 Lv.{{ cp.anchorLevel ?? '—' }} · {{ formatScore(cp.anchorScore) }} 分</span>
                </div>
              </template>
              <div class="checkpoint-detail-body">
                <div class="cp-sub-grid">
                  <div>
                    <span class="cp-sub-label">亮点表现</span>
                    <p v-if="!cp.strengths.length" class="muted-inline">未单列亮点</p>
                    <ul v-else class="compact-list"><li v-for="(s, i) in cp.strengths" :key="i">{{ s }}</li></ul>
                  </div>
                  <div>
                    <span class="cp-sub-label">差距与不足</span>
                    <p v-if="!cp.gaps.length" class="muted-inline">未单列差距</p>
                    <ul v-else class="compact-list"><li v-for="(g, i) in cp.gaps" :key="i">{{ g }}</li></ul>
                  </div>
                </div>
                <div v-if="cp.suggestedFollowUp" class="suggested-question-box">
                  <div class="suggested-tag-line">
                    <el-tag size="small" type="warning" effect="plain">参考问法，非唯一标准答案</el-tag>
                    <el-button size="small" link type="primary" @click="onCopyQuestion(cp.suggestedFollowUp)">复制</el-button>
                  </div>
                  <p>{{ cp.suggestedFollowUp }}</p>
                </div>
                <div class="cp-evidence-block">
                  <span class="cp-sub-label">证据原话 evidence（须逐字存在于面试官确认文本）</span>
                  <div v-if="cp.evidence.length" class="evidence-chip-row">
                    <button
                      v-for="(ev, idx) in cp.evidence"
                      :key="idx"
                      type="button"
                      class="evidence-quote-btn"
                      :data-testid="`checkpoint-evidence-${cp.code}-${idx}`"
                      @click="onEvidenceClick(ev)"
                    >
                      第 {{ resolveEvidenceTurnNo(ev) ?? '?' }} 轮 · 「{{ ev.quote }}」
                    </button>
                  </div>
                  <p v-else class="muted-inline">无可通过逐字守卫的有效证据（MISSING 项证据强制为空）</p>
                </div>
              </div>
            </el-collapse-item>
          </el-collapse>
        </section>

        <!-- 固定边界声明 + guardReport -->
        <section class="zpy-card report-section-card boundary-report-card" data-testid="report-boundary-card">
          <div class="card-head-row">
            <h2 class="card-title zpy-display">能力边界声明与规则护栏校验</h2>
            <el-tag size="small" type="warning" effect="plain">固定合规声明</el-tag>
          </div>
          <p class="boundary-notice-full">{{ BOUNDARY_NOTICE }}</p>

          <p class="guard-visible-summary" data-testid="guard-summary-line">
            校验摘要：AI 输出共 <strong class="zpy-num">{{ toStr(guardReportObj?.totalItems, '—') }}</strong> 项，规则校验剔除
            <strong class="zpy-num">{{ toStr(guardReportObj?.droppedItems, '—') }}</strong> 项无效证据/引用 · retrievalMode：{{ retrievalModeText }}
          </p>

          <el-collapse v-model="guardCollapseActive" class="guard-collapse">
            <el-collapse-item title="展开 guardReport 与 ruleMetrics 校验摘要（防幻觉与证据剔除记录）" name="guard">
              <div class="guard-summary-grid">
                <div class="guard-kv"><span>retrievalMode</span><strong>{{ retrievalModeText }}</strong></div>
                <div class="guard-kv"><span>AI 输出总项数 totalItems</span><strong class="zpy-num">{{ toStr(guardReportObj?.totalItems, '—') }}</strong></div>
                <div class="guard-kv"><span>规则校验剔除数 droppedItems</span><strong class="zpy-num">{{ toStr(guardReportObj?.droppedItems, '—') }}</strong></div>
                <div class="guard-kv"><span>守卫重试次数 retryCount</span><strong class="zpy-num">{{ toStr(guardReportObj?.retryCount, '—') }}</strong></div>
              </div>
              <p class="guard-plain-desc">
                本次 AI 输出共 <strong class="zpy-num">{{ toStr(guardReportObj?.totalItems, '—') }}</strong> 项，规则校验剔除
                <strong class="zpy-num">{{ toStr(guardReportObj?.droppedItems, '—') }}</strong> 项无效证据/引用；引文必须能在面试官确认文本中逐字找到。
              </p>
              <div v-if="guardWarnings.length" class="guard-warnings">
                <strong>守卫提示：</strong>
                <ul class="compact-list"><li v-for="(w, i) in guardWarnings" :key="i">{{ w }}</li></ul>
              </div>
              <div v-if="visitedNodes.length" class="visited-nodes-block">
                <span class="cp-sub-label">LangGraph 已执行节点 visitedNodes</span>
                <div class="tag-wrap">
                  <el-tag v-for="node in visitedNodes" :key="node" size="small" effect="plain" type="primary">{{ node }}</el-tag>
                </div>
              </div>
              <div v-if="guardReportObj" class="json-pre-wrap">
                <span class="cp-sub-label">guardReport 原始 JSON</span>
                <pre class="json-pre">{{ formatJsonPreview(guardReportObj) }}</pre>
              </div>
              <div v-if="ruleMetricsObj" class="json-pre-wrap">
                <span class="cp-sub-label">ruleMetrics 确定性规则指标与扣分明细</span>
                <pre class="json-pre">{{ formatJsonPreview(ruleMetricsObj) }}</pre>
              </div>
            </el-collapse-item>
          </el-collapse>
          <p class="model-meta-line">模型标识：{{ modelText }} · Prompt 版本：{{ promptVersionText }}<span v-if="traceIdText"> · TraceID：{{ traceIdText }}</span></p>
        </section>

        <!-- 回放列表 -->
        <section class="zpy-card report-section-card" data-testid="replay-section">
          <div class="card-head-row">
            <div>
              <p class="zpy-eyebrow">过程时间线回放</p>
              <h2 class="card-title zpy-display">逐轮问答与原声 / TTS 回放</h2>
            </div>
            <div class="replay-controls">
              <el-checkbox v-model="onlyEvidenceTurns" data-testid="only-evidence-checkbox">只看含证据轮次</el-checkbox>
              <el-select
                v-model="jumpSelectValue"
                size="small"
                clearable
                placeholder="跳转到第 N 轮"
                class="jump-select"
                @change="onJumpSelect"
              >
                <el-option v-for="t in turns" :key="t.turnNo" :label="`第 ${t.turnNo} 轮`" :value="t.turnNo" />
              </el-select>
              <el-button size="small" :loading="replayLoading" @click="fetchSessionDetailAndTurns(true)">刷新回放数据</el-button>
            </div>
          </div>

          <el-alert v-if="replayError" type="error" :title="replayError" show-icon :closable="false" class="report-block-alert">
            <template #default>
              <el-button size="small" @click="fetchSessionDetailAndTurns(true)">重试加载回放</el-button>
            </template>
          </el-alert>
          <el-alert v-if="recordedPlayError" type="warning" :title="recordedPlayError" show-icon closable class="report-block-alert" @close="recordedPlayError = ''" />
          <el-alert v-if="ttsPlayError" type="warning" :title="ttsPlayError" show-icon closable class="report-block-alert" @close="ttsPlayError = ''" />

          <el-empty v-if="!turns.length && !replayLoading" description="暂无问答轮次可回放" :image-size="68" />
          <el-empty v-else-if="!visibleReplayTurns.length" description="含证据轮次筛选下暂无匹配卡片，可取消勾选查看全部" :image-size="60" />

          <div v-if="allEvidenceLinks.length" class="evidence-quick-bar" data-testid="evidence-quick-bar">
            <span class="evidence-quick-label">证据原话快捷定位（点击平滑滚动并高亮对应轮次）：</span>
            <div class="evidence-chip-row">
              <button
                v-for="(link, index) in allEvidenceLinks"
                :key="link.key"
                type="button"
                class="evidence-quote-btn"
                :data-turn-no="link.turnNo"
                :data-testid="`quick-evidence-${index}`"
                @click="jumpToTurnNumber(link.turnNo)"
              >
                第 {{ link.turnNo }} 轮 · 「{{ link.quote }}」
              </button>
            </div>
          </div>

          <div class="replay-turn-list">
            <article
              v-for="turn in visibleReplayTurns"
              :id="`turn-${turn.turnNo}`"
              :key="turn.turnNo"
              class="replay-turn-card"
              :class="{ 'is-highlighted': highlightedTurnNo === turn.turnNo }"
              :data-testid="`replay-turn-${turn.turnNo}`"
            >
              <div class="replay-turn-head">
                <div class="replay-turn-title">
                  <span class="turn-index-badge zpy-num">第 {{ turn.turnNo }} 轮</span>
                  <el-tag size="small" effect="plain" :type="turn.channel === 'VOICE' ? 'warning' : 'info'">
                    {{ turn.channel === 'VOICE' ? '语音输入（VOICE）' : '文字输入（TEXT）' }}
                  </el-tag>
                  <el-tag v-if="turn.responseSource === 'RULE_TEMPLATE'" size="small" type="warning" effect="plain">规则模板应答（离线）</el-tag>
                  <span class="turn-time zpy-num">{{ formatDateTime(turn.occurredAt) }}</span>
                </div>
                <div class="tag-wrap">
                  <el-tag v-for="tag in turn.starStageHits" :key="`s-${turn.turnNo}-${tag}`" size="small" type="primary" effect="plain" :title="starTagLabel(tag)">
                    {{ tag }}
                  </el-tag>
                  <el-tag v-for="tag in turn.ruleTags.filter((t) => !turn.starStageHits.includes(t))" :key="`r-${turn.turnNo}-${tag}`" size="small" type="info" effect="plain">
                    {{ tag }}
                  </el-tag>
                  <el-tag v-for="tag in turn.complianceHits" :key="`c-${turn.turnNo}-${tag}`" size="small" type="danger">
                    合规命中：{{ tag }}
                  </el-tag>
                </div>
              </div>

              <div class="replay-columns">
                <div class="replay-side interviewer-side">
                  <h4 class="replay-side-title">面试官提问（确认文本为评分依据）</h4>
                  <p class="replay-main-text">{{ turn.text }}</p>
                  <div class="replay-asr-box">
                    <div class="replay-asr-head">
                      <span>原始语音识别文本</span>
                      <el-tag v-if="turn.rawAsrText !== null" size="small" :type="turn.asrCorrected ? 'warning' : 'success'" effect="plain">
                        {{ turn.asrCorrected ? '已人工修订' : '未修订' }}
                      </el-tag>
                    </div>
                    <p v-if="turn.rawAsrText !== null">{{ turn.rawAsrText }}</p>
                    <p v-else class="muted-inline">文字轮次或未返回原始 ASR 转写</p>
                  </div>
                  <div class="audio-button-row">
                    <el-button
                      v-if="turn.audioKey"
                      size="small"
                      type="primary"
                      plain
                      :loading="recordedLoadingTurnNo === turn.turnNo"
                      :data-testid="`play-audio-${turn.turnNo}`"
                      @click="onPlayRecorded(turn)"
                    >
                      播放面试官原声
                    </el-button>
                    <span v-else class="muted-small">本轮无原声录音</span>
                    <el-tag v-if="turn.audioKey" size="small" type="success" effect="plain">{{ turn.audioOrigin === 'TTS_SYNTHESIZED' ? '合成朗读' : '真人原声' }}</el-tag>
                  </div>
                  <div v-if="activeRecordedPlayer && activeRecordedPlayer.turnNo === turn.turnNo" class="audio-player-box">
                    <span class="audio-player-caption">面试官原声（RECORDED，真人录音回放）</span>
                    <audio
                      :key="activeRecordedPlayer.url"
                      :ref="setRecordedEl"
                      :src="activeRecordedPlayer.url"
                      controls
                      class="replay-audio-el"
                    />
                    <el-button size="small" link @click="stopRecordedPlayer">关闭原声播放器</el-button>
                  </div>
                </div>

                <div class="replay-side candidate-side">
                  <h4 class="replay-side-title">AI 候选人应答（文本 + AI 合成朗读 TTS）</h4>
                  <div class="candidate-audio-tags">
                    <el-tag size="small" type="primary" effect="plain">候选人回答</el-tag>
                    <el-tag size="small" type="warning" effect="plain">AI 合成朗读（TTS）</el-tag>
                  </div>
                  <p class="replay-main-text">{{ turn.candidateText }}</p>

                  <div v-if="turn.candidateQuestion" class="replay-question-box">
                    <strong>候选人反问</strong>
                    <p>{{ turn.candidateQuestion }}</p>
                  </div>

                  <div class="audio-button-row">
                    <el-button
                      size="small"
                      plain
                      type="primary"
                      :loading="ttsLoadingTurnNo === turn.turnNo"
                      :data-testid="`play-tts-${turn.turnNo}`"
                      @click="onPlayTts(turn)"
                    >
                      播放候选人 TTS 朗读
                    </el-button>
                    <span class="muted-small">AI 合成朗读（非真人语气表现）</span>
                  </div>

                  <div v-if="activeTtsPlayer && activeTtsPlayer.turnNo === turn.turnNo" class="audio-player-box tts-player-box">
                    <span class="audio-player-caption">AI 合成朗读（非真人语气表现）</span>
                    <audio
                      :key="activeTtsPlayer.url"
                      :ref="setTtsEl"
                      :src="activeTtsPlayer.url"
                      controls
                      class="replay-audio-el"
                    />
                    <el-button size="small" link @click="stopTtsPlayer">关闭 TTS 播放器</el-button>
                  </div>
                </div>
              </div>
            </article>
          </div>
        </section>

        <!-- 隐藏信息揭示复盘 -->
        <section class="zpy-card report-section-card playbook-section" data-testid="revealed-playbook-card">
          <div class="card-head-row">
            <div>
              <p class="zpy-eyebrow">报告完成后限定展示 · 防剧透复盘</p>
              <h2 class="card-title zpy-display">本局候选人隐藏信息揭示复盘（revealedPlaybook）</h2>
            </div>
            <el-tag size="small" type="success" effect="plain">仅已完成报告可见</el-tag>
          </div>
          <p class="panel-desc">对照每一层隐藏 STAR 事实文本、本场是否被您的提问触发解锁，以及首次在候选人回答中释放的轮次，定位「该问而没问出」的环节。</p>

          <el-empty v-if="!revealedPlaybookRows.length" description="本场报告未返回隐藏层复盘数据（或未配置隐藏层）" :image-size="64" />
          <div v-else class="playbook-grid">
            <div v-for="(layer, index) in revealedPlaybookRows" :key="layer.factKey || index" class="playbook-card" :class="{ 'is-unlocked': layer.unlocked }">
              <div class="playbook-head">
                <code class="fact-key-code">{{ layer.factKey || `LAYER_${index + 1}` }}</code>
                <el-tag size="small" :type="layer.unlocked ? 'success' : 'info'" :effect="layer.unlocked ? 'dark' : 'plain'">
                  {{ layer.unlocked ? '本场已解锁' : '本场未解锁' }}
                </el-tag>
              </div>
              <p class="playbook-layer-text">{{ layer.layerText || '—' }}</p>
              <div class="playbook-foot">
                <span>首次释放轮次 firstRevealedTurnNo：</span>
                <strong v-if="layer.firstRevealedTurnNo !== null" class="zpy-num">第 {{ layer.firstRevealedTurnNo }} 轮</strong>
                <span v-else class="not-revealed-text">未在回答中释放</span>
                <el-button
                  v-if="layer.firstRevealedTurnNo !== null"
                  size="small"
                  link
                  type="primary"
                  class="playbook-jump-btn"
                  @click="jumpToTurnNumber(layer.firstRevealedTurnNo)"
                >
                  定位该轮
                </el-button>
              </div>
            </div>
          </div>
        </section>

        <!-- 人工复核 -->
        <section class="zpy-card report-section-card" data-testid="review-section">
          <div class="card-head-row">
            <div>
              <p class="zpy-eyebrow">GJ-COA-09 · 只追加留痕，不修改原报告</p>
              <h2 class="card-title zpy-display">人工复核记录与意见提交</h2>
            </div>
            <span class="card-head-meta">共 {{ reviews.length }} 条历史复核</span>
          </div>

          <div class="review-layout">
            <div class="review-history-col">
              <el-empty v-if="!reviews.length" description="暂无人工复核记录" :image-size="60" />
              <div v-else class="review-timeline">
                <div v-for="review in reviews" :key="review.key" class="review-timeline-item">
                  <div class="review-item-head">
                    <el-tag size="small" :type="review.reviewScope === 'OVERALL' ? 'primary' : 'warning'" effect="plain">
                      {{ review.reviewScope === 'OVERALL' ? '整体反馈复核' : `维度复核：${dimensionNameOf(review.dimensionCode)}` }}
                    </el-tag>
                    <span class="review-time zpy-num">{{ formatDateTime(review.createdAt) }}</span>
                  </div>
                  <div class="review-score-line">
                    <span>AI 原分：<strong class="zpy-num">{{ review.originalScore !== null ? formatScore(review.originalScore) : '—' }}</strong></span>
                    <span>复核分：<strong class="zpy-num">{{ review.reviewScore !== null ? formatScore(review.reviewScore) : '未调整' }}</strong></span>
                    <span class="muted-inline">复核人 #{{ review.reviewerUserId ?? '—' }}</span>
                  </div>
                  <p class="review-comment-text">{{ review.comment }}</p>
                </div>
              </div>
            </div>

            <div class="review-form-col">
              <template v-if="canReview && reportStatusText === 'DONE'">
                <h3 class="review-form-title">提交人工复核意见（coach:review_feedback）</h3>
                <p class="panel-desc">复核分数可留空（表示仅写评语不改分）；理由必填至少 5 字。提交只新增复核记录，不覆盖 report_json 与原始分数。</p>
                <el-form label-position="top">
                  <el-form-item label="复核范围 reviewScope">
                    <el-radio-group v-model="reviewScope" data-testid="review-scope-radio">
                      <el-radio value="OVERALL">整体训练反馈（OVERALL）</el-radio>
                      <el-radio value="DIMENSION">指定评分维度（DIMENSION）</el-radio>
                    </el-radio-group>
                  </el-form-item>
                  <el-form-item v-if="reviewScope === 'DIMENSION'" label="复核维度 dimensionCode" required>
                    <el-select v-model="reviewDimensionCode" placeholder="选择维度" data-testid="review-dimension-select">
                      <el-option v-for="opt in reviewDimensionOptions" :key="opt.value" :label="opt.label" :value="opt.value" />
                    </el-select>
                  </el-form-item>
                  <el-form-item label="复核分数 reviewScore（0–100，可空）">
                    <el-input-number v-model="reviewScore" :min="0" :max="100" :precision="1" :step="5" controls-position="right" placeholder="留空表示只写评语" data-testid="review-score-input" />
                  </el-form-item>
                  <el-form-item label="复核理由与依据 comment（必填，≥5 字）" required>
                    <el-input
                      v-model="reviewComment"
                      type="textarea"
                      :rows="4"
                      maxlength="1000"
                      show-word-limit
                      placeholder="请结合具体提问轮次与行为锚点说明为何同意、调整或补充该维度评价…"
                      data-testid="review-comment-input"
                    />
                  </el-form-item>
                </el-form>

                <el-alert v-if="reviewFormError" type="error" :title="reviewFormError" show-icon :closable="false" class="report-block-alert" data-testid="review-submit-error" />
                <el-button type="primary" :loading="reviewSubmitting" data-testid="submit-coach-review" @click="submitReview">
                  提交复核意见
                </el-button>
              </template>
              <template v-else-if="!canReview">
                <el-alert
                  type="info"
                  title="当前账号仅可查看复核历史"
                  description="提交人工复核意见需要 coach:review_feedback 权限（默认由人力资源管理人员与业务管理者拥有）。"
                  show-icon
                  :closable="false"
                />
              </template>
              <template v-else>
                <el-alert type="info" title="报告完成后方可提交人工复核" :closable="false" show-icon />
              </template>
            </div>
          </div>
        </section>

        <div class="report-bottom-decision-bar">
          <strong>AI 参考 · 人事决定归人：</strong>
          <span>{{ AI_HR_DECISION_NOTICE }}</span>
        </div>
      </template>

      <!-- 生成中 / 轮询中 -->
      <section v-else-if="isGenerating" class="zpy-card generating-panel" data-testid="report-generating-panel">
        <p class="zpy-eyebrow">coach_eval_graph · 异步评估</p>
        <h2 class="card-title zpy-display">正在生成对练反馈报告</h2>
        <p class="panel-desc">系统正在评估提问覆盖、STAR 深挖、追问质量、锚点归纳与吸引合规维度，并执行逐字证据守卫。报告生成完成后将自动展示。</p>

        <div class="generating-progress-box">
          <el-progress :percentage="Math.min(96, Math.max(6, pollCount * 2.5))" :stroke-width="12" striped striped-flow />
          <p class="progress-caption zpy-num">已完成 {{ pollCount }} / {{ MAX_POLLS }} 次状态轮询（每 2.5 秒一次；进度条仅表示轮询等待刻度）</p>
        </div>

        <el-alert
          v-if="pollTimedOut"
          type="warning"
          title="报告生成等待时间较长：已达到 40 次自动轮询上限并暂停轮询，可点击「立即刷新继续查询」"
          :closable="false"
          show-icon
          class="report-block-alert"
          data-testid="report-poll-timeout"
        />

        <el-alert
          v-if="pollTransientError"
          type="warning"
          :title="`轮询请求失败：${pollTransientError}`"
          show-icon
          :closable="false"
          class="report-block-alert"
        >
          <template #default>
            <el-button size="small" @click="restartReportLoading">立即重试查询</el-button>
          </template>
        </el-alert>

        <div class="button-row">
          <el-button type="primary" plain :loading="manualRefreshing" @click="restartReportLoading">立即刷新继续查询</el-button>
          <el-button @click="goHall">先返回大厅</el-button>
        </div>
      </section>

      <!-- 未结束或已放弃等状态 -->
      <section v-else class="zpy-card report-loading">
        <el-empty
          :description="statusText === 'ABORTED' ? '本场对练已放弃（ABORTED），按规则不生成评分报告' : `当前会话状态为 ${statusText || '未知'}（${reportStatusText}），尚未生成可展示的评分报告`"
          :image-size="80"
        >
          <el-button v-if="statusText === 'READY' || statusText === 'IN_PROGRESS'" type="primary" @click="goSessionDirect">返回继续对练</el-button>
          <el-button :loading="manualRefreshing" @click="restartReportLoading">刷新状态</el-button>
          <el-button @click="goHall">返回大厅</el-button>
        </el-empty>
      </section>
    </template>
  </section>
</template>

<style scoped>
.report-topbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
  padding: 16px 22px;
  margin-bottom: 16px;
}

.report-topbar-main {
  display: flex;
  align-items: flex-start;
  gap: 14px;
}

.report-title {
  margin: 2px 0 6px;
  font-size: 22px;
  color: var(--zpy-ink);
}

.title-id {
  font-size: 15px;
  color: var(--zpy-ink-3);
  font-weight: 400;
}

.report-meta-line {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.report-topbar-actions {
  display: flex;
  gap: 8px;
}

.report-block-alert {
  margin-bottom: 14px;
}

.report-loading {
  padding: 32px;
  min-height: 260px;
}

.failed-panel,
.generating-panel {
  padding: 28px;
  max-width: 880px;
  margin: 0 auto;
}

.panel-desc {
  margin: 0 0 16px;
  font-size: 13px;
  line-height: 1.7;
  color: var(--zpy-ink-2);
}

.button-row {
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
}

.button-row .el-button + .el-button {
  margin-left: 0;
}

.overview-grid {
  display: grid;
  grid-template-columns: 360px minmax(0, 1fr);
  gap: 18px;
  margin-bottom: 18px;
}

.score-card,
.dimensions-card {
  padding: 22px 24px;
}

.big-score-row {
  display: flex;
  align-items: baseline;
  gap: 8px;
  margin: 10px 0 8px;
}

.big-score {
  font-size: 58px;
  font-weight: 600;
  line-height: 1;
  color: var(--zpy-accent);
}

.score-out-of {
  font-size: 18px;
  color: var(--zpy-ink-3);
}

.score-formula-note {
  margin: 0 0 6px;
  font-size: 13px;
  font-weight: 600;
  color: var(--zpy-ink);
}

.score-math {
  padding: 10px 12px;
  margin: 12px 0;
  border: 1px solid var(--zpy-line);
  border-radius: 8px;
  font-size: 13px;
  line-height: 1.7;
  overflow-wrap: anywhere;
}
.score-math summary { cursor: pointer; font-weight: 600; }
.score-math[open] summary { margin-bottom: 6px; }

.score-formula-detail {
  margin: 0;
  font-size: 12px;
  line-height: 1.7;
  color: var(--zpy-ink-2);
}

.latest-review-strip {
  margin-top: 16px;
  padding: 12px 14px;
  background: var(--zpy-success-soft);
  border: 1px solid rgba(46, 125, 91, 0.18);
  border-radius: var(--zpy-radius);
}

.latest-review-title {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 12px;
  color: var(--zpy-ink);
}

.latest-review-line {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-top: 8px;
}

.review-score-inline {
  font-weight: 600;
  color: var(--zpy-success);
}

.latest-review-comment {
  margin: 6px 0 0;
  font-size: 12px;
  line-height: 1.65;
  color: var(--zpy-ink);
}

.report-summary-box {
  margin-top: 14px;
  padding-top: 12px;
  border-top: 1px dashed var(--zpy-line-strong);
}

.summary-label {
  font-size: 12px;
  font-weight: 600;
  color: var(--zpy-ink-2);
}

.report-summary-box p {
  margin: 6px 0 0;
  font-size: 12px;
  line-height: 1.75;
  color: var(--zpy-ink-2);
}

.card-head-row {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 16px;
}

.card-title {
  margin: 4px 0 0;
  font-size: 18px;
  color: var(--zpy-ink);
}

.card-head-meta {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.bar-legend {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  font-size: 11px;
  color: var(--zpy-ink-2);
}

.legend-item {
  display: inline-flex;
  align-items: center;
  gap: 5px;
}

.legend-swatch {
  width: 10px;
  height: 10px;
  border-radius: 2px;
  display: inline-block;
}

.swatch-adj {
  background: var(--zpy-accent);
}

.swatch-raw {
  background: rgba(41, 70, 196, 0.2);
  border: 1px solid var(--zpy-accent-line);
}

.dimension-bars-list {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 18px 28px;
}

.dimension-bar-item {
  padding: 12px 14px;
  background: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.dimension-bar-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 10px;
}

.dimension-name-wrap {
  min-width: 0;
}

.dimension-name-wrap strong {
  display: block;
  font-size: 13px;
  color: var(--zpy-ink);
}

.dimension-code-label {
  font-size: 10px;
  color: var(--zpy-ink-3);
  font-family: var(--zpy-font-mono);
}

.bar-track-group {
  display: flex;
  flex-direction: column;
  gap: 5px;
}

.bar-track {
  height: 8px;
  overflow: hidden;
  background: var(--zpy-surface-3);
  border-radius: 4px;
}

.bar-track-raw {
  height: 5px;
}

.bar-fill {
  height: 100%;
  border-radius: 4px;
  transition: width 0.4s ease;
}

.bar-fill-adj {
  background: var(--zpy-accent);
}

.bar-fill-raw {
  background: rgba(41, 70, 196, 0.28);
}

.dimension-values-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 14px;
  margin-top: 8px;
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.adjusted-strong {
  color: var(--zpy-accent);
  font-size: 14px;
}

.report-section-card {
  padding: 22px 24px;
  margin-bottom: 18px;
  min-width: 0;
}

.overview-grid > *,
.two-col-feedback-grid > *,
.missed-groups-grid > *,
.attraction-layout > *,
.review-layout > *,
.replay-columns > * {
  min-width: 0;
}

.missed-groups-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 18px;
}

.missed-group {
  padding: 16px;
  border-radius: var(--zpy-radius);
  border: 1px solid var(--zpy-line);
  background: var(--zpy-surface-2);
}

.missing-group {
  border-top: 3px solid var(--zpy-danger);
}

.shallow-group {
  border-top: 3px solid var(--zpy-warning);
}

.missed-group-head {
  display: flex;
  align-items: center;
  gap: 10px;
  font-size: 14px;
  color: var(--zpy-ink);
  margin-bottom: 12px;
}

.missed-item-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.missed-item {
  padding: 13px 14px;
  background: var(--zpy-surface);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.missed-item-title {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  font-size: 13px;
  color: var(--zpy-ink);
}

.missed-reason {
  margin: 8px 0;
  font-size: 12px;
  line-height: 1.7;
  color: var(--zpy-ink-2);
}

.missed-reason span {
  color: var(--zpy-ink-3);
}

.suggested-question-box {
  padding: 9px 11px;
  background: #fffaf0;
  border: 1px solid rgba(181, 118, 27, 0.22);
  border-radius: var(--zpy-radius-sm);
}

.suggested-tag-line {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.suggested-question-box p {
  margin: 5px 0 0;
  font-size: 12px;
  line-height: 1.7;
  color: var(--zpy-ink);
}

.two-col-feedback-grid {
  display: grid;
  grid-template-columns: minmax(280px, 0.85fr) minmax(0, 1.35fr);
  gap: 18px;
}

.feedback-list {
  margin: 0;
  padding-left: 20px;
}

.feedback-list li {
  margin-bottom: 8px;
  font-size: 13px;
  line-height: 1.75;
  color: var(--zpy-ink-2);
}

.strengths-list li::marker {
  color: var(--zpy-success);
}

.improvement-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.improvement-item {
  padding: 12px 14px;
  background: var(--zpy-surface-2);
  border-radius: var(--zpy-radius);
  border: 1px solid var(--zpy-line);
}

.improvement-title {
  margin: 0 0 6px;
  font-size: 14px;
  color: var(--zpy-ink);
}

.improvement-detail {
  margin: 0 0 10px;
  font-size: 13px;
  line-height: 1.7;
  color: var(--zpy-ink-2);
}

.evidence-chip-row {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 10px;
}

.evidence-quote-btn {
  max-width: 100%;
  padding: 5px 10px;
  font-family: inherit;
  font-size: 12px;
  line-height: 1.55;
  text-align: left;
  color: var(--zpy-accent);
  background: var(--zpy-accent-soft);
  border: 1px solid var(--zpy-accent-line);
  border-radius: 6px;
  cursor: pointer;
  transition: background var(--zpy-dur-fast) ease;
  word-break: break-word;
}

.evidence-quote-btn:hover {
  background: #dfe5fa;
}

.attraction-layout {
  display: grid;
  grid-template-columns: minmax(0, 1.5fr) minmax(260px, 1fr);
  gap: 22px;
}

.attraction-summary {
  margin: 0 0 14px;
  padding: 12px 14px;
  font-size: 13px;
  line-height: 1.75;
  color: var(--zpy-ink);
  background: var(--zpy-surface-2);
  border-radius: var(--zpy-radius);
}

.attraction-concern-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 14px;
}

.concern-box {
  padding: 12px 14px;
  border-radius: var(--zpy-radius);
  border: 1px solid var(--zpy-line);
}

.concern-box h3,
.attraction-extra-block h3,
.attraction-compliance-side h3 {
  margin: 0 0 8px;
  font-size: 13px;
  color: var(--zpy-ink);
}

.concern-box ul,
.attraction-extra-block ul {
  margin: 0;
  padding-left: 18px;
  font-size: 12px;
  line-height: 1.7;
  color: var(--zpy-ink-2);
}

.concern-answered {
  background: var(--zpy-success-soft);
}

.concern-unanswered {
  background: var(--zpy-warning-soft);
}

.attraction-extra-block {
  margin-top: 14px;
}

.attraction-compliance-side {
  padding: 14px 16px;
  background: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.muted-small {
  margin: 0 0 8px;
  font-size: 11px;
  line-height: 1.6;
  color: var(--zpy-ink-3);
}

.turn-compliance-item {
  padding: 10px 0;
  border-top: 1px dashed var(--zpy-line-strong);
}

.turn-compliance-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 5px;
}

.link-like-btn {
  padding: 0;
  border: none;
  background: transparent;
  font-size: 12px;
  color: var(--zpy-accent);
  cursor: pointer;
}

.turn-compliance-quote {
  margin: 0 0 6px;
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.tag-wrap {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
}

.checkpoint-title-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
  width: 100%;
  padding-right: 16px;
  font-size: 13px;
}

.checkpoint-dim-name {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.anchor-level-label {
  margin-left: auto;
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.checkpoint-detail-body {
  padding: 4px 4px 12px;
}

.cp-sub-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 16px;
  margin-bottom: 10px;
}

.cp-sub-label {
  display: block;
  margin-bottom: 5px;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.compact-list {
  margin: 0;
  padding-left: 18px;
  font-size: 12px;
  line-height: 1.7;
  color: var(--zpy-ink-2);
}

.muted-inline {
  margin: 0;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.cp-evidence-block {
  margin-top: 12px;
}

.boundary-report-card {
  border-color: rgba(181, 118, 27, 0.28);
}

.guard-visible-summary {
  margin: 0 0 10px;
  padding: 9px 12px;
  font-size: 12px;
  line-height: 1.65;
  color: var(--zpy-ink-2);
  background: var(--zpy-surface-2);
  border-radius: var(--zpy-radius-sm);
}

.evidence-quick-bar {
  margin-bottom: 16px;
  padding: 12px 14px;
  background: var(--zpy-accent-soft);
  border: 1px solid var(--zpy-accent-line);
  border-radius: var(--zpy-radius);
}

.evidence-quick-label {
  display: block;
  font-size: 12px;
  font-weight: 600;
  color: var(--zpy-ink);
}

.evidence-quick-bar .evidence-quote-btn {
  background: var(--zpy-surface);
}

.boundary-notice-full {
  margin: 0 0 14px;
  padding: 13px 16px;
  font-size: 13px;
  line-height: 1.85;
  color: var(--zpy-ink);
  background: var(--zpy-warning-soft);
  border-left: 3px solid var(--zpy-warning);
  border-radius: 0 var(--zpy-radius-sm) var(--zpy-radius-sm) 0;
}

.guard-summary-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 12px;
}

.guard-kv {
  padding: 10px 12px;
  background: var(--zpy-surface-2);
  border-radius: var(--zpy-radius-sm);
}

.guard-kv span {
  display: block;
  font-size: 11px;
  color: var(--zpy-ink-3);
  margin-bottom: 4px;
}

.guard-kv strong {
  font-size: 13px;
  color: var(--zpy-ink);
  word-break: break-all;
}

.guard-plain-desc {
  margin: 0 0 12px;
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.visited-nodes-block {
  margin-top: 12px;
}

.json-pre-wrap {
  margin-top: 12px;
}

.json-pre {
  max-height: 260px;
  overflow: auto;
  margin: 4px 0 0;
  padding: 12px 14px;
  font-size: 11px;
  line-height: 1.55;
  background: var(--zpy-surface-3);
  border-radius: var(--zpy-radius-sm);
  color: var(--zpy-ink);
  white-space: pre-wrap;
  word-break: break-all;
}

.model-meta-line {
  margin: 12px 0 0;
  font-size: 11px;
  color: var(--zpy-ink-3);
  word-break: break-all;
}

.replay-controls {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
}

.jump-select {
  width: 150px;
}

.replay-turn-list {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.replay-turn-card {
  padding: 16px 18px;
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
  background: var(--zpy-surface);
  scroll-margin-top: 28px;
  transition: background-color 0.35s ease, border-color 0.35s ease, box-shadow 0.35s ease;
}

.replay-turn-card.is-highlighted {
  background: #eef2ff;
  border-color: var(--zpy-accent);
  box-shadow: 0 0 0 3px rgba(41, 70, 196, 0.22);
}

.replay-turn-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding-bottom: 12px;
  margin-bottom: 12px;
  border-bottom: 1px solid var(--zpy-line);
}

.replay-turn-title {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.turn-index-badge {
  font-weight: 600;
  font-size: 14px;
  color: var(--zpy-accent);
}

.turn-time {
  font-size: 11px;
  color: var(--zpy-ink-3);
}

.replay-columns {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 18px;
}

.replay-side {
  min-width: 0;
  padding: 12px 14px;
  border-radius: var(--zpy-radius-sm);
}

.interviewer-side {
  background: var(--zpy-accent-soft);
}

.candidate-side {
  background: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
}

.replay-side-title {
  margin: 0 0 8px;
  font-size: 12px;
  font-weight: 600;
  color: var(--zpy-ink-2);
}

.replay-main-text {
  margin: 0 0 10px;
  font-size: 13px;
  line-height: 1.75;
  color: var(--zpy-ink);
  white-space: pre-wrap;
  word-break: break-word;
}

.replay-asr-box {
  padding: 8px 10px;
  background: rgba(255, 255, 255, 0.75);
  border: 1px dashed var(--zpy-line-strong);
  border-radius: 6px;
}

.replay-asr-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  font-size: 11px;
  color: var(--zpy-ink-3);
  margin-bottom: 4px;
}

.replay-asr-box p {
  margin: 0;
  font-size: 12px;
  line-height: 1.65;
  color: var(--zpy-ink-2);
  white-space: pre-wrap;
}

.audio-button-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-top: 10px;
}

.candidate-audio-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-bottom: 8px;
}

.replay-question-box {
  margin-bottom: 10px;
  padding: 8px 10px;
  font-size: 12px;
  color: var(--zpy-ink);
  background: #fff8eb;
  border-left: 3px solid var(--zpy-warning);
  border-radius: 4px;
}

.replay-question-box p {
  margin: 4px 0 0;
}

.audio-player-box {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-top: 10px;
  padding: 8px 10px;
  background: rgba(255, 255, 255, 0.86);
  border-radius: 6px;
}

.audio-player-caption {
  width: 100%;
  font-size: 11px;
  color: var(--zpy-ink-2);
}

.replay-audio-el {
  width: 100%;
  height: 36px;
}

.playbook-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 14px;
}

.playbook-card {
  padding: 14px 16px;
  background: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-left: 3px solid var(--zpy-ink-3);
  border-radius: var(--zpy-radius-sm);
}

.playbook-card.is-unlocked {
  border-left-color: var(--zpy-success);
  background: rgba(231, 242, 236, 0.35);
}

.playbook-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 8px;
}

.fact-key-code {
  font-family: var(--zpy-font-mono);
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.playbook-layer-text {
  margin: 0 0 10px;
  font-size: 13px;
  line-height: 1.75;
  color: var(--zpy-ink);
  white-space: pre-wrap;
}

.playbook-foot {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.not-revealed-text {
  color: var(--zpy-ink-3);
}

.playbook-jump-btn {
  margin-left: auto;
}

.review-layout {
  display: grid;
  grid-template-columns: minmax(0, 1.15fr) minmax(320px, 1fr);
  gap: 24px;
}

.review-timeline {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.review-timeline-item {
  padding: 12px 14px;
  background: var(--zpy-surface-2);
  border-left: 3px solid var(--zpy-accent);
  border-radius: var(--zpy-radius-sm);
}

.review-item-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 6px;
}

.review-time {
  font-size: 11px;
  color: var(--zpy-ink-3);
}

.review-score-line {
  display: flex;
  flex-wrap: wrap;
  gap: 14px;
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.review-comment-text {
  margin: 8px 0 0;
  font-size: 13px;
  line-height: 1.7;
  color: var(--zpy-ink);
  white-space: pre-wrap;
}

.review-form-col {
  padding: 16px 18px;
  background: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.review-form-title {
  margin: 0 0 8px;
  font-size: 14px;
  color: var(--zpy-ink);
}

.review-form-col .el-select,
.review-form-col .el-input-number {
  width: 100%;
}

.generating-progress-box {
  margin: 20px 0;
  padding: 18px 20px;
  background: var(--zpy-surface-2);
  border-radius: var(--zpy-radius);
}

.progress-caption {
  margin: 10px 0 0;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.report-bottom-decision-bar {
  position: sticky;
  bottom: 0;
  z-index: 6;
  padding: 12px 18px;
  font-size: 12px;
  color: var(--zpy-ink);
  background: rgba(255, 255, 255, 0.96);
  backdrop-filter: blur(8px);
  border: 1px solid var(--zpy-accent-line);
  border-radius: var(--zpy-radius);
  box-shadow: var(--zpy-shadow-sm);
}

@media (max-width: 1280px) {
  .overview-grid {
    grid-template-columns: 1fr;
  }

  .dimension-bars-list,
  .missed-groups-grid,
  .two-col-feedback-grid,
  .replay-columns,
  .playbook-grid {
    grid-template-columns: 1fr;
  }

  .guard-summary-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
