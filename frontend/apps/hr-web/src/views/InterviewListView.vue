<script setup lang="ts">
import { onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import { fetchInterviewInvites } from '../api';
import type { InterviewInviteListItem, InviteStatus } from '../api';
import ZpyEmpty from '../components/ZpyEmpty.vue';
import {
  INVITE_STATUS_FILTER_OPTIONS,
  inviteStatusLabel,
  inviteStatusTag,
} from '../constants/labels';
import { formatDateTime, getErrorMessage } from '../utils/format';

/**
 * 面试管理列表（HR-INT-01 / HR-INT-02 / HR-INT-04 / HR-INT-05）：
 * - GET /api/application/interview-invites?status=&page=&pageSize=10（HR 本企业，后端先做懒过期）；
 * - 状态筛选：全部 / PENDING / CONFIRMED / COMPLETED / DECLINED / EXPIRED；
 * - 表格列：候选人 seekerName、职位 jobTitle、状态标签、确认截止、作答截止、
 *   进度/报告（题目准备中/已就绪；报告生成中/已生成）、发起时间；
 * - 操作：reportReady → 「查看报告」→ /interviews/:id/report；未就绪展示「题目准备中 / 评估中」。
 */
const PAGE_SIZE = 10;

const router = useRouter();

const statusFilter = ref<InviteStatus | ''>('');
const page = ref(1);
const total = ref(0);
const items = ref<InterviewInviteListItem[]>([]);
const loading = ref(false);

async function loadInvites(): Promise<void> {
  loading.value = true;
  try {
    const res = await fetchInterviewInvites({
      status: (statusFilter.value || undefined) as InviteStatus | undefined,
      page: page.value,
      pageSize: PAGE_SIZE,
    });
    items.value = res.items ?? [];
    total.value = res.total ?? 0;
  } catch (err) {
    items.value = [];
    total.value = 0;
    ElMessage.error(getErrorMessage(err));
  } finally {
    loading.value = false;
  }
}

function onStatusChange(value: string | number | boolean | undefined): void {
  statusFilter.value = typeof value === 'string' ? (value as InviteStatus | '') : '';
  page.value = 1;
  void loadInvites();
}

function onPageChange(nextPage: number): void {
  page.value = nextPage;
  void loadInvites();
}

function goReport(row: InterviewInviteListItem): void {
  void router.push(`/interviews/${row.id}/report`);
}

/** 未生成报告时的进度提示：已完成待评估 / 题目准备中 / 其他 */
function pendingHint(row: InterviewInviteListItem): string {
  if (row.status === 'COMPLETED') {
    return '评估中';
  }
  if (!row.questionsReady) {
    return '题目准备中';
  }
  return '-';
}

onMounted(() => {
  void loadInvites();
});
</script>

<template>
  <div class="interview-list-page">
    <div class="page-head">
      <div class="page-head-main">
        <h2 class="page-head-title zpy-display">面试管理</h2>
        <p class="page-head-desc">查看面试邀约状态、作答进度与评估报告</p>
      </div>
      <div class="page-head-actions">
        <el-button :loading="loading" @click="loadInvites">刷新</el-button>
      </div>
    </div>

    <div class="zpy-card table-card">
      <div class="toolbar">
        <div class="toolbar-left">
          <el-radio-group :model-value="statusFilter" @change="onStatusChange">
            <el-radio-button
              v-for="opt in INVITE_STATUS_FILTER_OPTIONS"
              :key="opt.value || 'ALL'"
              :value="opt.value"
            >
              {{ opt.label }}
            </el-radio-button>
          </el-radio-group>
        </div>
        <span class="toolbar-meta">共 {{ total }} 条邀约</span>
      </div>

      <el-table v-loading="loading" :data="items" row-key="id" class="invite-table">
        <template #empty>
          <ZpyEmpty compact description="暂无面试邀约" :size="40" />
        </template>

        <el-table-column label="候选人" min-width="120">
          <template #default="{ row }">
            <span class="seeker-name">{{ row.seekerName || '未命名候选人' }}</span>
          </template>
        </el-table-column>

        <el-table-column prop="jobTitle" label="职位" min-width="180" show-overflow-tooltip />

        <el-table-column label="状态" width="130">
          <template #default="{ row }">
            <el-tag :type="inviteStatusTag(row.status)" effect="light">
              {{ inviteStatusLabel(row.status) }}
            </el-tag>
          </template>
        </el-table-column>

        <el-table-column label="确认截止" width="160">
          <template #default="{ row }">
            <span class="time-num zpy-num">{{ formatDateTime(row.confirmDeadline) }}</span>
          </template>
        </el-table-column>

        <el-table-column label="作答截止" width="160">
          <template #default="{ row }">
            <span class="time-num zpy-num">{{ formatDateTime(row.answerDeadline) }}</span>
          </template>
        </el-table-column>

        <el-table-column label="进度 / 报告" width="190">
          <template #default="{ row }">
            <div class="progress-tags">
              <el-tag
                :type="row.questionsReady ? 'success' : 'info'"
                effect="plain"
                size="small"
              >
                {{ row.questionsReady ? '题目已就绪' : '题目准备中' }}
              </el-tag>
              <el-tag :type="row.reportReady ? 'success' : 'info'" effect="plain" size="small">
                {{ row.reportReady ? '报告已生成' : '报告生成中' }}
              </el-tag>
            </div>
          </template>
        </el-table-column>

        <el-table-column label="发起时间" width="160">
          <template #default="{ row }">
            <span class="time-num zpy-num">{{ formatDateTime(row.createdAt) }}</span>
          </template>
        </el-table-column>

        <el-table-column label="操作" width="130" fixed="right">
          <template #default="{ row }">
            <el-button v-if="row.reportReady" link type="primary" @click="goReport(row)">
              查看报告
            </el-button>
            <span v-else class="pending-hint">{{ pendingHint(row) }}</span>
          </template>
        </el-table-column>
      </el-table>

      <div class="pagination-bar">
        <el-pagination
          background
          layout="total, prev, pager, next, jumper"
          :total="total"
          :current-page="page"
          :page-size="PAGE_SIZE"
          @current-change="onPageChange"
        />
      </div>
    </div>
  </div>
</template>

<style scoped>
.table-card {
  padding: 20px 24px;
}

.seeker-name {
  font-weight: 500;
  color: var(--zpy-ink);
}

.time-num {
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.progress-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}

.pending-hint {
  font-size: 12px;
  color: var(--zpy-ink-3);
}
</style>
