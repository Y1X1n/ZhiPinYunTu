<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { ApiError, fetchCompanyAudits, freezeCompany, unfreezeCompany } from '../api';
import type { AuditTabStatus, CompanyAuditListItem } from '../api';
import { certStatusMeta } from '../utils/dict';
import { displayText, formatDateTime } from '../utils/format';

/**
 * 企业认证审核列表（PRD 8.3 / ADM-AUD-01，M1_CONTRACTS §2、§9.3；M6_CONTRACTS §3 企业冻结/解冻）：
 * - Tab：待审核 REVIEWING（默认）/ 已通过 APPROVED / 已驳回 REJECTED；
 * - 关键字搜索（企业名称）+ 刷新 + 分页（pageSize=10）；
 * - GET /api/company/admin/audits?status=&keyword=&page=&pageSize=10；
 * - 操作「查看详情」→ /admin/company-audits/:id；
 * - 已通过（APPROVED）行：未冻结显示「冻结」（弹窗可填原因 → POST .../freeze），已冻结显示「解冻」（确认 → POST .../unfreeze）；
 * - 状态列 frozen===true 时显示红色「已冻结」tag。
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

/** 冻结弹窗状态 */
const freezeDialogVisible = ref(false);
const freezeTarget = ref<CompanyAuditListItem | null>(null);
const freezeReason = ref('');
const freezing = ref(false);
/** 解冻请求中的行 id（防止重复点击） */
const unfreezingId = ref<number | string | null>(null);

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

/* -------------------- 冻结 / 解冻（M6_CONTRACTS §3） -------------------- */

function openFreezeDialog(row: CompanyAuditListItem): void {
  if (freezing.value) {
    return;
  }
  freezeTarget.value = row;
  freezeReason.value = '';
  freezeDialogVisible.value = true;
}

async function submitFreeze(): Promise<void> {
  const target = freezeTarget.value;
  if (!target || freezing.value) {
    return;
  }
  freezing.value = true;
  try {
    await freezeCompany(target.id, freezeReason.value);
    freezeDialogVisible.value = false;
    ElMessage.success(`已冻结「${target.name}」`);
    await loadList();
  } catch (err) {
    ElMessage.error(err instanceof ApiError ? err.message : '冻结失败，请稍后重试');
  } finally {
    freezing.value = false;
  }
}

async function onUnfreeze(row: CompanyAuditListItem): Promise<void> {
  if (unfreezingId.value !== null || freezing.value) {
    return;
  }
  try {
    await ElMessageBox.confirm(
      `确认解冻「${row.name}」吗？解冻后企业主页恢复对外展示，并可重新发布职位。`,
      '解冻企业',
      {
        type: 'warning',
        confirmButtonText: '确认解冻',
        cancelButtonText: '取消',
      },
    );
  } catch {
    return;
  }
  unfreezingId.value = row.id;
  try {
    await unfreezeCompany(row.id);
    ElMessage.success(`已解冻「${row.name}」`);
    await loadList();
  } catch (err) {
    ElMessage.error(err instanceof ApiError ? err.message : '解冻失败，请稍后重试');
  } finally {
    unfreezingId.value = null;
  }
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
        <el-table-column label="状态" width="140" align="center">
          <template #default="{ row }">
            <div class="status-tags">
              <el-tag :type="certStatusMeta(row.certStatus).type" effect="light">
                {{ certStatusMeta(row.certStatus).label }}
              </el-tag>
              <el-tag v-if="row.frozen === true" type="danger" effect="light">已冻结</el-tag>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="180" align="center" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="goDetail(row.id)">查看详情</el-button>
            <template v-if="row.certStatus === 'APPROVED'">
              <el-button
                v-if="row.frozen === true"
                link
                type="success"
                :loading="unfreezingId === row.id"
                :disabled="freezing"
                @click="onUnfreeze(row)"
              >
                解冻
              </el-button>
              <el-button
                v-else
                link
                type="danger"
                :disabled="unfreezingId !== null"
                @click="openFreezeDialog(row)"
              >
                冻结
              </el-button>
            </template>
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

    <!-- 冻结弹窗：原因选填（未填写时按「平台风控」通知企业） -->
    <el-dialog
      v-model="freezeDialogVisible"
      title="冻结企业"
      width="480px"
      append-to-body
      :close-on-click-modal="false"
      :close-on-press-escape="!freezing"
      :show-close="!freezing"
    >
      <p class="freeze-tip">
        冻结「{{ freezeTarget ? displayText(freezeTarget.name) : '' }}」后：企业主页对外不可见，且不可发布新职位；已在架职位不自动下架。将通知企业 HR。
      </p>
      <el-form label-position="top" @submit.prevent>
        <el-form-item label="冻结原因（选填）">
          <el-input
            v-model="freezeReason"
            type="textarea"
            :rows="4"
            maxlength="500"
            show-word-limit
            placeholder="请填写冻结原因（选填），未填写将按「平台风控」通知企业 HR"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="freezing" @click="freezeDialogVisible = false">取消</el-button>
        <el-button type="danger" :loading="freezing" @click="submitFreeze">确认冻结</el-button>
      </template>
    </el-dialog>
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

.status-tags {
  display: inline-flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: center;
  gap: 4px;
}

.freeze-tip {
  margin: 0 0 14px;
  font-size: 13px;
  line-height: 1.7;
  color: #606266;
}

.pagination-wrap {
  display: flex;
  justify-content: flex-end;
  margin-top: 16px;
}
</style>
