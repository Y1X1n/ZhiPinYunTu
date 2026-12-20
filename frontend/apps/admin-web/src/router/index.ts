import { createRouter, createWebHistory } from 'vue-router';
import type { RouteRecordRaw } from 'vue-router';
import { clearAuth, getToken, getUser } from '@zpy/shared';
import type { UserRole } from '@zpy/shared';
import MainLayout from '../layouts/MainLayout.vue';
import PlaceholderPage from '../components/PlaceholderPage.vue';
import LoginView from '../views/LoginView.vue';
import CompanyAuditListView from '../views/CompanyAuditListView.vue';
import CompanyAuditDetailView from '../views/CompanyAuditDetailView.vue';
import ContentReviewView from '../views/ContentReviewView.vue';

/** 本端允许的角色：管理端仅 ADMIN 可登录（ACC-03 三端角色隔离） */
const EXPECTED_ROLE: UserRole = 'ADMIN';
/** 本端登录页 / 首页路径（与 PRD 8.3 一一对应） */
const LOGIN_PATH = '/admin/login';
const HOME_PATH = '/admin/dashboard';

/**
 * 管理端路由表：与 PRD 8.3 页面清单一一对应（路径不得随意修改，要改先改 PRD）。
 * M1 已实现：登录页、企业认证审核（列表 / 详情）、职位内容风控队列；
 * 其余页面保留 M0 占位页（展示「页面建设中」+ 页面名 + PRD 需求编号）。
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
        component: PlaceholderPage,
        props: { title: '数据总览', requirement: 'ADM-ANA-01' },
        meta: { title: '数据总览' },
      },
      {
        path: 'company-audits',
        name: 'admin-company-audits',
        component: CompanyAuditListView,
        meta: { title: '认证审核列表' },
      },
      {
        path: 'company-audits/:id',
        name: 'admin-company-audit-detail',
        component: CompanyAuditDetailView,
        meta: { title: '认证审核详情' },
      },
      {
        path: 'content-reviews',
        name: 'admin-content-reviews',
        component: ContentReviewView,
        meta: { title: '内容风控队列' },
      },
      {
        path: 'reports',
        name: 'admin-reports',
        component: PlaceholderPage,
        props: { title: '举报处理', requirement: 'ADM-CRC-03' },
        meta: { title: '举报处理' },
      },
      {
        path: 'users',
        name: 'admin-users',
        component: PlaceholderPage,
        props: { title: '用户管理', requirement: 'ADM-USR-01 / ADM-USR-04' },
        meta: { title: '用户管理' },
      },
      {
        path: 'roles',
        name: 'admin-roles',
        component: PlaceholderPage,
        props: { title: '管理员与角色', requirement: 'ADM-USR-02 / ADM-USR-03' },
        meta: { title: '管理员与角色' },
      },
      {
        path: 'fairs',
        name: 'admin-fairs',
        component: PlaceholderPage,
        props: { title: '招聘会管理', requirement: 'ADM-FAIR-01 / ADM-FAIR-02 / ADM-FAIR-03' },
        meta: { title: '招聘会管理' },
      },
      {
        path: 'analytics',
        name: 'admin-analytics',
        component: PlaceholderPage,
        props: { title: '数据报表', requirement: 'ADM-ANA-01 / ADM-ANA-02 / ADM-ANA-03' },
        meta: { title: '数据报表' },
      },
      {
        path: 'logs',
        name: 'admin-logs',
        component: PlaceholderPage,
        props: { title: '操作日志', requirement: 'ADM-SYS-03' },
        meta: { title: '操作日志' },
      },
      {
        path: 'settings',
        name: 'admin-settings',
        component: PlaceholderPage,
        props: { title: '系统配置', requirement: 'ADM-SYS-01 / ADM-SYS-02 / ADM-SYS-04' },
        meta: { title: '系统配置' },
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
 * 路由守卫（ACC-02 / ACC-03 三端角色隔离）：
 * - 未登录（无 token 或 user 缺失 / 非法）访问非登录页 → 重定向本端登录页并带 redirect；
 * - 已登录（token 且 user 角色匹配）访问登录页 → 重定向本端首页；
 * - 本地角色与本端不匹配 → 清除登录态并回登录页；
 * - 仅读本地存储、不发起网络请求；401 / 20001 由 request 层清除登录态，由随后的导航或刷新触发本守卫。
 */
router.beforeEach((to) => {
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

  return true;
});

router.afterEach((to) => {
  const title = typeof to.meta.title === 'string' ? to.meta.title : '';
  document.title = title ? `${title} · 智聘云图管理端` : '智聘云图管理端';
});

export default router;
