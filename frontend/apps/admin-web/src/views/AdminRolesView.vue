<script setup lang="ts">
import { computed, nextTick, onMounted, reactive, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import type { FormInstance, FormRules } from 'element-plus';
import {
  ApiError,
  createAdminAccount,
  createAdminRole,
  deleteAdminRole,
  fetchAdminAccounts,
  fetchAdminRoles,
  fetchPermissionDefs,
  resetAdminAccountPassword,
  updateAdminAccountRole,
  updateAdminAccountStatus,
  updateAdminRole,
} from '../api';
import type { AdminAccount, AdminRole, PermissionDef } from '../api';
import ZpyEmpty from '../components/ZpyEmpty.vue';
import { adminMe, loadAdminMe } from '../utils/adminPermissions';
import { userStatusMeta } from '../utils/dict';
import { displayText, formatDateTime } from '../utils/format';

/**
 * 管理员与角色（PRD 8.3 / ADM-USR-02 / ADM-USR-03，M7_CONTRACTS §0、§1、§5.2）：
 * - 管理员账号：GET /api/user/admin/admins?keyword=&status=&roleId=&page=&pageSize=10；
 *   新建（POST /admins）、修改角色（POST /admins/{id}/role）、重置密码（POST /admins/{id}/reset-password）、
 *   禁用 / 启用（POST /admins/{id}/status）；受保护账号（当前登录者 / SUPER_ADMIN）不显示修改角色与禁用；
 * - 角色权限：GET /api/user/admin/roles、GET /api/user/admin/roles/permissions；
 *   新建（POST /roles）、编辑（PUT /roles/{id}）、删除（DELETE /roles/{id}）；
 *   SUPER_ADMIN 不可修改 / 删除；builtin 或 userCount > 0 不可删除；
 * - 操作成功 ElMessage.success 后刷新列表，错误展示后端 ApiError.message。
 */

const PAGE_SIZE = 10;
const ROLE_CODE_PATTERN = /^[A-Z][A-Z0-9_]{1,29}$/;
const PERMISSION_GROUP_ORDER = ['总览', '审核与风控', '用户与系统'];

const ACCOUNT_STATUS_OPTIONS: Array<{ value: string; label: string }> = [
  { value: '', label: '全部状态' },
  { value: 'ACTIVE', label: '正常' },
  { value: 'DISABLED', label: '已禁用' },
];

function errorMessage(err: unknown, fallback: string): string {
  return err instanceof ApiError ? err.message : fallback;
}

/* ========================================================================== */
/* 角色与权限目录（管理员区块筛选、角色区块共用）                                  */
/* ========================================================================== */

const rolesLoading = ref(false);
const roles = ref<AdminRole[]>([]);
let rolesSeq = 0;
const roleActingId = ref<number | null>(null);

const permissionsLoading = ref(false);
const permissionDefs = ref<PermissionDef[]>([]);
let permissionsSeq = 0;

async function loadRoles(): Promise<void> {
  const seq = ++rolesSeq;
  rolesLoading.value = true;
  try {
    const result = await fetchAdminRoles();
    if (seq !== rolesSeq) {
      return;
    }
    roles.value = Array.isArray(result) ? result : [];
  } catch (err) {
    if (seq !== rolesSeq) {
      return;
    }
    roles.value = [];
    ElMessage.error(errorMessage(err, '加载角色列表失败，请稍后重试'));
  } finally {
    if (seq === rolesSeq) {
      rolesLoading.value = false;
    }
  }
}

async function loadPermissions(): Promise<void> {
  const seq = ++permissionsSeq;
  permissionsLoading.value = true;
  try {
    const result = await fetchPermissionDefs();
    if (seq !== permissionsSeq) {
      return;
    }
    permissionDefs.value = Array.isArray(result) ? result : [];
  } catch (err) {
    if (seq !== permissionsSeq) {
      return;
    }
    permissionDefs.value = [];
    ElMessage.error(errorMessage(err, '加载权限点目录失败，请稍后重试'));
  } finally {
    if (seq === permissionsSeq) {
      permissionsLoading.value = false;
    }
  }
}

const permissionLabelMap = computed<Record<string, string>>(() => {
  const map: Record<string, string> = {};
  for (const def of permissionDefs.value) {
    map[def.code] = def.name;
  }
  return map;
});

function permissionLabel(code: string): string {
  if (code === '*') {
    return '全部权限';
  }
  return permissionLabelMap.value[code] ?? code;
}

function hasAllPermissions(role: AdminRole): boolean {
  return Array.isArray(role.permissions) && role.permissions.includes('*');
}

function permissionLabels(role: AdminRole): string[] {
  if (!Array.isArray(role.permissions)) {
    return [];
  }
  return role.permissions.filter((code) => code !== '*').map(permissionLabel);
}

const groupedPermissions = computed<Array<{ group: string; items: PermissionDef[] }>>(() => {
  const grouped = new Map<string, PermissionDef[]>();
  for (const def of permissionDefs.value) {
    const list = grouped.get(def.group) ?? [];
    list.push(def);
    grouped.set(def.group, list);
  }
  const ordered: Array<{ group: string; items: PermissionDef[] }> = [];
  for (const group of PERMISSION_GROUP_ORDER) {
    const items = grouped.get(group);
    if (items && items.length > 0) {
      ordered.push({ group, items });
      grouped.delete(group);
    }
  }
  for (const [group, items] of grouped) {
    if (items.length > 0) {
      ordered.push({ group, items });
    }
  }
  return ordered;
});

function isSuperAdminRole(role: AdminRole): boolean {
  return role.code === 'SUPER_ADMIN';
}

/** 角色删除禁用原因（空串表示可删除） */
function deleteDisabledReason(role: AdminRole): string {
  if (isSuperAdminRole(role)) {
    return '内置超级管理员角色不可修改';
  }
  if (role.builtin) {
    return '内置角色不可删除';
  }
  if (role.userCount > 0) {
    return `该角色下仍有 ${role.userCount} 个管理员账号，不可删除`;
  }
  return '';
}

/* ========================================================================== */
/* 区块一：管理员账号                                                           */
/* ========================================================================== */

const accountKeyword = ref('');
const accountStatus = ref('');
const accountRoleId = ref<number | string>('');
const accountPage = ref(1);
const accountTotal = ref(0);
const accountLoading = ref(false);
const accounts = ref<AdminAccount[]>([]);
const accountActingId = ref<number | null>(null);
let accountSeq = 0;

const accountEmptyText = computed(() => (accountLoading.value ? '加载中…' : '暂无管理员账号'));

async function loadAccounts(): Promise<void> {
  const seq = ++accountSeq;
  accountLoading.value = true;
  try {
    const result = await fetchAdminAccounts({
      keyword: accountKeyword.value,
      status: accountStatus.value,
      roleId: accountRoleId.value,
      page: accountPage.value,
      pageSize: PAGE_SIZE,
    });
    if (seq !== accountSeq) {
      return;
    }
    accounts.value = result && Array.isArray(result.items) ? result.items : [];
    accountTotal.value = result && typeof result.total === 'number' ? result.total : 0;
    // 当前页已无数据但总数非 0（如筛选后列表缩短）：回退到最后一个有效页
    if (accounts.value.length === 0 && accountTotal.value > 0 && accountPage.value > 1) {
      const lastPage = Math.max(1, Math.ceil(accountTotal.value / PAGE_SIZE));
      if (lastPage < accountPage.value) {
        accountPage.value = lastPage;
        void loadAccounts();
        return;
      }
    }
  } catch (err) {
    if (seq !== accountSeq) {
      return;
    }
    accounts.value = [];
    accountTotal.value = 0;
    ElMessage.error(errorMessage(err, '加载管理员列表失败，请稍后重试'));
  } finally {
    if (seq === accountSeq) {
      accountLoading.value = false;
    }
  }
}

function onAccountFilterChange(): void {
  accountPage.value = 1;
  void loadAccounts();
}

function onAccountSearch(): void {
  accountPage.value = 1;
  void loadAccounts();
}

function onAccountReset(): void {
  accountKeyword.value = '';
  accountStatus.value = '';
  accountRoleId.value = '';
  accountPage.value = 1;
  void loadAccounts();
}

function onAccountPageChange(): void {
  void loadAccounts();
}

/** 受保护账号：当前登录者自身或 SUPER_ADMIN 账号（不显示修改角色 / 禁用） */
function isProtectedAccount(row: AdminAccount): boolean {
  return row.roleCode === 'SUPER_ADMIN' || (adminMe.id !== 0 && row.id === adminMe.id);
}

/** 重置密码：后端仅禁止非本人重置 SUPER_ADMIN 账号密码（21006） */
function canResetAccountPassword(row: AdminAccount): boolean {
  return row.roleCode !== 'SUPER_ADMIN' || (adminMe.id !== 0 && row.id === adminMe.id);
}

async function onToggleAccountStatus(row: AdminAccount): Promise<void> {
  if (isProtectedAccount(row) || accountActingId.value !== null) {
    return;
  }
  const disabling = row.status === 'ACTIVE';
  const nextStatus = disabling ? 'DISABLED' : 'ACTIVE';
  const actionText = disabling ? '禁用' : '启用';
  const displayName = row.nickname?.trim() || row.phone;
  try {
    await ElMessageBox.confirm(
      disabling
        ? `确认禁用管理员「${displayName}」（${row.phone}）吗？禁用后该管理员将无法登录管理端。`
        : `确认启用管理员「${displayName}」（${row.phone}）吗？启用后该管理员可正常登录管理端。`,
      `${actionText}管理员`,
      {
        type: 'warning',
        confirmButtonText: `确认${actionText}`,
        cancelButtonText: '取消',
      },
    );
  } catch {
    return;
  }
  accountActingId.value = row.id;
  try {
    await updateAdminAccountStatus(row.id, nextStatus);
    ElMessage.success(`已${actionText}该管理员`);
    void loadAccounts();
  } catch (err) {
    ElMessage.error(errorMessage(err, '操作失败，请稍后重试'));
    // 状态或权限已变化：刷新列表展示最新状态
    void loadAccounts();
  } finally {
    accountActingId.value = null;
  }
}

/* ------------------------------ 新建管理员对话框 ------------------------------ */

const accountDialogVisible = ref(false);
const accountFormRef = ref<FormInstance>();
const accountSubmitting = ref(false);
const accountForm = reactive<{
  phone: string;
  nickname: string;
  password: string;
  roleId: number | string;
}>({
  phone: '',
  nickname: '',
  password: '',
  roleId: '',
});

const accountRules: FormRules = {
  phone: [
    { required: true, message: '请输入手机号', trigger: 'blur' },
    { pattern: /^1[3-9]\d{9}$/, message: '请输入正确的 11 位手机号', trigger: 'blur' },
  ],
  nickname: [{ max: 64, message: '昵称不能超过 64 个字符', trigger: 'blur' }],
  password: [
    { required: true, message: '请输入初始密码', trigger: 'blur' },
    { min: 8, max: 64, message: '密码长度为 8–64 位', trigger: 'blur' },
  ],
  roleId: [{ required: true, message: '请选择角色', trigger: 'change' }],
};

function openCreateAccountDialog(): void {
  accountForm.phone = '';
  accountForm.nickname = '';
  accountForm.password = '';
  accountForm.roleId = '';
  accountDialogVisible.value = true;
  void nextTick(() => accountFormRef.value?.clearValidate());
}

async function submitCreateAccount(): Promise<void> {
  if (accountSubmitting.value) {
    return;
  }
  const formEl = accountFormRef.value;
  if (!formEl) {
    return;
  }
  try {
    await formEl.validate();
  } catch {
    // 校验未通过：错误信息由 el-form-item 内联展示
    return;
  }
  if (typeof accountForm.roleId !== 'number') {
    ElMessage.error('请选择角色');
    return;
  }
  const nickname = accountForm.nickname.trim();
  accountSubmitting.value = true;
  try {
    await createAdminAccount({
      phone: accountForm.phone.trim(),
      nickname: nickname ? nickname : undefined,
      password: accountForm.password,
      roleId: accountForm.roleId,
    });
    accountDialogVisible.value = false;
    ElMessage.success('管理员账号已创建');
    accountPage.value = 1;
    void loadAccounts();
    void loadRoles();
  } catch (err) {
    ElMessage.error(errorMessage(err, '创建管理员失败，请稍后重试'));
  } finally {
    accountSubmitting.value = false;
  }
}

/* ------------------------------ 修改角色对话框 ------------------------------ */

const roleChangeVisible = ref(false);
const roleChangeTarget = ref<AdminAccount | null>(null);
const roleChangeRoleId = ref<number | string>('');
const roleChangeSubmitting = ref(false);

function openRoleChangeDialog(row: AdminAccount): void {
  if (isProtectedAccount(row)) {
    return;
  }
  roleChangeTarget.value = row;
  roleChangeRoleId.value = typeof row.roleId === 'number' ? row.roleId : '';
  roleChangeVisible.value = true;
}

async function submitRoleChange(): Promise<void> {
  if (roleChangeSubmitting.value) {
    return;
  }
  const target = roleChangeTarget.value;
  if (!target) {
    return;
  }
  if (typeof roleChangeRoleId.value !== 'number') {
    ElMessage.error('请选择角色');
    return;
  }
  roleChangeSubmitting.value = true;
  try {
    await updateAdminAccountRole(target.id, roleChangeRoleId.value);
    roleChangeVisible.value = false;
    ElMessage.success('已修改管理员角色');
    void loadAccounts();
    void loadRoles();
  } catch (err) {
    ElMessage.error(errorMessage(err, '修改角色失败，请稍后重试'));
    void loadAccounts();
  } finally {
    roleChangeSubmitting.value = false;
  }
}

/* ------------------------------ 重置密码对话框 ------------------------------ */

const resetDialogVisible = ref(false);
const resetTarget = ref<AdminAccount | null>(null);
const resetFormRef = ref<FormInstance>();
const resetSubmitting = ref(false);
const resetForm = reactive({ newPassword: '', confirmPassword: '' });

const resetRules: FormRules = {
  newPassword: [
    { required: true, message: '请输入新密码', trigger: 'blur' },
    { min: 8, max: 64, message: '密码长度为 8–64 位', trigger: 'blur' },
  ],
  confirmPassword: [
    {
      required: true,
      trigger: 'blur',
      validator: (_rule, value, callback) => {
        if (typeof value !== 'string' || value === '') {
          callback(new Error('请再次输入新密码'));
          return;
        }
        if (value !== resetForm.newPassword) {
          callback(new Error('两次输入的密码不一致'));
          return;
        }
        callback();
      },
    },
  ],
};

function openResetDialog(row: AdminAccount): void {
  if (!canResetAccountPassword(row)) {
    return;
  }
  resetTarget.value = row;
  resetForm.newPassword = '';
  resetForm.confirmPassword = '';
  resetDialogVisible.value = true;
  void nextTick(() => resetFormRef.value?.clearValidate());
}

async function submitResetPassword(): Promise<void> {
  if (resetSubmitting.value) {
    return;
  }
  const target = resetTarget.value;
  const formEl = resetFormRef.value;
  if (!target || !formEl) {
    return;
  }
  try {
    await formEl.validate();
  } catch {
    return;
  }
  resetSubmitting.value = true;
  try {
    await resetAdminAccountPassword(target.id, resetForm.newPassword);
    resetDialogVisible.value = false;
    ElMessage.success('密码已重置');
  } catch (err) {
    ElMessage.error(errorMessage(err, '重置密码失败，请稍后重试'));
  } finally {
    resetSubmitting.value = false;
  }
}

/* ========================================================================== */
/* 区块二：角色权限                                                             */
/* ========================================================================== */

const roleDialogVisible = ref(false);
const roleDialogMode = ref<'create' | 'edit'>('create');
const editingRoleId = ref<number | null>(null);
const roleFormRef = ref<FormInstance>();
const roleFormSubmitting = ref(false);
const roleForm = reactive<{
  name: string;
  code: string;
  description: string;
  permissions: string[];
}>({
  name: '',
  code: '',
  description: '',
  permissions: [],
});

const roleDialogTitle = computed(() => (roleDialogMode.value === 'create' ? '新建角色' : '编辑角色'));

const roleRules: FormRules = {
  name: [
    {
      required: true,
      trigger: 'blur',
      validator: (_rule, value, callback) => {
        const text = typeof value === 'string' ? value.trim() : '';
        if (!text) {
          callback(new Error('请输入角色名称'));
          return;
        }
        if (text.length > 50) {
          callback(new Error('角色名称不能超过 50 个字符'));
          return;
        }
        callback();
      },
    },
  ],
  code: [
    {
      trigger: 'blur',
      validator: (_rule, value, callback) => {
        if (roleDialogMode.value === 'edit') {
          callback();
          return;
        }
        const text = typeof value === 'string' ? value.trim() : '';
        if (!text) {
          callback(new Error('请输入角色编码'));
          return;
        }
        if (!ROLE_CODE_PATTERN.test(text)) {
          callback(new Error('编码需以大写字母开头，仅含大写字母、数字、下划线，长度 2–30 位'));
          return;
        }
        callback();
      },
    },
  ],
  description: [{ max: 200, message: '描述不能超过 200 个字符', trigger: 'blur' }],
  permissions: [
    {
      trigger: 'change',
      validator: (_rule, value, callback) => {
        if (!Array.isArray(value) || value.length === 0) {
          callback(new Error('请至少选择一项权限'));
          return;
        }
        callback();
      },
    },
  ],
};

function openCreateRoleDialog(): void {
  roleDialogMode.value = 'create';
  editingRoleId.value = null;
  roleForm.name = '';
  roleForm.code = '';
  roleForm.description = '';
  roleForm.permissions = [];
  roleDialogVisible.value = true;
  void nextTick(() => roleFormRef.value?.clearValidate());
}

function openEditRoleDialog(row: AdminRole): void {
  if (isSuperAdminRole(row)) {
    return;
  }
  roleDialogMode.value = 'edit';
  editingRoleId.value = row.id;
  roleForm.name = row.name ?? '';
  roleForm.code = row.code ?? '';
  roleForm.description = row.description ?? '';
  roleForm.permissions = Array.isArray(row.permissions)
    ? row.permissions.filter((code) => code !== '*')
    : [];
  roleDialogVisible.value = true;
  void nextTick(() => roleFormRef.value?.clearValidate());
}

async function submitRole(): Promise<void> {
  if (roleFormSubmitting.value) {
    return;
  }
  const formEl = roleFormRef.value;
  if (!formEl) {
    return;
  }
  try {
    await formEl.validate();
  } catch {
    return;
  }
  const name = roleForm.name.trim();
  const description = roleForm.description.trim();
  const permissions = [...roleForm.permissions];
  roleFormSubmitting.value = true;
  try {
    if (roleDialogMode.value === 'create') {
      await createAdminRole({
        code: roleForm.code.trim(),
        name,
        description: description ? description : undefined,
        permissions,
      });
      ElMessage.success('角色已创建');
      roleDialogVisible.value = false;
      void loadRoles();
    } else {
      const id = editingRoleId.value;
      if (id === null) {
        roleDialogVisible.value = false;
        return;
      }
      await updateAdminRole(id, { name, description, permissions });
      ElMessage.success('角色已更新');
      roleDialogVisible.value = false;
      void loadRoles();
      if (adminMe.roleId === id) {
        // 当前管理员所属角色被修改：刷新权限，菜单与角色文案即时生效
        void loadAdminMe(true);
      }
    }
    void loadAccounts();
  } catch (err) {
    ElMessage.error(errorMessage(err, '保存角色失败，请稍后重试'));
    void loadRoles();
  } finally {
    roleFormSubmitting.value = false;
  }
}

async function onDeleteRole(row: AdminRole): Promise<void> {
  const reason = deleteDisabledReason(row);
  if (reason || roleActingId.value !== null) {
    return;
  }
  try {
    await ElMessageBox.confirm(
      `确认删除角色「${row.name}」（${row.code}）吗？删除后不可恢复。`,
      '删除角色',
      {
        type: 'warning',
        confirmButtonText: '确认删除',
        cancelButtonText: '取消',
      },
    );
  } catch {
    return;
  }
  roleActingId.value = row.id;
  try {
    await deleteAdminRole(row.id);
    ElMessage.success('角色已删除');
    void loadRoles();
    void loadAccounts();
  } catch (err) {
    ElMessage.error(errorMessage(err, '删除角色失败，请稍后重试'));
    void loadRoles();
  } finally {
    roleActingId.value = null;
  }
}

/* ========================================================================== */
/* 页面级刷新                                                                   */
/* ========================================================================== */

const refreshing = computed(
  () => accountLoading.value || rolesLoading.value || permissionsLoading.value,
);

function onRefresh(): void {
  void loadRoles();
  void loadPermissions();
  void loadAccounts();
}

onMounted(() => {
  void loadPermissions();
  void loadRoles();
  void loadAccounts();
});
</script>

<template>
  <div class="admin-page admin-roles-page">
    <header class="page-head">
      <div class="page-head-main">
        <h1 class="page-head-title zpy-display">管理员与角色</h1>
        <p class="page-head-desc">管理员账号管理与 RBAC 角色权限配置</p>
      </div>
      <div class="page-head-actions">
        <el-button :loading="refreshing" @click="onRefresh">刷新</el-button>
        <el-button type="primary" @click="openCreateAccountDialog">新建管理员</el-button>
      </div>
    </header>

    <!-- 区块一：管理员账号 -->
    <section class="zpy-card admin-panel">
      <div class="panel-head">
        <div>
          <h2 class="panel-title">管理员账号</h2>
          <p class="panel-sub">
            仅展示 ADMIN 账号；当前登录者与超级管理员账号受保护，不可修改角色或禁用
          </p>
        </div>
      </div>

      <div class="filter-bar">
        <el-select
          v-model="accountStatus"
          class="filter-select"
          placeholder="全部状态"
          @change="onAccountFilterChange"
        >
          <el-option
            v-for="opt in ACCOUNT_STATUS_OPTIONS"
            :key="`account-status-${opt.value}`"
            :label="opt.label"
            :value="opt.value"
          />
        </el-select>
        <el-select
          v-model="accountRoleId"
          class="filter-select"
          placeholder="全部角色"
          @change="onAccountFilterChange"
        >
          <el-option label="全部角色" :value="''" />
          <el-option
            v-for="role in roles"
            :key="`filter-role-${role.id}`"
            :label="role.name"
            :value="role.id"
          />
        </el-select>
        <el-input
          v-model="accountKeyword"
          class="filter-input"
          placeholder="搜索手机号 / 昵称"
          clearable
          @keyup.enter="onAccountSearch"
          @clear="onAccountSearch"
        />
        <el-button type="primary" @click="onAccountSearch">搜索</el-button>
        <el-button @click="onAccountReset">重置</el-button>
      </div>

      <el-table
        v-loading="accountLoading"
        :data="accounts"
        row-key="id"
        class="data-table"
      >
        <el-table-column prop="phone" label="手机号" min-width="130">
          <template #default="{ row }">
            <span class="cell-time zpy-num">{{ displayText(row.phone) }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="nickname" label="昵称" min-width="130" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="cell-primary">{{ displayText(row.nickname) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="角色" min-width="170">
          <template #default="{ row }">
            <div class="role-cell">
              <span class="role-name">{{ displayText(row.roleName) }}</span>
              <el-tag v-if="row.builtin" type="info" size="small" effect="plain">内置</el-tag>
              <el-tag
                v-if="isProtectedAccount(row)"
                type="warning"
                size="small"
                effect="light"
              >
                受保护
              </el-tag>
            </div>
            <div v-if="row.roleCode" class="cell-sub cell-code">{{ row.roleCode }}</div>
          </template>
        </el-table-column>
        <el-table-column label="状态" width="96" align="center">
          <template #default="{ row }">
            <el-tag :type="userStatusMeta(row.status).type" effect="light">
              {{ userStatusMeta(row.status).label }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="createdAt" label="创建时间" min-width="148">
          <template #default="{ row }">
            <span class="cell-time zpy-num">{{ formatDateTime(row.createdAt) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="220" align="center" fixed="right">
          <template #default="{ row }">
            <div class="action-cell">
              <el-button
                v-if="!isProtectedAccount(row)"
                link
                type="primary"
                :disabled="accountActingId !== null || roleChangeSubmitting"
                @click="openRoleChangeDialog(row)"
              >
                修改角色
              </el-button>
              <el-button
                v-if="canResetAccountPassword(row)"
                link
                type="primary"
                @click="openResetDialog(row)"
              >
                重置密码
              </el-button>
              <el-button
                v-if="!isProtectedAccount(row)"
                link
                :type="row.status === 'ACTIVE' ? 'danger' : 'success'"
                :loading="accountActingId === row.id"
                :disabled="accountActingId !== null && accountActingId !== row.id"
                @click="onToggleAccountStatus(row)"
              >
                {{ row.status === 'ACTIVE' ? '禁用' : '启用' }}
              </el-button>
              <span
                v-if="isProtectedAccount(row) && !canResetAccountPassword(row)"
                class="muted-text"
              >
                -
              </span>
            </div>
          </template>
        </el-table-column>
        <template #empty>
          <ZpyEmpty :description="accountEmptyText" compact />
        </template>
      </el-table>

      <div class="pagination-wrap">
        <el-pagination
          v-model:current-page="accountPage"
          :page-size="PAGE_SIZE"
          :total="accountTotal"
          layout="total, prev, pager, next, jumper"
          @current-change="onAccountPageChange"
        />
      </div>
    </section>

    <!-- 区块二：角色权限 -->
    <section class="zpy-card admin-panel">
      <div class="panel-head">
        <div>
          <h2 class="panel-title">角色权限</h2>
          <p class="panel-sub">
            内置角色不可删除，超级管理员角色不可修改或删除；被管理员引用的角色不可删除
          </p>
        </div>
        <el-button type="primary" @click="openCreateRoleDialog">新建角色</el-button>
      </div>

      <el-table v-loading="rolesLoading" :data="roles" row-key="id" class="data-table">
        <el-table-column prop="name" label="角色名称" min-width="120">
          <template #default="{ row }">
            <span class="cell-primary">{{ displayText(row.name) }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="code" label="编码" min-width="140">
          <template #default="{ row }">
            <span class="cell-code">{{ displayText(row.code) }}</span>
          </template>
        </el-table-column>
        <el-table-column
          prop="description"
          label="描述"
          min-width="150"
          show-overflow-tooltip
        >
          <template #default="{ row }">
            {{ displayText(row.description) }}
          </template>
        </el-table-column>
        <el-table-column label="权限" min-width="240">
          <template #default="{ row }">
            <div v-if="hasAllPermissions(row)" class="perm-tags">
              <el-tag type="warning" size="small" effect="light">全部权限（*）</el-tag>
            </div>
            <div v-else-if="permissionLabels(row).length > 0" class="perm-tags">
              <el-tag
                v-for="(label, idx) in permissionLabels(row)"
                :key="`${row.id}-perm-${idx}`"
                type="info"
                size="small"
                effect="light"
              >
                {{ label }}
              </el-tag>
            </div>
            <span v-else class="muted-text">-</span>
          </template>
        </el-table-column>
        <el-table-column prop="userCount" label="管理员数" width="88" align="center">
          <template #default="{ row }">
            <span class="zpy-num">{{ displayText(row.userCount) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="内置" width="76" align="center">
          <template #default="{ row }">
            <el-tag v-if="row.builtin" type="info" size="small" effect="plain">内置</el-tag>
            <span v-else class="muted-text">-</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="140" align="center" fixed="right">
          <template #default="{ row }">
            <div class="action-cell">
              <el-tooltip
                v-if="isSuperAdminRole(row)"
                content="内置超级管理员角色不可修改"
                placement="top"
              >
                <span class="tooltip-wrap">
                  <el-button link type="primary" disabled>编辑</el-button>
                </span>
              </el-tooltip>
              <el-button
                v-else
                link
                type="primary"
                :disabled="roleActingId !== null"
                @click="openEditRoleDialog(row)"
              >
                编辑
              </el-button>
              <el-tooltip
                v-if="deleteDisabledReason(row)"
                :content="deleteDisabledReason(row)"
                placement="top"
              >
                <span class="tooltip-wrap">
                  <el-button link type="danger" disabled>删除</el-button>
                </span>
              </el-tooltip>
              <el-button
                v-else
                link
                type="danger"
                :loading="roleActingId === row.id"
                :disabled="roleActingId !== null && roleActingId !== row.id"
                @click="onDeleteRole(row)"
              >
                删除
              </el-button>
            </div>
          </template>
        </el-table-column>
        <template #empty>
          <ZpyEmpty :description="rolesLoading ? '加载中…' : '暂无角色数据'" compact />
        </template>
      </el-table>
    </section>

    <!-- 新建管理员对话框 -->
    <el-dialog
      v-model="accountDialogVisible"
      title="新建管理员"
      width="480px"
      append-to-body
      :close-on-click-modal="false"
      :close-on-press-escape="!accountSubmitting"
      :show-close="!accountSubmitting"
    >
      <el-form
        ref="accountFormRef"
        :model="accountForm"
        :rules="accountRules"
        label-width="88px"
        @submit.prevent
      >
        <el-form-item label="手机号" prop="phone">
          <el-input
            v-model="accountForm.phone"
            maxlength="11"
            placeholder="请输入 11 位手机号"
            autocomplete="off"
          />
        </el-form-item>
        <el-form-item label="昵称" prop="nickname">
          <el-input
            v-model="accountForm.nickname"
            maxlength="64"
            placeholder="选填，展示在管理端顶栏"
          />
        </el-form-item>
        <el-form-item label="初始密码" prop="password">
          <el-input
            v-model="accountForm.password"
            type="password"
            show-password
            maxlength="64"
            placeholder="8–64 位"
            autocomplete="new-password"
          />
        </el-form-item>
        <el-form-item label="角色" prop="roleId">
          <el-select v-model="accountForm.roleId" class="form-control" placeholder="请选择角色">
            <el-option
              v-for="role in roles"
              :key="`create-role-${role.id}`"
              :label="`${role.name}（${role.code}）`"
              :value="role.id"
            />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="accountSubmitting" @click="accountDialogVisible = false">
          取消
        </el-button>
        <el-button type="primary" :loading="accountSubmitting" @click="submitCreateAccount">
          创建
        </el-button>
      </template>
    </el-dialog>

    <!-- 修改角色对话框 -->
    <el-dialog
      v-model="roleChangeVisible"
      title="修改角色"
      width="460px"
      append-to-body
      :close-on-click-modal="false"
      :close-on-press-escape="!roleChangeSubmitting"
      :show-close="!roleChangeSubmitting"
    >
      <div v-if="roleChangeTarget" class="dialog-target">
        管理员：{{ displayText(roleChangeTarget.nickname) }}（{{ displayText(roleChangeTarget.phone) }}）
      </div>
      <el-form label-width="64px" @submit.prevent>
        <el-form-item label="角色">
          <el-select v-model="roleChangeRoleId" class="form-control" placeholder="请选择角色">
            <el-option
              v-for="role in roles"
              :key="`change-role-${role.id}`"
              :label="`${role.name}（${role.code}）`"
              :value="role.id"
            />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="roleChangeSubmitting" @click="roleChangeVisible = false">
          取消
        </el-button>
        <el-button type="primary" :loading="roleChangeSubmitting" @click="submitRoleChange">
          保存
        </el-button>
      </template>
    </el-dialog>

    <!-- 重置密码对话框 -->
    <el-dialog
      v-model="resetDialogVisible"
      title="重置密码"
      width="460px"
      append-to-body
      :close-on-click-modal="false"
      :close-on-press-escape="!resetSubmitting"
      :show-close="!resetSubmitting"
    >
      <div v-if="resetTarget" class="dialog-target">
        管理员：{{ displayText(resetTarget.nickname) }}（{{ displayText(resetTarget.phone) }}）
      </div>
      <el-form
        ref="resetFormRef"
        :model="resetForm"
        :rules="resetRules"
        label-width="96px"
        @submit.prevent
      >
        <el-form-item label="新密码" prop="newPassword">
          <el-input
            v-model="resetForm.newPassword"
            type="password"
            show-password
            maxlength="64"
            placeholder="8–64 位"
            autocomplete="new-password"
          />
        </el-form-item>
        <el-form-item label="确认新密码" prop="confirmPassword">
          <el-input
            v-model="resetForm.confirmPassword"
            type="password"
            show-password
            maxlength="64"
            placeholder="请再次输入新密码"
            autocomplete="new-password"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="resetSubmitting" @click="resetDialogVisible = false">
          取消
        </el-button>
        <el-button type="primary" :loading="resetSubmitting" @click="submitResetPassword">
          确认重置
        </el-button>
      </template>
    </el-dialog>

    <!-- 新建 / 编辑角色对话框 -->
    <el-dialog
      v-model="roleDialogVisible"
      :title="roleDialogTitle"
      width="640px"
      append-to-body
      :close-on-click-modal="false"
      :close-on-press-escape="!roleFormSubmitting"
      :show-close="!roleFormSubmitting"
    >
      <el-form
        ref="roleFormRef"
        :model="roleForm"
        :rules="roleRules"
        label-width="88px"
        @submit.prevent
      >
        <el-form-item label="角色名称" prop="name">
          <el-input
            v-model="roleForm.name"
            maxlength="50"
            show-word-limit
            placeholder="请输入角色名称"
          />
        </el-form-item>
        <el-form-item label="角色编码" prop="code">
          <el-input
            v-model="roleForm.code"
            maxlength="30"
            :disabled="roleDialogMode === 'edit'"
            placeholder="如 CONTENT_AUDITOR"
          />
          <div v-if="roleDialogMode === 'create'" class="form-hint">
            大写字母开头，仅含大写字母、数字与下划线，长度 2–30 位；创建后不可修改
          </div>
        </el-form-item>
        <el-form-item label="描述" prop="description">
          <el-input
            v-model="roleForm.description"
            type="textarea"
            :rows="2"
            maxlength="200"
            show-word-limit
            placeholder="角色职责说明（选填）"
          />
        </el-form-item>
        <el-form-item label="权限" prop="permissions">
          <div class="perm-groups">
            <template v-if="groupedPermissions.length > 0">
              <div v-for="group in groupedPermissions" :key="group.group" class="perm-group">
                <div class="perm-group-title">{{ group.group }}</div>
                <el-checkbox-group v-model="roleForm.permissions" class="perm-checkbox-group">
                  <el-checkbox v-for="def in group.items" :key="def.code" :value="def.code">
                    {{ def.name }}
                  </el-checkbox>
                </el-checkbox-group>
              </div>
            </template>
            <ZpyEmpty
              v-else
              :description="permissionsLoading ? '权限目录加载中…' : '权限目录暂不可用，请稍后重试'"
              compact
            />
          </div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="roleFormSubmitting" @click="roleDialogVisible = false">
          取消
        </el-button>
        <el-button type="primary" :loading="roleFormSubmitting" @click="submitRole">
          {{ roleDialogMode === 'create' ? '创建' : '保存' }}
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.filter-select {
  width: 140px;
}

.filter-input {
  width: 220px;
}

.data-table {
  width: 100%;
}

.role-cell {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}

.role-name {
  font-size: 13px;
  font-weight: 500;
  color: var(--zpy-ink);
}

.perm-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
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

.tooltip-wrap {
  display: inline-flex;
}

.dialog-target {
  margin-bottom: 16px;
  font-size: 13px;
  line-height: 1.6;
  color: var(--zpy-ink-2);
  word-break: break-word;
}

.form-control {
  width: 100%;
}

.form-hint {
  width: 100%;
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.5;
  color: var(--zpy-ink-3);
}

.perm-groups {
  width: 100%;
  padding: 12px 14px;
  background-color: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.perm-group + .perm-group {
  margin-top: 12px;
  padding-top: 12px;
  border-top: 1px dashed var(--zpy-line);
}

.perm-group-title {
  margin-bottom: 6px;
  font-size: 12px;
  font-weight: 500;
  color: var(--zpy-ink-3);
  letter-spacing: 0.04em;
}

.perm-checkbox-group {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 16px;
}
</style>
