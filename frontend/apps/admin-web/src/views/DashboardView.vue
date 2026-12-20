<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import { ApiError, fetchAdminDashboard } from '../api';
import type { AdminDashboardStats } from '../api';
import StatCard from '../components/StatCard.vue';
import { formatNumber, formatPercent } from '../utils/format';

/**
 * 数据总览（PRD 8.3 / ADM-ANA-01，M3_CONTRACTS §2、§6.3）：
 * - GET /api/analytics/admin/dashboard 一次加载，渲染精简核心指标：
 *   用户总数（seekers/hrs/admins）、企业总数/已认证、职位总数/招聘中、投递总数、Offer 已接受、中枢失败数；
 * - 快捷入口：内容风控 / 企业审核 / 招聘会 / 举报处理 / 用户管理 / 数据分析；
 * - 接口失败降级：显示占位提示 + 重试按钮（不阻塞快捷入口）。
 */

interface ShortcutItem {
  path: string;
  title: string;
  desc: string;
}

const SHORTCUTS: ShortcutItem[] = [
  { path: '/admin/content-reviews', title: '内容风控', desc: '职位内容风险审核' },
  { path: '/admin/company-audits', title: '企业审核', desc: '企业认证资质审核' },
  { path: '/admin/fairs', title: '招聘会', desc: '招聘会管理与报名审核' },
  { path: '/admin/reports', title: '举报处理', desc: '职位举报核实与处置' },
  { path: '/admin/users', title: '用户管理', desc: '用户查询与启禁用' },
  { path: '/admin/analytics', title: '数据分析', desc: '核心指标与 AI 运营分析' },
];

const router = useRouter();

const loading = ref(false);
const error = ref('');
const stats = ref<AdminDashboardStats | null>(null);
let requestSeq = 0;

function errorMessage(err: unknown, fallback: string): string {
  return err instanceof ApiError ? err.message : fallback;
}

async function loadStats(): Promise<void> {
  const seq = ++requestSeq;
  loading.value = true;
  error.value = '';
  try {
    const data = await fetchAdminDashboard();
    if (seq !== requestSeq) {
      return;
    }
    stats.value = data;
  } catch (err) {
    if (seq !== requestSeq) {
      return;
    }
    stats.value = null;
    error.value = errorMessage(err, '数据总览加载失败，请稍后重试');
    ElMessage.error(error.value);
  } finally {
    if (seq === requestSeq) {
      loading.value = false;
    }
  }
}

const userTotal = computed(() => {
  const users = stats.value?.users;
  return users ? users.seekers + users.hrs + users.admins : 0;
});

function go(path: string): void {
  void router.push(path);
}

onMounted(() => {
  void loadStats();
});
</script>

<template>
  <div class="dashboard-page">
    <!-- 核心指标精简总览 -->
    <el-card shadow="never" class="main-card">
      <div class="section-head">
        <h3 class="section-title">核心指标</h3>
        <div class="section-actions">
          <el-button :loading="loading" @click="loadStats">刷新</el-button>
          <el-button type="primary" plain @click="go('/admin/analytics')">查看完整数据分析</el-button>
        </div>
      </div>

      <el-skeleton v-if="loading && !stats" :rows="4" animated />

      <div v-else-if="error && !stats" class="degrade-block">
        <el-empty description="数据总览暂时不可用" :image-size="72">
          <template #default>
            <p class="degrade-text">{{ error }}</p>
            <el-button type="primary" :loading="loading" @click="loadStats">重试</el-button>
          </template>
        </el-empty>
      </div>

      <div v-else-if="stats" class="stat-grid">
        <StatCard
          label="用户总数"
          :value="formatNumber(userTotal)"
          :hint="`求职者 ${formatNumber(stats.users.seekers)} · HR ${formatNumber(stats.users.hrs)} · 管理员 ${formatNumber(stats.users.admins)}`"
          tone="primary"
        />
        <StatCard
          label="企业总数"
          :value="formatNumber(stats.companies.total)"
          :hint="`已认证 ${formatNumber(stats.companies.approved)}`"
          tone="success"
        />
        <StatCard
          label="职位总数"
          :value="formatNumber(stats.jobs.total)"
          :hint="`招聘中 ${formatNumber(stats.jobs.published)}`"
          tone="primary"
        />
        <StatCard
          label="投递总数"
          :value="formatNumber(stats.applications.total)"
          :hint="`面试总数 ${formatNumber(stats.interviews.total)}`"
          tone="default"
        />
        <StatCard
          label="Offer 已接受"
          :value="formatNumber(stats.offers.accepted)"
          :hint="`Offer 总数 ${formatNumber(stats.offers.total)}`"
          tone="success"
        />
        <StatCard
          label="中枢失败数"
          :value="formatNumber(stats.hub.failed)"
          :hint="`失败率 ${formatPercent(stats.hub.failRate)} · 完成 ${formatNumber(stats.hub.done)}`"
          :tone="stats.hub.failed > 0 ? 'danger' : 'default'"
        />
      </div>

      <div v-else class="degrade-block">
        <el-empty description="暂无数据总览指标" :image-size="72" />
      </div>
    </el-card>

    <!-- 快捷入口 -->
    <el-card shadow="never" class="main-card">
      <div class="section-head">
        <h3 class="section-title">快捷入口</h3>
      </div>
      <div class="shortcut-grid">
        <button
          v-for="item in SHORTCUTS"
          :key="item.path"
          type="button"
          class="shortcut-item"
          @click="go(item.path)"
        >
          <span class="shortcut-title">{{ item.title }}</span>
          <span class="shortcut-desc">{{ item.desc }}</span>
        </button>
      </div>
    </el-card>
  </div>
</template>

<style scoped>
.dashboard-page {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.main-card {
  border-radius: 6px;
}

.section-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 16px;
}

.section-title {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
  color: #1f2d3d;
}

.section-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.stat-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(200px, 1fr));
  gap: 12px;
}

.degrade-block {
  padding: 12px 0;
}

.degrade-text {
  margin: 0 0 12px;
  font-size: 13px;
  color: #909399;
  word-break: break-word;
}

.shortcut-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(180px, 1fr));
  gap: 12px;
}

.shortcut-item {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 14px 16px;
  text-align: left;
  cursor: pointer;
  background-color: #f8fafc;
  border: 1px solid #e4e7ed;
  border-radius: 6px;
  transition: border-color 0.15s ease, background-color 0.15s ease;
}

.shortcut-item:hover {
  background-color: #ecf5ff;
  border-color: #b3d8ff;
}

.shortcut-title {
  font-size: 14px;
  font-weight: 600;
  color: #303133;
}

.shortcut-desc {
  font-size: 12px;
  color: #909399;
}
</style>
