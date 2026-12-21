<script setup lang="ts">
import { computed } from 'vue';
import { useRoute, useRouter } from 'vue-router';

interface TabItem {
  path: string;
  title: string;
  icon: string;
}

/** 底部 tabbar（PRD 8.2）：首页 / 职位 / 投递 / 消息 / 我的 */
const tabs: TabItem[] = [
  { path: '/h5', title: '首页', icon: 'home-o' },
  { path: '/h5/jobs', title: '职位', icon: 'search' },
  { path: '/h5/applications', title: '投递', icon: 'orders-o' },
  { path: '/h5/messages', title: '消息', icon: 'chat-o' },
  { path: '/h5/me', title: '我的', icon: 'user-o' },
];

const route = useRoute();
const router = useRouter();

function isTabActive(path: string): boolean {
  if (path === '/h5') {
    return route.path === '/h5';
  }
  return route.path === path || route.path.startsWith(`${path}/`);
}

const activeTab = computed(() => tabs.find((tab) => isTabActive(tab.path))?.path ?? '');

function onTabChange(name: number | string): void {
  if (typeof name === 'string') {
    void router.push(name);
  }
}
</script>

<template>
  <div class="h5-layout">
    <main class="h5-layout-content">
      <router-view />
    </main>
    <van-tabbar
      class="h5-tabbar"
      :model-value="activeTab"
      safe-area-inset-bottom
      @change="onTabChange"
    >
      <van-tabbar-item v-for="tab in tabs" :key="tab.path" :name="tab.path" :icon="tab.icon">
        {{ tab.title }}
      </van-tabbar-item>
    </van-tabbar>
  </div>
</template>

<style scoped>
.h5-layout {
  min-height: 100vh;
  background-color: var(--zpy-paper);
}

.h5-layout-content {
  min-height: 100vh;
  padding-bottom: 72px;
}

/* 安静 tabbar：白底 + 顶部发丝线 + 墨蓝选中 */
.h5-tabbar {
  --van-tabbar-background: var(--zpy-surface);
  --van-tabbar-item-text-color: var(--zpy-ink-3);
  --van-tabbar-item-active-color: var(--zpy-accent);
  --van-tabbar-item-active-background: var(--zpy-surface);
  --van-tabbar-item-icon-size: 20px;
  --van-tabbar-item-font-size: 11px;
  --van-tabbar-item-icon-margin-bottom: 2px;
  left: 50%;
  max-width: 480px;
  transform: translateX(-50%);
}

/* 顶部 1px 发丝线（不改变 Vant tabbar 高度） */
.h5-tabbar::before {
  position: absolute;
  top: 0;
  right: 0;
  left: 0;
  height: 1px;
  content: '';
  background-color: var(--zpy-line);
}

.h5-tabbar :deep(.van-tabbar-item) {
  letter-spacing: 0.02em;
}

.h5-tabbar :deep(.van-tabbar-item--active) {
  font-weight: 500;
}
</style>
