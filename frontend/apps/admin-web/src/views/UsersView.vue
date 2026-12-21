<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { ApiError, fetchAdminUsers, updateAdminUserStatus, warnUser } from '../api';
import type { AdminUserItem, UserStatus } from '../api';
import ZpyEmpty from '../components/ZpyEmpty.vue';
import { userRoleMeta, userStatusMeta } from '../utils/dict';
import { displayText, formatDateTime } from '../utils/format';

/**
 * 用户管理（PRD 8.3 / ADM-USR-01 / ADM-USR-04 / M8_CONTRACTS §1.4、§12.1）：
 * - 筛选：角色（全部/SEEKER/HR/ADMIN）、状态（全部/ACTIVE/DISABLED）、关键词（手机号/昵称）；
 * - GET /api/user/admin/users?role=&status=&keyword=&page=&pageSize=10；
 * - 表格：手机号、昵称、角色标签、状态标签、注册时间、操作；
 * - 操作：role !== 'ADMIN' 时 ACTIVE 行可「禁用」（confirm → {status:"DISABLED"}），
 *   DISABLED 行可「启用」（confirm → {status:"ACTIVE"}）；role === 'ADMIN' 显示「-」；
 * - 警告：非 ADMIN 行可「警告」→ 弹窗填写原因（去空白 1-200 字）→
 *   POST /api/user/admin/users/{id}/warn {reason}（目标不存在 21001 / 管理员 20003 / 原因非法 10002）。
 */

const PAGE_SIZE = 10;

const ROLE_OPTIONS: Array<{ value: string; label: string }> = [
  { value: '', label: '全部角色' },
  { value: 'SEEKER', label: '求职者' },
  { value: 'HR', label: '招聘方' },
  { value: 'ADMIN', label: '管理员' },
];

const STATUS_OPTIONS: Array<{ value: string; label: string }> = [
  { value: '', label: '全部状态' },
  { value: 'ACTIVE', label: '正常' },
  { value: 'DISABLED', label: '已禁用' },
];

const USER_STATE_CODES = [20003, 21001];

function errorMessage(err: unknown, fallback: string): string {
  return err instanceof ApiError ? err.message : fallback;
}

function isStateError(err: unknown): boolean {
  return err instanceof ApiError && USER_STATE_CODES.includes(err.code);
}

const roleFilter = ref('');
const statusFilter = ref('');
const keyword = ref('');
const page = ref(1);
const total = ref(0);
const loading = ref(false);
const items = ref<AdminUserItem[]>([]);
let requestSeq = 0;

const emptyText = computed(() => (loading.value ? '加载中…' : '暂无用户数据'));

async function loadList(): Promise<void> {
  const seq = ++requestSeq;
  loading.value = true;
  try {
    const result = await fetchAdminUsers({
      role: roleFilter.value,
      status: statusFilter.value,
      keyword: keyword.value,
      page: page.value,
      pageSize: PAGE_SIZE,
    });
    if (seq !== requestSeq) {
      return;
    }
    items.value = result && Array.isArray(result.items) ? result.items : [];
    total.value = result && typeof result.total === 'number' ? result.total : 0;
    // 当前页已无数据但总数非 0（如筛选后列表缩短）：回退到最后一个有效页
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
    ElMessage.error(errorMessage(err, '加载用户列表失败，请稍后重试'));
  } finally {
    if (seq === requestSeq) {
      loading.value = false;
    }
  }
}

function onFilterChange(): void {
  page.value = 1;
  void loadList();
}

function onSearch(): void {
  page.value = 1;
  void loadList();
}

function onReset(): void {
  roleFilter.value = '';
  statusFilter.value = '';
  keyword.value = '';
  page.value = 1;
  void loadList();
}

function onRefresh(): void {
  void loadList();
}

function onPageChange(): void {
  void loadList();
}

/* ------------------------------ 启用 / 禁用 ------------------------------ */

const actingId = ref<number | null>(null);

function canOperate(user: AdminUserItem): boolean {
  return user.role !== 'ADMIN' && (user.status === 'ACTIVE' || user.status === 'DISABLED');
}

async function onToggleStatus(user: AdminUserItem): Promise<void> {
  if (!canOperate(user) || actingId.value !== null || warnSubmitting.value) {
    return;
  }
  const disabling = user.status === 'ACTIVE';
  const nextStatus: UserStatus = disabling ? 'DISABLED' : 'ACTIVE';
  const actionText = disabling ? '禁用' : '启用';
  const displayName = user.nickname?.trim() || user.phone;
  try {
    await ElMessageBox.confirm(
      disabling
        ? `确认禁用用户「${displayName}」（${user.phone}）吗？禁用后该用户将无法登录。`
        : `确认启用用户「${displayName}」（${user.phone}）吗？启用后该用户可正常登录。`,
      `${actionText}用户`,
      {
        type: 'warning',
        confirmButtonText: `确认${actionText}`,
        cancelButtonText: '取消',
      },
    );
  } catch {
    return;
  }
  actingId.value = user.id;
  try {
    await updateAdminUserStatus(user.id, nextStatus);
    ElMessage.success(`已${actionText}该用户`);
    void loadList();
  } catch (err) {
    ElMessage.error(errorMessage(err, '操作失败，请稍后重试'));
    if (isStateError(err)) {
      // 用户状态已变化或不可操作（如管理员账号 / 用户不存在）：刷新列表
      void loadList();
    }
  } finally {
    actingId.value = null;
  }
}

/* ------------------------------ 平台警告 ------------------------------ */

const WARN_REASON_MAX = 200;

const warnDialogVisible = ref(false);
const warnTarget = ref<AdminUserItem | null>(null);
const warnReason = ref('');
const warnReasonError = ref('');
const warnError = ref('');
const warnSubmitting = ref(false);

const warnTargetName = computed(() => {
  const target = warnTarget.value;
  if (!target) {
    return '-';
  }
  return target.nickname?.trim() || target.phone;
});

/** 非 ADMIN 行均可警告（管理员账号不可警告：后端 20003） */
function canWarn(user: AdminUserItem): boolean {
  return user.role !== 'ADMIN';
}

function openWarnDialog(user: AdminUserItem): void {
  if (!canWarn(user) || actingId.value !== null || warnSubmitting.value) {
    return;
  }
  warnTarget.value = user;
  warnReason.value = '';
  warnReasonError.value = '';
  warnError.value = '';
  warnDialogVisible.value = true;
}

function onWarnReasonInput(): void {
  if (warnReasonError.value) {
    warnReasonError.value = '';
  }
  if (warnError.value) {
    warnError.value = '';
  }
}

function validateWarnReason(): string {
  const text = warnReason.value.trim();
  if (!text) {
    return '请输入警告原因';
  }
  if (text.length > WARN_REASON_MAX) {
    return `警告原因不能超过 ${WARN_REASON_MAX} 个字符`;
  }
  return '';
}

async function submitWarn(): Promise<void> {
  if (warnSubmitting.value) {
    return;
  }
  const target = warnTarget.value;
  if (!target) {
    return;
  }
  const validation = validateWarnReason();
  if (validation) {
    warnReasonError.value = validation;
    return;
  }
  const reason = warnReason.value.trim();
  warnSubmitting.value = true;
  warnReasonError.value = '';
  warnError.value = '';
  try {
    await warnUser(target.id, reason);
    warnDialogVisible.value = false;
    ElMessage.success(`已向用户「${warnTargetName.value}」发送平台警告`);
  } catch (err) {
    const message = errorMessage(err, '发送警告失败，请稍后重试');
    warnError.value = message;
    ElMessage.error(message);
    if (isStateError(err)) {
      // 目标已变为管理员 / 用户不存在：关闭弹窗并刷新列表
      warnDialogVisible.value = false;
      void loadList();
    }
  } finally {
    warnSubmitting.value = false;
  }
}

onMounted(() => {
  void loadList();
});
</script>

<template>
  <div class="admin-page users-page">
    <header class="page-head">
      <div class="page-head-main">
        <h1 class="page-head-title zpy-display">平台用户</h1>
        <p class="page-head-desc">
          查询平台注册用户，可按角色、状态与关键词筛选，支持禁用、启用账号或向违规用户发送平台警告
        </p>
      </div>
      <div class="page-head-actions">
        <el-button :loading="loading" @click="onRefresh">刷新</el-button>
      </div>
    </header>

    <section class="zpy-card admin-panel">
      <div class="filter-bar">
        <el-select
          v-model="roleFilter"
          class="filter-select"
          placeholder="全部角色"
          @change="onFilterChange"
        >
          <el-option
            v-for="opt in ROLE_OPTIONS"
            :key="`role-${opt.value}`"
            :label="opt.label"
            :value="opt.value"
          />
        </el-select>
        <el-select
          v-model="statusFilter"
          class="filter-select"
          placeholder="全部状态"
          @change="onFilterChange"
        >
          <el-option
            v-for="opt in STATUS_OPTIONS"
            :key="`status-${opt.value}`"
            :label="opt.label"
            :value="opt.value"
          />
        </el-select>
        <el-input
          v-model="keyword"
          class="filter-input"
          placeholder="搜索手机号 / 昵称"
          clearable
          @keyup.enter="onSearch"
          @clear="onSearch"
        />
        <el-button type="primary" @click="onSearch">搜索</el-button>
        <el-button @click="onReset">重置</el-button>
      </div>

      <el-table v-loading="loading" :data="items" row-key="id" class="data-table">
        <el-table-column prop="phone" label="手机号" min-width="130">
          <template #default="{ row }">
            <span class="cell-time zpy-num">{{ displayText(row.phone) }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="nickname" label="昵称" min-width="140" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="cell-primary">{{ displayText(row.nickname) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="角色" width="100" align="center">
          <template #default="{ row }">
            <el-tag :type="userRoleMeta(row.role).type" effect="light">
              {{ userRoleMeta(row.role).label }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="100" align="center">
          <template #default="{ row }">
            <el-tag :type="userStatusMeta(row.status).type" effect="light">
              {{ userStatusMeta(row.status).label }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="createdAt" label="注册时间" min-width="148">
          <template #default="{ row }">
            <span class="cell-time zpy-num">{{ formatDateTime(row.createdAt) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="150" align="center" fixed="right">
          <template #default="{ row }">
            <div v-if="canWarn(row) || canOperate(row)" class="action-cell">
              <el-button
                v-if="canWarn(row)"
                link
                type="warning"
                :disabled="warnSubmitting || actingId !== null"
                @click="openWarnDialog(row)"
              >
                警告
              </el-button>
              <el-button
                v-if="canOperate(row)"
                link
                :type="row.status === 'ACTIVE' ? 'danger' : 'success'"
                :loading="actingId === row.id"
                :disabled="warnSubmitting || (actingId !== null && actingId !== row.id)"
                @click="onToggleStatus(row)"
              >
                {{ row.status === 'ACTIVE' ? '禁用' : '启用' }}
              </el-button>
            </div>
            <span v-else class="muted-text">-</span>
          </template>
        </el-table-column>
        <template #empty>
          <ZpyEmpty :description="emptyText" compact />
        </template>
      </el-table>

      <div class="pagination-wrap">
        <el-pagination
          v-model:current-page="page"
          :page-size="PAGE_SIZE"
          :total="total"
          layout="total, prev, pager, next, jumper"
          @current-change="onPageChange"
        />
      </div>
    </section>

    <!-- 发送平台警告对话框 -->
    <el-dialog
      v-model="warnDialogVisible"
      title="发送平台警告"
      width="520px"
      append-to-body
      :close-on-click-modal="false"
      :close-on-press-escape="!warnSubmitting"
      :show-close="!warnSubmitting"
      @closed="warnTarget = null"
    >
      <div class="dialog-target">
        用户：<span class="cell-primary">{{ warnTargetName }}</span>
        <span class="dialog-target-sub zpy-num">{{ warnTarget?.phone }}</span>
        <div class="dialog-target-desc">
          警告将记录到操作日志，并通过站内信通知该用户，请填写具体违规原因。
        </div>
      </div>
      <el-form label-width="84px" @submit.prevent>
        <el-form-item label="警告原因" required :error="warnReasonError">
          <el-input
            v-model="warnReason"
            type="textarea"
            :rows="4"
            :maxlength="WARN_REASON_MAX"
            show-word-limit
            placeholder="请输入警告原因（1-200 字）"
            :disabled="warnSubmitting"
            @input="onWarnReasonInput"
          />
        </el-form-item>
      </el-form>
      <el-alert
        v-if="warnError"
        :title="warnError"
        type="error"
        :closable="false"
        show-icon
        class="warn-error-alert"
      />
      <template #footer>
        <el-button :disabled="warnSubmitting" @click="warnDialogVisible = false">取消</el-button>
        <el-button type="warning" :loading="warnSubmitting" @click="submitWarn">发送警告</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.filter-select {
  width: 132px;
}

.filter-input {
  width: 220px;
}

.data-table {
  width: 100%;
}

.action-cell {
  display: inline-flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: center;
  gap: 10px;
}

.action-cell .el-button + .el-button {
  margin-left: 0;
}

.dialog-target {
  margin-bottom: 16px;
  font-size: 13px;
  line-height: 1.6;
  color: var(--zpy-ink-2);
  word-break: break-word;
}

.dialog-target-sub {
  margin-left: 8px;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.dialog-target-desc {
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--zpy-ink-3);
}

.warn-error-alert {
  margin-top: 4px;
}
</style>
