<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { ElMessage } from 'element-plus';
import { ApiError, fetchAdminReports, handleAdminReport } from '../api';
import type { JobReportItem, ReportHandlePayload, ReportStatus } from '../api';
import { reportStatusMeta } from '../utils/dict';
import { displayText, formatDateTime } from '../utils/format';

/**
 * 举报处理（PRD 8.3 / ADM-CRC-03，M3_CONTRACTS §3、§6.3）：
 * - Tab：待处理 PENDING（默认）/ 已处理 RESOLVED / 已忽略 DISMISSED；
 * - GET /api/job/admin/reports?status=&page=&pageSize=10；
 * - 表格：职位标题（jobTitle + jobId）、举报原因、补充说明、举报时间、状态、处理备注/时间；
 * - 仅 PENDING 行可「处置」：弹窗单选（下架该职位并标记已处理 / 仅标记已处理 / 忽略举报）+ 备注
 *   → POST /api/job/admin/reports/{id}/handle（offline/resolve → action=RESOLVE，offline 时 offlineJob=true；
 *   dismiss → action=DISMISS）→ 刷新 + 提示。
 */

const PAGE_SIZE = 10;

const TABS: Array<{ value: ReportStatus; label: string }> = [
  { value: 'PENDING', label: '待处理' },
  { value: 'RESOLVED', label: '已处理' },
  { value: 'DISMISSED', label: '已忽略' },
];

const HANDLE_STATE_CODES = [40060, 40061];

function errorMessage(err: unknown, fallback: string): string {
  return err instanceof ApiError ? err.message : fallback;
}

function isStateError(err: unknown): boolean {
  return err instanceof ApiError && HANDLE_STATE_CODES.includes(err.code);
}

const activeStatus = ref<ReportStatus>('PENDING');
const page = ref(1);
const total = ref(0);
const loading = ref(false);
const items = ref<JobReportItem[]>([]);
let requestSeq = 0;

const emptyText = computed(() => {
  if (loading.value) {
    return '加载中…';
  }
  switch (activeStatus.value) {
    case 'PENDING':
      return '暂无待处理举报';
    case 'RESOLVED':
      return '暂无已处理举报';
    case 'DISMISSED':
      return '暂无已忽略举报';
    default:
      return '暂无举报数据';
  }
});

async function loadList(): Promise<void> {
  const seq = ++requestSeq;
  loading.value = true;
  try {
    const result = await fetchAdminReports({
      status: activeStatus.value,
      page: page.value,
      pageSize: PAGE_SIZE,
    });
    if (seq !== requestSeq) {
      return;
    }
    items.value = result && Array.isArray(result.items) ? result.items : [];
    total.value = result && typeof result.total === 'number' ? result.total : 0;
    // 当前页已无数据但总数非 0（如刚处置完本页最后一条）：回退到最后一个有效页
    if (items.value.length === 0 && total.value > 0 && page.value > 1) {
      const lastPage = Math.max(1, Math.ceil(total.value / PAGE_SIZE));
      if (lastPage < page.value) {
        page.value = lastPage;
        void loadList();
        return;
      }
    }
  } catch (err) {
    if (seq !== requestSeq) {
      return;
    }
    items.value = [];
    total.value = 0;
    ElMessage.error(errorMessage(err, '加载举报列表失败，请稍后重试'));
  } finally {
    if (seq === requestSeq) {
      loading.value = false;
    }
  }
}

function onTabChange(): void {
  page.value = 1;
  void loadList();
}

function onRefresh(): void {
  void loadList();
}

function onPageChange(): void {
  void loadList();
}

/* ------------------------------ 处置弹窗 ------------------------------ */

type HandleMode = 'offline' | 'resolve' | 'dismiss';

const handleDialogVisible = ref(false);
const handleTarget = ref<JobReportItem | null>(null);
const handleMode = ref<HandleMode>('offline');
const handleNote = ref('');
const handling = ref(false);

function openHandleDialog(item: JobReportItem): void {
  if (handling.value) {
    return;
  }
  handleTarget.value = item;
  handleMode.value = 'offline';
  handleNote.value = '';
  handleDialogVisible.value = true;
}

function buildHandlePayload(): ReportHandlePayload {
  const payload: ReportHandlePayload =
    handleMode.value === 'dismiss'
      ? { action: 'DISMISS' }
      : handleMode.value === 'offline'
        ? { action: 'RESOLVE', offlineJob: true }
        : { action: 'RESOLVE' };
  const note = handleNote.value.trim();
  if (note) {
    payload.note = note;
  }
  return payload;
}

async function submitHandle(): Promise<void> {
  if (handling.value) {
    return;
  }
  const target = handleTarget.value;
  if (!target) {
    return;
  }
  handling.value = true;
  try {
    await handleAdminReport(target.id, buildHandlePayload());
    handleDialogVisible.value = false;
    ElMessage.success(handleMode.value === 'dismiss' ? '已忽略该举报' : '举报已处理');
    void loadList();
  } catch (err) {
    ElMessage.error(errorMessage(err, '操作失败，请稍后重试'));
    if (isStateError(err)) {
      // 举报已被其他管理员处理或已不存在：刷新列表展示最新状态
      handleDialogVisible.value = false;
      void loadList();
    }
  } finally {
    handling.value = false;
  }
}

onMounted(() => {
  void loadList();
});
</script>

<template>
  <div class="reports-page">
    <el-card shadow="never" class="main-card">
      <el-tabs v-model="activeStatus" class="status-tabs" @tab-change="onTabChange">
        <el-tab-pane v-for="tab in TABS" :key="tab.value" :label="tab.label" :name="tab.value" />
      </el-tabs>

      <div class="toolbar">
        <div class="toolbar-spacer" />
        <el-button :loading="loading" @click="onRefresh">刷新</el-button>
      </div>

      <el-table
        v-loading="loading"
        :data="items"
        row-key="id"
        border
        stripe
        class="data-table"
      >
        <el-table-column label="职位" min-width="200">
          <template #default="{ row }">
            <div class="job-title">{{ displayText(row.jobTitle) }}</div>
            <div class="muted-text">职位 ID：{{ displayText(row.jobId) }}</div>
          </template>
        </el-table-column>
        <el-table-column prop="reason" label="举报原因" min-width="130" show-overflow-tooltip>
          <template #default="{ row }">
            {{ displayText(row.reason) }}
          </template>
        </el-table-column>
        <el-table-column prop="detail" label="补充说明" min-width="220" show-overflow-tooltip>
          <template #default="{ row }">
            {{ displayText(row.detail) }}
          </template>
        </el-table-column>
        <el-table-column prop="createdAt" label="举报时间" min-width="150">
          <template #default="{ row }">
            {{ formatDateTime(row.createdAt) }}
          </template>
        </el-table-column>
        <el-table-column label="状态" width="94" align="center">
          <template #default="{ row }">
            <el-tag :type="reportStatusMeta(row.status).type" effect="light">
              {{ reportStatusMeta(row.status).label }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="处理信息" min-width="190">
          <template #default="{ row }">
            <template v-if="row.status !== 'PENDING'">
              <div>{{ formatDateTime(row.handledAt) }}</div>
              <div
                v-if="row.handleNote"
                class="muted-text cell-ellipsis"
                :title="row.handleNote"
              >
                备注：{{ row.handleNote }}
              </div>
              <div v-else class="muted-text">无备注</div>
            </template>
            <span v-else class="muted-text">-</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="90" align="center" fixed="right">
          <template #default="{ row }">
            <el-button
              v-if="row.status === 'PENDING'"
              link
              type="primary"
              :disabled="handling"
              @click="openHandleDialog(row)"
            >
              处置
            </el-button>
            <span v-else class="muted-text">-</span>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty :description="emptyText" :image-size="72" />
        </template>
      </el-table>

      <div class="pagination-wrap">
        <el-pagination
          v-model:current-page="page"
          :page-size="PAGE_SIZE"
          :total="total"
          layout="total, prev, pager, next, jumper"
          background
          @current-change="onPageChange"
        />
      </div>
    </el-card>

    <!-- 处置举报弹窗 -->
    <el-dialog
      v-model="handleDialogVisible"
      title="处置举报"
      width="520px"
      append-to-body
      :close-on-click-modal="false"
      :close-on-press-escape="!handling"
      :show-close="!handling"
    >
      <div v-if="handleTarget" class="target-info">
        <div class="target-job">
          职位：{{ displayText(handleTarget.jobTitle) }}
          <span class="muted-text">（ID：{{ displayText(handleTarget.jobId) }}）</span>
        </div>
        <div class="target-row">举报原因：{{ displayText(handleTarget.reason) }}</div>
        <div v-if="handleTarget.detail" class="target-row">补充说明：{{ handleTarget.detail }}</div>
      </div>
      <el-form label-position="top" @submit.prevent>
        <el-form-item label="处置方式">
          <el-radio-group v-model="handleMode" class="handle-radios">
            <el-radio value="offline">下架该职位并标记已处理</el-radio>
            <el-radio value="resolve">仅标记已处理（不下架职位）</el-radio>
            <el-radio value="dismiss">忽略举报</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="处理备注（选填）">
          <el-input
            v-model="handleNote"
            type="textarea"
            :rows="3"
            maxlength="500"
            show-word-limit
            placeholder="选填，记录本次处置说明"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="handling" @click="handleDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="handling" @click="submitHandle">
          {{ handleMode === 'dismiss' ? '确认忽略' : '确认处置' }}
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.reports-page {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.main-card {
  border-radius: 6px;
}

.status-tabs {
  margin-bottom: 4px;
}

.toolbar {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 16px;
}

.toolbar-spacer {
  flex: 1;
}

.data-table {
  width: 100%;
}

.pagination-wrap {
  display: flex;
  justify-content: flex-end;
  margin-top: 16px;
}

.job-title {
  font-size: 14px;
  color: #303133;
  word-break: break-word;
}

.muted-text {
  font-size: 12px;
  color: #909399;
}

.cell-ellipsis {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.target-info {
  padding: 10px 12px;
  margin-bottom: 16px;
  font-size: 13px;
  line-height: 1.7;
  color: #606266;
  word-break: break-word;
  background-color: #f5f7fa;
  border: 1px solid #ebeef5;
  border-radius: 6px;
}

.target-job {
  color: #303133;
  font-weight: 600;
}

.target-row {
  margin-top: 4px;
}

.handle-radios {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 6px;
}
</style>
