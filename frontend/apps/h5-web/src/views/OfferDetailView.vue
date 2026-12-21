<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { showConfirmDialog, showToast } from 'vant';
import { ApiError } from '@zpy/shared';
import { acceptOffer, declineOffer, getOfferDetail } from '../api';
import type { OfferDetail } from '../api';
import ZpyEmpty from '../components/ZpyEmpty.vue';
import { offerStatusLabel, offerStatusTagType, softTagTone } from '../utils/constants';
import { formatDate, formatDateTime, getErrorMessage, toText } from '../utils/format';
import { goBackOr } from '../utils/navigation';

/**
 * Offer 详情（`/h5/offers/:id`，M2_CONTRACTS §4.2）：
 * - GET /api/application/offers/{id}：companyName、jobTitle、position、salaryDetail、onboardDate、
 *   workLocation、validUntil、remark、状态；
 * - SENT 且未过期 → 底部「接受 Offer」「拒绝」：确认弹窗 → POST .../accept 或 .../decline → 刷新并提示；
 * - ACCEPTED → 展示「已接受 Offer，入职结案」；DECLINED / EXPIRED 只读；
 * - 错误（40048 过期、40047 状态）toast ApiError.message 并刷新。
 */
const OFFER_NOT_FOUND_CODE = 40045;

const route = useRoute();
const router = useRouter();

const offerId = computed(() => String(route.params.id ?? ''));

const loading = ref(true);
const errorMessage = ref('');
const notFound = ref(false);
const offer = ref<OfferDetail | null>(null);
const acting = ref<'' | 'accept' | 'decline'>('');

/** 生效状态：SENT 但已超过 validUntil（本地时间兜底）按已过期展示 */
const effectiveStatus = computed(() => {
  const current = offer.value;
  if (!current) {
    return '';
  }
  if (current.status === 'SENT' && current.validUntil) {
    const deadline = new Date(current.validUntil).getTime();
    if (!Number.isNaN(deadline) && deadline <= Date.now()) {
      return 'EXPIRED';
    }
  }
  return current.status;
});

const isSent = computed(() => effectiveStatus.value === 'SENT');

const infoRows = computed<{ label: string; value: string }[]>(() => {
  const current = offer.value;
  if (!current) {
    return [];
  }
  return [
    { label: '入职岗位', value: toText(current.position) },
    { label: '薪资说明', value: toText(current.salaryDetail) },
    { label: '入职日期', value: current.onboardDate ? formatDate(current.onboardDate) : '' },
    { label: '工作地点', value: toText(current.workLocation) },
    {
      label: '有效期至',
      value: current.validUntil ? formatDateTime(current.validUntil) : '',
    },
    { label: '发放时间', value: current.sentAt ? formatDateTime(current.sentAt) : '' },
    { label: '回应时间', value: current.respondedAt ? formatDateTime(current.respondedAt) : '' },
    { label: '备注', value: toText(current.remark) },
  ].filter((row) => row.value.length > 0);
});

async function loadDetail(): Promise<void> {
  if (!offerId.value) {
    loading.value = false;
    notFound.value = true;
    return;
  }
  loading.value = true;
  errorMessage.value = '';
  notFound.value = false;
  try {
    offer.value = await getOfferDetail(offerId.value);
  } catch (err) {
    offer.value = null;
    if (err instanceof ApiError && err.code === OFFER_NOT_FOUND_CODE) {
      notFound.value = true;
    } else {
      errorMessage.value = getErrorMessage(err, 'Offer 加载失败，请稍后重试');
      showToast(errorMessage.value);
    }
  } finally {
    loading.value = false;
  }
}

/** 静默刷新详情（操作失败 / 成功后同步最新状态） */
async function refreshDetail(): Promise<void> {
  try {
    offer.value = await getOfferDetail(offerId.value);
    notFound.value = false;
  } catch (err) {
    if (err instanceof ApiError && err.code === OFFER_NOT_FOUND_CODE) {
      notFound.value = true;
    }
    // 其它错误：保留当前已展示的数据
  }
}

function applyUpdatedOffer(updated: OfferDetail | null | undefined): void {
  const current = offer.value;
  if (!current || !updated || typeof updated !== 'object') {
    return;
  }
  offer.value = { ...current, ...updated };
}

async function onAccept(): Promise<void> {
  const current = offer.value;
  if (!current || acting.value !== '') {
    return;
  }
  try {
    await showConfirmDialog({
      title: '接受 Offer',
      message: '确认接受该 Offer 吗？接受后将入职结案，流程不可撤销。',
      confirmButtonText: '确认接受',
      cancelButtonText: '再想想',
    });
  } catch {
    return;
  }
  acting.value = 'accept';
  try {
    const updated = await acceptOffer(current.id);
    applyUpdatedOffer(updated);
    showToast('已接受 Offer，入职结案');
    await refreshDetail();
  } catch (err) {
    showToast(getErrorMessage(err, '接受 Offer 失败，请稍后重试'));
    await refreshDetail();
  } finally {
    acting.value = '';
  }
}

async function onDecline(): Promise<void> {
  const current = offer.value;
  if (!current || acting.value !== '') {
    return;
  }
  try {
    await showConfirmDialog({
      title: '拒绝 Offer',
      message: '确定拒绝该 Offer 吗？拒绝后不可恢复。',
      confirmButtonText: '确定拒绝',
      cancelButtonText: '再想想',
    });
  } catch {
    return;
  }
  acting.value = 'decline';
  try {
    const updated = await declineOffer(current.id);
    applyUpdatedOffer(updated);
    showToast('已拒绝 Offer');
    await refreshDetail();
  } catch (err) {
    showToast(getErrorMessage(err, '拒绝 Offer 失败，请稍后重试'));
    await refreshDetail();
  } finally {
    acting.value = '';
  }
}

function goBack(): void {
  goBackOr(router, '/h5/messages');
}

function backToMessages(): void {
  void router.replace('/h5/messages');
}

onMounted(() => {
  void loadDetail();
});
</script>

<template>
  <div class="page-shell offer-page" :class="{ 'has-action-bar': Boolean(offer) && isSent && !loading && !errorMessage && !notFound }">
    <van-nav-bar title="Offer 详情" left-arrow safe-area-inset-top @click-left="goBack" />

    <div v-if="loading" class="state-block">
      <van-loading size="24px" vertical>加载中…</van-loading>
    </div>

    <ZpyEmpty
      v-else-if="notFound"
      description="Offer 不存在"
      tip="返回消息中心查看其他消息"
      action-text="返回消息中心"
      @action="backToMessages"
    />

    <div v-else-if="errorMessage" class="state-block">
      <p class="error-text">{{ errorMessage }}</p>
      <van-button class="quiet-btn" size="small" plain type="primary" @click="loadDetail">
        重试
      </van-button>
    </div>

    <template v-else-if="offer">
      <section class="card header-card">
        <div class="header-top">
          <h1 class="offer-job">{{ toText(offer.jobTitle) || '录用职位' }}</h1>
          <span class="soft-tag" :class="softTagTone(offerStatusTagType(effectiveStatus))">
            {{ offerStatusLabel(effectiveStatus) }}
          </span>
        </div>
        <p class="offer-company">{{ toText(offer.companyName) || '企业名称待完善' }}</p>
      </section>

      <section v-if="effectiveStatus === 'ACCEPTED'" class="card accepted-card">
        <div class="accepted-text">
          <h2 class="accepted-title">已接受 Offer，入职结案</h2>
          <p class="accepted-tip">请按 Offer 约定的入职日期与地点办理入职，祝一切顺利。</p>
        </div>
      </section>

      <section v-else-if="effectiveStatus === 'DECLINED'" class="card status-card">
        <p class="status-text">您已拒绝该 Offer，本次招聘流程已结束。</p>
      </section>

      <section v-else-if="effectiveStatus === 'EXPIRED'" class="card status-card">
        <p class="status-text">该 Offer 已超过有效期，无法再回应。</p>
      </section>

      <section class="card info-card">
        <h2 class="section-title">Offer 信息</h2>
        <dl v-if="infoRows.length > 0" class="info-list">
          <div v-for="row in infoRows" :key="row.label" class="info-row">
            <dt class="info-label">{{ row.label }}</dt>
            <dd class="info-value">{{ row.value }}</dd>
          </div>
        </dl>
        <p v-else class="muted-text">暂无 Offer 详细信息</p>
      </section>
    </template>

    <div
      v-if="offer && !loading && !errorMessage && !notFound && isSent"
      class="action-bar offer-action-bar"
    >
      <van-button
        class="offer-action-decline"
        plain
        type="danger"
        :loading="acting === 'decline'"
        :disabled="acting === 'accept'"
        @click="onDecline"
      >
        拒绝
      </van-button>
      <van-button
        class="offer-action-accept"
        type="primary"
        :loading="acting === 'accept'"
        :disabled="acting === 'decline'"
        @click="onAccept"
      >
        接受 Offer
      </van-button>
    </div>
  </div>
</template>

<style scoped>
.header-top {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.offer-job {
  flex: 1;
  min-width: 0;
  margin: 0;
  font-size: 18px;
  font-weight: 600;
  line-height: 1.4;
  color: var(--zpy-ink);
  word-break: break-word;
}

.offer-company {
  margin: 8px 0 0;
  font-size: 13px;
  color: var(--zpy-ink-2);
}

.accepted-card {
  background-color: var(--zpy-success-soft);
  border-color: transparent;
}

.accepted-text {
  flex: 1;
  min-width: 0;
}

.accepted-title {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
  line-height: 1.4;
  color: var(--zpy-success);
}

.accepted-tip {
  margin: 6px 0 0;
  font-size: 13px;
  line-height: 1.6;
  color: var(--zpy-ink-2);
}

.status-card {
  padding: 16px 20px;
}

.status-text {
  margin: 0;
  font-size: 13px;
  line-height: 1.6;
  color: var(--zpy-ink-2);
}

.info-list {
  margin: 0;
}

.info-row {
  display: flex;
  align-items: flex-start;
  gap: 16px;
  padding: 10px 0;
}

.info-row + .info-row {
  border-top: 1px solid var(--zpy-line);
}

.info-label {
  flex: 0 0 72px;
  font-size: 13px;
  line-height: 1.7;
  color: var(--zpy-ink-3);
}

.info-value {
  flex: 1;
  min-width: 0;
  margin: 0;
  font-size: 14px;
  line-height: 1.7;
  color: var(--zpy-ink);
  white-space: pre-wrap;
  word-break: break-word;
}

.offer-action-bar {
  gap: 12px;
}

.offer-action-decline.van-button,
.offer-action-accept.van-button {
  height: 44px;
  margin: 0;
  font-size: 14px;
  border-radius: var(--van-radius-md);
}

.offer-action-decline.van-button {
  flex: 1;
  color: var(--zpy-danger);
  background-color: var(--zpy-surface);
  border-color: var(--zpy-line-strong);
}

.offer-action-decline.van-button:active {
  background-color: var(--zpy-danger-soft);
}

.offer-action-accept.van-button {
  flex: 2;
  font-size: 15px;
}
</style>
