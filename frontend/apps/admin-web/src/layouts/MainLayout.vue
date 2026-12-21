<script setup lang="ts">
import { computed } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import { clearAuth, getUser } from '@zpy/shared';

interface MenuItem {
  path: string;
  title: string;
}

interface MenuGroup {
  label: string;
  items: MenuItem[];
}

/** 侧栏菜单分组（总览 / 审核与风控 / 用户与系统） */
const MENU_GROUPS: MenuGroup[] = [
  {
    label: '总览',
    items: [
      { path: '/admin/dashboard', title: '数据总览' },
      { path: '/admin/analytics', title: '数据报表' },
    ],
  },
  {
    label: '审核与风控',
    items: [
      { path: '/admin/company-audits', title: '认证审核' },
      { path: '/admin/content-reviews', title: '内容风控' },
      { path: '/admin/reports', title: '举报处理' },
      { path: '/admin/fairs', title: '招聘会管理' },
    ],
  },
  {
    label: '用户与系统',
    items: [
      { path: '/admin/users', title: '用户管理' },
      { path: '/admin/roles', title: '管理员与角色' },
      { path: '/admin/logs', title: '操作日志' },
      { path: '/admin/settings', title: '系统配置' },
    ],
  },
];

const menuItems: MenuItem[] = MENU_GROUPS.flatMap((group) => group.items);

const ROLE_LABELS: Record<string, string> = {
  ADMIN: '管理员',
  HR: '招聘方',
  SEEKER: '求职者',
};

const route = useRoute();
const router = useRouter();

// 顶栏展示的当前用户昵称（登录成功时由 setAuth 写入本地；无昵称回退手机号）
const currentUser = getUser();
const nickname = currentUser?.nickname || currentUser?.phone || '未登录';
const roleLabel = currentUser?.role ? ROLE_LABELS[currentUser.role] ?? currentUser.role : '未登录';

// 退出登录（ACC-02）：清除本地 token / 用户信息并回到登录页
function onLogout(): void {
  clearAuth();
  ElMessage.success('已退出登录');
  void router.replace('/admin/login');
}

// 详情页 / 子页高亮所属菜单（取最长前缀匹配）
const activeMenu = computed(() => {
  const matched = menuItems
    .map((item) => item.path)
    .filter((path) => route.path === path || route.path.startsWith(`${path}/`))
    .sort((a, b) => b.length - a.length);
  return matched[0] ?? route.path;
});

const pageTitle = computed(() => (typeof route.meta.title === 'string' ? route.meta.title : ''));

// 顶栏标题前的分组眉标（如「审核与风控 / 认证审核列表」）
const activeGroup = computed(() => {
  const group = MENU_GROUPS.find((item) => item.items.some((menu) => menu.path === activeMenu.value));
  return group?.label ?? '';
});
</script>

<template>
  <el-container class="layout">
    <el-aside width="232px" class="layout-aside">
      <router-link to="/admin/dashboard" class="layout-brand" aria-label="智聘云图管理端">
        <span class="zpy-mark brand-mark" aria-hidden="true" />
        <span class="brand-text">
          <span class="brand-name zpy-display">智聘云图</span>
          <span class="brand-sub">管理端</span>
        </span>
      </router-link>

      <nav class="layout-menu" aria-label="管理端导航">
        <div v-for="group in MENU_GROUPS" :key="group.label" class="menu-group">
          <div class="menu-group-label zpy-eyebrow">{{ group.label }}</div>
          <router-link
            v-for="item in group.items"
            :key="item.path"
            :to="item.path"
            class="menu-item"
            :class="{ 'is-active': activeMenu === item.path }"
          >
            {{ item.title }}
          </router-link>
        </div>
      </nav>
    </el-aside>

    <el-container class="layout-body">
      <el-header class="layout-header" height="64px">
        <div class="layout-title-wrap">
          <template v-if="activeGroup">
            <span class="layout-group zpy-eyebrow">{{ activeGroup }}</span>
            <span class="layout-slash" aria-hidden="true">/</span>
          </template>
          <span class="layout-title zpy-display">{{ pageTitle }}</span>
        </div>
        <div class="layout-user">
          <div class="layout-user-info">
            <span class="layout-nickname" :title="nickname">{{ nickname }}</span>
            <span class="layout-role">{{ roleLabel }}</span>
          </div>
          <span class="layout-user-divider" aria-hidden="true" />
          <button type="button" class="layout-logout" @click="onLogout">退出登录</button>
        </div>
      </el-header>
      <el-main class="layout-main">
        <router-view v-slot="{ Component }">
          <transition name="page-fade">
            <component :is="Component" />
          </transition>
        </router-view>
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
  flex: none;
  flex-direction: column;
  width: 232px;
  background-color: var(--zpy-surface);
  border-right: 1px solid var(--zpy-line);
}

.layout-brand {
  display: flex;
  align-items: center;
  gap: 10px;
  height: 64px;
  padding: 0 20px;
  text-decoration: none;
  border-bottom: 1px solid var(--zpy-line);
}

.brand-mark {
  font-size: 26px;
  line-height: 1;
  color: var(--zpy-accent);
}

.brand-text {
  display: flex;
  flex-direction: column;
  gap: 1px;
  min-width: 0;
}

.brand-name {
  font-size: 18px;
  line-height: 1.25;
  color: var(--zpy-ink);
  letter-spacing: 0.06em;
  white-space: nowrap;
}

.brand-sub {
  font-size: 11px;
  line-height: 1.3;
  color: var(--zpy-ink-3);
  letter-spacing: 0.14em;
}

.layout-menu {
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: 20px;
  padding: 16px 12px 24px;
  overflow-y: auto;
}

.menu-group {
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.menu-group-label {
  padding: 0 12px 6px;
}

.menu-item {
  position: relative;
  display: flex;
  align-items: center;
  height: 36px;
  padding: 0 12px;
  font-size: 13px;
  color: var(--zpy-ink-2);
  text-decoration: none;
  border-radius: 8px;
  transition: background-color var(--zpy-dur-fast) var(--zpy-ease),
    color var(--zpy-dur-fast) var(--zpy-ease);
}

.menu-item:hover {
  color: var(--zpy-ink);
  background-color: var(--zpy-surface-2);
}

.menu-item.is-active {
  font-weight: 500;
  color: var(--zpy-accent);
  background-color: var(--zpy-accent-soft);
}

.menu-item.is-active::before {
  position: absolute;
  top: 6px;
  bottom: 6px;
  left: 0;
  width: 2px;
  content: '';
  background-color: var(--zpy-accent);
  border-radius: 1px;
}

.layout-body {
  min-width: 0;
  background-color: var(--zpy-paper);
}

.layout-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 0 32px;
  background-color: var(--zpy-surface);
  border-bottom: 1px solid var(--zpy-line);
}

.layout-title-wrap {
  display: flex;
  align-items: baseline;
  gap: 8px;
  min-width: 0;
}

.layout-group {
  flex: none;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.layout-slash {
  flex: none;
  font-size: 12px;
  color: var(--zpy-ink-3);
  opacity: 0.7;
}

.layout-title {
  min-width: 0;
  overflow: hidden;
  font-size: 20px;
  line-height: 1.3;
  color: var(--zpy-ink);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.layout-user {
  display: flex;
  align-items: center;
  gap: 12px;
  min-width: 0;
}

.layout-user-info {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 1px;
  min-width: 0;
  line-height: 1.3;
}

.layout-nickname {
  max-width: 160px;
  overflow: hidden;
  font-size: 13px;
  font-weight: 500;
  color: var(--zpy-ink);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.layout-role {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.layout-user-divider {
  width: 1px;
  height: 20px;
  background-color: var(--zpy-line-strong);
}

.layout-logout {
  padding: 4px 0;
  font-family: inherit;
  font-size: 13px;
  color: var(--zpy-ink-3);
  cursor: pointer;
  background: transparent;
  border: none;
  transition: color var(--zpy-dur-fast) var(--zpy-ease);
}

.layout-logout:hover {
  color: var(--zpy-ink);
}

.layout-main {
  padding: 24px 32px 32px;
  overflow-y: auto;
}
</style>
