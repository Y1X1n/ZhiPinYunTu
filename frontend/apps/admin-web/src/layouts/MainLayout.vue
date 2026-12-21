<script setup lang="ts">
import { computed, onMounted } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import { clearAuth, getUser } from '@zpy/shared';
import {
  ADMIN_MENU_GROUPS,
  ADMIN_MENU_ITEMS,
  adminMe,
  adminMeState,
  hasAdminPermission,
  loadAdminMe,
  resetAdminMe,
} from '../utils/adminPermissions';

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
// 顶栏角色文案优先显示当前管理员绑定的角色名称（GET /user/admin/me），回退本地角色映射
const roleLabel = computed(() => {
  const roleName = adminMe.roleName?.trim();
  if (roleName) {
    return roleName;
  }
  return currentUser?.role ? ROLE_LABELS[currentUser.role] ?? currentUser.role : '未登录';
});

// 仅渲染当前管理员有权限的菜单分组（加载完成前菜单为空，由占位文案承接）
const visibleGroups = computed(() =>
  ADMIN_MENU_GROUPS.map((group) => ({
    label: group.label,
    items: group.items.filter((item) => hasAdminPermission(item.perm)),
  })).filter((group) => group.items.length > 0),
);

// 菜单加载完成但无任何可访问菜单（如 /me 加载失败或角色无权限）
const showMenuPlaceholder = computed(
  () => adminMeState.loaded && visibleGroups.value.length === 0,
);

// 退出登录（ACC-02）：清除本地 token / 用户信息与权限缓存并回到登录页
function onLogout(): void {
  clearAuth();
  resetAdminMe();
  ElMessage.success('已退出登录');
  void router.replace('/admin/login');
}

// 详情页 / 子页高亮所属菜单（取最长前缀匹配）
const activeMenu = computed(() => {
  const matched = ADMIN_MENU_ITEMS.map((item) => item.path)
    .filter((path) => route.path === path || route.path.startsWith(`${path}/`))
    .sort((a, b) => b.length - a.length);
  return matched[0] ?? route.path;
});

const pageTitle = computed(() => (typeof route.meta.title === 'string' ? route.meta.title : ''));

// 顶栏标题前的分组眉标（如「审核与风控 / 认证审核列表」）
const activeGroup = computed(() => {
  const group = ADMIN_MENU_GROUPS.find((item) =>
    item.items.some((menu) => menu.path === activeMenu.value),
  );
  return group?.label ?? '';
});

onMounted(() => {
  void loadAdminMe();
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
        <div v-if="!adminMeState.loaded" class="menu-placeholder" role="status">
          <span class="menu-placeholder-line" />
          <span class="menu-placeholder-line menu-placeholder-line--short" />
          <span class="menu-placeholder-text">正在加载菜单…</span>
        </div>
        <template v-else>
          <div v-for="group in visibleGroups" :key="group.label" class="menu-group">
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
          <div v-if="showMenuPlaceholder" class="menu-placeholder" role="status">
            <span class="menu-placeholder-text">暂无可访问的菜单</span>
          </div>
        </template>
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

.menu-placeholder {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 8px 12px;
}

.menu-placeholder-line {
  height: 10px;
  background-color: var(--zpy-surface-3);
  border-radius: 5px;
  animation: menu-placeholder-pulse 1.4s ease-in-out infinite;
}

.menu-placeholder-line--short {
  width: 62%;
}

.menu-placeholder-text {
  margin-top: 2px;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

@keyframes menu-placeholder-pulse {
  0%,
  100% {
    opacity: 0.55;
  }

  50% {
    opacity: 1;
  }
}

@media (prefers-reduced-motion: reduce) {
  .menu-placeholder-line {
    animation: none;
  }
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
