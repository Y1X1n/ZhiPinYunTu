import { createRouter, createWebHistory } from 'vue-router';
import type { RouteRecordRaw } from 'vue-router';
import { clearAuth, getToken, getUser } from '@zpy/shared';
import type { UserRole } from '@zpy/shared';
import H5Layout from '../layouts/H5Layout.vue';
import PlaceholderPage from '../components/PlaceholderPage.vue';
import LoginView from '../views/LoginView.vue';
import MeView from '../views/MeView.vue';

/** 本端允许的角色：应聘端仅 SEEKER 可登录（ACC-03 三端角色隔离） */
const EXPECTED_ROLE: UserRole = 'SEEKER';
/** 本端登录页 / 首页路径（与 PRD 8.2 一一对应） */
const LOGIN_PATH = '/h5/login';
const HOME_PATH = '/h5';

/**
 * 应聘端 H5 路由表：与 PRD 8.2 页面清单一一对应（路径不得随意修改，要改先改 PRD）。
 * M0 阶段除登录页外均为占位页，占位页展示「页面建设中」+ 页面名 + PRD 需求编号。
 */
const routes: RouteRecordRaw[] = [
  {
    path: '/',
    redirect: '/h5',
  },
  {
    path: '/h5/login',
    name: 'h5-login',
    component: LoginView,
    meta: { title: '登录 / 注册' },
  },
  {
    path: '/h5',
    component: H5Layout,
    children: [
      {
        path: '',
        name: 'h5-home',
        component: PlaceholderPage,
        props: { title: '首页', requirement: 'JS-JOB-01 / JS-JOB-02' },
        meta: { title: '首页' },
      },
      {
        path: 'jobs',
        name: 'h5-jobs',
        component: PlaceholderPage,
        props: { title: '职位搜索', requirement: 'JS-JOB-01' },
        meta: { title: '职位搜索' },
      },
      {
        path: 'jobs/:id',
        name: 'h5-job-detail',
        component: PlaceholderPage,
        props: { title: '职位详情', requirement: 'JS-JOB-03 / JS-JOB-04' },
        meta: { title: '职位详情' },
      },
      {
        path: 'companies/:id',
        name: 'h5-company-detail',
        component: PlaceholderPage,
        props: { title: '企业主页', requirement: 'JS-JOB-06' },
        meta: { title: '企业主页' },
      },
      {
        path: 'resume',
        name: 'h5-resume',
        component: PlaceholderPage,
        props: { title: '我的简历', requirement: 'JS-RES-01' },
        meta: { title: '我的简历' },
      },
      {
        path: 'resume/upload',
        name: 'h5-resume-upload',
        component: PlaceholderPage,
        props: { title: '附件解析', requirement: 'JS-RES-02' },
        meta: { title: '附件解析' },
      },
      {
        path: 'resume/diagnosis',
        name: 'h5-resume-diagnosis',
        component: PlaceholderPage,
        props: { title: 'AI 简历诊断', requirement: 'JS-RES-03' },
        meta: { title: 'AI 简历诊断' },
      },
      {
        path: 'applications',
        name: 'h5-applications',
        component: PlaceholderPage,
        props: { title: '投递记录', requirement: 'JS-JOB-05' },
        meta: { title: '投递记录' },
      },
      {
        path: 'applications/:id',
        name: 'h5-application-detail',
        component: PlaceholderPage,
        props: { title: '投递详情', requirement: 'JS-JOB-05' },
        meta: { title: '投递详情' },
      },
      {
        path: 'interviews',
        name: 'h5-interviews',
        component: PlaceholderPage,
        props: { title: '面试邀约', requirement: 'JS-INT-01' },
        meta: { title: '面试邀约' },
      },
      {
        path: 'interviews/:id/session',
        name: 'h5-interview-session',
        component: PlaceholderPage,
        props: { title: 'AI 面试房间', requirement: 'JS-INT-02 / JS-INT-03 / JS-INT-04' },
        meta: { title: 'AI 面试房间' },
      },
      {
        path: 'offers/:id',
        name: 'h5-offer-detail',
        component: PlaceholderPage,
        props: { title: 'Offer 详情', requirement: 'JS-OFF-01 / JS-OFF-02' },
        meta: { title: 'Offer 详情' },
      },
      {
        path: 'assistant',
        name: 'h5-assistant',
        component: PlaceholderPage,
        props: { title: '求职助手', requirement: 'JS-QA-01 / JS-QA-02 / JS-QA-03' },
        meta: { title: '求职助手' },
      },
      {
        path: 'messages',
        name: 'h5-messages',
        component: PlaceholderPage,
        props: { title: '消息中心', requirement: 'NTF-01' },
        meta: { title: '消息中心' },
      },
      {
        path: 'me',
        name: 'h5-me',
        component: MeView,
        meta: { title: '我的' },
      },
    ],
  },
  {
    path: '/:pathMatch(.*)*',
    redirect: '/h5',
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
  document.title = title ? `${title} · 智聘云图` : '智聘云图';
});

export default router;
