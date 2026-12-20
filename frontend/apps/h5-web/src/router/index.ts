import { createRouter, createWebHistory } from 'vue-router';
import type { RouteRecordRaw } from 'vue-router';
import { clearAuth, getToken, getUser } from '@zpy/shared';
import type { UserRole } from '@zpy/shared';
import H5Layout from '../layouts/H5Layout.vue';
import LoginView from '../views/LoginView.vue';
import MeView from '../views/MeView.vue';
import HomeView from '../views/HomeView.vue';
import JobsView from '../views/JobsView.vue';
import JobDetailView from '../views/JobDetailView.vue';
import FavoritesView from '../views/FavoritesView.vue';
import CompanyView from '../views/CompanyView.vue';
import ResumeView from '../views/ResumeView.vue';
import ResumeUploadView from '../views/ResumeUploadView.vue';
import ResumeDiagnosisView from '../views/ResumeDiagnosisView.vue';
import ApplicationsView from '../views/ApplicationsView.vue';
import ApplicationDetailView from '../views/ApplicationDetailView.vue';
import InterviewsView from '../views/InterviewsView.vue';
import InterviewSessionView from '../views/InterviewSessionView.vue';
import OfferDetailView from '../views/OfferDetailView.vue';
import OffersView from '../views/OffersView.vue';
import ChatView from '../views/ChatView.vue';
import MessagesView from '../views/MessagesView.vue';
import AssistantView from '../views/AssistantView.vue';
import FairsView from '../views/FairsView.vue';
import FairDetailView from '../views/FairDetailView.vue';

/** 本端允许的角色：应聘端仅 SEEKER 可登录（ACC-03 三端角色隔离） */
const EXPECTED_ROLE: UserRole = 'SEEKER';
/** 本端登录页 / 首页路径（与 PRD 8.2 一一对应） */
const LOGIN_PATH = '/h5/login';
const HOME_PATH = '/h5';

/**
 * 应聘端 H5 路由表：与 PRD 8.2 页面清单一一对应（路径不得随意修改，要改先改 PRD）。
 * M1：首页推荐、职位搜索/详情、企业主页、在线简历编辑/附件解析/AI 诊断、投递记录/详情、消息中心；
 * M2：面试邀约、AI 面试房间、Offer 详情、沟通聊天（`/h5/chat/:conversationId`）；
 * M3：求职助手（`/h5/assistant`）、招聘会列表/详情（`/h5/fairs`、`/h5/fairs/:id`）；
 * M4：我的收藏（`/h5/favorites`，收藏职位列表）。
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
        component: HomeView,
        meta: { title: '首页' },
      },
      {
        path: 'jobs',
        name: 'h5-jobs',
        component: JobsView,
        meta: { title: '职位搜索' },
      },
      {
        path: 'jobs/:id',
        name: 'h5-job-detail',
        component: JobDetailView,
        meta: { title: '职位详情' },
      },
      {
        path: 'favorites',
        name: 'h5-favorites',
        component: FavoritesView,
        meta: { title: '我的收藏' },
      },
      {
        path: 'companies/:id',
        name: 'h5-company-detail',
        component: CompanyView,
        meta: { title: '企业主页' },
      },
      {
        path: 'resume',
        name: 'h5-resume',
        component: ResumeView,
        meta: { title: '我的简历' },
      },
      {
        path: 'resume/upload',
        name: 'h5-resume-upload',
        component: ResumeUploadView,
        meta: { title: '附件解析' },
      },
      {
        path: 'resume/diagnosis',
        name: 'h5-resume-diagnosis',
        component: ResumeDiagnosisView,
        meta: { title: 'AI 简历诊断' },
      },
      {
        path: 'applications',
        name: 'h5-applications',
        component: ApplicationsView,
        meta: { title: '投递记录' },
      },
      {
        path: 'applications/:id',
        name: 'h5-application-detail',
        component: ApplicationDetailView,
        meta: { title: '投递详情' },
      },
      {
        path: 'interviews',
        name: 'h5-interviews',
        component: InterviewsView,
        meta: { title: '面试邀约' },
      },
      {
        path: 'interviews/:id/session',
        name: 'h5-interview-session',
        component: InterviewSessionView,
        meta: { title: 'AI 面试房间' },
      },
      {
        path: 'offers',
        name: 'h5-offers',
        component: OffersView,
        meta: { title: '我的 Offer' },
      },
      {
        path: 'offers/:id',
        name: 'h5-offer-detail',
        component: OfferDetailView,
        meta: { title: 'Offer 详情' },
      },
      {
        path: 'chat/:conversationId',
        name: 'h5-chat',
        component: ChatView,
        meta: { title: '沟通' },
      },
      {
        path: 'fairs',
        name: 'h5-fairs',
        component: FairsView,
        meta: { title: '招聘会' },
      },
      {
        path: 'fairs/:id',
        name: 'h5-fair-detail',
        component: FairDetailView,
        meta: { title: '招聘会详情' },
      },
      {
        path: 'assistant',
        name: 'h5-assistant',
        component: AssistantView,
        meta: { title: '求职助手' },
      },
      {
        path: 'messages',
        name: 'h5-messages',
        component: MessagesView,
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
