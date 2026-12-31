<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { provideLogoutCheck } from '../components/talent/useUnsavedChanges';
import { ElMessage } from 'element-plus';
import { clearAuth, getUser } from '@zpy/shared';
import { roleLabel as talentRoleLabel } from '../components/talent/coach/coachShared';
import { canShowTalentMenuItem, TALENT_MENU_ITEMS, useTalentStore } from '../stores/talent';

interface MenuItem {
  path: string;
  title: string;
}

interface MenuGroup {
  label: string;
  items: MenuItem[];
}

/** 侧栏分组（纯文字菜单，组标签用 .zpy-eyebrow） */
const menuGroups: MenuGroup[] = [
  {
    label: '概览',
    items: [
      { path: '/dashboard', title: '工作台' },
      { path: '/analytics', title: '招聘数据' },
    ],
  },
  {
    label: '招聘',
    items: [
      { path: '/jobs', title: '职位管理' },
      { path: '/candidates', title: '候选人' },
      { path: '/talent', title: '人才搜索' },
      { path: '/interviews', title: '面试管理' },
      { path: '/offers', title: 'Offer 管理' },
      { path: '/messages', title: '消息沟通' },
    ],
  },
  {
    label: '企业',
    items: [
      { path: '/onboarding', title: '企业认证' },
      { path: '/company', title: '企业主页' },
      { path: '/members', title: '企业成员' },
      { path: '/fairs', title: '招聘会' },
    ],
  },
];

/** 侧栏底部固定：账号设置 */
const footMenu: MenuItem[] = [{ path: '/settings', title: '账号设置' }];

const talentStore = useTalentStore();
const talentMenuGroups = computed<MenuGroup[]>(() => {
  const ctx = talentStore.context;
  if (!ctx) return [];
  const groups: MenuGroup[] = [];
  for (const item of TALENT_MENU_ITEMS) {
    if (!canShowTalentMenuItem(item, ctx)) continue;
    let g = groups.find((entry) => entry.label === item.group);
    if (!g) {
      g = { label: item.group, items: [] };
      groups.push(g);
    }
    g.items.push({ path: item.path, title: item.title });
  }
  return groups;
});
const talentMode = computed(() => route.path.startsWith('/talent/') && talentMenuGroups.value.length > 0);
const allVisibleGroups = computed(() => talentMode.value ? talentMenuGroups.value : [...talentMenuGroups.value, ...menuGroups]);
const allVisibleMenuItems = computed<MenuItem[]>(() => [
  ...talentMenuGroups.value.flatMap((g) => g.items),
  ...menuItems,
]);

const menuItems: MenuItem[] = [...menuGroups.flatMap((group) => group.items), ...footMenu];

const route = useRoute();
const router = useRouter();

// 顶栏展示的当前用户昵称 / 头像（登录 / 注册成功时由 setAuth 写入本地；账号设置更新后通过事件刷新）
const currentUser = ref(getUser());

function syncCurrentUser(): void {
  currentUser.value = getUser();
}

watch(
  () => route.fullPath,
  () => {
    syncCurrentUser();
    if (route.path === '/talent' || route.path.startsWith('/talent/')) {
      void talentStore.load();
    }
  },
  { immediate: true },
);

onMounted(() => {
  window.addEventListener('zpy:user-updated', syncCurrentUser);
});

onBeforeUnmount(() => {
  window.removeEventListener('zpy:user-updated', syncCurrentUser);
});

// 无昵称回退手机号
const nickname = computed(
  () => currentUser.value?.nickname || currentUser.value?.phone || '未登录',
);
const avatarText = computed(() => nickname.value.slice(0, 1));
const avatarUrl = computed(() => currentUser.value?.avatarUrl?.trim() || '');
const avatarBroken = ref(false);
const showAvatarImage = computed(() => avatarUrl.value.length > 0 && !avatarBroken.value);

watch(avatarUrl, () => {
  avatarBroken.value = false;
});

const ROLE_LABEL: Record<string, string> = {
  HR: '企业 HR',
  SEEKER: '求职者',
  ADMIN: '平台管理员',
};
const roleLabel = computed(() => {
  if (route.path.startsWith('/talent/') && talentStore.context?.roles.length) {
    return talentStore.context.roles.map(talentRoleLabel).join('、');
  }
  const role = currentUser.value?.role;
  if (!role) {
    return '未登录';
  }
  return ROLE_LABEL[role] ?? role;
});

// 退出登录（ACC-02）：清除本地 token / 用户信息并回到登录页
const canLogout = provideLogoutCheck();
async function onLogout(): Promise<void> {
  if (!await canLogout()) return;
  talentStore.clear();
  clearAuth();
  ElMessage.success('已退出登录');
  void router.replace('/login');
}

// 详情页 / 子页高亮所属菜单（取最长前缀匹配）
const activeMenu = computed(() => {
  const matched = allVisibleMenuItems.value
    .map((item) => item.path)
    .filter((path) => route.path === path || route.path.startsWith(`${path}/`))
    .sort((a, b) => b.length - a.length);
  return matched[0] ?? route.path;
});

const menuOpen = ref(false);
watch(() => route.path, () => { menuOpen.value = false; });
const pageTitle = computed(() => (typeof route.meta.title === 'string' ? route.meta.title : ''));
</script>

<template>
  <el-container class="layout" :class="{ 'menu-open': menuOpen }" @keydown.esc="menuOpen = false">
    <button v-if="menuOpen" type="button" class="menu-shade" aria-label="关闭导航" @click="menuOpen = false"></button>
    <el-aside id="main-navigation" width="232px" class="layout-aside">
      <div class="layout-brand">
        <span class="zpy-mark brand-mark" aria-hidden="true"></span>
        <span class="brand-name zpy-display">智聘云图</span>
        <span class="brand-role">{{ talentStore.context ? '人才工作台' : '招聘端' }}</span>
      </div>
      <nav class="layout-nav" aria-label="主导航">
        <section v-for="group in allVisibleGroups" :key="group.label" class="menu-group">
          <div class="menu-group-label zpy-eyebrow">{{ group.label }}</div>
          <el-menu :default-active="activeMenu" router class="layout-menu" @select="menuOpen = false">
            <el-menu-item v-for="item in group.items" :key="item.path" :index="item.path">
              {{ item.title }}
            </el-menu-item>
          </el-menu>
        </section>
        <details v-if="talentMode" class="recruiting">
          <summary>招聘与企业管理</summary>
          <el-menu :default-active="activeMenu" router class="layout-menu" @select="menuOpen = false">
            <el-menu-item v-for="item in menuGroups.flatMap(group => group.items)" :key="item.path" :index="item.path">
              {{ item.title }}
            </el-menu-item>
          </el-menu>
        </details>
        <div class="layout-nav-foot">
          <el-menu :default-active="activeMenu" router class="layout-menu" @select="menuOpen = false">
            <el-menu-item v-for="item in footMenu" :key="item.path" :index="item.path">
              {{ item.title }}
            </el-menu-item>
          </el-menu>
        </div>
      </nav>
    </el-aside>
    <el-container class="layout-body">
      <el-header class="layout-header" height="64px">
        <el-button class="menu-toggle" aria-controls="main-navigation" :aria-expanded="menuOpen" @click="menuOpen = !menuOpen">菜单</el-button>
        <span class="layout-title zpy-display">{{ pageTitle }}</span>
        <div class="layout-user">
          <span class="user-avatar" aria-hidden="true">
            <img
              v-if="showAvatarImage"
              :src="avatarUrl"
              alt=""
              class="user-avatar-img"
              @error="avatarBroken = true"
            />
            <template v-else>{{ avatarText }}</template>
          </span>
          <div class="user-meta">
            <span class="layout-nickname" :title="nickname">{{ nickname }}</span>
            <span class="user-role" :title="roleLabel">{{ roleLabel }}</span>
          </div>
          <el-button link class="logout-btn" @click="onLogout">退出登录</el-button>
        </div>
      </el-header>
      <el-main class="layout-main">
        <div class="page-stage" :class="{ 'talent-content': talentMode }">
          <router-view :key="route.path.startsWith('/talent/') ? route.path : undefined" />
        </div>
      </el-main>
    </el-container>
  </el-container>
</template>

<style scoped>
.layout {
  height: 100%;
  background-color: var(--zpy-paper);
}

.layout-aside {
  display: flex;
  flex-direction: column;
  width: 232px;
  background-color: var(--zpy-surface);
  border-right: 1px solid var(--zpy-line);
}

.layout-brand {
  display: flex;
  flex: none;
  align-items: center;
  gap: 10px;
  height: 64px;
  padding: 0 20px;
  white-space: nowrap;
  border-bottom: 1px solid var(--zpy-line);
}

.brand-mark {
  font-size: 24px;
  color: var(--zpy-accent);
}

.brand-name {
  font-size: 18px;
  line-height: 1;
  color: var(--zpy-ink);
}

.brand-role {
  padding: 2px 6px;
  margin-left: 2px;
  font-size: 11px;
  line-height: 1.4;
  color: var(--zpy-ink-3);
  background-color: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius-sm);
}

.layout-nav {
  display: flex;
  flex: 1;
  flex-direction: column;
  min-height: 0;
  padding: 12px 12px 16px;
  overflow-y: auto;
}

.menu-group {
  margin-bottom: 4px;
}

.menu-group-label {
  padding: 12px 12px 6px;
}

.layout-menu {
  padding: 0;
  background-color: transparent;
  border-right: none;
  --el-menu-bg-color: transparent;
  --el-menu-text-color: var(--zpy-ink-2);
  --el-menu-active-color: var(--zpy-accent);
  --el-menu-hover-bg-color: var(--zpy-surface-2);
  --el-menu-item-height: 38px;
  --el-menu-item-font-size: 14px;
  --el-menu-base-level-padding: 12px;
  --el-menu-level-padding: 12px;
}

.layout-menu :deep(.el-menu-item) {
  position: relative;
  height: 38px;
  margin-bottom: 2px;
  line-height: 38px;
  border-radius: 8px;
  transition:
    color var(--zpy-dur-fast) var(--zpy-ease),
    background-color var(--zpy-dur-fast) var(--zpy-ease);
}

.layout-menu :deep(.el-menu-item:hover) {
  color: var(--zpy-ink);
  background-color: var(--zpy-surface-2);
}

.layout-menu :deep(.el-menu-item.is-active) {
  font-weight: 500;
  color: var(--zpy-accent);
  background-color: var(--zpy-accent-soft);
}

.layout-menu :deep(.el-menu-item.is-active:hover) {
  background-color: var(--zpy-accent-soft);
}

.layout-menu :deep(.el-menu-item.is-active::before) {
  position: absolute;
  top: 8px;
  bottom: 8px;
  left: 0;
  width: 2px;
  content: '';
  background-color: var(--zpy-accent);
  border-radius: 1px;
}

.layout-nav-foot {
  padding-top: 12px;
  margin-top: auto;
  border-top: 1px solid var(--zpy-line);
}

.layout-body {
  min-width: 0;
}

.layout-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  height: 64px;
  padding: 0 32px;
  background-color: var(--zpy-surface);
  border-bottom: 1px solid var(--zpy-line);
}

.layout-title {
  overflow: hidden;
  font-size: 20px;
  line-height: 1.2;
  color: var(--zpy-ink);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.layout-user {
  display: flex;
  flex-shrink: 0;
  align-items: center;
  gap: 12px;
  min-width: 0;
}

.user-avatar {
  display: inline-flex;
  flex: none;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  overflow: hidden;
  font-size: 13px;
  font-weight: 500;
  color: var(--zpy-accent);
  background-color: var(--zpy-accent-soft);
  border-radius: 50%;
}

.user-avatar-img {
  display: block;
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.user-meta {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  min-width: 0;
  line-height: 1.3;
}

.layout-nickname {
  max-width: 140px;
  overflow: hidden;
  font-size: 13px;
  font-weight: 500;
  color: var(--zpy-ink);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.user-role {
  font-size: 11px;
  color: var(--zpy-ink-3);
  letter-spacing: 0.02em;
}

.layout-user .logout-btn {
  font-weight: 400;
  color: var(--zpy-ink-3);
}

.layout-user .logout-btn:hover {
  color: var(--zpy-accent);
}

.layout-main {
  padding: 24px 32px 32px;
  overflow-y: auto;
  background-color: var(--zpy-paper);
}

.page-stage {
  max-width: 1440px;
  margin: 0 auto;
}

@media (max-width: 1100px) {
  .layout-header {
    padding: 0 20px;
  }

  .layout-main {
    padding: 20px 20px 24px;
  }
}
.menu-toggle, .menu-shade { display: none; }
@media (max-width: 760px) {
  .menu-toggle { display: inline-flex; }
  .menu-shade { display: block; position: fixed; inset: 0; z-index: 1000; background: #14224255; border: none; }
  .layout-aside { display: none; position: fixed; inset: 0 auto 0 0; z-index: 1001; }
  .menu-open .layout-aside { display: flex; }
  .layout-body { min-width: 0; }
  .layout-main { padding: 10px; }
  .layout-header { padding: 0 12px; gap: 8px; }
  .layout-title { font-size: 16px; white-space: normal; }
  .user-avatar, .user-meta { display: none; }
}
.recruiting { border-top: 1px solid var(--zpy-line); margin: 12px 0 0; }
.recruiting summary { padding: 14px 10px; font-size: 14px; color: var(--zpy-ink-2); cursor: pointer; }
.layout-nav .menu-group { margin-bottom: 12px; }
.layout-nav .menu-group-label { color: var(--zpy-ink-2); }
.talent-content {
  --zpy-ink-3: #606775;
  --el-text-color-secondary: #606775;
  --el-text-color-placeholder: #666e7c;
}
</style>
