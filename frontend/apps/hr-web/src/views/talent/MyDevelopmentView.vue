<script setup lang="ts">
import { useUnsavedChanges } from '../../components/talent/useUnsavedChanges';
import { computed, onMounted, reactive, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import {
  addDevPlanCommunication,
  exportDevPlan,
  getMySharedPlans,
  getMyWish,
  getDevPlan,
  submitMyWish,
  withdrawMyWish,
} from '../../api/development';
import { getTalentPositions, type PositionItem } from '../../api/talentMember';
import { useTalentStore } from '../../stores/talent';
import DevActionReadonly from '../../components/talent/dev/DevActionReadonly.vue';
import {
  ACTION_TYPE_OPTIONS,
  actionProgress,
  newCommunicationId,
  actionTypeLabel,
  asArray,
  asBool,
  asNum,
  asRecord,
  asStr,
  errText,
  feedbackSourceMeta,
  formatDate,
  formatDateTime,
  isWishEffective,
  parseCommunication,
  parseDraft,
  parsePlanDetail,
  parseWish,
  planStatusMeta,
  PREFERRED_ACTION_OPTIONS,
  ROTATION_OPTIONS,
  rotationLabel,
  sortWishesDesc,
  todayPlusDate,
  todayPlusStr,
  isValidWishDate,
  wishSourceMeta,
  wishStatusMeta,
  type CommunicationItem,
  type DevDraft,
  type WishItem,
} from '../../components/talent/dev/devUtils';

interface SharedPlanCard {
  id: number;
  versionNo: number | null;
  planNo: string;
  status: string;
  confirmedAt: string;
  sharedWithEmployee: boolean;
  managerSummary: string;
  currentDraft: DevDraft | null;
  communications: CommunicationItem[];
  detailError: string;
  detailLoading: boolean;
  needsDetail: boolean;
}

const talentStore = useTalentStore();

const contextChecking = ref(false);
const contextError = ref('');
const unboundEmployee = computed(() => talentStore.context !== null && talentStore.context.employeeId == null);

const wishLoading = ref(false);
const wishError = ref('');
const wishActionError = ref('');
const currentWish = ref<WishItem | null>(null);
const wishHistory = ref<WishItem[]>([]);
const historyCollapseActive = ref<string[]>([]);

const positions = ref<PositionItem[]>([]);
const positionsLoading = ref(false);
const positionsError = ref('');

const wishForm = reactive({
  targetPositionId: null as number | null,
  targetDirection: '',
  rotationScope: '',
  preferredActions: [] as string[],
  careerInterestText: '',
  concernsText: '',
  validUntil: todayPlusStr(180),
});

const formErrors = reactive({
  target: '',
  rotationScope: '',
  preferredActions: '',
  validUntil: '',
});

const submitting = ref(false);
const withdrawing = ref(false);

const sharedLoading = ref(false);
const sharedError = ref('');
const sharedCards = ref<SharedPlanCard[]>([]);
const followKeys = reactive<Record<number,string>>({});
const pending = new Map<number,{signature: string; event: string}>();
function cardActions(card: SharedPlanCard) {
  return actionProgress(card.currentDraft?.stages ?? [],card.communications);
}
const feedbackInputs = reactive<Record<number, string>>({});
const feedbackSaving = reactive<Record<number, boolean>>({});
const feedbackError = reactive<Record<number, string>>({});
const exportingMap = reactive<Record<number, boolean>>({});
const exportError = reactive<Record<number, string>>({});

const minWishDate = computed(() => todayPlusStr(7));
const maxWishDate = computed(() => todayPlusStr(730));
const currentWishEffective = computed(() => isWishEffective(currentWish.value));
const currentWishExpired = computed(
  () =>
    currentWish.value?.status === 'SUBMITTED' &&
    Boolean(currentWish.value.validUntil) &&
    !currentWishEffective.value,
);

const targetPositionModel = computed<number | null>({
  get: () => wishForm.targetPositionId,
  set: (v) => {
    wishForm.targetPositionId = asNum(v);
  },
});

const positionOptions = computed(() => {
  const opts = positions.value.map((p) => ({
    id: p.id,
    label: `${p.positionName}${p.jobFamily ? `（${p.jobFamily}）` : ''}`,
  }));
  const selected = wishForm.targetPositionId;
  if (selected !== null && !opts.some((o) => o.id === selected)) {
    const foundInWish = findWishByTarget(selected);
    opts.push({
      id: selected,
      label: foundInWish || `岗位编号 ${selected}`,
    });
  }
  return opts;
});

function findWishByTarget(positionId: number): string {
  const all = currentWish.value ? [currentWish.value, ...wishHistory.value] : wishHistory.value;
  const hit = all.find((w) => w.targetPositionId === positionId && w.targetDirection);
  return hit ? `${hit.targetDirection}（岗位编号 ${positionId}）` : '';
}

function positionNameOf(id: number | null): string {
  if (id === null) return '未指定目标岗位';
  const found = positions.value.find((p) => p.id === id);
  return found ? found.positionName : `岗位编号 ${id}`;
}

function actionLabelsOf(list: string[]): string {
  if (!list || list.length === 0) return '—';
  return list.map((v) => actionTypeLabel(v)).join('、');
}

function preferredText(list: string[]): string {
  return actionLabelsOf(list);
}

function clearFormErrors(): void {
  formErrors.target = '';
  formErrors.rotationScope = '';
  formErrors.preferredActions = '';
  formErrors.validUntil = '';
}

const savedWish = ref('');
const wishChanged = computed(() => !!savedWish.value && JSON.stringify(wishForm) !== savedWish.value);
const writingWish = computed(() => submitting.value || withdrawing.value);
const canLeave = useUnsavedChanges(
  () => wishChanged.value || Object.values(feedbackInputs).some(text => text.trim().length > 0),
  () => writingWish.value || Object.values(feedbackSaving).some(Boolean),
  '还有未提交的发展意愿或反馈，继续操作将放弃未提交的内容。',
);
async function resetWish() {
  if (await canLeave()) prefillForm(currentWish.value);
}
async function refreshPage() {
  if (await canLeave()) await initPage();
}

function prefillForm(wish: WishItem | null): void {
  wishForm.targetPositionId = wish?.targetPositionId ?? null;
  wishForm.targetDirection = wish?.targetDirection ?? '';
  wishForm.rotationScope = wish?.rotationScope || '';
  const validSet = new Set(ACTION_TYPE_OPTIONS.map((o) => o.value));
  wishForm.preferredActions = (wish?.preferredActions ?? []).filter((v) => validSet.has(v));
  wishForm.careerInterestText = wish?.careerInterestText ?? '';
  wishForm.concernsText = wish?.concernsText ?? '';
  const rawDate = (wish?.validUntil ?? '').slice(0, 10);
  wishForm.validUntil = rawDate && isValidWishDate(rawDate) ? rawDate : todayPlusStr(180);
  clearFormErrors();
  wishActionError.value = '';
}

function disabledWishDate(time: Date): boolean {
  const target = new Date(time.getFullYear(), time.getMonth(), time.getDate()).getTime();
  return target < todayPlusDate(7).getTime() || target > todayPlusDate(730).getTime();
}

async function loadPositions(): Promise<void> {
  positionsLoading.value = true;
  positionsError.value = '';
  try {
    const list = await getTalentPositions();
    positions.value = Array.isArray(list) ? list : [];
  } catch (err) {
    positionsError.value = errText(err, '岗位列表加载失败，仍可直接填写意向发展方向');
  } finally {
    positionsLoading.value = false;
  }
}

async function loadWish(): Promise<void> {
  wishLoading.value = true;
  wishError.value = '';
  try {
    const raw = await getMyWish();
    const rec = asRecord(raw) ?? {};
    const cur = rec.currentWish ? parseWish(rec.currentWish) : null;
    currentWish.value = cur;
    const historyList = asArray(rec.history).map(parseWish);
    if (cur && !historyList.some((w) => (cur.id !== null && w.id === cur.id) || (cur.versionNo !== null && w.versionNo === cur.versionNo))) {
      historyList.unshift(cur);
    }
    wishHistory.value = sortWishesDesc(historyList);
    prefillForm(cur);
    savedWish.value = JSON.stringify(wishForm);
  } catch (err) {
    wishError.value = errText(err, '加载我的发展意愿失败');
  } finally {
    wishLoading.value = false;
  }
}

function validateWishForm(): boolean {
  clearFormErrors();
  if (asNum(wishForm.targetPositionId) === null && !wishForm.targetDirection.trim()) {
    formErrors.target = '请选择期望发展岗位或填写意向发展方向（至少填写一项）';
  }
  if (wishForm.targetDirection.trim().length > 50) {
    formErrors.target = '意向发展方向不能超过 50 字';
  }
  if (!ROTATION_OPTIONS.some((o) => o.value === wishForm.rotationScope)) {
    formErrors.rotationScope = '请选择轮岗接受范围';
  }
  if (wishForm.preferredActions.length === 0) {
    formErrors.preferredActions = '请至少选择一项偏好的发展方式';
  }
  if (!wishForm.validUntil || !isValidWishDate(wishForm.validUntil)) {
    formErrors.validUntil = `有效期须在今天起 7–730 天内（${minWishDate.value} 至 ${maxWishDate.value}）`;
  }
  return !formErrors.target && !formErrors.rotationScope && !formErrors.preferredActions && !formErrors.validUntil;
}

async function onSubmitWish(): Promise<void> {
  if (writingWish.value || wishLoading.value) return;
  if (!validateWishForm()) {
    ElMessage.warning('请检查并完善表单中的必填项');
    return;
  }
  submitting.value = true;
  wishActionError.value = '';
  try {
    const body: Record<string, unknown> = {
      targetPositionId: asNum(wishForm.targetPositionId),
      targetDirection: wishForm.targetDirection.trim() || null,
      rotationScope: wishForm.rotationScope,
      preferredActions: [...wishForm.preferredActions],
      careerInterestText: wishForm.careerInterestText.trim() || null,
      concernsText: wishForm.concernsText.trim() || null,
      validUntil: wishForm.validUntil,
    };
    const res = await submitMyWish(body);
    savedWish.value = JSON.stringify(wishForm);
    const nw = parseWish(res);
    const verText = nw.versionNo !== null ? ` V${nw.versionNo}` : '新版本';
    ElMessage.success(`已提交发展意愿${verText}，旧版本已保留为历史快照`);
    await loadWish();
  } catch (err) {
    wishActionError.value = errText(err, '提交发展意愿失败');
    ElMessage.error(wishActionError.value);
  } finally {
    submitting.value = false;
  }
}

async function onWithdrawWish(): Promise<void> {
  if (writingWish.value || wishLoading.value || !await canLeave()) return;
  try {
    await ElMessageBox.confirm(
      '撤回将新增一条“已撤回”版本记录，历史版本仍会保留且不会删除。确认撤回当前意愿吗？',
      '撤回当前意愿',
      {
        type: 'warning',
        confirmButtonText: '确认撤回',
        cancelButtonText: '取消',
      },
    );
  } catch {
    return;
  }
  withdrawing.value = true;
  wishActionError.value = '';
  try {
    const res = await withdrawMyWish();
    const nw = parseWish(res);
    ElMessage.success(nw.versionNo !== null ? `已撤回当前意愿（已记录 V${nw.versionNo} 撤回版本）` : '已撤回当前意愿');
    await loadWish();
  } catch (err) {
    wishActionError.value = errText(err, '撤回发展意愿失败');
    ElMessage.error(wishActionError.value);
  } finally {
    withdrawing.value = false;
  }
}

async function applyHistoryToForm(wish: WishItem): Promise<void> {
  if (!await canLeave()) return;
  prefillForm(wish);
  ElMessage.success(`已将该历史版本内容填入表单，确认后提交将生成新版本`);
}

function parseSharedCard(v: unknown): SharedPlanCard {
  const rec = asRecord(v) ?? {};
  return {
    id: asNum(rec.id) ?? 0,
    versionNo: asNum(rec.versionNo),
    planNo: asStr(rec.planNo),
    status: asStr(rec.status),
    confirmedAt: asStr(rec.confirmedAt),
    sharedWithEmployee: asBool(rec.sharedWithEmployee),
    managerSummary: asStr(rec.managerSummary),
    currentDraft: asRecord(rec.currentDraft) ? parseDraft(rec.currentDraft) : null,
    communications: asArray(rec.communications).map(parseCommunication),
    detailError: '',
    detailLoading: false,
    needsDetail:
      !asRecord(rec.currentDraft) ||
      !Array.isArray(asRecord(rec.currentDraft)?.stages) ||
      !('communications' in rec),
  };
}

async function fetchPlanIntoCard(card: SharedPlanCard): Promise<void> {
  card.detailLoading = true;
  card.detailError = '';
  try {
    const raw = await getDevPlan(card.id);
    const model = parsePlanDetail(raw);
    card.versionNo = model.versionNo ?? card.versionNo;
    card.planNo = model.planNo || card.planNo;
    card.status = model.status || card.status;
    card.confirmedAt = model.confirmedAt || card.confirmedAt;
    card.managerSummary = model.managerSummary || card.managerSummary;
    card.sharedWithEmployee = model.sharedWithEmployee || card.sharedWithEmployee;
    card.currentDraft = model.currentDraft;
    card.communications = model.communications;
    card.needsDetail = false;
  } catch (err) {
    card.detailError = errText(err, '发展建议详情加载失败');
  } finally {
    card.detailLoading = false;
  }
}

async function loadSharedPlans(): Promise<void> {
  sharedLoading.value = true;
  sharedError.value = '';
  try {
    const raw = await getMySharedPlans();
    const list = (Array.isArray(raw) ? raw : []).map(parseSharedCard).filter((c) => c.id > 0);
    sharedCards.value = list;
    const needDetail = sharedCards.value.filter((c) => c.needsDetail);
    await Promise.all(needDetail.map((proxyCard) => fetchPlanIntoCard(proxyCard)));
  } catch (err) {
    sharedCards.value = [];
    sharedError.value = errText(err, '加载与我共享的发展建议失败');
  } finally {
    sharedLoading.value = false;
  }
}

async function submitFeedback(card: SharedPlanCard): Promise<void> {
  const text = (feedbackInputs[card.id] ?? '').trim();
  if (!text) {
    feedbackError[card.id] = '请输入您的想法或反馈后再提交';
    return;
  }
  if (text.length > 1000) {
    feedbackError[card.id] = '反馈内容不能超过 1000 字';
    return;
  }
  feedbackSaving[card.id] = true;
  feedbackError[card.id] = '';
  try {
    const actionKey = followKeys[card.id];
    const body: Record<string,unknown> = { employeeFeedback: text };
    if (actionKey) {
      const signature = JSON.stringify([actionKey,text]);
      let entry = pending.get(card.id);
      if (entry?.signature !== signature) {
        entry = { signature, event: newCommunicationId() };
        pending.set(card.id,entry);
      }
      Object.assign(body,{ actionKey, clientEventId: entry.event });
    }
    await addDevPlanCommunication(card.id,body);
    pending.delete(card.id);
    followKeys[card.id] = '';
    feedbackInputs[card.id] = '';
    ElMessage.success('您的反馈已提交，并已追加到沟通记录');
    await loadSharedPlans();
  } catch (err) {
    feedbackError[card.id] = errText(err, '提交反馈失败');
    ElMessage.error(feedbackError[card.id]);
  } finally {
    feedbackSaving[card.id] = false;
  }
}

async function downloadPlan(card: SharedPlanCard): Promise<void> {
  exportingMap[card.id] = true;
  exportError[card.id] = '';
  try {
    await exportDevPlan(card.id);
    ElMessage.success('发展沟通建议稿已开始下载');
  } catch (err) {
    exportError[card.id] = errText(err, '下载发展沟通建议稿失败');
  } finally {
    exportingMap[card.id] = false;
  }
}

async function initPage(): Promise<void> {
  contextError.value = '';
  contextChecking.value = true;
  try {
    if (!talentStore.context && !talentStore.loaded) {
      await talentStore.load();
    }
  } catch (err) {
    contextError.value = errText(err, '加载账号上下文失败');
    contextChecking.value = false;
    return;
  }
  contextChecking.value = false;
  if (talentStore.context && talentStore.context.employeeId == null) {
    return;
  }
  await Promise.all([loadPositions(), loadWish(), loadSharedPlans()]);
}

async function retryBindCheck(): Promise<void> {
  contextChecking.value = true;
  contextError.value = '';
  await talentStore.load(true);
  contextChecking.value = false;
  if (talentStore.context && talentStore.context.employeeId == null) return;
  await Promise.all([loadPositions(), loadWish(), loadSharedPlans()]);
}

onMounted(() => {
  void initPage();
});
</script>

<template>
  <div class="my-dev-page" data-testid="my-development-page">
    <div class="page-head">
      <div class="page-head-main">
        <span class="zpy-eyebrow">员工自服务</span>
        <h2 class="page-head-title zpy-display">我的发展意愿与沟通</h2>
        <p class="page-head-desc">
          主动表达职业发展方向与偏好，查看管理者确认定稿并共享给您的发展建议，并随时提交反馈。
        </p>
      </div>
      <div class="page-head-actions">
        <el-button
          :loading="wishLoading || sharedLoading || contextChecking"
          @click="refreshPage"
        >
          刷新
        </el-button>
      </div>
    </div>

    <el-alert
      v-if="contextError"
      type="error"
      show-icon
      :closable="false"
      title="账号上下文加载失败"
      :description="contextError"
      class="section-alert"
    >
      <template #default>
        <el-button size="small" @click="retryBindCheck">重试</el-button>
      </template>
    </el-alert>

    <section v-if="unboundEmployee" class="zpy-card unbound-card" data-testid="unbound-employee">
      <el-alert
        type="warning"
        show-icon
        :closable="false"
        title="暂未关联员工档案，请联系人力资源管理员绑定"
        class="unbound-alert"
      />
      <el-empty
        description="您的账号尚未绑定 talent_employees 员工档案。完成绑定后即可填报本人发展意愿并查看共享的发展建议。"
        :image-size="110"
      >
        <el-button type="primary" :loading="contextChecking" @click="retryBindCheck">重新检查绑定状态</el-button>
      </el-empty>
    </section>

    <template v-else>
      <section class="zpy-card wish-card" v-loading="wishLoading || contextChecking">
        <div class="card-header wish-card-header">
          <div>
            <h3 class="section-title zpy-display">我的发展意愿</h3>
            <p class="section-subtitle">每次提交都会生成独立版本，旧版本作为历史快照保留，可随时撤回。</p>
          </div>
          <div v-if="currentWish" class="current-wish-badges">
            <el-tag :type="wishStatusMeta(currentWish.status).type" effect="light">
              {{ wishStatusMeta(currentWish.status).label }}
            </el-tag>
            <el-tag v-if="currentWishExpired" type="warning" effect="plain">已过期</el-tag>
            <el-tag :type="wishSourceMeta(currentWish.sourceType).type" effect="plain">
              {{ wishSourceMeta(currentWish.sourceType).label }}
            </el-tag>
          </div>
        </div>

        <el-alert
          v-if="wishError"
          type="error"
          show-icon
          :closable="false"
          :title="wishError"
          class="section-alert"
          data-testid="wish-load-error"
        >
          <template #default>
            <el-button size="small" type="danger" plain @click="loadWish">重试加载意愿</el-button>
          </template>
        </el-alert>

        <template v-if="!wishError">
          <div v-if="currentWish" class="current-wish-summary soft-panel" data-testid="current-wish-summary">
            <div class="summary-top">
              <div class="summary-title-wrap">
                <strong>当前最新版本</strong>
                <span class="version-chip zpy-num">V{{ currentWish.versionNo ?? '—' }}</span>
                <span v-if="currentWishEffective" class="effective-text">当前有效</span>
                <span v-else-if="currentWish.status === 'WITHDRAWN'" class="withdrawn-text">当前意愿已撤回</span>
                <span v-else-if="currentWishExpired" class="warning-text">已超过有效期，请更新</span>
              </div>
              <el-button
                v-if="currentWish.status === 'SUBMITTED'"
                type="danger"
                plain
                size="small"
                class="withdraw-wish-btn"
                data-testid="withdraw-wish-btn"
                :loading="withdrawing"
                @click="onWithdrawWish"
              >
                撤回当前意愿
              </el-button>
            </div>
            <div class="summary-grid">
              <span>目标岗位：<b>{{ positionNameOf(currentWish.targetPositionId) }}</b></span>
              <span>意向方向：<b>{{ currentWish.targetDirection || '—' }}</b></span>
              <span>轮岗范围：<b>{{ rotationLabel(currentWish.rotationScope) }}</b></span>
              <span>有效期至：<b class="zpy-num">{{ currentWish.validUntil || '—' }}</b></span>
              <span class="wide">偏好方式：{{ preferredText(currentWish.preferredActions) }}</span>
              <span>提交时间：<b class="zpy-num">{{ formatDateTime(currentWish.createdAt) }}</b></span>
            </div>
          </div>

          <el-alert
            v-if="wishActionError"
            type="error"
            show-icon
            :closable="false"
            :title="wishActionError"
            class="section-alert"
          >
            <template #default>
              <el-button size="small" @click="onSubmitWish">重试提交</el-button>
            </template>
          </el-alert>

          <el-form :disabled="writingWish || wishLoading" label-position="top" class="wish-form" data-testid="wish-form" @submit.prevent>
            <div class="target-grid">
              <el-form-item label="期望发展岗位（与意向方向至少填一项）">
                <el-select
                  v-model="targetPositionModel"
                  clearable
                  filterable
                  :loading="positionsLoading"
                  placeholder="选择期望发展的目标岗位"
                  class="full-width"
                  data-testid="wish-target-position"
                  @change="formErrors.target = ''"
                >
                  <el-option
                    v-for="opt in positionOptions"
                    :key="opt.id"
                    :label="opt.label"
                    :value="opt.id"
                  />
                </el-select>
              </el-form-item>
              <el-form-item label="意向发展序列 / 方向（≤50 字）" :error="formErrors.target">
                <el-input
                  v-model="wishForm.targetDirection"
                  maxlength="50"
                  show-word-limit
                  clearable
                  placeholder="如：投行承做、行业研究、财富管理（可直接填写）"
                  data-testid="wish-target-direction"
                  @input="formErrors.target = ''"
                />
              </el-form-item>
            </div>

            <el-alert
              v-if="positionsError"
              type="warning"
              show-icon
              :closable="false"
              :title="positionsError"
              class="inline-position-alert"
            >
              <template #default>
                <el-button size="small" @click="loadPositions">重试岗位列表</el-button>
              </template>
            </el-alert>

            <el-form-item label="轮岗接受范围（必选）" :error="formErrors.rotationScope">
              <el-radio-group
                v-model="wishForm.rotationScope"
                class="rotation-card-group"
                data-testid="wish-rotation-scope"
                @change="formErrors.rotationScope = ''"
              >
                <el-radio
                  v-for="opt in ROTATION_OPTIONS"
                  :key="opt.value"
                  :value="opt.value"
                  class="rotation-card"
                >
                  <span class="radio-title">{{ opt.label }}</span>
                  <span class="radio-desc">{{ opt.desc }}</span>
                </el-radio>
              </el-radio-group>
            </el-form-item>

            <el-form-item label="偏好发展方式（至少选择一项）" :error="formErrors.preferredActions">
              <el-checkbox-group
                v-model="wishForm.preferredActions"
                class="action-card-group"
                data-testid="wish-preferred-actions"
                @change="formErrors.preferredActions = ''"
              >
                <el-checkbox
                  v-for="opt in PREFERRED_ACTION_OPTIONS"
                  :key="opt.value"
                  :value="opt.value"
                  class="action-card"
                >
                  <span class="radio-title">{{ opt.label }}</span>
                  <span class="radio-desc">{{ opt.desc }}</span>
                </el-checkbox>
              </el-checkbox-group>
            </el-form-item>

            <div class="text-grid">
              <el-form-item label="兴趣与优势自述（≤500 字）">
                <el-input
                  v-model="wishForm.careerInterestText"
                  type="textarea"
                  :rows="3"
                  maxlength="500"
                  show-word-limit
                  placeholder="请结合您的兴趣、擅长领域或希望深入发展的专业能力描述（请勿填写敏感个人信息）"
                  data-testid="wish-career-interest"
                />
              </el-form-item>
              <el-form-item label="顾虑与限制条件（选填，≤500 字）">
                <el-input
                  v-model="wishForm.concernsText"
                  type="textarea"
                  :rows="3"
                  maxlength="500"
                  show-word-limit
                  placeholder="可填写工作安排、地域通勤等客观限制条件（请勿填写婚育、健康等敏感信息）"
                  data-testid="wish-concerns"
                />
              </el-form-item>
            </div>

            <div class="validity-row">
              <el-form-item label="意愿有效期至（7–730 天内）" :error="formErrors.validUntil" class="validity-item">
                <el-date-picker
                  v-model="wishForm.validUntil"
                  type="date"
                  value-format="YYYY-MM-DD"
                  format="YYYY-MM-DD"
                  :clearable="false"
                  :disabled-date="disabledWishDate"
                  placeholder="选择有效期截止日期"
                  data-testid="wish-valid-until"
                  @change="formErrors.validUntil = ''"
                />
                <span class="validity-hint">
                  可选范围：{{ minWishDate }} 至 {{ maxWishDate }}（默认今天 +180 天）
                </span>
              </el-form-item>
            </div>

            <p class="privacy-notice" data-testid="privacy-notice">
              请勿填写婚育、怀孕、健康等敏感个人信息；意愿仅作为发展讨论参考，您可随时更新版本。系统不会据此自动作出人事决定。
            </p>

            <div class="form-actions">
              <el-button
                type="primary"
                :loading="submitting"
                class="submit-wish-btn"
                data-testid="submit-wish-btn"
                @click="onSubmitWish"
              >
                提交为新版本
              </el-button>
              <el-button @click="resetWish">{{ currentWish ? '恢复已提交内容' : '清空表单' }}</el-button>
              <el-tag v-if="wishChanged" type="warning">有未提交的修改</el-tag>
            </div>
          </el-form>

          <div class="history-block">
            <el-collapse v-model="historyCollapseActive" class="history-collapse" data-testid="wish-history-collapse">
              <el-collapse-item name="history">
                <template #title>
                  <span class="history-title">历史意愿版本（共 <span class="zpy-num">{{ wishHistory.length }}</span> 个版本）</span>
                </template>
                <el-empty
                  v-if="wishHistory.length === 0"
                  description="暂无历史意愿版本，提交后将在此按版本归档"
                  :image-size="70"
                />
                <div v-else class="history-list">
                  <article v-for="item in wishHistory" :key="`${item.versionNo}-${item.id}`" class="history-item">
                    <div class="history-item-head">
                      <div class="history-tags">
                        <span class="version-chip zpy-num">V{{ item.versionNo ?? '—' }}</span>
                        <el-tag size="small" :type="wishStatusMeta(item.status).type">{{ wishStatusMeta(item.status).label }}</el-tag>
                        <el-tag size="small" effect="plain" :type="wishSourceMeta(item.sourceType).type">
                          {{ wishSourceMeta(item.sourceType).label }}
                        </el-tag>
                      </div>
                      <div class="history-actions">
                        <span class="history-time zpy-num">{{ formatDateTime(item.createdAt) }}</span>
                        <el-button v-if="item.status !== 'WITHDRAWN'" link type="primary" size="small" @click="applyHistoryToForm(item)">
                          填入表单参考
                        </el-button>
                      </div>
                    </div>
                    <div class="history-fields">
                      <span>目标岗位：{{ positionNameOf(item.targetPositionId) }}</span>
                      <span>意向方向：{{ item.targetDirection || '—' }}</span>
                      <span>轮岗范围：{{ rotationLabel(item.rotationScope) }}</span>
                      <span>有效期至：<span class="zpy-num">{{ formatDate(item.validUntil) }}</span></span>
                      <span class="wide">偏好方式：{{ preferredText(item.preferredActions) }}</span>
                      <span v-if="item.careerInterestText" class="wide">兴趣优势：{{ item.careerInterestText }}</span>
                      <span v-if="item.concernsText" class="wide">顾虑限制：{{ item.concernsText }}</span>
                    </div>
                  </article>
                </div>
              </el-collapse-item>
            </el-collapse>
          </div>
        </template>
      </section>

      <section class="shared-section">
        <div class="card-header shared-header">
          <div>
            <h3 class="section-title zpy-display">与我共享的发展建议</h3>
            <p class="section-subtitle">仅展示管理者已确认定稿并共享给您的建议版本及沟通记录。</p>
          </div>
          <el-button size="small" :loading="sharedLoading" @click="loadSharedPlans">刷新共享建议</el-button>
        </div>

        <div class="boundary-banner soft-panel">
          发展建议仅用于双方沟通讨论参考，不会自动触发岗位、职级或薪酬变更；系统不会自动作出人事决定。
        </div>

        <el-alert
          v-if="sharedError"
          type="error"
          show-icon
          :closable="false"
          :title="sharedError"
          class="section-alert"
          data-testid="shared-error-alert"
        >
          <template #default>
            <el-button size="small" type="danger" plain data-testid="retry-shared-btn" @click="loadSharedPlans">重试</el-button>
          </template>
        </el-alert>

        <div v-loading="sharedLoading" class="shared-list" data-testid="shared-plans-list">
          <el-empty
            v-if="!sharedLoading && !sharedError && sharedCards.length === 0"
            description="暂无与您共享的发展建议。经管理者确认定稿并共享后可见，系统不会自动作出人事决定。"
            :image-size="110"
            data-testid="shared-empty"
          />

          <article
            v-for="card in sharedCards"
            :key="card.id"
            class="zpy-card shared-plan-card"
            :data-plan-id="card.id"
            data-testid="shared-plan-card"
          >
            <div class="shared-card-head">
              <div class="shared-title-wrap">
                <h4 class="shared-card-title">
                  {{ card.planNo || '发展建议' }}
                  <span class="zpy-num version-chip">V{{ card.versionNo ?? '—' }}</span>
                </h4>
                <el-tag size="small" :type="planStatusMeta(card.status).type">
                  {{ planStatusMeta(card.status).label }}
                </el-tag>
                <el-tag v-if="card.sharedWithEmployee" size="small" type="success" effect="plain">已共享</el-tag>
              </div>
              <div class="shared-card-side">
                <span class="confirmed-time">确认时间：<span class="zpy-num">{{ formatDateTime(card.confirmedAt) }}</span></span>
                <el-button size="small" :loading="!!exportingMap[card.id]" @click="downloadPlan(card)">
                  下载沟通建议稿
                </el-button>
              </div>
            </div>

            <el-alert
              v-if="card.detailError"
              type="warning"
              show-icon
              :closable="false"
              :title="card.detailError"
              class="section-alert"
            >
              <template #default>
                <el-button size="small" @click="fetchPlanIntoCard(card)">重试详情</el-button>
              </template>
            </el-alert>
            <el-alert
              v-if="exportError[card.id]"
              type="error"
              show-icon
              :closable="false"
              :title="exportError[card.id]"
              class="section-alert"
            />

            <div v-loading="card.detailLoading" class="shared-card-body">
              <div v-if="card.managerSummary" class="manager-summary soft-panel">
                <span class="summary-label">管理者沟通纪要</span>
                <p>{{ card.managerSummary }}</p>
              </div>

              <div v-if="card.currentDraft && card.currentDraft.stages.length > 0" class="shared-stages">
                <section v-for="stage in card.currentDraft.stages" :key="stage.stage" class="shared-stage-block">
                  <div class="stage-heading">
                    <h5>{{ stage.stageLabel }}</h5>
                    <span class="stage-count zpy-num">{{ stage.actions.length }} 项</span>
                  </div>
                  <div v-if="stage.actions.length > 0" class="stage-actions">
                    <DevActionReadonly
                      v-for="action in stage.actions"
                      :key="action.actionKey"
                      :action="action"
                      :refs-clickable="false"
                    />
                  </div>
                  <p v-else class="stage-empty">本阶段暂无具体措施</p>
                </section>
              </div>
              <el-empty
                v-else-if="!card.detailLoading"
                description="该共享建议暂无措施明细"
                :image-size="70"
              />

              <div class="comm-block">
                <h5 class="sub-block-title">沟通与反馈记录</h5>
                <div v-for="item in cardActions(card)" :key="item.key" class="comm-item">
                  <b>{{ item.title }}</b> · {{ item.statusText }} · 责任人 {{ item.owner }}
                  <span v-if="item.deadline"> · {{ item.deadline }} 复盘</span>
                  <el-tag v-if="item.overdue" type="danger" size="small">已逾期</el-tag>
                  <p v-if="item.result" class="comm-text">{{ item.result }}</p>
                </div>
                <el-timeline v-if="card.communications.length > 0" class="comm-timeline">
                  <el-timeline-item
                    v-for="(comm, idx) in card.communications"
                    :key="comm.id ?? idx"
                    :timestamp="formatDateTime(comm.createdAt)"
                    placement="top"
                  >
                    <div class="comm-item">
                      <el-tag size="small" :type="feedbackSourceMeta(comm.feedbackSource).type" effect="light">
                        {{ feedbackSourceMeta(comm.feedbackSource).label }}
                      </el-tag>
                      <p v-if="comm.actionKey" class="comm-text">关联措施 {{ cardActions(card).find(i => i.key === comm.actionKey)?.title || '历史措施' }}</p>
                      <p v-if="comm.managerSummary" class="comm-text">沟通纪要：{{ comm.managerSummary }}</p>
                      <p v-if="comm.employeeFeedback" class="comm-text feedback">员工反馈：{{ comm.employeeFeedback }}</p>
                      <p v-if="comm.nextReviewDate" class="comm-next">
                        下次复盘日期：<span class="zpy-num">{{ comm.nextReviewDate }}</span>
                      </p>
                    </div>
                  </el-timeline-item>
                </el-timeline>
                <p v-else class="empty-inline-text">暂无沟通与反馈记录，您可在下方提交第一条反馈。</p>
              </div>

              <el-form label-position="top" class="feedback-form" :data-plan-id="card.id" @submit.prevent>
                <el-form-item v-if="cardActions(card).length" label="反馈范围">
                  <el-select v-model="followKeys[card.id]" placeholder="整份计划（可选择具体措施）" clearable>
                    <el-option v-for="item in cardActions(card)" :key="item.key" :value="item.key" :label="item.title" />
                  </el-select>
                </el-form-item>
                <el-form-item
                  label="提交我的反馈（认可、补充想法或异议，≤1000 字）"
                  :error="feedbackError[card.id]"
                >
                  <el-input
                    v-model="feedbackInputs[card.id]"
                    :disabled="!!feedbackSaving[card.id]"
                    type="textarea"
                    :rows="3"
                    maxlength="1000"
                    show-word-limit
                    placeholder="写下想法、补充或疑问。提交后，管理者可在沟通记录中查看。"
                    class="feedback-input"
                  />
                </el-form-item>
                <div class="feedback-actions">
                  <el-button
                    type="primary"
                    :loading="!!feedbackSaving[card.id]"
                    class="submit-feedback-btn"
                    data-testid="submit-feedback-btn"
                    @click="submitFeedback(card)"
                  >
                    提交我的反馈
                  </el-button>
                </div>
              </el-form>
            </div>
          </article>
        </div>
      </section>
    </template>
  </div>
</template>

<style scoped>
.section-alert {
  margin-bottom: 14px;
}

.section-title {
  margin: 0;
  font-size: 18px;
  line-height: 1.4;
  color: var(--zpy-ink);
}

.section-subtitle {
  margin: 4px 0 0;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.unbound-card {
  padding: 24px;
}

.unbound-alert {
  max-width: 680px;
  margin: 0 auto;
}

.wish-card {
  padding: 22px 24px;
  margin-bottom: 28px;
}

.wish-card-header {
  margin-bottom: 16px;
}

.current-wish-badges {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.current-wish-summary {
  margin-bottom: 20px;
}

.summary-top {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 12px;
}

.summary-title-wrap {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  color: var(--zpy-ink);
}

.version-chip {
  padding: 1px 8px;
  font-size: 12px;
  color: var(--zpy-accent);
  background: var(--zpy-accent-soft);
  border-radius: 999px;
}

.effective-text {
  font-size: 12px;
  color: var(--zpy-success);
}

.withdrawn-text {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.warning-text {
  font-size: 12px;
  color: var(--zpy-warning);
}

.summary-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 8px 24px;
  font-size: 13px;
  color: var(--zpy-ink-2);
}

.summary-grid .wide {
  grid-column: 1 / -1;
}

.summary-grid b {
  font-weight: 500;
  color: var(--zpy-ink);
}

.full-width {
  width: 100%;
}

.target-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 18px;
}

.text-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 18px;
}

.inline-position-alert {
  margin-bottom: 14px;
}

.rotation-card-group,
.action-card-group {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  width: 100%;
}

.rotation-card,
.action-card {
  display: flex;
  align-items: flex-start;
  height: auto;
  margin-right: 0 !important;
  padding: 12px 14px;
  white-space: normal;
  background: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
  transition: border-color var(--zpy-dur-fast) var(--zpy-ease), background-color var(--zpy-dur-fast) var(--zpy-ease);
}

.rotation-card:hover,
.action-card:hover {
  border-color: var(--zpy-accent-line);
}

.rotation-card.is-checked,
.action-card.is-checked {
  background: var(--zpy-accent-soft);
  border-color: var(--zpy-accent);
}

.rotation-card :deep(.el-radio__label),
.action-card :deep(.el-checkbox__label) {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding-left: 8px;
  line-height: 1.5;
}

.radio-title {
  font-size: 13px;
  font-weight: 500;
  color: var(--zpy-ink);
}

.radio-desc {
  font-size: 12px;
  color: var(--zpy-ink-3);
  white-space: normal;
}

.validity-row {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  gap: 12px;
}

.validity-item {
  margin-bottom: 8px;
}

.validity-item :deep(.el-date-editor) {
  width: 230px;
}

.validity-hint {
  display: inline-block;
  margin-left: 12px;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.privacy-notice {
  margin: 2px 0 16px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--zpy-ink-3);
}

.form-actions {
  display: flex;
  align-items: center;
  gap: 10px;
}

.history-block {
  margin-top: 22px;
  border-top: 1px solid var(--zpy-line);
  padding-top: 8px;
}

.history-title {
  font-size: 14px;
  font-weight: 500;
  color: var(--zpy-ink);
}

.history-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding-bottom: 8px;
}

.history-item {
  padding: 14px 16px;
  background: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.history-item-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 10px;
}

.history-tags,
.history-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.history-time {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.history-fields {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 6px 20px;
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.history-fields .wide {
  grid-column: 1 / -1;
}

.shared-section {
  margin-top: 8px;
}

.shared-header {
  margin-bottom: 12px;
}

.boundary-banner {
  margin-bottom: 16px;
}

.shared-list {
  display: flex;
  flex-direction: column;
  gap: 18px;
  min-height: 120px;
}

.shared-plan-card {
  padding: 22px 24px;
}

.shared-card-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 16px;
  padding-bottom: 14px;
  border-bottom: 1px solid var(--zpy-line);
}

.shared-title-wrap,
.shared-card-side {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}

.shared-card-title {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 0;
  font-size: 16px;
  color: var(--zpy-ink);
}

.confirmed-time {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.manager-summary {
  margin-bottom: 16px;
}

.summary-label {
  display: block;
  margin-bottom: 4px;
  font-size: 12px;
  font-weight: 500;
  color: var(--zpy-ink-3);
}

.manager-summary p {
  margin: 0;
  color: var(--zpy-ink);
  white-space: pre-wrap;
}

.shared-stages {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.shared-stage-block {
  padding: 14px 16px;
  background: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.stage-heading {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 12px;
}

.stage-heading h5 {
  margin: 0;
  font-size: 14px;
  color: var(--zpy-ink);
}

.stage-count {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.stage-actions {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(380px, 1fr));
  gap: 12px;
}

.stage-empty,
.empty-inline-text {
  margin: 0;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.comm-block {
  margin-top: 18px;
  padding-top: 16px;
  border-top: 1px solid var(--zpy-line);
}

.sub-block-title {
  margin: 0 0 12px;
  font-size: 14px;
  color: var(--zpy-ink);
}

.comm-timeline {
  padding-left: 4px;
}

.comm-item {
  padding: 12px 14px;
  background: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.comm-text {
  margin: 8px 0 0;
  font-size: 13px;
  line-height: 1.65;
  color: var(--zpy-ink-2);
  white-space: pre-wrap;
}

.comm-text.feedback {
  color: var(--zpy-ink);
}

.comm-next {
  margin: 8px 0 0;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.feedback-form {
  margin-top: 16px;
  padding-top: 14px;
  border-top: 1px dashed var(--zpy-line-strong);
}

.feedback-form .el-form-item {
  margin-bottom: 10px;
}

@media (max-width: 1200px) {
  .rotation-card-group,
  .action-card-group {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .stage-actions {
    grid-template-columns: 1fr;
  }
}

@media (max-width: 800px) {
  .target-grid,
  .text-grid,
  .summary-grid,
  .history-fields {
    grid-template-columns: 1fr;
  }

  .summary-grid .wide,
  .history-fields .wide {
    grid-column: auto;
  }
}
</style>
