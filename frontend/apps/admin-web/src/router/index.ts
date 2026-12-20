import { createRouter, createWebHistory } from 'vue-router';
import type { RouteRecordRaw } from 'vue-router';
import MainLayout from '../layouts/MainLayout.vue';
import PlaceholderPage from '../components/PlaceholderPage.vue';
import LoginView from '../views/LoginView.vue';

/**
 * 管理端路由表：与 PRD 8.3 页面清单一一对应（路径不得随意修改，要改先改 PRD）。
 * M0 阶段除登录页外均为占位页，占位页展示「页面建设中」+ 页面名 + PRD 需求编号。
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
        component: PlaceholderPage,
        props: { title: '认证审核列表', requirement: 'ADM-AUD-01' },
        meta: { title: '认证审核列表' },
      },
      {
        path: 'company-audits/:id',
        name: 'admin-company-audit-detail',
        component: PlaceholderPage,
        props: { title: '认证审核详情', requirement: 'ADM-AUD-02 / ADM-AUD-03 / ADM-AUD-04' },
        meta: { title: '认证审核详情' },
      },
      {
        path: 'content-reviews',
        name: 'admin-content-reviews',
        component: PlaceholderPage,
        props: { title: '内容风控队列', requirement: 'ADM-CRC-01 / ADM-CRC-02 / ADM-CRC-04' },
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

router.afterEach((to) => {
  const title = typeof to.meta.title === 'string' ? to.meta.title : '';
  document.title = title ? `${title} · 智聘云图管理端` : '智聘云图管理端';
});

export default router;
