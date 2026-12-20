<script setup lang="ts">
import { onMounted, ref } from 'vue';
import { ElMessage } from 'element-plus';
import { fetchOffers } from '../api';
import type { OfferListItem } from '../api';
import { offerStatusLabel, offerStatusTag } from '../constants/labels';
import { formatDateTime, getErrorMessage } from '../utils/format';

/**
 * Offer 管理（HR-DEC-01 ~ HR-DEC-05）：
 * - GET /api/application/offers?page=&pageSize=10（HR 本企业，后端懒过期后返回当前状态）；
 * - 表格列：候选人 seekerName、职位 jobTitle、岗位 position、状态标签（SENT 待接受 / ACCEPTED 已接受 /
 *   DECLINED 已拒绝 / EXPIRED 已过期）、有效期 validUntil、发放时间 sentAt、回应时间 respondedAt（空显示 -）；
 * - 分页、刷新、空态。
 */
const PAGE_SIZE = 10;

const page = ref(1);
const total = ref(0);
const items = ref<OfferListItem[]>([]);
const loading = ref(false);

async function loadOffers(): Promise<void> {
  loading.value = true;
  try {
    const res = await fetchOffers({ page: page.value, pageSize: PAGE_SIZE });
    items.value = res.items ?? [];
    total.value = res.total ?? 0;
  } catch (err) {
    items.value = [];
    total.value = 0;
    ElMessage.error(getErrorMessage(err));
  } finally {
    loading.value = false;
  }
}

function onPageChange(nextPage: number): void {
  page.value = nextPage;
  void loadOffers();
}

onMounted(() => {
  void loadOffers();
});
</script>

<template>
  <div class="offer-list-page">
    <el-card shadow="never" class="table-card">
      <div class="toolbar">
        <span class="toolbar-title">Offer 列表</span>
        <el-button :loading="loading" @click="loadOffers">刷新</el-button>
      </div>

      <el-table v-loading="loading" :data="items" row-key="id" class="offer-table">
        <template #empty>
          <el-empty description="暂无 Offer 记录" :image-size="80" />
        </template>

        <el-table-column label="候选人" min-width="110">
          <template #default="{ row }">
            <span class="seeker-name">{{ row.seekerName || '未命名候选人' }}</span>
          </template>
        </el-table-column>

        <el-table-column prop="jobTitle" label="职位" min-width="170" show-overflow-tooltip />

        <el-table-column prop="position" label="岗位" min-width="150" show-overflow-tooltip />

        <el-table-column label="状态" width="110">
          <template #default="{ row }">
            <el-tag :type="offerStatusTag(row.status)" effect="light">
              {{ offerStatusLabel(row.status) }}
            </el-tag>
          </template>
        </el-table-column>

        <el-table-column label="有效期至" width="160">
          <template #default="{ row }">{{ formatDateTime(row.validUntil) }}</template>
        </el-table-column>

        <el-table-column label="发放时间" width="160">
          <template #default="{ row }">{{ formatDateTime(row.sentAt) }}</template>
        </el-table-column>

        <el-table-column label="回应时间" width="160">
          <template #default="{ row }">{{ formatDateTime(row.respondedAt) }}</template>
        </el-table-column>
      </el-table>

      <div class="pagination-bar">
        <el-pagination
          background
          layout="total, prev, pager, next, jumper"
          :total="total"
          :current-page="page"
          :page-size="PAGE_SIZE"
          @current-change="onPageChange"
        />
      </div>
    </el-card>
  </div>
</template>

<style scoped>
.toolbar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 16px;
}

.toolbar-title {
  font-size: 15px;
  font-weight: 600;
  color: #1f2d3d;
}

.seeker-name {
  font-weight: 500;
  color: #1f2d3d;
}

.pagination-bar {
  display: flex;
  justify-content: flex-end;
  margin-top: 16px;
}
</style>
