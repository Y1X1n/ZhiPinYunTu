<script setup lang="ts">
import { computed, nextTick, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import type { FormInstance, FormRules } from 'element-plus';
import {
  createInterviewInvite,
  createOffer,
  fetchApplicationDetail,
  rejectApplication,
  startConversation,
  withdrawInterviewInvite,
} from '../api';
import type {
  ApplicationDetail,
  ApplicationStatus,
  CreateInterviewInvitePayload,
  CreateOfferPayload,
  InviteStatus,
  LatestInviteSummary,
  MatchDimensions,
  OfferSummary,
} from '../api';
import ResumeSnapshotPanel from '../components/ResumeSnapshotPanel.vue';
import {
  APPLICATION_STATUS_LABEL,
  APPLICATION_STATUS_TAG,
  MATCH_DIMENSION_ITEMS,
  MATCH_STATUS_LABEL,
  OPERATOR_TYPE_LABEL,
  applicationStatusLabel,
  inviteStatusLabel,
  inviteStatusTag,
  offerStatusLabel,
  offerStatusTag,
  type TagType,
} from '../constants/labels';
import { formatDateTime, getErrorMessage, localDateTimeToIso, trimOrNull } from '../utils/format';

/**
 * 候选人详情（HR-CAND-02 / HR-CAND-03 / HR-CAND-04 + M2 招聘回程闭环）：
 * - GET /api/application/applications/{id}（HR 视角：含 matchScore / matchDimensions / matchReason，
 *   以及 M2 新增字段 conversationId / latestInvite / offer；字段缺失按 null 兼容）；
 * - 发起沟通 / 进入沟通：POST /api/application/applications/{id}/conversation → /messages?conversationId={id}；
 * - 邀请面试：POST /api/application/applications/{id}/interview-invites（note / focus / confirmDeadline / answerDeadline）；
 * - 最新邀约状态卡片（状态标签、note/focus、截止时间、题目/报告就绪、查看面试报告、
 *   PENDING/CONFIRMED 且投递未进入面试中时展示「撤回邀约」→ POST /api/application/interview-invites/{id}/withdraw）；
 * - 发放 Offer：POST /api/application/applications/{id}/offer（两阶段状态 INTERVIEW_DONE 或重新发放）；
 * - Offer 摘要卡片（position / status / validUntil；ACCEPTED 时展示入职结案）；
 * - 标记不合适：POST /api/application/applications/{id}/reject {remark}（M2 允许状态已扩展）。
 */
type MatchViewState = 'RUNNING' | 'FAILED' | 'PENDING' | 'NO_SCORE' | 'DONE';

/** 不允许发起沟通的投递状态（后端终态，M2_CONTRACTS §1.1） */
const CHAT_BLOCKED_STATUSES: readonly ApplicationStatus[] = [
  'REJECTED',
  'ACCEPTED',
  'DECLINED',
  'OFFER_EXPIRED',
];

/** 最新邀约为这些状态时，INVITED 的投递允许重新发起邀约（M2_CONTRACTS §1.2） */
const REINVITE_TRIGGER_INVITE_STATUSES: readonly InviteStatus[] = [
  'DECLINED',
  'EXPIRED',
  'WITHDRAWN',
];

/** 最新邀约为这些状态时，HR 可撤回邀约（M6_CONTRACTS §1） */
const WITHDRAWABLE_INVITE_STATUSES: readonly InviteStatus[] = ['PENDING', 'CONFIRMED'];

/** 允许 HR 标记不合适的投递状态（M2_CONTRACTS §1.5 扩展） */
const REJECTABLE_STATUSES: readonly ApplicationStatus[] = [
  'TO_REVIEW',
  'CHATTING',
  'INVITED',
  'INTERVIEWING',
  'INTERVIEW_DONE',
  'OFFER_EXPIRED',
  'DECLINED',
];

/** 允许发放 / 重新发放 Offer 的投递状态（M2_CONTRACTS §1.4 D9 规则） */
const OFFERABLE_STATUSES: readonly ApplicationStatus[] = [
  'INTERVIEW_DONE',
  'OFFER_EXPIRED',
  'DECLINED',
];

const route = useRoute();
const router = useRouter();

const applicationId = computed<string>(() => {
  const raw = route.params.applicationId;
  const value = Array.isArray(raw) ? raw[0] : raw;
  return value ?? '';
});

const loading = ref(false);
const loadError = ref('');
const detail = ref<ApplicationDetail | null>(null);

/* ------------------------------ 标记不合适 ------------------------------ */
const rejectDialogVisible = ref(false);
const rejectRemark = ref('');
const rejecting = ref(false);

/* ------------------------------ 发起 / 进入沟通 ------------------------------ */
const startingChat = ref(false);

/* ------------------------------ 邀请面试 ------------------------------ */
const inviteDialogVisible = ref(false);
const inviteSubmitting = ref(false);
const inviteNote = ref('');
const inviteFocus = ref('');
/** 本地时间输入值 `YYYY-MM-DD HH:mm:ss`（el-date-picker value-format），留空使用后端默认 */
const inviteConfirmDeadline = ref<string | null>(null);
const inviteAnswerDeadline = ref<string | null>(null);

/** 撤回邀约进行中 */
const withdrawingInvite = ref(false);

/* ------------------------------ 发放 Offer ------------------------------ */
interface OfferFormState {
  position: string;
  salaryDetail: string;
  /** 入职日期 YYYY-MM-DD（可选） */
  onboardDate: string | null;
  workLocation: string;
  /** Offer 有效期本地时间 `YYYY-MM-DD HH:mm:ss`（必填且需大于当前时间） */
  validUntil: string | null;
  remark: string;
}

const offerDialogVisible = ref(false);
const offerSubmitting = ref(false);
const offerFormRef = ref<FormInstance>();
const offerForm = reactive<OfferFormState>({
  position: '',
  salaryDetail: '',
  onboardDate: null,
  workLocation: '',
  validUntil: null,
  remark: '',
});

function validateValidUntil(_rule: unknown, value: unknown, callback: (error?: Error) => void): void {
  if (typeof value !== 'string' || !value.trim()) {
    callback(new Error('请选择 Offer 有效期'));
    return;
  }
  const iso = localDateTimeToIso(value);
  if (!iso || new Date(iso).getTime() <= Date.now()) {
    callback(new Error('Offer 有效期需晚于当前时间'));
    return;
  }
  callback();
}

const offerRules: FormRules = {
  position: [{ required: true, message: '请输入岗位名称', trigger: 'blur' }],
  salaryDetail: [{ required: true, message: '请输入薪资构成', trigger: 'blur' }],
  validUntil: [{ required: true, validator: validateValidUntil, trigger: 'change' }],
};

async function loadDetail(): Promise<void> {
  if (!applicationId.value) {
    detail.value = null;
    loadError.value = '缺少投递记录编号';
    return;
  }
  loading.value = true;
  loadError.value = '';
  try {
    detail.value = await fetchApplicationDetail(applicationId.value);
  } catch (err) {
    detail.value = null;
    loadError.value = getErrorMessage(err, '候选人详情加载失败，请稍后重试');
    ElMessage.error(loadError.value);
  } finally {
    loading.value = false;
  }
}

watch(
  applicationId,
  () => {
    void loadDetail();
  },
  { immediate: true },
);

const seekerName = computed(() => {
  const current = detail.value;
  if (!current) {
    return '';
  }
  return current.seekerName || current.resumeSnapshot?.basic?.name || '未命名候选人';
});

const status = computed<ApplicationStatus | null>(() => detail.value?.status ?? null);

const statusLabel = computed(() => {
  const value = status.value;
  return value ? (APPLICATION_STATUS_LABEL[value] ?? value) : '';
});

const statusTag = computed<TagType>(() => {
  const value = status.value;
  return value ? (APPLICATION_STATUS_TAG[value] ?? 'info') : 'info';
});

/** M2 摘要字段（缺失按 null 兼容） */
const conversationId = computed<number | null>(() => detail.value?.conversationId ?? null);
const latestInvite = computed<LatestInviteSummary | null>(() => detail.value?.latestInvite ?? null);
const offer = computed<OfferSummary | null>(() => detail.value?.offer ?? null);

const isAccepted = computed(() => status.value === 'ACCEPTED');

/** 发起 / 进入沟通：投递非终态（REJECTED / ACCEPTED / DECLINED / OFFER_EXPIRED 隐藏） */
const canChat = computed(() => {
  const value = status.value;
  return value !== null && !CHAT_BLOCKED_STATUSES.includes(value);
});

/** 邀请面试：TO_REVIEW / CHATTING，或 INVITED 且最新邀约为 DECLINED / EXPIRED / WITHDRAWN */
const canInvite = computed(() => {
  const value = status.value;
  if (!value) {
    return false;
  }
  if (value === 'TO_REVIEW' || value === 'CHATTING') {
    return true;
  }
  if (value === 'INVITED') {
    const invite = latestInvite.value;
    return invite !== null && REINVITE_TRIGGER_INVITE_STATUSES.includes(invite.status);
  }
  return false;
});

/** 撤回邀约：最新邀约为 PENDING / CONFIRMED 且投递未进入面试中（INTERVIEWING 后端拒绝 40041） */
const canWithdrawInvite = computed(() => {
  const invite = latestInvite.value;
  if (!invite) {
    return false;
  }
  if (!WITHDRAWABLE_INVITE_STATUSES.includes(invite.status)) {
    return false;
  }
  return status.value !== 'INTERVIEWING';
});

/** 发放 / 重新发放 Offer：INTERVIEW_DONE 或 OFFER_EXPIRED / DECLINED */
const canOffer = computed(() => {
  const value = status.value;
  return value !== null && OFFERABLE_STATUSES.includes(value);
});

const canReject = computed(() => {
  const value = status.value;
  return value !== null && REJECTABLE_STATUSES.includes(value);
});

const matchState = computed<MatchViewState>(() => {
  const current = detail.value;
  if (!current) {
    return 'NO_SCORE';
  }
  if (current.matchStatus === 'RUNNING') {
    return 'RUNNING';
  }
  if (current.matchStatus === 'FAILED') {
    return 'FAILED';
  }
  if (current.matchStatus === 'PENDING') {
    return 'PENDING';
  }
  if (typeof current.matchScore === 'number') {
    return 'DONE';
  }
  return 'NO_SCORE';
});

const matchDimensions = computed<MatchDimensions>(() => detail.value?.matchDimensions ?? {});
const timeline = computed(() => detail.value?.timeline ?? []);

function dimensionScore(key: keyof MatchDimensions): number | null {
  const value = matchDimensions.value[key];
  return typeof value === 'number' && !Number.isNaN(value) ? value : null;
}

function dimensionPercent(key: keyof MatchDimensions): number {
  const score = dimensionScore(key);
  if (score === null) {
    return 0;
  }
  return Math.max(0, Math.min(100, Math.round(score)));
}

function scoreColor(score: number): string {
  if (score >= 80) {
    return '#67c23a';
  }
  if (score >= 60) {
    return '#409eff';
  }
  if (score >= 40) {
    return '#e6a23c';
  }
  return '#f56c6c';
}

function progressColor(key: keyof MatchDimensions): string {
  return scoreColor(dimensionPercent(key));
}

function operatorLabel(type?: string | null): string {
  if (!type) {
    return '';
  }
  return OPERATOR_TYPE_LABEL[type] ?? type;
}

async function onChatClick(): Promise<void> {
  if (!canChat.value || startingChat.value) {
    return;
  }
  startingChat.value = true;
  try {
    const conversation = await startConversation(applicationId.value);
    const id = typeof conversation?.id === 'number' ? conversation.id : conversationId.value;
    if (typeof id === 'number' && id > 0) {
      await router.push({ path: '/messages', query: { conversationId: String(id) } });
    } else {
      ElMessage.error('未获取到会话编号，请稍后重试');
    }
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '发起沟通失败，请稍后重试'));
  } finally {
    startingChat.value = false;
  }
}

function openInviteDialog(): void {
  if (!canInvite.value) {
    return;
  }
  inviteNote.value = '';
  inviteFocus.value = '';
  inviteConfirmDeadline.value = null;
  inviteAnswerDeadline.value = null;
  inviteDialogVisible.value = true;
}

async function submitInvite(): Promise<void> {
  if (inviteSubmitting.value) {
    return;
  }
  const now = Date.now();
  const confirmIso = localDateTimeToIso(inviteConfirmDeadline.value);
  const answerIso = localDateTimeToIso(inviteAnswerDeadline.value);
  if (inviteConfirmDeadline.value && !confirmIso) {
    ElMessage.error('确认截止时间格式不正确');
    return;
  }
  if (inviteAnswerDeadline.value && !answerIso) {
    ElMessage.error('作答截止时间格式不正确');
    return;
  }
  if (confirmIso && new Date(confirmIso).getTime() <= now) {
    ElMessage.error('确认截止时间需晚于当前时间');
    return;
  }
  if (answerIso) {
    const answerTime = new Date(answerIso).getTime();
    if (answerTime <= now) {
      ElMessage.error('作答截止时间需晚于当前时间');
      return;
    }
    if (confirmIso && answerTime <= new Date(confirmIso).getTime()) {
      ElMessage.error('作答截止时间需晚于确认截止时间');
      return;
    }
  }
  const payload: CreateInterviewInvitePayload = {
    note: trimOrNull(inviteNote.value) ?? undefined,
    focus: trimOrNull(inviteFocus.value) ?? undefined,
    confirmDeadline: confirmIso ?? undefined,
    answerDeadline: answerIso ?? undefined,
  };
  inviteSubmitting.value = true;
  try {
    await createInterviewInvite(applicationId.value, payload);
    inviteDialogVisible.value = false;
    ElMessage.success('面试邀约已发送，等待候选人确认');
    await loadDetail();
  } catch (err) {
    ElMessage.error(getErrorMessage(err));
  } finally {
    inviteSubmitting.value = false;
  }
}

async function onWithdrawInvite(): Promise<void> {
  const invite = latestInvite.value;
  if (!invite || !canWithdrawInvite.value || withdrawingInvite.value) {
    return;
  }
  try {
    await ElMessageBox.confirm(
      '撤回后候选人将收到邀约撤回通知，投递将退回「沟通中」，您可以重新发起邀约。确认撤回该面试邀约吗？',
      '撤回邀约',
      {
        type: 'warning',
        confirmButtonText: '确认撤回',
        cancelButtonText: '取消',
      },
    );
  } catch {
    // 用户取消
    return;
  }
  withdrawingInvite.value = true;
  try {
    await withdrawInterviewInvite(invite.id);
    ElMessage.success('面试邀约已撤回');
    await loadDetail();
  } catch (err) {
    ElMessage.error(getErrorMessage(err));
  } finally {
    withdrawingInvite.value = false;
  }
}

function goReport(inviteId: number): void {
  void router.push(`/interviews/${inviteId}/report`);
}

function openOfferDialog(): void {
  if (!canOffer.value) {
    return;
  }
  offerForm.position = offer.value?.position || detail.value?.jobTitle || '';
  offerForm.salaryDetail = '';
  offerForm.onboardDate = null;
  offerForm.workLocation = '';
  offerForm.validUntil = null;
  offerForm.remark = '';
  offerDialogVisible.value = true;
  void nextTick(() => offerFormRef.value?.clearValidate());
}

async function submitOffer(): Promise<void> {
  if (offerSubmitting.value) {
    return;
  }
  const formEl = offerFormRef.value;
  if (formEl) {
    try {
      await formEl.validate();
    } catch {
      // 校验失败：错误信息由各 el-form-item 内联展示
      return;
    }
  }
  const validUntilIso = localDateTimeToIso(offerForm.validUntil);
  if (!validUntilIso) {
    ElMessage.error('请选择 Offer 有效期');
    return;
  }
  const payload: CreateOfferPayload = {
    position: offerForm.position.trim(),
    salaryDetail: offerForm.salaryDetail.trim(),
    onboardDate: offerForm.onboardDate || null,
    workLocation: trimOrNull(offerForm.workLocation),
    validUntil: validUntilIso,
    remark: trimOrNull(offerForm.remark),
  };
  offerSubmitting.value = true;
  try {
    await createOffer(applicationId.value, payload);
    offerDialogVisible.value = false;
    ElMessage.success('Offer 已发放，等待候选人回应');
    await loadDetail();
  } catch (err) {
    ElMessage.error(getErrorMessage(err));
  } finally {
    offerSubmitting.value = false;
  }
}

function openRejectDialog(): void {
  if (!canReject.value) {
    return;
  }
  rejectRemark.value = '';
  rejectDialogVisible.value = true;
}

async function confirmReject(): Promise<void> {
  if (rejecting.value) {
    return;
  }
  rejecting.value = true;
  try {
    await rejectApplication(applicationId.value, rejectRemark.value);
    rejectDialogVisible.value = false;
    ElMessage.success('已标记为不合适');
    await loadDetail();
  } catch (err) {
    ElMessage.error(getErrorMessage(err));
  } finally {
    rejecting.value = false;
  }
}

function goBack(): void {
  void router.push('/candidates');
}
</script>

<template>
  <div class="candidate-detail-page" v-loading="loading">
    <el-result
      v-if="loadError && !loading"
      icon="error"
      title="候选人详情加载失败"
      :sub-title="loadError"
    >
      <template #extra>
        <el-button @click="goBack">返回列表</el-button>
        <el-button type="primary" @click="loadDetail">重新加载</el-button>
      </template>
    </el-result>

    <template v-else-if="detail">
      <div class="page-header">
        <div class="page-header-left">
          <el-button @click="goBack">返回列表</el-button>
          <span class="page-title">{{ seekerName }}</span>
          <el-tag :type="statusTag" effect="light">{{ statusLabel }}</el-tag>
        </div>
        <div class="page-header-actions">
          <el-button
            v-if="canChat"
            type="primary"
            plain
            :loading="startingChat"
            :disabled="startingChat"
            @click="onChatClick"
          >
            {{ conversationId ? '进入沟通' : '发起沟通' }}
          </el-button>
          <el-button v-if="canInvite || isAccepted" :disabled="isAccepted" @click="openInviteDialog">
            邀请面试
          </el-button>
          <el-button
            v-if="canOffer || isAccepted"
            type="success"
            plain
            :disabled="isAccepted"
            @click="openOfferDialog"
          >
            发放 Offer
          </el-button>
          <el-button
            type="danger"
            plain
            :disabled="!canReject || rejecting"
            @click="openRejectDialog"
          >
            标记不合适
          </el-button>
        </div>
      </div>

      <el-alert
        v-if="isAccepted"
        class="flow-alert"
        type="success"
        :closable="false"
        show-icon
        title="招聘流程已完成"
        description="候选人已接受 Offer，入职结案，无需再进行沟通、邀请面试或发放 Offer 等操作。"
      />

      <el-card shadow="never" class="section-card">
        <template #header>
          <span class="card-title">基本信息</span>
        </template>
        <el-descriptions :column="3" border size="small">
          <el-descriptions-item label="候选人">{{ seekerName }}</el-descriptions-item>
          <el-descriptions-item label="应聘职位">{{ detail.jobTitle || '-' }}</el-descriptions-item>
          <el-descriptions-item label="当前状态">
            <el-tag :type="statusTag" effect="light" size="small">{{ statusLabel }}</el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="投递时间">
            {{ formatDateTime(detail.createdAt) }}
          </el-descriptions-item>
          <el-descriptions-item label="更新时间">
            {{ formatDateTime(detail.updatedAt) }}
          </el-descriptions-item>
          <el-descriptions-item v-if="detail.companyName" label="招聘企业">
            {{ detail.companyName }}
          </el-descriptions-item>
        </el-descriptions>
      </el-card>

      <el-card v-if="latestInvite" shadow="never" class="section-card">
        <template #header>
          <div class="card-header">
            <span class="card-title">最新面试邀约</span>
            <el-tag :type="inviteStatusTag(latestInvite.status)" effect="light">
              {{ inviteStatusLabel(latestInvite.status) }}
            </el-tag>
          </div>
        </template>
        <el-descriptions :column="2" border size="small">
          <el-descriptions-item v-if="latestInvite.note" label="邀约说明" :span="2">
            {{ latestInvite.note }}
          </el-descriptions-item>
          <el-descriptions-item v-if="latestInvite.focus" label="考察重点" :span="2">
            {{ latestInvite.focus }}
          </el-descriptions-item>
          <el-descriptions-item label="确认截止">
            {{ formatDateTime(latestInvite.confirmDeadline) }}
          </el-descriptions-item>
          <el-descriptions-item label="作答截止">
            {{ formatDateTime(latestInvite.answerDeadline) }}
          </el-descriptions-item>
          <el-descriptions-item label="题目准备">
            <el-tag
              :type="latestInvite.questionsReady ? 'success' : 'info'"
              effect="plain"
              size="small"
            >
              {{ latestInvite.questionsReady ? '题目已就绪' : '题目准备中' }}
            </el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="评估报告">
            <el-tag :type="latestInvite.reportReady ? 'success' : 'info'" effect="plain" size="small">
              {{ latestInvite.reportReady ? '报告已生成' : '报告生成中' }}
            </el-tag>
          </el-descriptions-item>
        </el-descriptions>
        <div v-if="latestInvite.reportReady || canWithdrawInvite" class="card-footer-actions">
          <el-button
            v-if="canWithdrawInvite"
            type="danger"
            plain
            :loading="withdrawingInvite"
            :disabled="withdrawingInvite"
            @click="onWithdrawInvite"
          >
            撤回邀约
          </el-button>
          <el-button v-if="latestInvite.reportReady" type="primary" @click="goReport(latestInvite.id)">
            查看面试报告
          </el-button>
        </div>
      </el-card>

      <el-card v-if="offer" shadow="never" class="section-card">
        <template #header>
          <div class="card-header">
            <span class="card-title">Offer</span>
            <el-tag :type="offerStatusTag(offer.status)" effect="light">
              {{ offerStatusLabel(offer.status) }}
            </el-tag>
          </div>
        </template>
        <el-descriptions :column="2" border size="small">
          <el-descriptions-item label="岗位">{{ offer.position || '-' }}</el-descriptions-item>
          <el-descriptions-item label="有效期至">{{ formatDateTime(offer.validUntil) }}</el-descriptions-item>
        </el-descriptions>
        <el-alert
          v-if="offer.status === 'ACCEPTED'"
          class="offer-done-alert"
          type="success"
          :closable="false"
          show-icon
          title="候选人已接受 Offer，入职结案"
        />
      </el-card>

      <el-card shadow="never" class="section-card">
        <template #header>
          <div class="card-header">
            <span class="card-title">匹配评分</span>
            <el-button v-if="matchState === 'RUNNING'" size="small" @click="loadDetail">
              刷新评估结果
            </el-button>
          </div>
        </template>

        <div v-if="matchState === 'RUNNING'" class="match-placeholder">
          <el-tag type="warning" effect="plain">{{ MATCH_STATUS_LABEL.RUNNING }}</el-tag>
          <p>AI 正在评估候选人与职位的匹配度，评分生成后即可查看总分、分维度得分与推荐理由，请稍后刷新。</p>
        </div>
        <div v-else-if="matchState === 'FAILED'" class="match-placeholder">
          <el-tag type="danger" effect="plain">{{ MATCH_STATUS_LABEL.FAILED }}</el-tag>
          <p>匹配评估失败，暂未生成评分与推荐理由；您仍可查看候选人简历并人工判断是否合适。</p>
        </div>
        <div v-else-if="matchState === 'PENDING'" class="match-placeholder">
          <el-tag type="info" effect="plain">{{ MATCH_STATUS_LABEL.PENDING }}</el-tag>
          <p>匹配评估尚未开始，请稍后刷新查看评分结果。</p>
        </div>
        <div v-else-if="matchState === 'NO_SCORE'" class="match-placeholder">
          <el-tag type="info" effect="plain">暂无评分</el-tag>
          <p>暂未获取到匹配评分结果。</p>
        </div>

        <div v-else class="match-content">
          <div class="match-overview">
            <div class="match-total">
              <span class="match-total-value" :style="{ color: scoreColor(detail.matchScore ?? 0) }">
                {{ detail.matchScore }}
              </span>
              <span class="match-total-unit">分</span>
            </div>
            <div class="match-total-label">综合匹配度（满分 100）</div>
          </div>

          <div class="match-dimensions">
            <div v-for="item in MATCH_DIMENSION_ITEMS" :key="item.key" class="dimension-row">
              <span class="dimension-label">{{ item.label }}</span>
              <el-progress
                class="dimension-progress"
                :percentage="dimensionPercent(item.key)"
                :stroke-width="10"
                :show-text="false"
                :color="progressColor(item.key)"
              />
              <span class="dimension-score">{{ dimensionScore(item.key) ?? '-' }}</span>
            </div>
          </div>

          <div class="match-reason">
            <div class="match-reason-label">推荐理由</div>
            <p v-if="detail.matchReason" class="match-reason-text">{{ detail.matchReason }}</p>
            <p v-else class="empty-text">暂无推荐理由</p>
          </div>
        </div>
      </el-card>

      <el-card shadow="never" class="section-card">
        <template #header>
          <span class="card-title">简历快照</span>
        </template>
        <ResumeSnapshotPanel :snapshot="detail.resumeSnapshot" />
      </el-card>

      <el-card shadow="never" class="section-card">
        <template #header>
          <span class="card-title">投递时间线</span>
        </template>
        <el-timeline v-if="timeline.length > 0">
          <el-timeline-item
            v-for="(item, index) in timeline"
            :key="item.id ?? index"
            :timestamp="formatDateTime(item.createdAt)"
            placement="top"
          >
            <div class="timeline-title">
              {{ applicationStatusLabel(item.toStatus) }}
              <span v-if="item.operatorType" class="timeline-operator">
                （{{ operatorLabel(item.operatorType) }}）
              </span>
            </div>
            <div v-if="item.remark" class="timeline-remark">{{ item.remark }}</div>
          </el-timeline-item>
        </el-timeline>
        <p v-else class="empty-text">暂无状态记录</p>
      </el-card>
    </template>

    <!-- 标记不合适 -->
    <el-dialog
      v-model="rejectDialogVisible"
      title="标记不合适"
      width="480px"
      :close-on-click-modal="false"
      :close-on-press-escape="!rejecting"
      :show-close="!rejecting"
    >
      <p class="dialog-tip">
        标记后候选人投递状态将变更为「不合适」，并通知候选人。该操作不可撤销，请谨慎操作。
      </p>
      <el-form label-position="top" @submit.prevent>
        <el-form-item label="不合适原因（选填）">
          <el-input
            v-model="rejectRemark"
            type="textarea"
            :rows="4"
            maxlength="500"
            show-word-limit
            placeholder="可填写不合适的原因说明，将记录在投递时间线中"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="rejecting" @click="rejectDialogVisible = false">取消</el-button>
        <el-button type="danger" :loading="rejecting" @click="confirmReject">确认标记不合适</el-button>
      </template>
    </el-dialog>

    <!-- 邀请面试 -->
    <el-dialog
      v-model="inviteDialogVisible"
      title="邀请面试"
      width="600px"
      :close-on-click-modal="false"
      :close-on-press-escape="!inviteSubmitting"
      :show-close="!inviteSubmitting"
    >
      <p class="dialog-tip">
        发送后候选人将收到面试邀约通知。确认截止、作答截止可留空，系统将使用默认时间（确认截止为当前起 72 小时，作答截止不早于确认后 24 小时）。
      </p>
      <el-form label-position="top" @submit.prevent>
        <el-form-item label="邀约说明（选填）">
          <el-input
            v-model="inviteNote"
            maxlength="500"
            show-word-limit
            placeholder="例如：面试流程说明、注意事项等"
          />
        </el-form-item>
        <el-form-item label="考察重点（选填）">
          <el-input
            v-model="inviteFocus"
            maxlength="500"
            placeholder="例如：项目深挖、系统设计能力、沟通表达"
          />
        </el-form-item>
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="确认截止时间（选填）">
              <el-date-picker
                v-model="inviteConfirmDeadline"
                type="datetime"
                value-format="YYYY-MM-DD HH:mm:ss"
                format="YYYY-MM-DD HH:mm"
                placeholder="留空使用默认时间"
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="作答截止时间（选填）">
              <el-date-picker
                v-model="inviteAnswerDeadline"
                type="datetime"
                value-format="YYYY-MM-DD HH:mm:ss"
                format="YYYY-MM-DD HH:mm"
                placeholder="留空使用默认时间"
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
        </el-row>
      </el-form>
      <template #footer>
        <el-button :disabled="inviteSubmitting" @click="inviteDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="inviteSubmitting" @click="submitInvite">
          发送面试邀约
        </el-button>
      </template>
    </el-dialog>

    <!-- 发放 Offer -->
    <el-dialog
      v-model="offerDialogVisible"
      title="发放 Offer"
      width="620px"
      :close-on-click-modal="false"
      :close-on-press-escape="!offerSubmitting"
      :show-close="!offerSubmitting"
    >
      <el-form
        ref="offerFormRef"
        :model="offerForm"
        :rules="offerRules"
        label-position="top"
        @submit.prevent
      >
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="岗位名称" prop="position">
              <el-input
                v-model="offerForm.position"
                maxlength="200"
                placeholder="请输入 Offer 岗位名称"
              />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="工作地点（选填）">
              <el-input
                v-model="offerForm.workLocation"
                maxlength="200"
                placeholder="请输入工作地点"
              />
            </el-form-item>
          </el-col>
        </el-row>
        <el-form-item label="薪资构成" prop="salaryDetail">
          <el-input
            v-model="offerForm.salaryDetail"
            type="textarea"
            :rows="3"
            maxlength="1000"
            show-word-limit
            placeholder="例如：基本工资 20K × 14 薪 + 绩效奖金，具体以录用通知为准"
          />
        </el-form-item>
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="入职日期（选填）">
              <el-date-picker
                v-model="offerForm.onboardDate"
                type="date"
                value-format="YYYY-MM-DD"
                format="YYYY-MM-DD"
                placeholder="选填，入职日期"
                clearable
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="Offer 有效期" prop="validUntil">
              <el-date-picker
                v-model="offerForm.validUntil"
                type="datetime"
                value-format="YYYY-MM-DD HH:mm:ss"
                format="YYYY-MM-DD HH:mm"
                placeholder="请选择有效期截止时间"
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
        </el-row>
        <el-form-item label="备注（选填）">
          <el-input
            v-model="offerForm.remark"
            type="textarea"
            :rows="3"
            maxlength="500"
            show-word-limit
            placeholder="可填写 Offer 备注说明"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="offerSubmitting" @click="offerDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="offerSubmitting" @click="submitOffer">确认发放 Offer</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.candidate-detail-page {
  min-height: 240px;
}

.page-header {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 16px;
}

.page-header-left {
  display: flex;
  align-items: center;
  gap: 12px;
}

.page-title {
  font-size: 16px;
  font-weight: 600;
  color: #1f2d3d;
}

.page-header-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.page-header-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

.flow-alert {
  margin-bottom: 16px;
}

.section-card {
  margin-bottom: 16px;
}

.card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.card-title {
  font-size: 15px;
  font-weight: 600;
  color: #1f2d3d;
}

.card-footer-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  margin-top: 12px;
}

.card-footer-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

.offer-done-alert {
  margin-top: 12px;
}

.match-placeholder {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
  padding: 20px 16px;
  text-align: center;
}

.match-placeholder p {
  max-width: 520px;
  margin: 0;
  font-size: 13px;
  line-height: 1.7;
  color: #909399;
}

.match-content {
  display: flex;
  flex-direction: column;
  gap: 20px;
}

.match-overview {
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 16px;
  background-color: #f5f7fa;
  border-radius: 6px;
}

.match-total {
  display: flex;
  align-items: baseline;
  gap: 4px;
  line-height: 1;
}

.match-total-value {
  font-size: 48px;
  font-weight: 700;
}

.match-total-unit {
  font-size: 16px;
  color: #606266;
}

.match-total-label {
  margin-top: 8px;
  font-size: 13px;
  color: #909399;
}

.match-dimensions {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(320px, 1fr));
  gap: 12px 32px;
}

.dimension-row {
  display: flex;
  align-items: center;
  gap: 12px;
}

.dimension-label {
  flex-shrink: 0;
  width: 40px;
  font-size: 13px;
  color: #606266;
}

.dimension-progress {
  flex: 1;
  min-width: 0;
}

.dimension-score {
  flex-shrink: 0;
  width: 36px;
  font-size: 14px;
  font-weight: 600;
  color: #303133;
  text-align: right;
}

.match-reason {
  padding: 12px 14px;
  background-color: #f5f7fa;
  border-radius: 6px;
}

.match-reason-label {
  margin-bottom: 6px;
  font-size: 13px;
  font-weight: 600;
  color: #1f2d3d;
}

.match-reason-text {
  margin: 0;
  font-size: 13px;
  line-height: 1.8;
  color: #606266;
  white-space: pre-wrap;
}

.empty-text {
  margin: 0;
  font-size: 13px;
  color: #909399;
}

.timeline-title {
  font-size: 14px;
  font-weight: 500;
  color: #1f2d3d;
}

.timeline-operator {
  font-size: 12px;
  font-weight: 400;
  color: #909399;
}

.timeline-remark {
  margin-top: 4px;
  font-size: 13px;
  line-height: 1.6;
  color: #606266;
  white-space: pre-wrap;
}

.dialog-tip {
  margin: 0 0 12px;
  font-size: 13px;
  line-height: 1.6;
  color: #606266;
}
</style>
