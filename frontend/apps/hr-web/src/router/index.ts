import { createRouter, createWebHistory } from 'vue-router';
import type { RouteRecordRaw } from 'vue-router';
import { clearAuth, getToken, getUser } from '@zpy/shared';
import type { UserRole } from '@zpy/shared';
import MainLayout from '../layouts/MainLayout.vue';
import PlaceholderPage from '../components/PlaceholderPage.vue';
import LoginView from '../views/LoginView.vue';
import OnboardingView from '../views/OnboardingView.vue';
import DashboardView from '../views/DashboardView.vue';
import JobListView from '../views/JobListView.vue';
import JobEditView from '../views/JobEditView.vue';
import CandidateListView from '../views/CandidateListView.vue';
import CandidateDetailView from '../views/CandidateDetailView.vue';

/** 本端允许的角色：招聘端仅 HR 可登录（ACC-03 三端角色隔离） */
const EXPECTED_ROLE: UserRole = 'HR';
/** 本端登录页 / 首页路径（与 PRD 8.1 一一对应） */
const LOGIN_PATH = '/login';
const HOME_PATH = '/dashboard';

/**
 * 招聘端路由表：与 PRD 8.1 页面清单一一对应（路径不得随意修改，要改先改 PRD）。
 * M1 已接入真实接口：/dashboard、/onboarding、/jobs、/jobs/new、/jobs/:id/edit、/candidates、
 * /candidates/:applicationId；其余页面保留占位页（展示「页面建设中」+ 页面名 + PRD 需求编号）。
 */
const routes: RouteRecordRaw[] = [
  {
    path: '/login',
    name: 'login',
    component: LoginView,
    meta: { title: '登录 / 注册' },
  },
  {
    path: '/',
    component: MainLayout,
    redirect: '/dashboard',
    children: [
      {
        path: 'onboarding',
        name: 'onboarding',
        component: OnboardingView,
        meta: { title: '企业认证' },
      },
      {
        path: 'dashboard',
        name: 'dashboard',
        component: DashboardView,
        meta: { title: '工作台' },
      },
      {
        path: 'company',
        name: 'company',
        component: PlaceholderPage,
        props: { title: '企业主页管理', requirement: 'HR-ENT-04' },
        meta: { title: '企业主页管理' },
      },
      {
        path: 'jobs',
        name: 'jobs',
        component: JobListView,
        meta: { title: '职位管理' },
      },
      {
        path: 'jobs/new',
        name: 'job-create',
        component: JobEditView,
        meta: { title: '新建职位' },
      },
      {
        path: 'jobs/:id/edit',
        name: 'job-edit',
        component: JobEditView,
        meta: { title: '编辑职位' },
      },
      {
        path: 'candidates',
        name: 'candidates',
        component: CandidateListView,
        meta: { title: '候选人' },
      },
      {
        path: 'candidates/:applicationId',
        name: 'candidate-detail',
        component: CandidateDetailView,
        meta: { title: '候选人详情' },
      },
      {
        path: 'messages',
        name: 'messages',
        component: PlaceholderPage,
        props: { title: '消息 / 沟通', requirement: 'HR-CAND-05 / NTF-01' },
        meta: { title: '消息 / 沟通' },
      },
      {
        path: 'interviews',
        name: 'interviews',
        component: PlaceholderPage,
        props: { title: '面试管理', requirement: 'HR-INT-01 / HR-INT-02 / HR-INT-04 / HR-INT-05' },
        meta: { title: '面试管理' },
      },
      {
        path: 'interviews/:id/report',
        name: 'interview-report',
        component: PlaceholderPage,
        props: { title: '面试报告', requirement: 'HR-INT-03' },
        meta: { title: '面试报告' },
      },
      {
        path: 'offers',
        name: 'offers',
        component: PlaceholderPage,
        props: {
          title: 'Offer 管理',
          requirement: 'HR-DEC-01 / HR-DEC-02 / HR-DEC-03 / HR-DEC-04 / HR-DEC-05',
        },
        meta: { title: 'Offer 管理' },
      },
      {
        path: 'fairs',
        name: 'fairs',
        component: PlaceholderPage,
        props: { title: '招聘会', requirement: 'HR-FAIR-01 / HR-FAIR-02 / HR-FAIR-03' },
        meta: { title: '招聘会' },
      },
      {
        path: 'analytics',
        name: 'analytics',
        component: PlaceholderPage,
        props: { title: '数据统计', requirement: 'HR-ANA-01 / HR-ANA-02 / HR-ANA-03' },
        meta: { title: '数据统计' },
      },
      {
        path: 'settings',
        name: 'settings',
        component: PlaceholderPage,
        props: { title: '账号设置', requirement: 'ACC-04 / HR-ENT-05' },
        meta: { title: '账号设置' },
      },
    ],
  },
  {
    path: '/:pathMatch(.*)*',
    redirect: '/dashboard',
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
  document.title = title ? `${title} · 智聘云图招聘端` : '智聘云图招聘端';
});

export default router;
