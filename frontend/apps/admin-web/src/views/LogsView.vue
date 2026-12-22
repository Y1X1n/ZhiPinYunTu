<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { ElMessage } from 'element-plus';
import { ApiError, exportAdminAuditLogs, getAuditLogs, getHubTasks } from '../api';
import type { AuditLogItem, HubTaskItem } from '../api';
import ZpyEmpty from '../components/ZpyEmpty.vue';
import {
  LOG_TYPE,
  TASK_STATUS,
  TASK_TYPE,
  logTypeMeta,
  targetTypeLabel,
  taskStatusMeta,
  taskTypeMeta,
} from '../utils/dict';
import { displayText, formatDateTime } from '../utils/format';

/**
 * 操作日志 + 中枢任务观测
 * （PRD 8.3 / ADM-SYS-03 / HUB-05，M4_CONTRACTS §3.2、§3.3、§5.3；M8_CONTRACTS §4.1、§12.1）：
 * - Tab「操作日志」：类型筛选（全部 / 企业审核 / 职位审核 / 举报处置 / 用户管理 / 用户警告 / 管理操作 / 人才管理操作，
 *   选项与标签随 utils/dict 的 LOG_TYPE 自动更新）+ 刷新 + 导出明细；
 *   → GET /api/analytics/admin/audit-logs?type=&page=&pageSize=10；
 *   → GET /api/analytics/admin/export?type=audit-logs&logType=（带 token fetch blob → 下载 zpy-audit-logs-<时间>.csv）；
 *   表格：时间、类型标签、操作人（actorId）、对象（targetType 中文 + targetId，含 SYSTEM 系统配置与人才域业务对象类型）、摘要、详情；
 * - Tab「中枢任务」：状态 / 任务类型 / 业务 ID 关键词 + 查询 / 重置 / 刷新
 *   → GET /api/hub/admin/tasks?status=&taskType=&keyword=&page=&pageSize=10；
 *   表格：ID、类型标签、业务 ID、状态标签、重试次数、错误信息、traceId、创建时间、更新时间；
 * - 两 Tab 各自维护分页与加载态；中枢任务在首次切入该 Tab 时才请求，避免无谓调用。
 */

type LogTab = 'audit' | 'tasks';

const PAGE_SIZE = 10;

function errorMessage(err: unknown, fallback: string): string {
  return err instanceof ApiError ? err.message : fallback;
}

const activeTab = ref<LogTab>('audit');

const AUDIT_TYPE_OPTIONS: Array<{ value: string; label: string }> = [
  { value: '', label: '全部类型' },
  ...Object.entries(LOG_TYPE).map(([value, meta]) => ({ value, label: meta.label })),
];

const TASK_STATUS_OPTIONS: Array<{ value: string; label: string }> = [
  { value: '', label: '全部状态' },
  ...Object.entries(TASK_STATUS).map(([value, meta]) => ({ value, label: meta.label })),
];

const TASK_TYPE_OPTIONS: Array<{ value: string; label: string }> = [
  { value: '', label: '全部类型' },
  ...Object.entries(TASK_TYPE).map(([value, meta]) => ({ value, label: meta.label })),
];

/* ------------------------------ 操作日志 ------------------------------ */

const auditType = ref('');
const auditPage = ref(1);
const auditTotal = ref(0);
const auditLoading = ref(false);
const auditItems = ref<AuditLogItem[]>([]);
let auditSeq = 0;

const auditEmptyText = computed(() => (auditLoading.value ? '加载中…' : '暂无操作日志'));

async function loadAuditLogs(): Promise<void> {
  const seq = ++auditSeq;
  auditLoading.value = true;
  try {
    const result = await getAuditLogs({
      type: auditType.value,
      page: auditPage.value,
      pageSize: PAGE_SIZE,
    });
    if (seq !== auditSeq) {
      return;
    }
    auditItems.value = result && Array.isArray(result.items) ? result.items : [];
    auditTotal.value = result && typeof result.total === 'number' ? result.total : 0;
    // 当前页已无数据但总数非 0（如筛选后列表缩短）：回退到最后一个有效页
    if (auditItems.value.length === 0 && auditTotal.value > 0 && auditPage.value > 1) {
      const lastPage = Math.max(1, Math.ceil(auditTotal.value / PAGE_SIZE));
      if (lastPage < auditPage.value) {
        auditPage.value = lastPage;
        void loadAuditLogs();
        return;
      }
    }
  } catch (err) {
    if (seq !== auditSeq) {
      return;
    }
    auditItems.value = [];
    auditTotal.value = 0;
    ElMessage.error(errorMessage(err, '加载操作日志失败，请稍后重试'));
  } finally {
    if (seq === auditSeq) {
      auditLoading.value = false;
    }
  }
}

function onAuditTypeChange(): void {
  auditPage.value = 1;
  void loadAuditLogs();
}

function onAuditRefresh(): void {
  void loadAuditLogs();
}

function onAuditPageChange(): void {
  void loadAuditLogs();
}

/* ------------------------------ 导出明细（M8 §12.1） ------------------------------ */

const auditExporting = ref(false);

/** 按当前 logType 导出操作日志明细（CSV blob 下载；失败 toast 后端 message） */
async function onExportAuditLogs(): Promise<void> {
  if (auditExporting.value) {
    return;
  }
  auditExporting.value = true;
  try {
    await exportAdminAuditLogs(auditType.value);
    ElMessage.success('操作日志明细已开始下载');
  } catch (err) {
    ElMessage.error(errorMessage(err, '导出操作日志失败，请稍后重试'));
  } finally {
    auditExporting.value = false;
  }
}

/** 对象展示：`{targetType 中文} #{targetId}`；targetId 为空时仅展示中文类型 */
function targetObjectText(row: AuditLogItem): string {
  const label = targetTypeLabel(row.targetType);
  const idText =
    row.targetId === null || row.targetId === undefined ? '' : String(row.targetId).trim();
  return idText ? `${label} #${idText}` : label;
}

/* ------------------------------ 中枢任务 ------------------------------ */

const taskStatus = ref('');
const taskType = ref('');
const taskKeyword = ref('');
const taskPage = ref(1);
const taskTotal = ref(0);
const taskLoading = ref(false);
const taskItems = ref<HubTaskItem[]>([]);
const tasksLoaded = ref(false);
let taskSeq = 0;

const taskEmptyText = computed(() => (taskLoading.value ? '加载中…' : '暂无中枢任务'));

async function loadHubTasks(): Promise<void> {
  const seq = ++taskSeq;
  tasksLoaded.value = true;
  taskLoading.value = true;
  try {
    const result = await getHubTasks({
      status: taskStatus.value,
      taskType: taskType.value,
      keyword: taskKeyword.value,
      page: taskPage.value,
      pageSize: PAGE_SIZE,
    });
    if (seq !== taskSeq) {
      return;
    }
    taskItems.value = result && Array.isArray(result.items) ? result.items : [];
    taskTotal.value = result && typeof result.total === 'number' ? result.total : 0;
    // 当前页已无数据但总数非 0：回退到最后一个有效页
    if (taskItems.value.length === 0 && taskTotal.value > 0 && taskPage.value > 1) {
      const lastPage = Math.max(1, Math.ceil(taskTotal.value / PAGE_SIZE));
      if (lastPage < taskPage.value) {
        taskPage.value = lastPage;
        void loadHubTasks();
        return;
      }
    }
  } catch (err) {
    if (seq !== taskSeq) {
      return;
    }
    taskItems.value = [];
    taskTotal.value = 0;
    ElMessage.error(errorMessage(err, '加载中枢任务失败，请稍后重试'));
  } finally {
    if (seq === taskSeq) {
      taskLoading.value = false;
    }
  }
}

function onTaskSearch(): void {
  taskPage.value = 1;
  void loadHubTasks();
}

function onTaskReset(): void {
  taskStatus.value = '';
  taskType.value = '';
  taskKeyword.value = '';
  taskPage.value = 1;
  void loadHubTasks();
}

function onTaskRefresh(): void {
  void loadHubTasks();
}

function onTaskPageChange(): void {
  void loadHubTasks();
}

function onTabChange(name: string | number): void {
  if (name === 'tasks' && !tasksLoaded.value) {
    void loadHubTasks();
  }
}

/** 页面头刷新：刷新当前 Tab 的数据 */
function onRefreshActive(): void {
  if (activeTab.value === 'tasks') {
    onTaskRefresh();
  } else {
    onAuditRefresh();
  }
}

onMounted(() => {
  void loadAuditLogs();
});
</script>

<template>
  <div class="admin-page logs-page">
    <header class="page-head">
      <div class="page-head-main">
        <h1 class="page-head-title zpy-display">操作日志与中枢任务</h1>
        <p class="page-head-desc">查看管理操作留痕与 AI 中枢任务执行状态</p>
      </div>
      <div class="page-head-actions">
        <el-button
          :loading="activeTab === 'tasks' ? taskLoading : auditLoading"
          @click="onRefreshActive"
        >
          刷新
        </el-button>
      </div>
    </header>

    <section class="zpy-card admin-panel">
      <el-tabs v-model="activeTab" class="panel-tabs" @tab-change="onTabChange">
        <!-- Tab 1：操作日志 -->
        <el-tab-pane label="操作日志" name="audit">
          <div class="filter-bar">
            <el-select
              v-model="auditType"
              class="filter-select"
              placeholder="全部类型"
              @change="onAuditTypeChange"
            >
              <el-option
                v-for="opt in AUDIT_TYPE_OPTIONS"
                :key="`audit-type-${opt.value || 'all'}`"
                :label="opt.label"
                :value="opt.value"
              />
            </el-select>
            <el-button
              type="primary"
              plain
              class="filter-export-btn"
              :loading="auditExporting"
              @click="onExportAuditLogs"
            >
              导出明细
            </el-button>
          </div>

          <el-table v-loading="auditLoading" :data="auditItems" row-key="id" class="data-table">
            <el-table-column prop="createdAt" label="时间" width="148">
              <template #default="{ row }">
                <span class="cell-time zpy-num">{{ formatDateTime(row.createdAt) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="类型" width="96" align="center">
              <template #default="{ row }">
                <el-tag :type="logTypeMeta(row.logType).type" effect="light">
                  {{ logTypeMeta(row.logType).label }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="actorId" label="操作人" width="84" align="center">
              <template #default="{ row }">
                <span class="zpy-num">{{ displayText(row.actorId) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="对象" min-width="110">
              <template #default="{ row }">
                {{ targetObjectText(row) }}
              </template>
            </el-table-column>
            <el-table-column prop="summary" label="摘要" min-width="170" show-overflow-tooltip>
              <template #default="{ row }">
                {{ displayText(row.summary) }}
              </template>
            </el-table-column>
            <el-table-column prop="detail" label="详情" min-width="220" show-overflow-tooltip>
              <template #default="{ row }">
                {{ displayText(row.detail) }}
              </template>
            </el-table-column>
            <template #empty>
              <ZpyEmpty :description="auditEmptyText" compact />
            </template>
          </el-table>

          <div class="pagination-wrap">
            <el-pagination
              v-model:current-page="auditPage"
              :page-size="PAGE_SIZE"
              :total="auditTotal"
              layout="total, prev, pager, next, jumper"
              @current-change="onAuditPageChange"
            />
          </div>
        </el-tab-pane>

        <!-- Tab 2：中枢任务 -->
        <el-tab-pane label="中枢任务" name="tasks">
          <div class="filter-bar">
            <el-select v-model="taskStatus" class="filter-select" placeholder="全部状态">
              <el-option
                v-for="opt in TASK_STATUS_OPTIONS"
                :key="`task-status-${opt.value || 'all'}`"
                :label="opt.label"
                :value="opt.value"
              />
            </el-select>
            <el-select v-model="taskType" class="filter-select" placeholder="全部类型">
              <el-option
                v-for="opt in TASK_TYPE_OPTIONS"
                :key="`task-type-${opt.value || 'all'}`"
                :label="opt.label"
                :value="opt.value"
              />
            </el-select>
            <el-input
              v-model="taskKeyword"
              class="filter-input"
              placeholder="业务 ID 关键词"
              clearable
              @keyup.enter="onTaskSearch"
              @clear="onTaskSearch"
            />
            <el-button type="primary" @click="onTaskSearch">查询</el-button>
            <el-button @click="onTaskReset">重置</el-button>
          </div>

          <el-table v-loading="taskLoading" :data="taskItems" row-key="id" class="data-table">
            <el-table-column prop="id" label="ID" width="64" align="center">
              <template #default="{ row }">
                <span class="zpy-num">{{ displayText(row.id) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="类型" width="100" align="center">
              <template #default="{ row }">
                <el-tag :type="taskTypeMeta(row.taskType).type" effect="light">
                  {{ taskTypeMeta(row.taskType).label }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="bizId" label="业务 ID" min-width="118" show-overflow-tooltip>
              <template #default="{ row }">
                <span class="cell-code">{{ displayText(row.bizId) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="88" align="center">
              <template #default="{ row }">
                <el-tag :type="taskStatusMeta(row.status).type" effect="light">
                  {{ taskStatusMeta(row.status).label }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="retryCount" label="重试次数" width="84" align="center">
              <template #default="{ row }">
                <span class="zpy-num">{{ displayText(row.retryCount) }}</span>
              </template>
            </el-table-column>
            <el-table-column prop="errorMsg" label="错误信息" min-width="170" show-overflow-tooltip>
              <template #default="{ row }">
                {{ displayText(row.errorMsg) }}
              </template>
            </el-table-column>
            <el-table-column prop="traceId" label="traceId" min-width="150" show-overflow-tooltip>
              <template #default="{ row }">
                <span class="cell-code">{{ displayText(row.traceId) }}</span>
              </template>
            </el-table-column>
            <el-table-column prop="createdAt" label="创建时间" width="148">
              <template #default="{ row }">
                <span class="cell-time zpy-num">{{ formatDateTime(row.createdAt) }}</span>
              </template>
            </el-table-column>
            <el-table-column prop="updatedAt" label="更新时间" width="148">
              <template #default="{ row }">
                <span class="cell-time zpy-num">{{ formatDateTime(row.updatedAt) }}</span>
              </template>
            </el-table-column>
            <template #empty>
              <ZpyEmpty :description="taskEmptyText" compact />
            </template>
          </el-table>

          <div class="pagination-wrap">
            <el-pagination
              v-model:current-page="taskPage"
              :page-size="PAGE_SIZE"
              :total="taskTotal"
              layout="total, prev, pager, next, jumper"
              @current-change="onTaskPageChange"
            />
          </div>
        </el-tab-pane>
      </el-tabs>
    </section>
  </div>
</template>

<style scoped>
.filter-select {
  width: 132px;
}

.filter-input {
  width: 220px;
}

.filter-export-btn {
  margin-left: auto;
}

.data-table {
  width: 100%;
}
</style>
