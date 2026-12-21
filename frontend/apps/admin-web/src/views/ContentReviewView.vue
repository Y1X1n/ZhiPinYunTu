<script setup lang="ts">
import { computed, nextTick, onMounted, reactive, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import type { FormInstance, FormRules } from 'element-plus';
import {
  ApiError,
  approveJobReview,
  fetchAdminJobDetail,
  fetchJobReviews,
  offlineJob,
  rejectJobReview,
} from '../api';
import type { AdminJobDetailResult, JobReviewHitItem, JobReviewListItem } from '../api';
import ZpyEmpty from '../components/ZpyEmpty.vue';
import { jobStatusMeta, reviewDecisionLabel, riskLevelMeta, workTypeLabel } from '../utils/dict';
import { displayText, formatDateTime, formatSalary, formatWeight } from '../utils/format';

/**
 * 职位内容风控队列（PRD 8.3 / ADM-CRC-01 / ADM-CRC-02 / ADM-CRC-04，M1_CONTRACTS §4、§9.3）：
 * - 审核队列：GET /api/job/admin/reviews?status=REVIEWING&keyword=&page=&pageSize=10；
 * - 行操作「查看」→ 打开详情抽屉：GET /api/job/admin/jobs/{jobId} 展示完整职位 + 最新 review；
 * - 抽屉内操作：通过（confirm → POST .../reviews/{id}/approve）、驳回（reason* → POST .../reviews/{id}/reject）、
 *   下架（reason 选填 → POST .../jobs/{id}/offline）；操作成功关闭抽屉并刷新列表。
 * M1 仅实现 REVIEWING 队列（不扩展「已发布职位」Tab）。
 */

const PAGE_SIZE = 10;
const REVIEW_STATUS = 'REVIEWING';
const STATUS_INVALID_CODES = [40011, 40010];

/* -------------------- 审核队列列表 -------------------- */

const keyword = ref('');
const page = ref(1);
const total = ref(0);
const loading = ref(false);
const items = ref<JobReviewListItem[]>([]);
let listSeq = 0;

const emptyText = computed(() => (loading.value ? '加载中…' : '暂无待审核职位'));

function errorMessage(err: unknown, fallback: string): string {
  return err instanceof ApiError ? err.message : fallback;
}

function isStateError(err: unknown): boolean {
  return err instanceof ApiError && STATUS_INVALID_CODES.includes(err.code);
}

async function loadList(): Promise<void> {
  const seq = ++listSeq;
  loading.value = true;
  try {
    const result = await fetchJobReviews({
      status: REVIEW_STATUS,
      keyword: keyword.value.trim(),
      page: page.value,
      pageSize: PAGE_SIZE,
    });
    if (seq !== listSeq) {
      return;
    }
    items.value = result && Array.isArray(result.items) ? result.items : [];
    total.value = result && typeof result.total === 'number' ? result.total : 0;
    // 当前页已无数据但总数非 0（如刚审核通过/驳回/下架了本页最后一条）：回退到最后一个有效页
    if (items.value.length === 0 && total.value > 0 && page.value > 1) {
      const lastPage = Math.max(1, Math.ceil(total.value / PAGE_SIZE));
      if (lastPage < page.value) {
        page.value = lastPage;
        void loadList();
        return;
      }
    }
  } catch (err) {
    if (seq !== listSeq) {
      return;
    }
    items.value = [];
    total.value = 0;
    ElMessage.error(errorMessage(err, '加载内容风控队列失败，请稍后重试'));
  } finally {
    if (seq === listSeq) {
      loading.value = false;
    }
  }
}

function onSearch(): void {
  page.value = 1;
  void loadList();
}

function onReset(): void {
  keyword.value = '';
  page.value = 1;
  void loadList();
}

function onRefresh(): void {
  void loadList();
}

function onPageChange(): void {
  void loadList();
}

/* -------------------- 命中项摘要 -------------------- */

function hitLabels(hitItems: JobReviewHitItem[] | null | undefined): string[] {
  if (!Array.isArray(hitItems)) {
    return [];
  }
  const labels: string[] = [];
  for (const item of hitItems) {
    if (!item) {
      continue;
    }
    const label = (item.keyword || item.category || '').trim();
    if (label !== '') {
      labels.push(label);
    }
  }
  return labels;
}

function hitPreviewText(hitItems: JobReviewHitItem[] | null | undefined): string {
  const labels = hitLabels(hitItems);
  return labels.length > 0 ? labels.slice(0, 2).join('、') : '-';
}

function hitExtraCount(hitItems: JobReviewHitItem[] | null | undefined): number {
  return Math.max(hitLabels(hitItems).length - 2, 0);
}

function hitAllText(hitItems: JobReviewHitItem[] | null | undefined): string {
  return hitLabels(hitItems).join('、');
}

/* -------------------- 详情抽屉 -------------------- */

const drawerVisible = ref(false);
const activeJobId = ref<number | string | null>(null);
const detailLoading = ref(false);
const detailError = ref('');
const detail = ref<AdminJobDetailResult | null>(null);
let detailSeq = 0;

const activeJob = computed(() => detail.value?.job ?? null);
const profile = computed(() => detail.value?.job.profile ?? null);
const review = computed(() => detail.value?.review ?? null);

const salaryText = computed(() => {
  const job = activeJob.value;
  if (!job) {
    return '-';
  }
  const hasRange = job.salaryMin !== null || job.salaryMax !== null;
  const base = formatSalary(job.salaryMin, job.salaryMax);
  const text = hasRange ? `${base} 元/月` : base;
  return job.salaryNegotiable && hasRange ? `${text}，可面议` : text;
});

async function loadDetail(jobId: number | string): Promise<void> {
  const seq = ++detailSeq;
  detailLoading.value = true;
  detailError.value = '';
  detail.value = null;
  try {
    const data = await fetchAdminJobDetail(jobId);
    if (seq !== detailSeq) {
      return;
    }
    detail.value = data;
  } catch (err) {
    if (seq !== detailSeq) {
      return;
    }
    const message = errorMessage(err, '加载职位详情失败，请稍后重试');
    detailError.value = message;
    ElMessage.error(message);
  } finally {
    if (seq === detailSeq) {
      detailLoading.value = false;
    }
  }
}

function openDetail(jobId: number | string): void {
  activeJobId.value = jobId;
  drawerVisible.value = true;
  void loadDetail(jobId);
}

function reloadDetail(): void {
  const jobId = activeJobId.value;
  if (jobId === null || jobId === '') {
    return;
  }
  void loadDetail(jobId);
}

function onDrawerClosed(): void {
  // 关闭后作废在途请求并清理状态
  detailSeq += 1;
  activeJobId.value = null;
  detail.value = null;
  detailError.value = '';
  detailLoading.value = false;
}

function currentJobId(): number | string | null {
  const jobId = activeJobId.value;
  if (jobId === null || jobId === '') {
    return null;
  }
  return jobId;
}

/* -------------------- 审核操作：通过 / 驳回 / 下架 -------------------- */

const approving = ref(false);
const rejecting = ref(false);
const offlining = ref(false);
const actionBusy = computed(() => approving.value || rejecting.value || offlining.value);

const rejectDialogVisible = ref(false);
const rejectFormRef = ref<FormInstance>();
const rejectForm = reactive({ reason: '' });
const rejectRules: FormRules = {
  reason: [
    {
      required: true,
      message: '请输入驳回原因',
      trigger: 'blur',
      validator: (_rule, value, callback) => {
        if (typeof value === 'string' && value.trim() !== '') {
          callback();
        } else {
          callback(new Error('请输入驳回原因'));
        }
      },
    },
  ],
};

const offlineDialogVisible = ref(false);
const offlineForm = reactive({ reason: '' });

/** 操作成功：提示 → 关闭抽屉 → 刷新列表 */
function finishAction(message: string): void {
  ElMessage.success(message);
  drawerVisible.value = false;
  void loadList();
}

async function onApprove(): Promise<void> {
  const jobId = currentJobId();
  const job = activeJob.value;
  if (jobId === null || !job || actionBusy.value) {
    return;
  }
  try {
    await ElMessageBox.confirm(
      `确认通过职位「${job.title}」的审核并发布上线吗？通过后该职位将进入招聘中状态并通知 HR。`,
      '通过审核',
      {
        type: 'warning',
        confirmButtonText: '确认通过',
        cancelButtonText: '取消',
      },
    );
  } catch {
    return;
  }

  approving.value = true;
  try {
    await approveJobReview(jobId);
    finishAction('审核已通过，职位已发布上线');
  } catch (err) {
    ElMessage.error(errorMessage(err, '操作失败，请稍后重试'));
    if (isStateError(err)) {
      // 职位状态已变化（如已被处理）：刷新详情以展示最新状态
      await loadDetail(jobId);
    }
  } finally {
    approving.value = false;
  }
}

function openRejectDialog(): void {
  if (actionBusy.value || !activeJob.value) {
    return;
  }
  rejectForm.reason = '';
  rejectDialogVisible.value = true;
  void nextTick(() => {
    rejectFormRef.value?.clearValidate();
  });
}

async function submitReject(): Promise<void> {
  if (rejecting.value) {
    return;
  }
  const jobId = currentJobId();
  if (jobId === null) {
    return;
  }
  const formEl = rejectFormRef.value;
  if (!formEl) {
    return;
  }
  try {
    await formEl.validate();
  } catch {
    // 校验未通过：错误信息由 el-form-item 内联展示
    return;
  }
  const reason = rejectForm.reason.trim();
  if (!reason) {
    return;
  }

  rejecting.value = true;
  try {
    await rejectJobReview(jobId, reason);
    rejectDialogVisible.value = false;
    finishAction('已驳回该职位');
  } catch (err) {
    ElMessage.error(errorMessage(err, '操作失败，请稍后重试'));
    if (isStateError(err)) {
      rejectDialogVisible.value = false;
      await loadDetail(jobId);
    }
  } finally {
    rejecting.value = false;
  }
}

function openOfflineDialog(): void {
  if (actionBusy.value || !activeJob.value) {
    return;
  }
  offlineForm.reason = '';
  offlineDialogVisible.value = true;
}

async function submitOffline(): Promise<void> {
  if (offlining.value) {
    return;
  }
  const jobId = currentJobId();
  if (jobId === null) {
    return;
  }

  offlining.value = true;
  try {
    await offlineJob(jobId, offlineForm.reason);
    offlineDialogVisible.value = false;
    finishAction('职位已下架');
  } catch (err) {
    ElMessage.error(errorMessage(err, '操作失败，请稍后重试'));
    if (isStateError(err)) {
      offlineDialogVisible.value = false;
      await loadDetail(jobId);
    }
  } finally {
    offlining.value = false;
  }
}

onMounted(() => {
  void loadList();
});
</script>

<template>
  <div class="admin-page content-review-page">
    <header class="page-head">
      <div class="page-head-main">
        <h1 class="page-head-title zpy-display">职位内容风控</h1>
        <p class="page-head-desc">审核待发布职位信息，查看风险等级、命中项与岗位画像</p>
      </div>
      <div class="page-head-actions">
        <el-button :loading="loading" @click="onRefresh">刷新</el-button>
      </div>
    </header>

    <section class="zpy-card admin-panel">
      <div class="filter-bar">
        <el-input
          v-model="keyword"
          class="filter-input"
          placeholder="搜索职位名称 / 公司名称"
          clearable
          @keyup.enter="onSearch"
          @clear="onSearch"
        />
        <el-button type="primary" @click="onSearch">搜索</el-button>
        <el-button @click="onReset">重置</el-button>
      </div>

      <el-table v-loading="loading" :data="items" row-key="jobId" class="data-table">
        <el-table-column prop="title" label="职位" min-width="160" show-overflow-tooltip>
          <template #default="{ row }">
            <span class="cell-primary">{{ displayText(row.title) }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="companyName" label="公司" min-width="140" show-overflow-tooltip>
          <template #default="{ row }">
            {{ displayText(row.companyName) }}
          </template>
        </el-table-column>
        <el-table-column prop="city" label="城市" min-width="80" show-overflow-tooltip>
          <template #default="{ row }">
            {{ displayText(row.city) }}
          </template>
        </el-table-column>
        <el-table-column label="薪资（元/月）" min-width="130">
          <template #default="{ row }">
            <span class="cell-time zpy-num">{{ formatSalary(row.salaryMin, row.salaryMax) }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="submittedAt" label="提交时间" min-width="150">
          <template #default="{ row }">
            <span class="cell-time zpy-num">{{ formatDateTime(row.submittedAt) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="风险等级" width="90" align="center">
          <template #default="{ row }">
            <el-tag :type="riskLevelMeta(row.riskLevel).type" effect="light">
              {{ riskLevelMeta(row.riskLevel).label }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="命中项摘要" min-width="190">
          <template #default="{ row }">
            <span v-if="hitLabels(row.hitItems).length === 0" class="muted-text">-</span>
            <span v-else class="hit-summary">
              <span class="hit-text">{{ hitPreviewText(row.hitItems) }}</span>
              <el-tooltip
                v-if="hitExtraCount(row.hitItems) > 0"
                :content="hitAllText(row.hitItems)"
                placement="top"
              >
                <el-tag type="info" size="small" class="hit-more">+{{ hitExtraCount(row.hitItems) }}</el-tag>
              </el-tooltip>
            </span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="80" align="center" fixed="right">
          <template #default="{ row }">
            <el-button link type="primary" @click="openDetail(row.jobId)">查看</el-button>
          </template>
        </el-table-column>
        <template #empty>
          <ZpyEmpty :description="emptyText" compact />
        </template>
      </el-table>

      <div class="pagination-wrap">
        <el-pagination
          v-model:current-page="page"
          :page-size="PAGE_SIZE"
          :total="total"
          layout="total, prev, pager, next, jumper"
          @current-change="onPageChange"
        />
      </div>
    </section>

    <!-- 职位审核详情抽屉 -->
    <el-drawer
      v-model="drawerVisible"
      title="职位审核详情"
      size="680px"
      @closed="onDrawerClosed"
    >
      <div v-loading="detailLoading" class="drawer-body">
        <ZpyEmpty
          v-if="detailError && !activeJob"
          title="职位详情加载失败"
          :description="detailError"
        >
          <el-button type="primary" @click="reloadDetail">重试</el-button>
        </ZpyEmpty>

        <template v-else-if="activeJob">
          <!-- 职位信息 -->
          <section class="drawer-section">
            <h3 class="section-title">职位信息</h3>
            <el-descriptions :column="2" border>
              <el-descriptions-item label="职位名称" :span="2">
                {{ displayText(activeJob.title) }}
              </el-descriptions-item>
              <el-descriptions-item label="公司">
                {{ displayText(activeJob.companyName) }}
              </el-descriptions-item>
              <el-descriptions-item label="职位状态">
                <el-tag :type="jobStatusMeta(activeJob.status).type" size="small" effect="light">
                  {{ jobStatusMeta(activeJob.status).label }}
                </el-tag>
              </el-descriptions-item>
              <el-descriptions-item label="城市">
                {{ displayText(activeJob.city) }}
              </el-descriptions-item>
              <el-descriptions-item label="职位类别">
                {{ displayText(activeJob.category) }}
              </el-descriptions-item>
              <el-descriptions-item label="薪资">
                <span class="zpy-num">{{ salaryText }}</span>
              </el-descriptions-item>
              <el-descriptions-item label="工作类型">
                {{ workTypeLabel(activeJob.workType) }}
              </el-descriptions-item>
              <el-descriptions-item label="经验要求">
                {{ displayText(activeJob.experience) }}
              </el-descriptions-item>
              <el-descriptions-item label="学历要求">
                {{ displayText(activeJob.education) }}
              </el-descriptions-item>
              <el-descriptions-item label="招聘人数">
                <span class="zpy-num">{{ activeJob.headcount ?? '-' }}</span>
              </el-descriptions-item>
              <el-descriptions-item v-if="activeJob.rejectReason" label="驳回原因" :span="2">
                {{ activeJob.rejectReason }}
              </el-descriptions-item>
            </el-descriptions>
            <div class="block">
              <div class="block-label">职位描述</div>
              <div class="job-description">{{ activeJob.description || '暂无职位描述' }}</div>
            </div>
          </section>

          <!-- 岗位画像 -->
          <section class="drawer-section">
            <h3 class="section-title">岗位画像</h3>
            <template v-if="profile">
              <div class="block">
                <div class="block-label">技能标签</div>
                <div v-if="profile.skills.length > 0" class="skill-tags">
                  <el-tag
                    v-for="(skill, idx) in profile.skills"
                    :key="`${skill}-${idx}`"
                    size="small"
                    effect="plain"
                    type="info"
                  >
                    {{ skill }}
                  </el-tag>
                </div>
                <p v-else class="muted-text">暂无技能标签</p>
              </div>
              <div class="block">
                <div class="block-label">能力维度</div>
                <el-table
                  v-if="profile.dimensions.length > 0"
                  :data="profile.dimensions"
                  size="small"
                  class="mini-table"
                >
                  <el-table-column prop="name" label="维度" min-width="110">
                    <template #default="{ row }">
                      {{ displayText(row.name) }}
                    </template>
                  </el-table-column>
                  <el-table-column label="权重" width="86" align="center">
                    <template #default="{ row }">
                      <span class="cell-time zpy-num">{{ formatWeight(row.weight) }}</span>
                    </template>
                  </el-table-column>
                  <el-table-column prop="requirement" label="要求" min-width="200">
                    <template #default="{ row }">
                      {{ displayText(row.requirement) }}
                    </template>
                  </el-table-column>
                </el-table>
                <p v-else class="muted-text">暂无能力维度</p>
              </div>
              <div v-if="profile.summary" class="block">
                <div class="block-label">画像摘要</div>
                <p class="block-text">{{ profile.summary }}</p>
              </div>
            </template>
            <ZpyEmpty v-else description="暂无岗位画像" compact />
          </section>

          <!-- 最新审核信息 -->
          <section class="drawer-section">
            <h3 class="section-title">最新审核信息</h3>
            <template v-if="review">
              <el-descriptions :column="2" border>
                <el-descriptions-item label="风险等级">
                  <el-tag :type="riskLevelMeta(review.riskLevel).type" effect="light">
                    {{ riskLevelMeta(review.riskLevel).label }}
                  </el-tag>
                </el-descriptions-item>
                <el-descriptions-item label="审核结论">
                  {{ reviewDecisionLabel(review.decision) }}
                </el-descriptions-item>
              </el-descriptions>
              <div class="block">
                <div class="block-label">风险摘要</div>
                <p class="block-text">{{ review.summary || '暂无摘要' }}</p>
              </div>
              <div class="block">
                <div class="block-label">命中项（{{ review.hitItems.length }}）</div>
                <ul v-if="review.hitItems.length > 0" class="hit-list">
                  <li
                    v-for="(item, idx) in review.hitItems"
                    :key="`${item.keyword}-${idx}`"
                    class="hit-item"
                  >
                    <div class="hit-head">
                      <el-tag v-if="item.category" type="info" size="small" effect="plain">
                        {{ item.category }}
                      </el-tag>
                      <span class="hit-keyword">{{ item.keyword || '-' }}</span>
                    </div>
                    <p class="hit-reason">{{ item.reason || '无说明' }}</p>
                  </li>
                </ul>
                <p v-else class="muted-text">未命中风险项</p>
              </div>
              <div v-if="review.reason" class="block">
                <div class="block-label">审核意见</div>
                <p class="block-text">{{ review.reason }}</p>
              </div>
            </template>
            <ZpyEmpty v-else description="暂无审核信息" compact />
          </section>
        </template>

        <el-skeleton v-else-if="detailLoading" :rows="10" />
        <ZpyEmpty v-else description="暂无职位详情" compact />
      </div>

      <template #footer>
        <div class="drawer-footer">
          <el-button @click="drawerVisible = false">关闭</el-button>
          <el-button
            v-if="activeJob && (activeJob.status === 'PUBLISHED' || activeJob.status === 'PAUSED')"
            type="warning"
            :loading="offlining"
            :disabled="!activeJob || actionBusy"
            @click="openOfflineDialog"
          >
            下架
          </el-button>
          <el-button
            type="danger"
            :loading="rejecting"
            :disabled="!activeJob || actionBusy"
            @click="openRejectDialog"
          >
            驳回
          </el-button>
          <el-button
            type="success"
            :loading="approving"
            :disabled="!activeJob || actionBusy"
            @click="onApprove"
          >
            通过
          </el-button>
        </div>
      </template>
    </el-drawer>

    <!-- 驳回弹窗：reason 必填 -->
    <el-dialog
      v-model="rejectDialogVisible"
      title="驳回职位"
      width="480px"
      append-to-body
      :close-on-click-modal="false"
      :close-on-press-escape="!rejecting"
      :show-close="!rejecting"
    >
      <el-form
        ref="rejectFormRef"
        :model="rejectForm"
        :rules="rejectRules"
        label-position="top"
        @submit.prevent
      >
        <el-form-item label="驳回原因" prop="reason">
          <el-input
            v-model="rejectForm.reason"
            type="textarea"
            :rows="4"
            maxlength="500"
            show-word-limit
            placeholder="请填写驳回原因（必填），将通知 HR"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="rejecting" @click="rejectDialogVisible = false">取消</el-button>
        <el-button type="danger" :loading="rejecting" @click="submitReject">确认驳回</el-button>
      </template>
    </el-dialog>

    <!-- 下架弹窗：reason 选填 -->
    <el-dialog
      v-model="offlineDialogVisible"
      title="下架职位"
      width="480px"
      append-to-body
      :close-on-click-modal="false"
      :close-on-press-escape="!offlining"
      :show-close="!offlining"
    >
      <el-form label-position="top" @submit.prevent>
        <el-form-item label="下架原因（选填）">
          <el-input
            v-model="offlineForm.reason"
            type="textarea"
            :rows="4"
            maxlength="500"
            show-word-limit
            placeholder="选填，将随下架通知一并告知 HR"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="offlining" @click="offlineDialogVisible = false">取消</el-button>
        <el-button type="warning" :loading="offlining" @click="submitOffline">确认下架</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.filter-input {
  width: 280px;
}

.data-table {
  width: 100%;
}

.hit-summary {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  max-width: 100%;
}

.hit-text {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.hit-more {
  flex: none;
}

/* 抽屉 */
.drawer-body {
  min-height: 240px;
}

.drawer-section + .drawer-section {
  margin-top: 24px;
  padding-top: 20px;
  border-top: 1px solid var(--zpy-line);
}

.section-title {
  margin: 0 0 12px;
  font-size: 15px;
  font-weight: 500;
  color: var(--zpy-ink);
}

.block {
  margin-top: 16px;
}

.block-label {
  margin-bottom: 8px;
  font-size: 13px;
  font-weight: 500;
  color: var(--zpy-ink-2);
}

.block-text {
  margin: 0;
  font-size: 13px;
  line-height: 1.7;
  color: var(--zpy-ink);
  white-space: pre-wrap;
  word-break: break-word;
}

.job-description {
  padding: 12px 16px;
  font-size: 13px;
  line-height: 1.8;
  color: var(--zpy-ink-2);
  white-space: pre-wrap;
  word-break: break-word;
  background-color: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.mini-table {
  width: 100%;
}

.skill-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.hit-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.hit-item {
  padding: 10px 12px;
  background-color: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.hit-head {
  display: flex;
  align-items: center;
  gap: 8px;
}

.hit-keyword {
  font-size: 13px;
  font-weight: 500;
  color: var(--zpy-ink);
  word-break: break-word;
}

.hit-reason {
  margin: 6px 0 0;
  font-size: 13px;
  line-height: 1.6;
  color: var(--zpy-ink-2);
  white-space: pre-wrap;
  word-break: break-word;
}

.drawer-footer {
  display: flex;
  justify-content: flex-end;
}
</style>
