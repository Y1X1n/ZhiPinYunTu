<script setup lang="ts">
import { computed } from 'vue';
import { useRoute } from 'vue-router';

interface MenuItem {
  path: string;
  title: string;
}

const menuItems: MenuItem[] = [
  { path: '/admin/dashboard', title: '数据总览' },
  { path: '/admin/company-audits', title: '认证审核' },
  { path: '/admin/content-reviews', title: '内容风控' },
  { path: '/admin/reports', title: '举报处理' },
  { path: '/admin/users', title: '用户管理' },
  { path: '/admin/roles', title: '管理员与角色' },
  { path: '/admin/fairs', title: '招聘会管理' },
  { path: '/admin/analytics', title: '数据报表' },
  { path: '/admin/logs', title: '操作日志' },
  { path: '/admin/settings', title: '系统配置' },
];

const route = useRoute();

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
        <span>管理端</span>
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
        <el-tag type="info" effect="plain" size="small">M0 骨架</el-tag>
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

.layout-main {
  padding: 20px;
  overflow-y: auto;
}
</style>
