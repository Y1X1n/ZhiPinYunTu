import { createRouter, createWebHistory } from 'vue-router';
import type { RouteRecordRaw } from 'vue-router';
import { clearAuth, getToken, getUser } from '@zpy/shared';
import type { UserRole } from '@zpy/shared';
import { canShowTalentMenuItem, TALENT_MENU_ITEMS, useTalentStore } from '../stores/talent';
import MainLayout from '../layouts/MainLayout.vue';
import LoginView from '../views/LoginView.vue';
import OnboardingView from '../views/OnboardingView.vue';
import DashboardView from '../views/DashboardView.vue';
import JobListView from '../views/JobListView.vue';
import JobEditView from '../views/JobEditView.vue';
import CandidateListView from '../views/CandidateListView.vue';
import CandidateDetailView from '../views/CandidateDetailView.vue';
import MessagesView from '../views/MessagesView.vue';
import InterviewListView from '../views/InterviewListView.vue';
import InterviewReportView from '../views/InterviewReportView.vue';
import OfferListView from '../views/OfferListView.vue';
import FairsView from '../views/FairsView.vue';
import AnalyticsView from '../views/AnalyticsView.vue';
import TalentSearchView from '../views/TalentSearchView.vue';
import MembersView from '../views/MembersView.vue';
import CompanyView from '../views/CompanyView.vue';
import SettingsView from '../views/SettingsView.vue';

/** 本端允许的角色：招聘端仅 HR 可登录（ACC-03 三端角色隔离） */
const EXPECTED_ROLE: UserRole = 'HR';
/** 本端登录页 / 首页路径（与 PRD 8.1 一一对应） */
const LOGIN_PATH = '/login';
const HOME_PATH = '/dashboard';

/**
 * 招聘端路由表：与 PRD 8.1 页面清单一一对应（路径不得随意修改，要改先改 PRD）。
 * M1 已接入：/dashboard、/onboarding、/jobs、/jobs/new、/jobs/:id/edit、/candidates、/candidates/:applicationId；
 * M2 已接入：/messages（沟通）、/interviews（面试管理）、/interviews/:id/report（面试报告）、/offers（Offer 管理）；
 * M3 已接入：/fairs（招聘会）、/analytics（招聘数据）；
 * M4 已接入：/talent（人才搜索）；
 * M5 已接入：/members（企业成员）；
 * M8 已接入：/company（企业主页管理）、/settings（账号设置）；
 * 全部页面均已接入真实功能，无占位页。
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
        path: 'members',
        name: 'members',
        component: MembersView,
        meta: { title: '企业成员' },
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
        component: CompanyView,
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
        path: 'talent',
        name: 'talent',
        component: TalentSearchView,
        meta: { title: '人才搜索' },
      },
      {
        path: 'messages',
        name: 'messages',
        component: MessagesView,
        meta: { title: '消息 / 沟通' },
      },
      {
        path: 'interviews',
        name: 'interviews',
        component: InterviewListView,
        meta: { title: '面试管理' },
      },
      {
        path: 'interviews/:id/report',
        name: 'interview-report',
        component: InterviewReportView,
        meta: { title: '面试报告' },
      },
      {
        path: 'offers',
        name: 'offers',
        component: OfferListView,
        meta: { title: 'Offer 管理' },
      },
      {
        path: 'fairs',
        name: 'fairs',
        component: FairsView,
        meta: { title: '招聘会' },
      },
      {
        path: 'analytics',
        name: 'analytics',
        component: AnalyticsView,
        meta: { title: '招聘数据' },
      },
      {
        path: 'settings',
        name: 'settings',
        component: SettingsView,
        meta: { title: '账号设置' },
      },
      { path: 'talent/dashboard', name: 'talent-dashboard', component: () => import('../views/talent/TalentDashboardView.vue'), meta: { title: '人才管理工作台', talentPerm: 'coach:dashboard' } },
      { path: 'talent/coach', name: 'talent-coach', component: () => import('../views/talent/CoachHallView.vue'), meta: { title: '识人对练大厅', talentPerm: 'coach:practice' } },
      { path: 'talent/coach/:id/session', name: 'talent-coach-session', component: () => import('../views/talent/CoachSessionView.vue'), meta: { title: '模拟面试对练室', talentPerm: 'coach:practice' } },
      { path: 'talent/coach/:id/report', name: 'talent-coach-report', component: () => import('../views/talent/CoachReportView.vue'), meta: { title: '对练反馈与回放', talentPerm: 'coach:view_self' } },
      { path: 'talent/inventory', name: 'talent-inventory', component: () => import('../views/talent/InventoryListView.vue'), meta: { title: '人才盘点批次', talentPerm: 'inv:view' } },
      { path: 'talent/inventory/:id/import', name: 'talent-inventory-import', component: () => import('../views/talent/InventoryImportView.vue'), meta: { title: '材料归集与规则检查', talentPerm: 'inv:view' } },
      { path: 'talent/inventory/:id/analysis', name: 'talent-inventory-analysis', component: () => import('../views/talent/InventoryAnalysisView.vue'), meta: { title: '人才分布与梯队分析', talentPerm: 'inv:view' } },
      { path: 'talent/inventory/:id/calibration', name: 'talent-inventory-calibration', component: () => import('../views/talent/InventoryCalibrationView.vue'), meta: { title: '人才盘点校准与审批', talentPerm: 'inv:view' } },
      { path: 'talent/development', name: 'talent-development', component: () => import('../views/talent/DevelopmentListView.vue'), meta: { title: '员工发展总览', talentPerm: 'dev:view' } },
      { path: 'talent/development/:employeeId', name: 'talent-development-detail', component: () => import('../views/talent/DevelopmentDetailView.vue'), meta: { title: '员工发展建议详情', talentPerm: 'dev:view' } },
      { path: 'talent/my-development', name: 'talent-my-development', component: () => import('../views/talent/MyDevelopmentView.vue'), meta: { title: '我的发展意愿与沟通', talentPerm: 'dev:wish_self' } },
      { path: 'talent/knowledge', name: 'talent-knowledge', component: () => import('../views/talent/KnowledgeBaseView.vue'), meta: { title: '知识与胜任锚点库', talentPerm: 'kb:view' } },
      { path: 'talent/rules', name: 'talent-rules', component: () => import('../views/talent/RulesConfigView.vue'), meta: { title: '规则参数配置', talentPerm: 'kb:view' } },
      { path: 'talent/access', name: 'talent-access', component: () => import('../views/talent/TalentAccessView.vue'), meta: { title: '业务角色与数据权限', talentPerm: 'talent:member_manage' } },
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

  if (to.path === '/talent' || to.path.startsWith('/talent/')) {
    const store = useTalentStore();
    const ctx = await store.load();
    if (!ctx) {
      return { path: '/dashboard', query: { talentUnavailable: '1' } };
    }
    const required = typeof to.meta.talentPerm === 'string' ? to.meta.talentPerm : '';
    const allowed = !required || ctx.permissions.includes(required);
    if (!allowed) {
      const first = TALENT_MENU_ITEMS.find((item) => canShowTalentMenuItem(item, ctx));
      return { path: first ? first.path : '/dashboard', replace: true };
    }
  }

  return true;
});

router.afterEach((to, from, failure) => {
  if (failure) return;
  const store = useTalentStore();
  const list = store.listReturn?.path;
  if (list && to.path !== list && !to.path.startsWith(`${list}/`)) store.listReturn = null;
  if (from.path !== to.path) document.querySelector('.layout-main')?.scrollTo(0, 0);
  const title = typeof to.meta.title === 'string' ? to.meta.title : '';
  const app = to.path.startsWith('/talent/') ? '智聘云图人才管理' : '智聘云图招聘端';
  document.title = title ? `${title} · ${app}` : app;
});

export default router;
