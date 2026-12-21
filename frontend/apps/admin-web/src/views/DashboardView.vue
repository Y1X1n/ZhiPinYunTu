<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import { ApiError, fetchAdminDashboard } from '../api';
import type { AdminDashboardStats } from '../api';
import StatCard from '../components/StatCard.vue';
import ZpyEmpty from '../components/ZpyEmpty.vue';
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
  <div class="admin-page dashboard-page">
    <header class="page-head">
      <div class="page-head-main">
        <h1 class="page-head-title zpy-display">平台运行概览</h1>
        <p class="page-head-desc">用户、企业、职位、投递与中枢任务的核心指标</p>
      </div>
      <div class="page-head-actions">
        <el-button :loading="loading" @click="loadStats">刷新</el-button>
        <el-button type="primary" @click="go('/admin/analytics')">查看完整数据分析</el-button>
      </div>
    </header>

    <!-- 核心指标精简总览 -->
    <section class="zpy-card admin-panel">
      <div class="panel-head">
        <h2 class="panel-title">核心指标</h2>
        <span v-if="stats" class="panel-sub">数据来自平台实时统计</span>
      </div>

      <el-skeleton v-if="loading && !stats" :rows="4" />

      <div v-else-if="error && !stats" class="degrade-block">
        <ZpyEmpty title="数据总览暂时不可用" :description="error">
          <el-button type="primary" :loading="loading" @click="loadStats">重试</el-button>
        </ZpyEmpty>
      </div>

      <div v-else-if="stats" class="stat-grid">
        <StatCard
          class="kpi kpi--hero"
          label="用户总数"
          :value="formatNumber(userTotal)"
          :hint="`求职者 ${formatNumber(stats.users.seekers)} · HR ${formatNumber(stats.users.hrs)} · 管理员 ${formatNumber(stats.users.admins)}`"
          tone="primary"
        />
        <StatCard
          class="kpi kpi--hero"
          label="职位总数"
          :value="formatNumber(stats.jobs.total)"
          :hint="`招聘中 ${formatNumber(stats.jobs.published)} · 审核中 ${formatNumber(stats.jobs.reviewing)} · 下线 ${formatNumber(stats.jobs.offline)}`"
          tone="primary"
        />
        <StatCard
          class="kpi kpi--compact"
          label="企业总数"
          :value="formatNumber(stats.companies.total)"
          :hint="`已认证 ${formatNumber(stats.companies.approved)} · 审核中 ${formatNumber(stats.companies.reviewing)}`"
          tone="success"
        />
        <StatCard
          class="kpi kpi--compact"
          label="投递总数"
          :value="formatNumber(stats.applications.total)"
          :hint="`面试总数 ${formatNumber(stats.interviews.total)}`"
          tone="default"
        />
        <StatCard
          class="kpi kpi--compact"
          label="Offer 已接受"
          :value="formatNumber(stats.offers.accepted)"
          :hint="`Offer 总数 ${formatNumber(stats.offers.total)}`"
          tone="success"
        />
        <StatCard
          class="kpi kpi--compact"
          label="中枢失败数"
          :value="formatNumber(stats.hub.failed)"
          :hint="`失败率 ${formatPercent(stats.hub.failRate)} · 完成 ${formatNumber(stats.hub.done)}`"
          :tone="stats.hub.failed > 0 ? 'danger' : 'default'"
        />
      </div>

      <div v-else class="degrade-block">
        <ZpyEmpty description="暂无数据总览指标" compact />
      </div>
    </section>

    <!-- 快捷入口 -->
    <section class="zpy-card admin-panel">
      <div class="panel-head">
        <h2 class="panel-title">快捷入口</h2>
      </div>
      <div class="shortcut-grid">
        <button
          v-for="(item, index) in SHORTCUTS"
          :key="item.path"
          type="button"
          class="shortcut-item"
          @click="go(item.path)"
        >
          <span class="shortcut-head">
            <span class="shortcut-index zpy-num">{{ String(index + 1).padStart(2, '0') }}</span>
            <span class="shortcut-title">{{ item.title }}</span>
          </span>
          <span class="shortcut-desc">{{ item.desc }}</span>
        </button>
      </div>
    </section>
  </div>
</template>

<style scoped>
.dashboard-page {
  gap: 20px;
}

.degrade-block {
  padding: 8px 0;
}

/* KPI 不等宽栅格：2 大（跨 6 列）+ 4 小（跨 3 列） */
.stat-grid {
  display: grid;
  grid-template-columns: repeat(12, minmax(0, 1fr));
  gap: 16px;
}

.kpi {
  min-width: 0;
}

.kpi--hero {
  grid-column: span 6;
  --stat-value-size: 32px;
}

.kpi--compact {
  grid-column: span 3;
  --stat-value-size: 28px;
}

/* 快捷入口 */
.shortcut-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
}

.shortcut-item {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 16px;
  font-family: inherit;
  text-align: left;
  cursor: pointer;
  background-color: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
  transition: background-color var(--zpy-dur-fast) var(--zpy-ease),
    border-color var(--zpy-dur-fast) var(--zpy-ease);
}

.shortcut-item:hover {
  background-color: var(--zpy-surface);
  border-color: var(--zpy-line-strong);
}

.shortcut-head {
  display: flex;
  align-items: baseline;
  gap: 8px;
}

.shortcut-index {
  font-size: 11px;
  color: var(--zpy-ink-3);
}

.shortcut-title {
  font-size: 14px;
  font-weight: 500;
  color: var(--zpy-ink);
}

.shortcut-desc {
  font-size: 12px;
  line-height: 1.5;
  color: var(--zpy-ink-3);
}

@media (max-width: 1280px) {
  .kpi--compact {
    grid-column: span 6;
  }
}

@media (max-width: 1024px) {
  .kpi--hero {
    grid-column: span 12;
  }

  .shortcut-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}

@media (max-width: 640px) {
  .kpi--compact {
    grid-column: span 12;
  }

  .shortcut-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
