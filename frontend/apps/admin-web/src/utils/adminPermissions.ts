import { reactive } from 'vue';
import { ApiError, getToken } from '@zpy/shared';
import { fetchAdminMe } from '../api/rbac';
import type { AdminMe } from '../api/rbac';

/**
 * 管理端权限与菜单（M7_CONTRACTS §0.1、§5.1）：
 * - `adminMe`：当前管理员（GET /api/user/admin/me），reactive；
 * - `loadAdminMe(force?)`：模块级缓存 + 并发去重；失败时记录错误并置空权限（不自动重试，避免死循环）；
 * - `hasAdminPermission(code)`：`permissions` 含 `*` 或 code 时返回 true；未加载时返回 false；
 * - `resetAdminMe()`：退出登录 / token 失效后清空缓存。
 * 菜单顺序即路由守卫回退顺序（首个有权限的菜单路由）。
 */

export interface AdminMenuItem {
  path: string;
  title: string;
  /** 访问该菜单 / 路由所需权限点（§0.1） */
  perm: string;
}

export interface AdminMenuGroup {
  label: string;
  items: AdminMenuItem[];
}

/** 侧栏菜单分组与权限点（顺序即守卫回退顺序） */
export const ADMIN_MENU_GROUPS: AdminMenuGroup[] = [
  {
    label: '总览',
    items: [
      { path: '/admin/dashboard', title: '数据总览', perm: 'dashboard:view' },
      { path: '/admin/analytics', title: '数据报表', perm: 'analytics:view' },
    ],
  },
  {
    label: '审核与风控',
    items: [
      { path: '/admin/company-audits', title: '认证审核', perm: 'audit:company' },
      { path: '/admin/content-reviews', title: '内容风控', perm: 'review:content' },
      { path: '/admin/reports', title: '举报处理', perm: 'report:handle' },
      { path: '/admin/fairs', title: '招聘会管理', perm: 'fair:manage' },
    ],
  },
  {
    label: '用户与系统',
    items: [
      { path: '/admin/users', title: '用户管理', perm: 'user:manage' },
      { path: '/admin/roles', title: '管理员与角色', perm: 'admin:manage' },
      { path: '/admin/logs', title: '操作日志', perm: 'log:view' },
      { path: '/admin/settings', title: '系统配置', perm: 'system:manage' },
    ],
  },
];

/** 扁平菜单项（顺序同菜单展示顺序，供路由守卫回退使用） */
export const ADMIN_MENU_ITEMS: AdminMenuItem[] = ADMIN_MENU_GROUPS.flatMap(
  (group) => group.items,
);

/** 当前管理员信息（未加载时为空默认值，id=0 不与任何真实账号匹配） */
export const adminMe = reactive<AdminMe>({
  id: 0,
  phone: '',
  nickname: null,
  status: '',
  roleId: null,
  roleCode: null,
  roleName: null,
  builtin: false,
  permissions: [],
});

/** 加载状态（供布局在加载完成前展示占位，避免闪出全部菜单） */
export const adminMeState = reactive({
  loaded: false,
  loading: false,
  error: '',
});

let loadedToken: string | null = null;
let cachedMe: AdminMe | null = null;
let pending: Promise<AdminMe | null> | null = null;

function snapshot(me: AdminMe): AdminMe {
  return {
    id: typeof me.id === 'number' ? me.id : 0,
    phone: typeof me.phone === 'string' ? me.phone : '',
    nickname: typeof me.nickname === 'string' ? me.nickname : null,
    status: typeof me.status === 'string' ? me.status : '',
    roleId: typeof me.roleId === 'number' ? me.roleId : null,
    roleCode: typeof me.roleCode === 'string' ? me.roleCode : null,
    roleName: typeof me.roleName === 'string' ? me.roleName : null,
    builtin: Boolean(me.builtin),
    permissions: Array.isArray(me.permissions)
      ? me.permissions.filter((item): item is string => typeof item === 'string')
      : [],
  };
}

function applyAdminMe(next: AdminMe): void {
  adminMe.id = next.id;
  adminMe.phone = next.phone;
  adminMe.nickname = next.nickname;
  adminMe.status = next.status;
  adminMe.roleId = next.roleId;
  adminMe.roleCode = next.roleCode;
  adminMe.roleName = next.roleName;
  adminMe.builtin = next.builtin;
  adminMe.permissions = [...next.permissions];
}

/** 置空权限与身份（保留 loaded 标记，避免守卫反复触发） */
function clearAdminMeFields(): void {
  adminMe.id = 0;
  adminMe.phone = '';
  adminMe.nickname = null;
  adminMe.status = '';
  adminMe.roleId = null;
  adminMe.roleCode = null;
  adminMe.roleName = null;
  adminMe.builtin = false;
  adminMe.permissions = [];
}

/** 重置缓存（退出登录 / 登录态失效时调用） */
export function resetAdminMe(): void {
  clearAdminMeFields();
  adminMeState.loaded = false;
  adminMeState.loading = false;
  adminMeState.error = '';
  loadedToken = null;
  cachedMe = null;
  pending = null;
}

/**
 * 加载当前管理员信息：
 * - 已加载且 token 未变化时直接返回缓存；
 * - 并发调用复用同一请求；
 * - 失败时记录错误并置空权限（标记已加载，不自动重试，避免路由守卫死循环）。
 */
export function loadAdminMe(force = false): Promise<AdminMe | null> {
  const token = getToken();
  if (!token) {
    resetAdminMe();
    return Promise.resolve(null);
  }
  if (!force && adminMeState.loaded && loadedToken === token) {
    return Promise.resolve(cachedMe);
  }
  if (pending) {
    return pending;
  }
  adminMeState.loading = true;
  adminMeState.error = '';
  const request = (async (): Promise<AdminMe | null> => {
    try {
      const raw = await fetchAdminMe();
      const next = snapshot(raw);
      applyAdminMe(next);
      cachedMe = next;
      adminMeState.loaded = true;
      adminMeState.error = '';
      loadedToken = token;
      return next;
    } catch (err) {
      clearAdminMeFields();
      cachedMe = null;
      adminMeState.loaded = true;
      adminMeState.error = err instanceof ApiError ? err.message : '加载管理员权限失败';
      loadedToken = token;
      return null;
    } finally {
      adminMeState.loading = false;
      pending = null;
    }
  })();
  pending = request;
  return request;
}

/** 是否拥有某权限点：`permissions` 含 `*` 或 code；未加载 / 加载失败时返回 false */
export function hasAdminPermission(code: string): boolean {
  if (!code) {
    return true;
  }
  if (!adminMeState.loaded) {
    return false;
  }
  const permissions = adminMe.permissions;
  return permissions.includes('*') || permissions.includes(code);
}
