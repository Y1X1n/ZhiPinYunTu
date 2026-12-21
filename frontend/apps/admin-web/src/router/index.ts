import { createRouter, createWebHistory } from 'vue-router';
import type { RouteRecordRaw } from 'vue-router';
import { clearAuth, getToken, getUser } from '@zpy/shared';
import type { UserRole } from '@zpy/shared';
import MainLayout from '../layouts/MainLayout.vue';
import LoginView from '../views/LoginView.vue';
import CompanyAuditListView from '../views/CompanyAuditListView.vue';
import CompanyAuditDetailView from '../views/CompanyAuditDetailView.vue';
import ContentReviewView from '../views/ContentReviewView.vue';
import DashboardView from '../views/DashboardView.vue';
import FairsView from '../views/FairsView.vue';
import ReportsView from '../views/ReportsView.vue';
import UsersView from '../views/UsersView.vue';
import AnalyticsView from '../views/AnalyticsView.vue';
import LogsView from '../views/LogsView.vue';
import AdminRolesView from '../views/AdminRolesView.vue';
import SystemSettingsView from '../views/SystemSettingsView.vue';
import {
  ADMIN_MENU_ITEMS,
  hasAdminPermission,
  loadAdminMe,
} from '../utils/adminPermissions';

declare module 'vue-router' {
  interface RouteMeta {
    /** 页面标题（用于顶栏与 document.title） */
    title?: string;
    /** 访问该路由所需权限点（M7_CONTRACTS §0.1）；缺省表示仅需已登录 ADMIN */
    perm?: string;
  }
}

/** 本端允许的角色：管理端仅 ADMIN 可登录（ACC-03 三端角色隔离） */
const EXPECTED_ROLE: UserRole = 'ADMIN';
/** 本端登录页 / 首页路径（与 PRD 8.3 一一对应） */
const LOGIN_PATH = '/admin/login';
const HOME_PATH = '/admin/dashboard';

/**
 * 管理端路由表：与 PRD 8.3 页面清单一一对应（路径不得随意修改，要改先改 PRD）。
 * M1/M2 已实现：登录页、企业认证审核（列表 / 详情）、职位内容风控队列；
 * M3 已实现：数据总览、招聘会管理、举报处理、用户管理、数据分析；
 * M4 已实现：操作日志（操作日志聚合 + 中枢任务观测）；
 * M7 已实现：管理员与角色（RBAC）、系统配置（数据字典 / 公告管理 / 风控规则）。
 * 各业务路由 `meta.perm` 对应 M7_CONTRACTS §0.1 权限点，由全局守卫校验。
 */
const routes: RouteRecordRaw[] = [
  {
    path: '/',
    redirect: '/admin/dashboard',
  },
  {
    path: '/admin/login',
    name: 'admin-login',
    component: LoginView,
    meta: { title: '管理员登录' },
  },
  {
    path: '/admin',
    component: MainLayout,
    redirect: '/admin/dashboard',
    children: [
      {
        path: 'dashboard',
        name: 'admin-dashboard',
        component: DashboardView,
        meta: { title: '数据总览', perm: 'dashboard:view' },
      },
      {
        path: 'company-audits',
        name: 'admin-company-audits',
        component: CompanyAuditListView,
        meta: { title: '认证审核列表', perm: 'audit:company' },
      },
      {
        path: 'company-audits/:id',
        name: 'admin-company-audit-detail',
        component: CompanyAuditDetailView,
        meta: { title: '认证审核详情', perm: 'audit:company' },
      },
      {
        path: 'content-reviews',
        name: 'admin-content-reviews',
        component: ContentReviewView,
        meta: { title: '内容风控队列', perm: 'review:content' },
      },
      {
        path: 'reports',
        name: 'admin-reports',
        component: ReportsView,
        meta: { title: '举报处理', perm: 'report:handle' },
      },
      {
        path: 'users',
        name: 'admin-users',
        component: UsersView,
        meta: { title: '用户管理', perm: 'user:manage' },
      },
      {
        path: 'roles',
        name: 'admin-roles',
        component: AdminRolesView,
        meta: { title: '管理员与角色', perm: 'admin:manage' },
      },
      {
        path: 'fairs',
        name: 'admin-fairs',
        component: FairsView,
        meta: { title: '招聘会管理', perm: 'fair:manage' },
      },
      {
        path: 'analytics',
        name: 'admin-analytics',
        component: AnalyticsView,
        meta: { title: '数据报表', perm: 'analytics:view' },
      },
      {
        path: 'logs',
        name: 'admin-logs',
        component: LogsView,
        meta: { title: '操作日志', perm: 'log:view' },
      },
      {
        path: 'settings',
        name: 'admin-settings',
        component: SystemSettingsView,
        meta: { title: '系统配置', perm: 'system:manage' },
      },
    ],
  },
  {
    path: '/:pathMatch(.*)*',
    redirect: '/admin/dashboard',
  },
];

const router = createRouter({
  history: createWebHistory(),
  routes,
  scrollBehavior: () => ({ top: 0 }),
});

/**
 * 路由守卫（ACC-02 / ACC-03 三端角色隔离 + M7_CONTRACTS §5.1 权限点）：
 * - 未登录（无 token 或 user 缺失 / 非法）访问非登录页 → 重定向本端登录页并带 redirect；
 * - 已登录（token 且 user 角色匹配）访问登录页 → 重定向本端首页；
 * - 本地角色与本端不匹配 → 清除登录态并回登录页；
 * - 进入 /admin/**（非登录页）前确保 `loadAdminMe()` 完成；
 *   目标路由带 `meta.perm` 且当前管理员无该权限 → 重定向到第一个有权限的菜单路由
 *   （顺序同菜单）；无可访问路由时留在 /admin/dashboard，由页面报错（避免循环重定向）；
 * - 401 / 20001 由 request 层清除登录态，本守卫检测到 token 被清除后回登录页。
 */
router.beforeEach(async (to) => {
  const token = getToken();
  const user = getUser();
  const authenticated = Boolean(token && user && user.role === EXPECTED_ROLE);

  if (to.path === LOGIN_PATH) {
    if (authenticated) {
      return HOME_PATH;
    }
    if (token || user) {
      // 残留无效凭据或异端角色登录态：清除后停留在登录页
      clearAuth();
    }
    return true;
  }

  if (!token || !user) {
    if (token || user) {
      clearAuth();
    }
    return { path: LOGIN_PATH, query: { redirect: to.fullPath } };
  }

  if (user.role !== EXPECTED_ROLE) {
    clearAuth();
    return { path: LOGIN_PATH, query: { redirect: to.fullPath } };
  }

  if (to.path === '/admin' || to.path.startsWith('/admin/')) {
    await loadAdminMe();
    if (!getToken()) {
      // /me 返回未登录（token 已失效并被 request 层清除）：回登录页
      return { path: LOGIN_PATH, query: { redirect: to.fullPath } };
    }
    const required = to.meta.perm;
    if (required && !hasAdminPermission(required)) {
      const fallback = ADMIN_MENU_ITEMS.find((item) => hasAdminPermission(item.perm));
      if (fallback) {
        if (fallback.path !== to.path) {
          return { path: fallback.path, replace: true };
        }
        return true;
      }
      // 无任何可访问菜单：留在数据总览，由页面展示接口错误（无权限 20003）
      if (to.path !== HOME_PATH) {
        return { path: HOME_PATH, replace: true };
      }
    }
  }

  return true;
});

router.afterEach((to) => {
  const title = typeof to.meta.title === 'string' ? to.meta.title : '';
  document.title = title ? `${title} · 智聘云图管理端` : '智聘云图管理端';
});

export default router;
