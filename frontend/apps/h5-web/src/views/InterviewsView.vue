<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { showConfirmDialog, showToast } from 'vant';
import { ApiError } from '@zpy/shared';
import { confirmInterviewInvite, declineInterviewInvite, getMyInterviewInvites } from '../api';
import type { InterviewInviteItem } from '../api';
import ZpyEmpty from '../components/ZpyEmpty.vue';
import { inviteStatusLabel, inviteStatusTagType, softTagTone } from '../utils/constants';
import { formatDateTime, getErrorMessage, toText } from '../utils/format';

/**
 * 面试邀约列表（`/h5/interviews`，M2_CONTRACTS §4.2）：
 * - GET /api/application/interview-invites/mine?page=&pageSize=10 分页 + 加载更多；
 * - PENDING：「确认参加」POST .../confirm（成功 toast + 刷新；questionsReady=false 提示题目准备中）、
 *   「拒绝」确认弹窗 → POST .../decline → 刷新；
 * - CONFIRMED：questionsReady=true → 「进入面试」→ `/h5/interviews/:id/session`；否则「题目准备中」+「刷新」；
 * - COMPLETED / EXPIRED / DECLINED / WITHDRAWN 只读展示；空态、错误重试。
 */
const PAGE_SIZE = 10;
/** 40041 邀约状态不可操作 / 40042 邀约已过期 / 40040 邀约不存在：刷新列表同步最新状态 */
const REFRESH_ON_CODES = [40040, 40041, 40042];

const router = useRouter();

const items = ref<InterviewInviteItem[]>([]);
const total = ref(0);
const page = ref(1);
const loading = ref(true);
const loadingMore = ref(false);
const refreshing = ref(false);
const errorMessage = ref('');
/** 正在提交确认 / 拒绝的邀约 id（字符串化，避免数字/字符串 id 比较问题） */
const confirmingId = ref<string | null>(null);
const decliningId = ref<string | null>(null);

const hasMore = computed(() => items.value.length < total.value);

function applyPage(result: {
  items?: InterviewInviteItem[];
  total?: number;
  page?: number;
}): void {
  const list = Array.isArray(result.items) ? result.items : [];
  items.value = list;
  total.value = typeof result.total === 'number' ? result.total : list.length;
  page.value = typeof result.page === 'number' && result.page > 0 ? result.page : 1;
}

async function loadFirstPage(): Promise<void> {
  loading.value = true;
  errorMessage.value = '';
  try {
    applyPage(await getMyInterviewInvites({ page: 1, pageSize: PAGE_SIZE }));
  } catch (err) {
    items.value = [];
    total.value = 0;
    errorMessage.value = getErrorMessage(err, '面试邀约加载失败，请稍后重试');
    showToast(errorMessage.value);
  } finally {
    loading.value = false;
  }
}

/** 静默刷新第一页（确认 / 拒绝 / 手动刷新后保持当前列表不闪屏） */
async function refreshList(): Promise<void> {
  if (refreshing.value) {
    return;
  }
  refreshing.value = true;
  try {
    applyPage(await getMyInterviewInvites({ page: 1, pageSize: PAGE_SIZE }));
    errorMessage.value = '';
  } catch (err) {
    showToast(getErrorMessage(err, '刷新失败，请稍后重试'));
  } finally {
    refreshing.value = false;
  }
}

async function loadMore(): Promise<void> {
  if (loading.value || loadingMore.value || !hasMore.value) {
    return;
  }
  loadingMore.value = true;
  const nextPage = page.value + 1;
  try {
    const result = await getMyInterviewInvites({ page: nextPage, pageSize: PAGE_SIZE });
    const list = Array.isArray(result.items) ? result.items : [];
    items.value = [...items.value, ...list];
    total.value = typeof result.total === 'number' ? result.total : items.value.length;
    page.value = typeof result.page === 'number' && result.page > 0 ? result.page : nextPage;
  } catch (err) {
    showToast(getErrorMessage(err, '加载更多失败，请稍后重试'));
  } finally {
    loadingMore.value = false;
  }
}

function shouldRefreshAfterError(err: unknown): boolean {
  return err instanceof ApiError && REFRESH_ON_CODES.includes(err.code);
}

async function onConfirm(item: InterviewInviteItem): Promise<void> {
  const key = String(item.id);
  if (confirmingId.value !== null || decliningId.value !== null) {
    return;
  }
  confirmingId.value = key;
  try {
    const updated = await confirmInterviewInvite(item.id);
    // 题目尚未就绪（异步生成中）：提示稍后进入
    showToast(
      updated && updated.questionsReady === false
        ? '已确认，题目准备中，请稍后进入'
        : '已确认',
    );
    await refreshList();
  } catch (err) {
    showToast(getErrorMessage(err, '确认失败，请稍后重试'));
    if (shouldRefreshAfterError(err)) {
      await refreshList();
    }
  } finally {
    confirmingId.value = null;
  }
}

async function onDecline(item: InterviewInviteItem): Promise<void> {
  const key = String(item.id);
  if (confirmingId.value !== null || decliningId.value !== null) {
    return;
  }
  try {
    await showConfirmDialog({
      title: '拒绝面试邀约',
      message: `确定拒绝「${toText(item.jobTitle) || '该职位'}」的面试邀约吗？拒绝后不可恢复。`,
      confirmButtonText: '确定拒绝',
      cancelButtonText: '再想想',
    });
  } catch {
    // 用户取消
    return;
  }
  decliningId.value = key;
  try {
    await declineInterviewInvite(item.id);
    showToast('已拒绝');
    await refreshList();
  } catch (err) {
    showToast(getErrorMessage(err, '操作失败，请稍后重试'));
    if (shouldRefreshAfterError(err)) {
      await refreshList();
    }
  } finally {
    decliningId.value = null;
  }
}

function enterSession(item: InterviewInviteItem): void {
  void router.push(`/h5/interviews/${item.id}/session`);
}

onMounted(() => {
  void loadFirstPage();
});
</script>

<template>
  <div class="page-shell interviews-page">
    <header class="page-header">
      <div class="page-header-row">
        <h1 class="page-title zpy-display">面试邀约</h1>
        <van-button
          class="quiet-btn"
          size="small"
          plain
          :loading="refreshing"
          :disabled="loading"
          @click="refreshList"
        >
          刷新
        </van-button>
      </div>
    </header>

    <div v-if="loading" class="state-block">
      <van-loading size="24px" vertical>加载中…</van-loading>
    </div>

    <div v-else-if="errorMessage" class="state-block">
      <p class="error-text">{{ errorMessage }}</p>
      <van-button class="quiet-btn" size="small" plain type="primary" @click="loadFirstPage">
        重试
      </van-button>
    </div>

    <ZpyEmpty
      v-else-if="items.length === 0"
      description="暂无面试邀约"
      tip="企业发起面试邀约后会显示在这里"
    />

    <div v-else class="invite-list">
      <article v-for="item in items" :key="item.id" class="invite-card">
        <div class="invite-head">
          <h2 class="invite-job">{{ item.jobTitle }}</h2>
          <span class="soft-tag" :class="softTagTone(inviteStatusTagType(item.status))">
            {{ inviteStatusLabel(item.status) }}
          </span>
        </div>
        <p class="invite-company">{{ toText(item.companyName) || '企业名称待完善' }}</p>

        <div v-if="toText(item.note) || toText(item.focus)" class="invite-extra">
          <p v-if="toText(item.note)" class="invite-line">
            <span class="invite-label">邀约留言：</span>{{ item.note }}
          </p>
          <p v-if="toText(item.focus)" class="invite-line">
            <span class="invite-label">考察重点：</span>{{ item.focus }}
          </p>
        </div>

        <dl class="invite-deadlines">
          <div class="deadline-row">
            <dt>确认截止</dt>
            <dd class="zpy-num">{{ formatDateTime(item.confirmDeadline) }}</dd>
          </div>
          <div class="deadline-row">
            <dt>作答截止</dt>
            <dd class="zpy-num">{{ formatDateTime(item.answerDeadline) }}</dd>
          </div>
        </dl>

        <div class="invite-actions">
          <template v-if="item.status === 'PENDING'">
            <van-button
              class="invite-btn"
              size="small"
              type="primary"
              :loading="confirmingId === String(item.id)"
              :disabled="decliningId !== null"
              @click="onConfirm(item)"
            >
              确认参加
            </van-button>
            <van-button
              class="invite-btn invite-decline-btn"
              size="small"
              plain
              type="danger"
              :loading="decliningId === String(item.id)"
              :disabled="confirmingId !== null"
              @click="onDecline(item)"
            >
              拒绝
            </van-button>
          </template>

          <template v-else-if="item.status === 'CONFIRMED'">
            <van-button
              v-if="item.questionsReady === true"
              class="invite-btn"
              size="small"
              type="primary"
              @click="enterSession(item)"
            >
              进入面试
            </van-button>
            <template v-else>
              <span class="invite-hint">题目准备中</span>
              <van-button
                class="invite-btn quiet-btn"
                size="small"
                plain
                :loading="refreshing"
                @click="refreshList"
              >
                刷新
              </van-button>
            </template>
          </template>

          <template v-else-if="item.status === 'COMPLETED'">
            <span class="invite-hint done">面试已完成，等待企业评估</span>
          </template>

          <template v-else-if="item.status === 'EXPIRED'">
            <span class="invite-hint">邀约已过期</span>
          </template>

          <template v-else-if="item.status === 'DECLINED'">
            <span class="invite-hint">已拒绝该邀约</span>
          </template>

          <template v-else-if="item.status === 'WITHDRAWN'">
            <span class="invite-hint">邀约已撤回</span>
          </template>
        </div>
      </article>

      <div class="list-more">
        <van-button
          v-if="hasMore"
          class="quiet-btn"
          size="small"
          plain
          :loading="loadingMore"
          loading-text="加载中..."
          @click="loadMore"
        >
          加载更多
        </van-button>
        <span v-else class="list-more-end">没有更多了</span>
      </div>
    </div>
  </div>
</template>

<style scoped>
.page-header {
  padding: 20px 20px 4px;
}

.page-header-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.invite-list {
  padding: 16px 16px 4px;
}

.invite-card {
  margin-bottom: 12px;
  padding: 20px;
  background-color: var(--zpy-surface);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius-lg);
}

.invite-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.invite-job {
  flex: 1;
  min-width: 0;
  margin: 0;
  font-size: 16px;
  font-weight: 600;
  line-height: 1.4;
  color: var(--zpy-ink);
  word-break: break-word;
}

.invite-company {
  margin: 6px 0 0;
  font-size: 13px;
  color: var(--zpy-ink-2);
}

.invite-extra {
  margin-top: 12px;
  padding: 10px 12px;
  background-color: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--van-radius-md);
}

.invite-line {
  margin: 0;
  font-size: 13px;
  line-height: 1.6;
  color: var(--zpy-ink-2);
  white-space: pre-wrap;
  word-break: break-word;
}

.invite-line + .invite-line {
  margin-top: 4px;
}

.invite-label {
  color: var(--zpy-ink-3);
}

.invite-deadlines {
  margin: 12px 0 0;
}

.deadline-row {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
  font-size: 12px;
  line-height: 1.8;
}

.deadline-row dt {
  flex-shrink: 0;
  color: var(--zpy-ink-3);
}

.deadline-row dd {
  margin: 0;
  color: var(--zpy-ink-2);
  text-align: right;
}

.invite-actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 12px;
  padding-top: 12px;
  border-top: 1px solid var(--zpy-line);
}

.invite-btn.van-button {
  height: 32px;
  margin-left: 0;
  padding: 0 12px;
  font-size: 12px;
  border-radius: var(--van-radius-md);
}

.invite-decline-btn.van-button {
  color: var(--zpy-danger);
  background-color: var(--zpy-surface);
  border-color: var(--zpy-line-strong);
}

.invite-decline-btn.van-button:active {
  background-color: var(--zpy-danger-soft);
}

.invite-hint {
  flex: 1;
  min-width: 0;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.invite-hint.done {
  color: var(--zpy-success);
}
</style>
