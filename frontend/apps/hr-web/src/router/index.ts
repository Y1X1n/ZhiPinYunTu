import { createRouter, createWebHistory } from 'vue-router';
import type { RouteRecordRaw } from 'vue-router';
import MainLayout from '../layouts/MainLayout.vue';
import PlaceholderPage from '../components/PlaceholderPage.vue';
import LoginView from '../views/LoginView.vue';

/**
 * 招聘端路由表：与 PRD 8.1 页面清单一一对应（路径不得随意修改，要改先改 PRD）。
 * M0 阶段除登录页外均为占位页，占位页展示「页面建设中」+ 页面名 + PRD 需求编号。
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
        component: PlaceholderPage,
        props: { title: '入驻认证', requirement: 'HR-ENT-01 / HR-ENT-02 / HR-ENT-03' },
        meta: { title: '入驻认证' },
      },
      {
        path: 'dashboard',
        name: 'dashboard',
        component: PlaceholderPage,
        props: { title: '工作台', requirement: 'HR-WS-01' },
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
        component: PlaceholderPage,
        props: { title: '职位列表', requirement: 'HR-JOB-04' },
        meta: { title: '职位列表' },
      },
      {
        path: 'jobs/new',
        name: 'job-create',
        component: PlaceholderPage,
        props: { title: '职位编辑', requirement: 'HR-JOB-01 / HR-JOB-02 / HR-JOB-03' },
        meta: { title: '职位编辑' },
      },
      {
        path: 'candidates',
        name: 'candidates',
        component: PlaceholderPage,
        props: { title: '候选人列表', requirement: 'HR-CAND-01 / HR-CAND-03 / HR-CAND-06 / HR-CAND-07' },
        meta: { title: '候选人列表' },
      },
      {
        path: 'candidates/:applicationId',
        name: 'candidate-detail',
        component: PlaceholderPage,
        props: { title: '候选人详情', requirement: 'HR-CAND-02 / HR-CAND-03 / HR-CAND-04' },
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

router.afterEach((to) => {
  const title = typeof to.meta.title === 'string' ? to.meta.title : '';
  document.title = title ? `${title} · 智聘云图招聘端` : '智聘云图招聘端';
});

export default router;
