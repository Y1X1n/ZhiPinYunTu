<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { showToast } from 'vant';
import { ApiError } from '@zpy/shared';
import { getApplicationDetail } from '../api';
import type { ApplicationDetail, ApplicationTimelineNode } from '../api';
import ZpyEmpty from '../components/ZpyEmpty.vue';
import {
  applicationStatusLabel,
  applicationStatusTagType,
  softTagTone,
} from '../utils/constants';
import { formatDateTime, getErrorMessage, toText } from '../utils/format';
import { goBackOr } from '../utils/navigation';

/**
 * 投递详情（`/h5/applications/:id`）：
 * - GET /api/application/applications/{id}（候选人视角，不展示匹配评分）；
 * - 顶部展示职位 / 公司 / 当前状态；
 * - 时间线：按 createdAt 升序展示 toStatus 中文 + remark + 时间（后端可能倒序返回，前端统一排序）；
 * - M2：detail.conversationId 非空显示「联系 HR」→ `/h5/chat/{conversationId}`；为空显示「HR 发起沟通后可在此回复」。
 */
const NOT_FOUND_CODE = 40030;

const route = useRoute();
const router = useRouter();

const loading = ref(true);
const errorMessage = ref('');
const notFound = ref(false);
const detail = ref<ApplicationDetail | null>(null);

/** 沟通会话 id（HR 尚未发起沟通时为空） */
const conversationIdText = computed(() => {
  const id = detail.value?.conversationId;
  if (id === null || id === undefined) {
    return '';
  }
  return String(id).trim();
});

const timeline = computed<ApplicationTimelineNode[]>(() => {
  const list = Array.isArray(detail.value?.timeline) ? detail.value.timeline : [];
  return list
    .map((node, index) => ({ node, index }))
    .sort((a, b) => {
      const timeA = new Date(a.node.createdAt || '').getTime();
      const timeB = new Date(b.node.createdAt || '').getTime();
      const valueA = Number.isNaN(timeA) ? 0 : timeA;
      const valueB = Number.isNaN(timeB) ? 0 : timeB;
      if (valueA !== valueB) {
        return valueA - valueB;
      }
      return a.index - b.index;
    })
    .map((entry) => entry.node);
});

async function loadDetail(): Promise<void> {
  loading.value = true;
  errorMessage.value = '';
  notFound.value = false;
  try {
    detail.value = await getApplicationDetail(String(route.params.id ?? ''));
  } catch (err) {
    detail.value = null;
    if (err instanceof ApiError && err.code === NOT_FOUND_CODE) {
      notFound.value = true;
    } else {
      errorMessage.value = getErrorMessage(err, '投递详情加载失败，请稍后重试');
      showToast(errorMessage.value);
    }
  } finally {
    loading.value = false;
  }
}

function goJobDetail(): void {
  const jobId = detail.value?.jobId;
  if (jobId !== null && jobId !== undefined && String(jobId) !== '') {
    void router.push(`/h5/jobs/${jobId}`);
  }
}

function goApplications(): void {
  void router.replace('/h5/applications');
}

function goChat(): void {
  const id = conversationIdText.value;
  if (!id) {
    return;
  }
  const peer = toText(detail.value?.companyName);
  if (peer) {
    void router.push({ path: `/h5/chat/${id}`, query: { peer } });
  } else {
    void router.push(`/h5/chat/${id}`);
  }
}

function goBack(): void {
  goBackOr(router, '/h5/applications');
}

onMounted(() => {
  void loadDetail();
});
</script>

<template>
  <div class="page-shell application-detail-page">
    <van-nav-bar title="投递详情" left-arrow safe-area-inset-top @click-left="goBack" />

    <div v-if="loading" class="state-block">
      <van-loading size="24px" vertical>加载中…</van-loading>
    </div>

    <ZpyEmpty
      v-else-if="notFound"
      description="投递记录不存在"
      tip="返回投递记录查看其他投递"
      action-text="返回投递记录"
      @action="goApplications"
    />

    <div v-else-if="errorMessage" class="state-block">
      <p class="error-text">{{ errorMessage }}</p>
      <van-button class="quiet-btn" size="small" plain type="primary" @click="loadDetail">
        重试
      </van-button>
    </div>

    <template v-else-if="detail">
      <section class="card summary-card">
        <div class="summary-head">
          <h1 class="summary-title">{{ detail.jobTitle }}</h1>
          <span class="soft-tag" :class="softTagTone(applicationStatusTagType(detail.status))">
            {{ applicationStatusLabel(detail.status) }}
          </span>
        </div>
        <p class="summary-company">{{ toText(detail.companyName) || '企业名称待完善' }}</p>
        <div class="summary-meta">
          <span>投递时间：<span class="zpy-num">{{ formatDateTime(detail.createdAt) }}</span></span>
          <span v-if="detail.updatedAt">
            最近更新：<span class="zpy-num">{{ formatDateTime(detail.updatedAt) }}</span>
          </span>
        </div>
        <div class="summary-actions">
          <van-button
            v-if="detail.jobId !== null && detail.jobId !== undefined"
            class="quiet-btn"
            size="small"
            plain
            @click="goJobDetail"
          >
            查看职位详情
          </van-button>
          <van-button
            v-if="conversationIdText"
            class="chat-btn"
            size="small"
            type="primary"
            @click="goChat"
          >
            联系 HR
          </van-button>
        </div>
        <p v-if="!conversationIdText" class="summary-chat-hint">HR 发起沟通后可在此回复</p>
      </section>

      <section class="card timeline-card">
        <h2 class="section-title">进度时间线</h2>
        <ol v-if="timeline.length > 0" class="timeline">
          <li
            v-for="(node, index) in timeline"
            :key="`${node.toStatus}-${node.createdAt}-${index}`"
            class="timeline-item"
          >
            <div class="timeline-axis">
              <span class="timeline-dot" :class="{ current: index === timeline.length - 1 }" />
            </div>
            <div class="timeline-content">
              <div class="timeline-head">
                <span class="timeline-status">{{ applicationStatusLabel(node.toStatus) }}</span>
                <span class="timeline-time zpy-num">{{ formatDateTime(node.createdAt) }}</span>
              </div>
              <p v-if="toText(node.remark)" class="timeline-remark">{{ node.remark }}</p>
            </div>
          </li>
        </ol>
        <p v-else class="muted-text">暂无进度记录</p>
      </section>
    </template>
  </div>
</template>

<style scoped>
.summary-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.summary-title {
  flex: 1;
  min-width: 0;
  margin: 0;
  font-size: 18px;
  font-weight: 600;
  line-height: 1.4;
  color: var(--zpy-ink);
  word-break: break-word;
}

.summary-company {
  margin: 8px 0 0;
  font-size: 13px;
  color: var(--zpy-ink-2);
}

.summary-meta {
  display: flex;
  flex-direction: column;
  gap: 4px;
  margin-top: 12px;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.summary-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 16px;
}

.chat-btn.van-button {
  height: 32px;
  margin-left: 0;
  padding: 0 12px;
  font-size: 12px;
  border-radius: var(--van-radius-md);
}

.summary-chat-hint {
  margin: 12px 0 0;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

/* 时间线：点线样式（虚线轴 + 墨蓝当前节点） */
.timeline {
  margin: 0;
  padding: 0;
  list-style: none;
}

.timeline-item {
  display: flex;
  gap: 12px;
}

.timeline-axis {
  position: relative;
  display: flex;
  flex: 0 0 12px;
  justify-content: center;
}

.timeline-item:not(:last-child) .timeline-axis::after {
  position: absolute;
  top: 18px;
  bottom: -12px;
  left: 50%;
  content: '';
  border-left: 1px dashed var(--zpy-line-strong);
  transform: translateX(-50%);
}

.timeline-dot {
  position: relative;
  z-index: 1;
  width: 8px;
  height: 8px;
  margin-top: 5px;
  background-color: var(--zpy-surface-3);
  border: 1px solid var(--zpy-line-strong);
  border-radius: 50%;
}

.timeline-dot.current {
  background-color: var(--zpy-accent);
  border-color: var(--zpy-accent);
  outline: 3px solid var(--zpy-accent-soft);
}

.timeline-content {
  flex: 1;
  min-width: 0;
  padding-bottom: 20px;
}

.timeline-item:last-child .timeline-content {
  padding-bottom: 0;
}

.timeline-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
}

.timeline-status {
  font-size: 14px;
  font-weight: 600;
  line-height: 1.5;
  color: var(--zpy-ink);
}

.timeline-time {
  flex-shrink: 0;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.timeline-remark {
  margin: 4px 0 0;
  font-size: 13px;
  line-height: 1.6;
  color: var(--zpy-ink-2);
  white-space: pre-wrap;
  word-break: break-word;
}
</style>
