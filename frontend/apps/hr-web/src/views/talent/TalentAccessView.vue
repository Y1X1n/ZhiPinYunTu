<script setup lang="ts">
import { computed, nextTick, onMounted, reactive, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import type { FormInstance, FormRules } from 'element-plus';
import type { OrgTreeNode, TalentMemberRoleRow } from '../../api/talentMember';
import {
  createTalentMemberRole,
  deleteTalentMemberRole,
  getOrgTree,
  listTalentMembers,
  updateTalentMemberRole,
} from '../../api/talentMember';
import { useTalentStore } from '../../stores/talent';
import { errMessage } from '../../components/talent/kb/kbMeta';

interface RoleOption {
  value: string;
  label: string;
  tagType: 'primary' | 'warning' | 'info' | 'success';
  desc: string;
}

const ROLE_OPTIONS: RoleOption[] = [
  { value: 'HR_MANAGER', label: '人力资源管理人员', tagType: 'primary', desc: '盘点批次管理、发展建议、知识规则维护与角色指派（按授权权限点）' },
  { value: 'BIZ_MANAGER', label: '业务管理者', tagType: 'warning', desc: '管辖本部门及下级部门数据，必须指定管辖部门 scopeOrgId' },
  { value: 'INTERVIEWER', label: '面试官 / 员工', tagType: 'info', desc: '参与本人对练；绑定员工档案后可填报本人发展意愿' },
  { value: 'REVIEWER', label: '盘点复核审批人', tagType: 'success', desc: '盘点批次复核与审批（强制禁自审）' },
];

const ROLE_MAP: Record<string, RoleOption> = Object.fromEntries(ROLE_OPTIONS.map((r) => [r.value, r]));

function roleLabel(code: string): string {
  return ROLE_MAP[code]?.label ?? code;
}

function roleTagType(code: string): 'primary' | 'warning' | 'info' | 'success' {
  return ROLE_MAP[code]?.tagType ?? 'info';
}

/** 23 个人才域权限点目录（与 TalentPermissionCatalog 及 PRD §2.3 一一对应，静态文案常量） */
const PERMISSION_CATALOG: Array<{ code: string; label: string; group: string }> = [
  { code: 'coach:dashboard', label: '人才工作台查看', group: '工作台' },
  { code: 'coach:practice', label: '创建与参与本人对练', group: '识人对练' },
  { code: 'coach:view_self', label: '查看本人对练会话与报告', group: '识人对练' },
  { code: 'coach:review_org', label: '查看本部门管辖员工对练报告', group: '识人对练' },
  { code: 'coach:review_all', label: '查看全公司对练报告', group: '识人对练' },
  { code: 'coach:review_feedback', label: '对 AI 反馈写复核意见', group: '识人对练' },
  { code: 'kb:view', label: '查看已发布知识与规则版本', group: '知识与规则' },
  { code: 'kb:manage', label: '编辑知识与规则草稿、试检索/试跑', group: '知识与规则' },
  { code: 'kb:publish', label: '发布知识与规则新版本', group: '知识与规则' },
  { code: 'inv:view', label: '查看授权范围内盘点批次/异常/分布', group: '人才盘点' },
  { code: 'inv:import', label: '上传盘点材料/载入受控测试包/重跑规则', group: '人才盘点' },
  { code: 'inv:calibrate', label: '补充依据、校准草稿、确认 WARNING 说明', group: '人才盘点' },
  { code: 'inv:submit', label: '提交审批/撤回待审批批次', group: '人才盘点' },
  { code: 'inv:approve', label: '审批通过/驳回盘点批次（禁自审）', group: '人才盘点' },
  { code: 'inv:export', label: '导出授权范围规则统计与异常明细 CSV', group: '人才盘点' },
  { code: 'dev:view', label: '查看授权范围员工发展证据与计划', group: '员工发展' },
  { code: 'dev:wish_self', label: '填报/修改本人发展意愿、查看已共享建议与反馈', group: '员工发展' },
  { code: 'dev:wish_view', label: '查看授权范围员工的发展意愿', group: '员工发展' },
  { code: 'dev:draft', label: '触发生成 AI 建议草稿、编辑建议、维护沟通纪要', group: '员工发展' },
  { code: 'dev:confirm', label: '确认建议稿定稿并共享给员工用于沟通', group: '员工发展' },
  { code: 'dev:export', label: '导出发展沟通纪要', group: '员工发展' },
  { code: 'talent:member_manage', label: '指派本租户业务角色、部门范围与员工档案绑定', group: '权限与审计' },
  { code: 'talent:audit_view', label: '查看本租户人才域操作审计流水', group: '权限与审计' },
];

const PERMISSION_LABEL_MAP: Record<string, string> = Object.fromEntries(
  PERMISSION_CATALOG.map((p) => [p.code, p.label]),
);

function permLabel(code: string): string {
  return PERMISSION_LABEL_MAP[code] ?? code;
}

const talentStore = useTalentStore();
const canManage = computed(() => talentStore.hasPerm('talent:member_manage'));

/* ------------------------------ 组织树拍平 ------------------------------ */

interface FlatOrgNode {
  id: number;
  label: string;
  orgName: string;
  depth: number;
}

const orgTreeRaw = ref<OrgTreeNode[]>([]);
const orgLoading = ref(false);
const orgError = ref('');

const flatOrgOptions = computed<FlatOrgNode[]>(() => {
  const out: FlatOrgNode[] = [];
  const visited = new Set<number>();
  const walk = (nodes: OrgTreeNode[], depth: number) => {
    if (depth > 20) return;
    for (const node of nodes) {
      if (visited.has(node.id)) continue;
      visited.add(node.id);
      const indent = depth > 0 ? `${'　'.repeat(depth)}└ ` : '';
      out.push({
        id: node.id,
        label: `${indent}${node.orgName}${node.orgCode ? `（${node.orgCode}）` : ''}`,
        orgName: node.orgName,
        depth,
      });
      if (Array.isArray(node.children) && node.children.length) {
        walk(node.children, depth + 1);
      }
    }
  };
  walk(orgTreeRaw.value, 0);
  return out;
});

async function loadOrgTree(): Promise<void> {
  orgLoading.value = true;
  orgError.value = '';
  try {
    orgTreeRaw.value = await getOrgTree();
  } catch (err) {
    orgTreeRaw.value = [];
    orgError.value = errMessage(err, '组织部门树加载失败');
  } finally {
    orgLoading.value = false;
  }
}

/* ------------------------------ 成员角色分页表格 ------------------------------ */

const rows = ref<TalentMemberRoleRow[]>([]);
const total = ref(0);
const page = ref(1);
const pageSize = ref(20);
const loading = ref(true);
const loadError = ref('');
const pageActionError = ref('');

const keyword = ref('');
const roleFilter = ref('');
const enabledFilter = ref('');

const displayedRows = computed<TalentMemberRoleRow[]>(() =>
  rows.value.filter((row) => {
    if (roleFilter.value && row.roleCode !== roleFilter.value) return false;
    if (enabledFilter.value === 'true' && !row.enabled) return false;
    if (enabledFilter.value === 'false' && row.enabled) return false;
    return true;
  }),
);

async function loadMembers(silent = false): Promise<void> {
  if (!silent) loading.value = true;
  loadError.value = '';
  pageActionError.value = '';
  try {
    const params: Record<string, string | number | undefined> = {
      page: page.value,
      pageSize: pageSize.value,
    };
    const kw = keyword.value.trim();
    if (kw) params.keyword = kw;
    if (roleFilter.value) params.roleCode = roleFilter.value;
    if (enabledFilter.value) params.enabled = enabledFilter.value;
    const res = await listTalentMembers(params);
    rows.value = Array.isArray(res?.items) ? res.items : [];
    total.value = Number(res?.total ?? rows.value.length) || 0;
  } catch (err) {
    const msg = errMessage(err, '成员角色列表加载失败');
    if (silent && rows.value.length) {
      pageActionError.value = msg;
    } else {
      loadError.value = msg;
      rows.value = [];
      total.value = 0;
    }
  } finally {
    loading.value = false;
  }
}

function onSearch(): void {
  page.value = 1;
  void loadMembers();
}

function onResetFilters(): void {
  keyword.value = '';
  roleFilter.value = '';
  enabledFilter.value = '';
  page.value = 1;
  void loadMembers();
}

function onPageChange(nextPage: number): void {
  page.value = nextPage;
  void loadMembers();
}

function onPageSizeChange(nextSize: number): void {
  pageSize.value = nextSize;
  page.value = 1;
  void loadMembers();
}

function employeeBindingText(row: TalentMemberRoleRow): string {
  if (row.employeeNo && row.employeeId !== null && row.employeeId !== undefined) {
    return `${row.employeeNo}（ID ${row.employeeId}）`;
  }
  if (row.employeeNo) return String(row.employeeNo);
  if (row.employeeId !== null && row.employeeId !== undefined) return `员工 ID ${row.employeeId}`;
  return '';
}

function scopeText(row: TalentMemberRoleRow): string {
  if (row.scopeOrgName) return row.scopeOrgName;
  if (row.scopeOrgId !== null && row.scopeOrgId !== undefined) {
    const found = flatOrgOptions.value.find((o) => o.id === row.scopeOrgId);
    return found ? found.orgName : `部门 ID ${row.scopeOrgId}`;
  }
  return '全公司';
}

function rowExtraPerms(row: TalentMemberRoleRow): string[] {
  return Array.isArray(row.extraPermissions) ? row.extraPermissions.filter(Boolean) : [];
}

/* ------------------------------ 启停与移除 ------------------------------ */

const togglingIds = ref<number[]>([]);
const removingId = ref<number | null>(null);

async function onToggleEnabled(row: TalentMemberRoleRow, val: boolean | string | number): Promise<void> {
  const nextEnabled = Boolean(val);
  if (togglingIds.value.includes(row.id)) return;
  togglingIds.value = [...togglingIds.value, row.id];
  pageActionError.value = '';
  try {
    await updateTalentMemberRole(row.id, {
      userId: row.userId,
      roleCode: row.roleCode,
      scopeOrgId: row.scopeOrgId,
      employeeId: row.employeeId,
      extraPermissions: rowExtraPerms(row),
      enabled: nextEnabled,
      expectedVersion: row.version,
    });
    ElMessage.success(nextEnabled ? '已启用该业务角色，下一次请求立即生效' : '已停用该业务角色，下一次请求立即生效');
  } catch (err) {
    const msg = errMessage(err, '启停角色失败');
    pageActionError.value = msg;
    ElMessage.error(msg);
  } finally {
    togglingIds.value = togglingIds.value.filter((id) => id !== row.id);
    await loadMembers(true);
  }
}

async function onRemoveRow(row: TalentMemberRoleRow): Promise<void> {
  if (removingId.value !== null) return;
  const who = row.nickname || `用户 ${row.userId}`;
  try {
    await ElMessageBox.confirm(
      `确定移除「${who}」的「${roleLabel(row.roleCode)}」角色指派吗？移除将停用该角色记录（保留历史审计追溯），该用户下一次请求即按剩余角色计算权限。`,
      '移除业务角色',
      { type: 'warning', confirmButtonText: '确认移除', cancelButtonText: '取消', closeOnClickModal: false },
    );
  } catch {
    return;
  }
  removingId.value = row.id;
  pageActionError.value = '';
  try {
    await deleteTalentMemberRole(row.id, row.version);
    ElMessage.success('已移除该业务角色');
    if (displayedRows.value.length === 1 && page.value > 1) {
      page.value -= 1;
    }
  } catch (err) {
    const msg = errMessage(err, '移除角色失败');
    pageActionError.value = msg;
    ElMessage.error(msg);
  } finally {
    removingId.value = null;
    await loadMembers(true);
  }
}

/* ------------------------------ 新增 / 编辑弹窗 ------------------------------ */

const dialogVisible = ref(false);
const dialogMode = ref<'create' | 'edit'>('create');
const editingRow = ref<TalentMemberRoleRow | null>(null);
const dialogSaving = ref(false);
const dialogError = ref('');
const formRef = ref<FormInstance>();

const editForm = reactive({
  userId: undefined as number | undefined,
  roleCode: 'INTERVIEWER',
  scopeOrgId: undefined as number | undefined,
  employeeId: undefined as number | undefined,
  extraPermissions: [] as string[],
  enabled: true,
});

const formRules: FormRules = {
  userId: [
    {
      required: true,
      validator: (_rule, value, callback) => {
        if (typeof value !== 'number' || !Number.isFinite(value) || value <= 0) {
          callback(new Error('请填写有效的用户 ID（正整数 uid）'));
        } else {
          callback();
        }
      },
      trigger: 'blur',
    },
  ],
  roleCode: [{ required: true, message: '请选择业务角色', trigger: 'change' }],
  scopeOrgId: [
    {
      validator: (_rule, value, callback) => {
        if (editForm.roleCode === 'BIZ_MANAGER' && (value === undefined || value === null || value === '')) {
          callback(new Error('业务管理者（BIZ_MANAGER）必须指定管辖部门'));
        } else {
          callback();
        }
      },
      trigger: 'change',
    },
  ],
};

function openCreateDialog(): void {
  dialogMode.value = 'create';
  editingRow.value = null;
  editForm.userId = undefined;
  editForm.roleCode = 'INTERVIEWER';
  editForm.scopeOrgId = undefined;
  editForm.employeeId = undefined;
  editForm.extraPermissions = [];
  editForm.enabled = true;
  dialogError.value = '';
  dialogVisible.value = true;
  void nextTick(() => formRef.value?.clearValidate());
  if (!orgTreeRaw.value.length && !orgLoading.value) void loadOrgTree();
}

function openEditDialog(row: TalentMemberRoleRow): void {
  dialogMode.value = 'edit';
  editingRow.value = row;
  editForm.userId = row.userId;
  editForm.roleCode = row.roleCode;
  editForm.scopeOrgId = row.scopeOrgId ?? undefined;
  editForm.employeeId = row.employeeId ?? undefined;
  editForm.extraPermissions = rowExtraPerms(row);
  editForm.enabled = row.enabled;
  dialogError.value = '';
  dialogVisible.value = true;
  void nextTick(() => formRef.value?.clearValidate());
  if (!orgTreeRaw.value.length && !orgLoading.value) void loadOrgTree();
}

function onRoleCodeChange(): void {
  void nextTick(() => formRef.value?.validateField('scopeOrgId').catch(() => undefined));
}

async function onSubmitDialog(): Promise<void> {
  if (dialogSaving.value) return;
  if (!formRef.value) return;
  try {
    await formRef.value.validate();
  } catch {
    return;
  }
  if (typeof editForm.userId !== 'number' || editForm.userId <= 0) {
    ElMessage.warning('请填写有效的用户 ID');
    return;
  }

  dialogSaving.value = true;
  dialogError.value = '';
  try {
    const body: Record<string, unknown> = {
      userId: editForm.userId,
      roleCode: editForm.roleCode,
      scopeOrgId: editForm.scopeOrgId ?? null,
      employeeId: editForm.employeeId ?? null,
      extraPermissions: [...editForm.extraPermissions],
      enabled: editForm.enabled,
    };
    if (dialogMode.value === 'edit' && editingRow.value) {
      await updateTalentMemberRole(editingRow.value.id, {
        ...body,
        expectedVersion: editingRow.value.version,
      });
      ElMessage.success('业务角色已更新，下一次请求实时生效');
    } else {
      await createTalentMemberRole(body);
      ElMessage.success('已新增业务角色指派');
    }
    dialogVisible.value = false;
    await loadMembers(true);
  } catch (err) {
    // 43103 范围不匹配 / 43104 员工绑定冲突 / 43105 最后管理员保护 / 40004 并发冲突：展示 err.message
    const msg = errMessage(err, '保存业务角色失败');
    dialogError.value = msg;
    ElMessage.error(msg);
  } finally {
    dialogSaving.value = false;
  }
}

onMounted(async () => {
  if (!talentStore.loaded) {
    await talentStore.load();
  }
  await Promise.all([loadMembers(), loadOrgTree()]);
});
</script>

<template>
  <section class="talent-access-view talent-view-root page-stage">
    <div class="page-head">
      <div class="page-head-main">
        <div class="zpy-eyebrow access-eyebrow">权限治理 · 业务子角色与数据范围</div>
        <h1 class="page-head-title zpy-display">业务角色与数据权限</h1>
        <p class="page-head-desc">
          按行管理企业成员的人才业务子角色、管辖部门范围、员工档案绑定与附加权限点（同一用户可拥有多行角色，权限取并集）。
        </p>
      </div>
      <div class="page-head-side">
        <el-button
          v-if="canManage"
          type="primary"
          data-testid="member-add-btn"
          class="member-add-btn"
          @click="openCreateDialog"
        >
          + 新增角色指派
        </el-button>
      </div>
    </div>

    <el-alert
      type="info"
      show-icon
      :closable="false"
      class="security-banner"
      title="此处仅管理人才业务子角色与数据范围，不修改平台管理员（ADMIN）权限"
      description="业务子角色与部门范围每次请求实时查库生效，撤权立即生效、无需退出重登；不影响平台 ADMIN 账号权限。系统强制保护最后一位企业所有者的管理角色（43105），并防止员工档案重复绑定（43104）。"
      data-testid="access-security-banner"
    />

    <el-card shadow="never" class="filter-card section-card">
      <div class="filter-bar">
        <div class="filter-left">
          <el-input
            v-model="keyword"
            clearable
            placeholder="搜索昵称 / 手机号 / 用户关键词"
            class="keyword-input"
            @keyup.enter="onSearch"
            @clear="onSearch"
          />
          <el-select v-model="roleFilter" clearable placeholder="全部业务角色" class="role-filter-select">
            <el-option v-for="r in ROLE_OPTIONS" :key="r.value" :label="r.label" :value="r.value" />
          </el-select>
          <el-select v-model="enabledFilter" clearable placeholder="全部启停状态" class="enabled-filter-select">
            <el-option label="仅启用" value="true" />
            <el-option label="仅停用" value="false" />
          </el-select>
          <el-button type="primary" plain :loading="loading" data-testid="member-search-btn" @click="onSearch">查询</el-button>
          <el-button @click="onResetFilters">重置</el-button>
        </div>
        <div class="filter-meta">
          共 <strong class="zpy-num">{{ total }}</strong> 条角色记录
          <el-button text size="small" :loading="loading" class="refresh-btn" @click="loadMembers()">刷新</el-button>
        </div>
      </div>

      <el-alert
        v-if="!canManage"
        type="warning"
        show-icon
        :closable="false"
        title="当前账号未持有 talent:member_manage 权限，表格操作按钮已隐藏；无权限调用后端将返回 20003"
        class="perm-tip-alert"
      />

      <el-alert
        v-if="pageActionError && !loadError"
        type="error"
        show-icon
        closable
        :title="pageActionError"
        class="page-action-alert"
        data-testid="member-action-error"
        @close="pageActionError = ''"
      />

      <div v-if="loadError" class="access-load-error">
        <el-alert type="error" :title="loadError" show-icon :closable="false" data-testid="member-list-error">
          <template #default>
            <div class="alert-retry-bar">
              <span>可重新拉取成员角色分页列表</span>
              <el-button size="small" :loading="loading" data-testid="member-retry-btn" @click="loadMembers()">重试</el-button>
            </div>
          </template>
        </el-alert>
      </div>

      <template v-else>
        <el-table
          v-loading="loading"
          :data="displayedRows"
          row-key="id"
          class="member-role-table"
          data-testid="member-role-table"
        >
          <el-table-column label="用户 ID" width="95">
            <template #default="{ row }">
              <span class="zpy-num">{{ row.userId }}</span>
            </template>
          </el-table-column>

          <el-table-column label="成员昵称 / 脱敏手机号" min-width="170">
            <template #default="{ row }">
              <div class="member-cell">
                <span class="member-nickname">{{ row.nickname || `用户 ${row.userId}` }}</span>
                <span class="member-phone zpy-num">{{ row.phoneMasked || '-' }}</span>
              </div>
            </template>
          </el-table-column>

          <el-table-column label="业务角色" min-width="165">
            <template #default="{ row }">
              <div class="role-cell">
                <el-tag size="small" :type="roleTagType(row.roleCode)" effect="light">{{ roleLabel(row.roleCode) }}</el-tag>
                <span class="role-code-sub zpy-num">{{ row.roleCode }}</span>
              </div>
            </template>
          </el-table-column>

          <el-table-column label="数据范围部门" min-width="145">
            <template #default="{ row }">
              <el-tag
                v-if="row.roleCode === 'BIZ_MANAGER' && row.scopeOrgId == null"
                size="small"
                type="danger"
                effect="plain"
              >
                未指定部门（异常）
              </el-tag>
              <span v-else :class="{ 'scope-all-text': !row.scopeOrgId }">{{ scopeText(row) }}</span>
            </template>
          </el-table-column>

          <el-table-column label="绑定员工档案" min-width="155">
            <template #default="{ row }">
              <span v-if="employeeBindingText(row)" class="employee-bind-text">{{ employeeBindingText(row) }}</span>
              <span v-else class="muted-text">未绑定</span>
            </template>
          </el-table-column>

          <el-table-column label="附加权限点 extraPermissions" min-width="230">
            <template #default="{ row }">
              <div v-if="rowExtraPerms(row).length" class="extra-perm-chips">
                <el-tag
                  v-for="code in rowExtraPerms(row)"
                  :key="code"
                  size="small"
                  type="primary"
                  effect="plain"
                  class="perm-chip"
                  :title="code"
                >
                  <span class="perm-chip-inner">
                    <span class="perm-chip-label">{{ permLabel(code) }}</span>
                    <span class="perm-chip-code zpy-num">{{ code }}</span>
                  </span>
                </el-tag>
              </div>
              <span v-else class="muted-text">无附加权限</span>
            </template>
          </el-table-column>

          <el-table-column label="启用状态" width="120" align="center">
            <template #default="{ row }">
              <div class="enabled-cell">
                <el-switch
                  v-if="canManage"
                  :model-value="Boolean(row.enabled)"
                  :disabled="togglingIds.includes(row.id)"
                  :data-testid="`member-toggle-${row.id}`"
                  class="member-toggle-switch"
                  @change="onToggleEnabled(row, $event)"
                />
                <span v-else class="muted-text">{{ row.enabled ? '启用' : '停用' }}</span>
                <span v-if="canManage" class="enabled-label" :class="{ off: !row.enabled }">
                  {{ row.enabled ? '启用' : '停用' }}
                </span>
              </div>
            </template>
          </el-table-column>

          <el-table-column v-if="canManage" label="操作" width="160" fixed="right">
            <template #default="{ row }">
              <div class="row-actions">
                <el-button
                  size="small"
                  link
                  type="primary"
                  class="member-edit-btn"
                  :data-testid="`member-edit-${row.id}`"
                  @click="openEditDialog(row)"
                >
                  编辑
                </el-button>
                <el-button
                  size="small"
                  link
                  type="danger"
                  class="member-remove-btn"
                  :loading="removingId === row.id"
                  :data-testid="`member-remove-${row.id}`"
                  @click="onRemoveRow(row)"
                >
                  移除
                </el-button>
              </div>
            </template>
          </el-table-column>

          <template #empty>
            <el-empty
              :description="keyword || roleFilter || enabledFilter ? '没有符合当前筛选条件的业务角色记录' : '暂无人才业务角色指派记录，点击右上角「新增角色指派」添加'"
              :image-size="90"
            >
              <el-button v-if="canManage && !keyword && !roleFilter && !enabledFilter" type="primary" plain @click="openCreateDialog">
                新增角色指派
              </el-button>
            </el-empty>
          </template>
        </el-table>

        <div class="pagination-bar">
          <el-pagination
            v-model:current-page="page"
            v-model:page-size="pageSize"
            :total="total"
            :page-sizes="[10, 20, 50, 100]"
            layout="total, sizes, prev, pager, next, jumper"
            background
            @current-change="onPageChange"
            @size-change="onPageSizeChange"
          />
        </div>
      </template>
    </el-card>

    <!-- 新增 / 编辑业务角色弹窗 -->
    <el-dialog
      v-model="dialogVisible"
      :title="dialogMode === 'edit' ? `编辑业务角色（记录 ID ${editingRow?.id}）` : '新增业务角色指派'"
      width="600px"
      class="member-role-dialog"
      data-testid="member-role-dialog"
    >
      <el-alert
        v-if="dialogError"
        type="error"
        :title="dialogError"
        show-icon
        closable
        class="dialog-error-alert"
        data-testid="member-dialog-error"
        @close="dialogError = ''"
      />

      <el-form
        ref="formRef"
        :model="editForm"
        :rules="formRules"
        label-position="top"
        @submit.prevent="onSubmitDialog"
      >
        <div class="form-grid two-col">
          <el-form-item label="用户 ID userId" prop="userId" required>
            <el-input-number
              v-model="editForm.userId"
              :min="1"
              :disabled="dialogMode === 'edit'"
              controls-position="right"
              placeholder="请输入用户 ID"
              class="full-width"
              data-testid="member-userid-input"
            />
            <div class="field-hint">请填本企业成员的用户 ID（uid，纯数字）；需已是本企业成员</div>
          </el-form-item>

          <el-form-item label="业务角色 roleCode" prop="roleCode" required>
            <el-select v-model="editForm.roleCode" class="full-width" data-testid="member-rolecode-select" @change="onRoleCodeChange">
              <el-option v-for="r in ROLE_OPTIONS" :key="r.value" :label="`${r.label}（${r.value}）`" :value="r.value" />
            </el-select>
            <div class="field-hint">{{ ROLE_MAP[editForm.roleCode]?.desc ?? '选择业务子角色' }}</div>
          </el-form-item>
        </div>

        <el-form-item
          :label="editForm.roleCode === 'BIZ_MANAGER' ? '管辖部门 scopeOrgId（BIZ_MANAGER 必选）' : '管辖部门 scopeOrgId（选填，默认全公司）'"
          prop="scopeOrgId"
          :required="editForm.roleCode === 'BIZ_MANAGER'"
        >
          <el-select
            v-model="editForm.scopeOrgId"
            filterable
            clearable
            :loading="orgLoading"
            :placeholder="editForm.roleCode === 'BIZ_MANAGER' ? '请选择管辖部门（必选）' : '不选则视为全公司范围'"
            class="full-width"
            data-testid="member-scopeorg-select"
          >
            <el-option v-for="org in flatOrgOptions" :key="org.id" :label="org.label" :value="org.id" />
          </el-select>
          <div v-if="orgError" class="org-error-line">
            <span>{{ orgError }}</span>
            <el-button size="small" link type="primary" :loading="orgLoading" @click="loadOrgTree">重试加载部门</el-button>
          </div>
          <div v-else class="field-hint">部门范围包含所选部门及其全部下级部门（ORG_TREE），每次请求实时查库计算</div>
        </el-form-item>

        <el-form-item label="绑定员工档案 ID employeeId（选填）" prop="employeeId">
          <el-input-number
            v-model="editForm.employeeId"
            :min="1"
            controls-position="right"
            placeholder="留空表示不绑定员工档案"
            class="full-width"
            data-testid="member-employeeid-input"
          />
          <div class="field-hint highlight-hint">
            员工档案 ID（talent_employees.id），绑定后该账号可在「我的发展意愿」本人填报；已被他人绑定的员工档案会返回冲突提示（43104）
          </div>
        </el-form-item>

        <el-form-item label="附加权限点 extraPermissions（仅限 23 个权限点目录）" prop="extraPermissions">
          <el-select
            v-model="editForm.extraPermissions"
            multiple
            filterable
            clearable
            collapse-tags
            collapse-tags-tooltip
            :max-collapse-tags="4"
            placeholder="选择角色默认权限之外的附加权限点（如 inv:approve）"
            class="full-width"
            data-testid="member-extraperms-select"
          >
            <el-option
              v-for="perm in PERMISSION_CATALOG"
              :key="perm.code"
              :label="perm.label"
              :value="perm.code"
            >
              <div class="perm-option">
                <span class="perm-option-label">{{ perm.label }}</span>
                <span class="perm-option-code zpy-num">{{ perm.code }}</span>
              </div>
            </el-option>
          </el-select>
          <div class="field-hint">按角色授予主权限；跨职责授权（如给业务管理者额外加 inv:approve）在此勾选，权限取并集</div>
        </el-form-item>

        <el-form-item label="是否启用 enabled">
          <el-switch v-model="editForm.enabled" active-text="启用" inactive-text="停用" data-testid="member-enabled-switch" />
        </el-form-item>
      </el-form>

      <template #footer>
        <el-button :disabled="dialogSaving" @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="dialogSaving" data-testid="member-dialog-submit" @click="onSubmitDialog">
          {{ dialogMode === 'edit' ? '保存修改' : '确认指派' }}
        </el-button>
      </template>
    </el-dialog>
  </section>
</template>

<style scoped>
.access-eyebrow {
  margin-bottom: 4px;
}

.security-banner {
  margin-bottom: 16px;
  align-items: flex-start;
}

.filter-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.filter-left {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}

.keyword-input {
  width: 240px;
}

.role-filter-select {
  width: 185px;
}

.enabled-filter-select {
  width: 145px;
}

.filter-meta {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12.5px;
  color: var(--zpy-ink-3);
}

.perm-tip-alert,
.page-action-alert {
  margin-top: 12px;
}

.access-load-error {
  margin-top: 14px;
}

.alert-retry-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
  gap: 12px;
}

.member-role-table {
  margin-top: 14px;
}

.member-cell {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.member-nickname {
  font-weight: 500;
  color: var(--zpy-ink);
}

.member-phone {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.role-cell {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 3px;
}

.role-code-sub {
  font-size: 11px;
  color: var(--zpy-ink-3);
}

.scope-all-text {
  color: var(--zpy-ink-2);
}

.employee-bind-text {
  font-size: 12.5px;
  color: var(--zpy-ink);
}

.muted-text {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.extra-perm-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}

.perm-chip {
  height: auto;
  padding-top: 2px;
  padding-bottom: 2px;
}

.perm-chip-inner {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  line-height: 1.35;
}

.perm-chip-label {
  font-size: 12px;
}

.perm-chip-code {
  font-size: 10.5px;
  opacity: 0.8;
}

.enabled-cell {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
}

.enabled-label {
  font-size: 12px;
  color: var(--zpy-success);
}

.enabled-label.off {
  color: var(--zpy-ink-3);
}

.row-actions {
  display: flex;
  align-items: center;
  gap: 4px;
}

.row-actions .el-button + .el-button {
  margin-left: 0;
}

.member-role-dialog .full-width,
.full-width {
  width: 100%;
}

.form-grid {
  display: grid;
  gap: 0 16px;
}

.form-grid.two-col {
  grid-template-columns: repeat(2, minmax(0, 1fr));
}

.field-hint {
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.5;
  color: var(--zpy-ink-3);
}

.highlight-hint {
  color: var(--zpy-ink-2);
}

.org-error-line {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-top: 4px;
  font-size: 12px;
  color: var(--zpy-danger);
}

.perm-option {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.perm-option-label {
  color: var(--zpy-ink);
}

.perm-option-code {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.dialog-error-alert {
  margin-bottom: 14px;
}

@media (max-width: 680px) {
  .form-grid.two-col {
    grid-template-columns: 1fr;
  }
}
</style>
