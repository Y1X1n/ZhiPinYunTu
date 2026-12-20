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
.h5-layout-content {
  min-height: 100vh;
  padding-bottom: 72px;
}

.h5-tabbar {
  left: 50%;
  max-width: 480px;
  transform: translateX(-50%);
}
</style>
