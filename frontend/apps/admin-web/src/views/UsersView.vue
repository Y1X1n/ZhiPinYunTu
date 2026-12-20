<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { ApiError, fetchAdminUsers, updateAdminUserStatus } from '../api';
import type { AdminUserItem, UserStatus } from '../api';
import { userRoleMeta, userStatusMeta } from '../utils/dict';
import { displayText, formatDateTime } from '../utils/format';

/**
 * 用户管理（PRD 8.3 / ADM-USR-01 / ADM-USR-04，M3_CONTRACTS §4、§6.3）：
 * - 筛选：角色（全部/SEEKER/HR/ADMIN）、状态（全部/ACTIVE/DISABLED）、关键词（手机号/昵称）；
 * - GET /api/user/admin/users?role=&status=&keyword=&page=&pageSize=10；
 * - 表格：手机号、昵称、角色标签、状态标签、注册时间、操作；
 * - 操作：role !== 'ADMIN' 时 ACTIVE 行可「禁用」（confirm → {status:"DISABLED"}），
 *   DISABLED 行可「启用」（confirm → {status:"ACTIVE"}）；role === 'ADMIN' 显示「-」。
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
  if (!canOperate(user) || actingId.value !== null) {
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

onMounted(() => {
  void loadList();
});
</script>

<template>
  <div class="users-page">
    <el-card shadow="never" class="main-card">
      <div class="toolbar">
        <el-select
          v-model="roleFilter"
          class="toolbar-select"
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
          class="toolbar-select"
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
          class="toolbar-input"
          placeholder="搜索手机号 / 昵称"
          clearable
          @keyup.enter="onSearch"
          @clear="onSearch"
        />
        <el-button type="primary" @click="onSearch">搜索</el-button>
        <el-button @click="onReset">重置</el-button>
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
        <el-table-column prop="phone" label="手机号" min-width="130">
          <template #default="{ row }">
            {{ displayText(row.phone) }}
          </template>
        </el-table-column>
        <el-table-column prop="nickname" label="昵称" min-width="140" show-overflow-tooltip>
          <template #default="{ row }">
            {{ displayText(row.nickname) }}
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
        <el-table-column prop="createdAt" label="注册时间" min-width="160">
          <template #default="{ row }">
            {{ formatDateTime(row.createdAt) }}
          </template>
        </el-table-column>
        <el-table-column label="操作" width="110" align="center" fixed="right">
          <template #default="{ row }">
            <template v-if="canOperate(row)">
              <el-button
                link
                :type="row.status === 'ACTIVE' ? 'danger' : 'success'"
                :loading="actingId === row.id"
                :disabled="actingId !== null && actingId !== row.id"
                @click="onToggleStatus(row)"
              >
                {{ row.status === 'ACTIVE' ? '禁用' : '启用' }}
              </el-button>
            </template>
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
  </div>
</template>

<style scoped>
.users-page {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.main-card {
  border-radius: 6px;
}

.toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 16px;
}

.toolbar-select {
  width: 130px;
}

.toolbar-input {
  width: 220px;
}

.toolbar-spacer {
  flex: 1;
  min-width: 8px;
}

.data-table {
  width: 100%;
}

.pagination-wrap {
  display: flex;
  justify-content: flex-end;
  margin-top: 16px;
}

.muted-text {
  font-size: 12px;
  color: #909399;
}
</style>
