<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import { ApiError, fetchCompanyAudits } from '../api';
import type { AuditTabStatus, CompanyAuditListItem } from '../api';
import { certStatusMeta } from '../utils/dict';
import { displayText, formatDateTime } from '../utils/format';

/**
 * 企业认证审核列表（PRD 8.3 / ADM-AUD-01，M1_CONTRACTS §2、§9.3）：
 * - Tab：待审核 REVIEWING（默认）/ 已通过 APPROVED / 已驳回 REJECTED；
 * - 关键字搜索（企业名称）+ 刷新 + 分页（pageSize=10）；
 * - GET /api/company/admin/audits?status=&keyword=&page=&pageSize=10；
 * - 操作「查看详情」→ /admin/company-audits/:id。
 */

const PAGE_SIZE = 10;

const TABS: Array<{ value: AuditTabStatus; label: string }> = [
  { value: 'REVIEWING', label: '待审核' },
  { value: 'APPROVED', label: '已通过' },
  { value: 'REJECTED', label: '已驳回' },
];

const router = useRouter();

const activeStatus = ref<AuditTabStatus>('REVIEWING');
const keyword = ref('');
const page = ref(1);
const total = ref(0);
const loading = ref(false);
const items = ref<CompanyAuditListItem[]>([]);

/** 请求序号：仅采纳最后一次请求的响应，避免快速切换 Tab / 搜索时的竞态覆盖 */
let requestSeq = 0;

const emptyText = computed(() => (loading.value ? '加载中…' : '暂无审核数据'));

async function loadList(): Promise<void> {
  const seq = ++requestSeq;
  loading.value = true;
  try {
    const result = await fetchCompanyAudits({
      status: activeStatus.value,
      keyword: keyword.value.trim(),
      page: page.value,
      pageSize: PAGE_SIZE,
    });
    if (seq !== requestSeq) {
      return;
    }
    items.value = result && Array.isArray(result.items) ? result.items : [];
    total.value = result && typeof result.total === 'number' ? result.total : 0;
  } catch (err) {
    if (seq !== requestSeq) {
      return;
    }
    items.value = [];
    total.value = 0;
    ElMessage.error(err instanceof ApiError ? err.message : '加载认证审核列表失败，请稍后重试');
  } finally {
    if (seq === requestSeq) {
      loading.value = false;
    }
  }
}

/** Tab 切换：回到第一页重新加载 */
function onTabChange(): void {
  page.value = 1;
  void loadList();
}

/** 搜索：回到第一页重新加载 */
function onSearch(): void {
  page.value = 1;
  void loadList();
}

/** 重置：清空关键字并回到第一页 */
function onReset(): void {
  keyword.value = '';
  page.value = 1;
  void loadList();
}

/** 刷新：保持当前 Tab / 关键字 / 页码 */
function onRefresh(): void {
  void loadList();
}

function onPageChange(): void {
  void loadList();
}

function goDetail(id: number | string): void {
  void router.push(`/admin/company-audits/${encodeURIComponent(String(id))}`);
}

onMounted(() => {
  void loadList();
});
</script>

<template>
  <div class="audit-list-page">
    <el-card shadow="never" class="main-card">
      <el-tabs v-model="activeStatus" class="status-tabs" @tab-change="onTabChange">
        <el-tab-pane v-for="tab in TABS" :key="tab.value" :label="tab.label" :name="tab.value" />
      </el-tabs>

      <div class="toolbar">
        <el-input
          v-model="keyword"
          class="toolbar-input"
          placeholder="搜索企业名称"
          clearable
          @keyup.enter="onSearch"
          @clear="onSearch"
        />
        <el-button type="primary" @click="onSearch">搜索</el-button>
        <el-button @click="onReset">重置</el-button>
        <div class="toolbar-spacer" />
        <el-button :loading="loading" @click="onRefresh">刷新</el-button>
      </div>

      <el-table
        v-loading="loading"
        :data="items"
        row-key="id"
        border
        stripe
        class="data-table"
      >
        <el-table-column prop="name" label="企业名称" min-width="180" show-overflow-tooltip>
          <template #default="{ row }">
            {{ displayText(row.name) }}
          </template>
        </el-table-column>
        <el-table-column prop="creditCode" label="统一社会信用代码" min-width="190" show-overflow-tooltip>
          <template #default="{ row }">
            {{ displayText(row.creditCode) }}
          </template>
        </el-table-column>
        <el-table-column prop="industry" label="行业" min-width="110" show-overflow-tooltip>
          <template #default="{ row }">
            {{ displayText(row.industry) }}
          </template>
        </el-table-column>
        <el-table-column prop="scale" label="规模" min-width="100" show-overflow-tooltip>
          <template #default="{ row }">
            {{ displayText(row.scale) }}
          </template>
        </el-table-column>
        <el-table-column prop="city" label="城市" min-width="90" show-overflow-tooltip>
          <template #default="{ row }">
            {{ displayText(row.city) }}
          </template>
        </el-table-column>
        <el-table-column prop="submittedAt" label="提交时间" min-width="160">
          <template #default="{ row }">
            {{ formatDateTime(row.submittedAt) }}
          </template>
        </el-table-column>
        <el-table-column label="状态" width="100" align="center">
          <template #default="{ row }">
            <el-tag :type="certStatusMeta(row.certStatus).type" effect="light">
              {{ certStatusMeta(row.certStatus).label }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="110" align="center" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="goDetail(row.id)">查看详情</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty :description="emptyText" :image-size="72" />
        </template>
      </el-table>

      <div class="pagination-wrap">
        <el-pagination
          v-model:current-page="page"
          :page-size="PAGE_SIZE"
          :total="total"
          layout="total, prev, pager, next, jumper"
          background
          @current-change="onPageChange"
        />
      </div>
    </el-card>
  </div>
</template>

<style scoped>
.audit-list-page {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.main-card {
  border-radius: 6px;
}

.status-tabs {
  margin-bottom: 4px;
}

.toolbar {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 16px;
}

.toolbar-input {
  width: 260px;
}

.toolbar-spacer {
  flex: 1;
}

.data-table {
  width: 100%;
}

.pagination-wrap {
  display: flex;
  justify-content: flex-end;
  margin-top: 16px;
}
</style>
