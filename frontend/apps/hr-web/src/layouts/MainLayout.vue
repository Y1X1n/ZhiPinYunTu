<script setup lang="ts">
import { computed } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import { clearAuth, getUser } from '@zpy/shared';

interface MenuItem {
  path: string;
  title: string;
}

const menuItems: MenuItem[] = [
  { path: '/dashboard', title: '工作台' },
  { path: '/onboarding', title: '企业认证' },
  { path: '/members', title: '企业成员' },
  { path: '/company', title: '企业主页' },
  { path: '/jobs', title: '职位管理' },
  { path: '/candidates', title: '候选人' },
  { path: '/talent', title: '人才搜索' },
  { path: '/messages', title: '消息沟通' },
  { path: '/interviews', title: '面试管理' },
  { path: '/offers', title: 'Offer 管理' },
  { path: '/fairs', title: '招聘会' },
  { path: '/analytics', title: '招聘数据' },
  { path: '/settings', title: '账号设置' },
];

const route = useRoute();
const router = useRouter();

// 顶栏展示的当前用户昵称（登录 / 注册成功时由 setAuth 写入本地；无昵称回退手机号）
const currentUser = getUser();
const nickname = currentUser?.nickname || currentUser?.phone || '未登录';

// 退出登录（ACC-02）：清除本地 token / 用户信息并回到登录页
function onLogout(): void {
  clearAuth();
  ElMessage.success('已退出登录');
  void router.replace('/login');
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
</script>

<template>
  <el-container class="layout">
    <el-aside width="220px" class="layout-aside">
      <div class="layout-brand">
        智聘云图
        <span>招聘端</span>
      </div>
      <el-menu :default-active="activeMenu" router class="layout-menu">
        <el-menu-item v-for="item in menuItems" :key="item.path" :index="item.path">
          {{ item.title }}
        </el-menu-item>
      </el-menu>
    </el-aside>
    <el-container class="layout-body">
      <el-header class="layout-header" height="56px">
        <span class="layout-title">{{ pageTitle }}</span>
        <div class="layout-user">
          <el-tag type="info" effect="plain" size="small">M1</el-tag>
          <span class="layout-nickname" :title="nickname">{{ nickname }}</span>
          <el-button link type="primary" size="small" @click="onLogout">退出登录</el-button>
        </div>
      </el-header>
      <el-main class="layout-main">
        <router-view />
      </el-main>
    </el-container>
  </el-container>
</template>

<style scoped>
.layout {
  height: 100%;
}

.layout-aside {
  display: flex;
  flex-direction: column;
  background-color: #ffffff;
  border-right: 1px solid #e4e7ed;
}

.layout-brand {
  display: flex;
  align-items: center;
  gap: 6px;
  height: 56px;
  padding: 0 20px;
  font-size: 18px;
  font-weight: 600;
  color: #1f2d3d;
  white-space: nowrap;
  border-bottom: 1px solid #e4e7ed;
}

.layout-brand span {
  font-size: 12px;
  font-weight: 400;
  color: #909399;
}

.layout-menu {
  flex: 1;
  overflow-y: auto;
  border-right: none;
}

.layout-body {
  min-width: 0;
}

.layout-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  background-color: #ffffff;
  border-bottom: 1px solid #e4e7ed;
}

.layout-title {
  font-size: 16px;
  font-weight: 600;
  color: #1f2d3d;
}

.layout-user {
  display: flex;
  align-items: center;
  gap: 12px;
  min-width: 0;
}

.layout-nickname {
  max-width: 160px;
  overflow: hidden;
  font-size: 14px;
  color: #606266;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.layout-main {
  padding: 20px;
  overflow-y: auto;
}
</style>
