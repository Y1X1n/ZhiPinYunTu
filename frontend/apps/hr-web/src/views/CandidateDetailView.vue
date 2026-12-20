<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import { fetchApplicationDetail, rejectApplication } from '../api';
import type { ApplicationDetail, ApplicationStatus, MatchDimensions } from '../api';
import ResumeSnapshotPanel from '../components/ResumeSnapshotPanel.vue';
import {
  APPLICATION_STATUS_LABEL,
  APPLICATION_STATUS_TAG,
  MATCH_DIMENSION_ITEMS,
  MATCH_STATUS_LABEL,
  OPERATOR_TYPE_LABEL,
  applicationStatusLabel,
  type TagType,
} from '../constants/labels';
import { formatDateTime, getErrorMessage } from '../utils/format';

/**
 * 候选人详情（HR-CAND-02 / HR-CAND-03 / HR-CAND-04）：
 * - GET /api/application/applications/{id}（HR 视角：含 matchScore / matchDimensions / matchReason）；
 * - 基本信息、匹配评分卡片（总分 + 5 维度 + 理由；RUNNING / FAILED / PENDING 占位说明）、
 *   简历快照（ResumeSnapshotPanel）、投递时间线；
 * - 「标记不合适」弹窗可填 remark → POST /api/application/applications/{id}/reject {remark}；
 * - 「邀请面试」「沟通」按钮禁用并标注「M2 开放」。
 */
type MatchViewState = 'RUNNING' | 'FAILED' | 'PENDING' | 'NO_SCORE' | 'DONE';

/** 允许 HR 标记不合适的状态（M1_CONTRACTS §6：TO_REVIEW / CHATTING / INTERVIEW_DONE） */
const REJECTABLE_STATUSES: readonly ApplicationStatus[] = ['TO_REVIEW', 'CHATTING', 'INTERVIEW_DONE'];

const route = useRoute();
const router = useRouter();

const applicationId = computed<string>(() => {
  const raw = route.params.applicationId;
  const value = Array.isArray(raw) ? raw[0] : raw;
  return value ?? '';
});

const loading = ref(false);
const loadError = ref('');
const detail = ref<ApplicationDetail | null>(null);

const rejectDialogVisible = ref(false);
const rejectRemark = ref('');
const rejecting = ref(false);

async function loadDetail(): Promise<void> {
  if (!applicationId.value) {
    detail.value = null;
    loadError.value = '缺少投递记录编号';
    return;
  }
  loading.value = true;
  loadError.value = '';
  try {
    detail.value = await fetchApplicationDetail(applicationId.value);
  } catch (err) {
    detail.value = null;
    loadError.value = getErrorMessage(err, '候选人详情加载失败，请稍后重试');
    ElMessage.error(loadError.value);
  } finally {
    loading.value = false;
  }
}

watch(
  applicationId,
  () => {
    void loadDetail();
  },
  { immediate: true },
);

const seekerName = computed(() => {
  const current = detail.value;
  if (!current) {
    return '';
  }
  return current.seekerName || current.resumeSnapshot?.basic?.name || '未命名候选人';
});

const statusLabel = computed(() => {
  const status = detail.value?.status;
  return status ? (APPLICATION_STATUS_LABEL[status] ?? status) : '';
});

const statusTag = computed<TagType>(() => {
  const status = detail.value?.status;
  return status ? (APPLICATION_STATUS_TAG[status] ?? 'info') : 'info';
});

const canReject = computed(() => {
  const status = detail.value?.status;
  return status ? REJECTABLE_STATUSES.includes(status) : false;
});

const matchState = computed<MatchViewState>(() => {
  const current = detail.value;
  if (!current) {
    return 'NO_SCORE';
  }
  if (current.matchStatus === 'RUNNING') {
    return 'RUNNING';
  }
  if (current.matchStatus === 'FAILED') {
    return 'FAILED';
  }
  if (current.matchStatus === 'PENDING') {
    return 'PENDING';
  }
  if (typeof current.matchScore === 'number') {
    return 'DONE';
  }
  return 'NO_SCORE';
});

const matchDimensions = computed<MatchDimensions>(() => detail.value?.matchDimensions ?? {});
const timeline = computed(() => detail.value?.timeline ?? []);

function dimensionScore(key: keyof MatchDimensions): number | null {
  const value = matchDimensions.value[key];
  return typeof value === 'number' && !Number.isNaN(value) ? value : null;
}

function dimensionPercent(key: keyof MatchDimensions): number {
  const score = dimensionScore(key);
  if (score === null) {
    return 0;
  }
  return Math.max(0, Math.min(100, Math.round(score)));
}

function scoreColor(score: number): string {
  if (score >= 80) {
    return '#67c23a';
  }
  if (score >= 60) {
    return '#409eff';
  }
  if (score >= 40) {
    return '#e6a23c';
  }
  return '#f56c6c';
}

function progressColor(key: keyof MatchDimensions): string {
  return scoreColor(dimensionPercent(key));
}

function operatorLabel(type?: string | null): string {
  if (!type) {
    return '';
  }
  return OPERATOR_TYPE_LABEL[type] ?? type;
}

function openRejectDialog(): void {
  if (!canReject.value) {
    return;
  }
  rejectRemark.value = '';
  rejectDialogVisible.value = true;
}

async function confirmReject(): Promise<void> {
  if (rejecting.value) {
    return;
  }
  rejecting.value = true;
  try {
    await rejectApplication(applicationId.value, rejectRemark.value);
    rejectDialogVisible.value = false;
    ElMessage.success('已标记为不合适');
    await loadDetail();
  } catch (err) {
    ElMessage.error(getErrorMessage(err));
  } finally {
    rejecting.value = false;
  }
}

function goBack(): void {
  void router.push('/candidates');
}
</script>

<template>
  <div class="candidate-detail-page" v-loading="loading">
    <el-result
      v-if="loadError && !loading"
      icon="error"
      title="候选人详情加载失败"
      :sub-title="loadError"
    >
      <template #extra>
        <el-button @click="goBack">返回列表</el-button>
        <el-button type="primary" @click="loadDetail">重新加载</el-button>
      </template>
    </el-result>

    <template v-else-if="detail">
      <div class="page-header">
        <div class="page-header-left">
          <el-button @click="goBack">返回列表</el-button>
          <span class="page-title">{{ seekerName }}</span>
          <el-tag :type="statusTag" effect="light">{{ statusLabel }}</el-tag>
        </div>
        <div class="page-header-actions">
          <el-button disabled>沟通（M2 开放）</el-button>
          <el-button disabled>邀请面试（M2 开放）</el-button>
          <el-button
            type="danger"
            plain
            :disabled="!canReject || rejecting"
            @click="openRejectDialog"
          >
            标记不合适
          </el-button>
        </div>
      </div>

      <el-card shadow="never" class="section-card">
        <template #header>
          <span class="card-title">基本信息</span>
        </template>
        <el-descriptions :column="3" border size="small">
          <el-descriptions-item label="候选人">{{ seekerName }}</el-descriptions-item>
          <el-descriptions-item label="应聘职位">{{ detail.jobTitle || '-' }}</el-descriptions-item>
          <el-descriptions-item label="当前状态">
            <el-tag :type="statusTag" effect="light" size="small">{{ statusLabel }}</el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="投递时间">
            {{ formatDateTime(detail.createdAt) }}
          </el-descriptions-item>
          <el-descriptions-item label="更新时间">
            {{ formatDateTime(detail.updatedAt) }}
          </el-descriptions-item>
          <el-descriptions-item v-if="detail.companyName" label="招聘企业">
            {{ detail.companyName }}
          </el-descriptions-item>
        </el-descriptions>
      </el-card>

      <el-card shadow="never" class="section-card">
        <template #header>
          <div class="card-header">
            <span class="card-title">匹配评分</span>
            <el-button v-if="matchState === 'RUNNING'" size="small" @click="loadDetail">
              刷新评估结果
            </el-button>
          </div>
        </template>

        <div v-if="matchState === 'RUNNING'" class="match-placeholder">
          <el-tag type="warning" effect="plain">{{ MATCH_STATUS_LABEL.RUNNING }}</el-tag>
          <p>AI 正在评估候选人与职位的匹配度，评分生成后即可查看总分、分维度得分与推荐理由，请稍后刷新。</p>
        </div>
        <div v-else-if="matchState === 'FAILED'" class="match-placeholder">
          <el-tag type="danger" effect="plain">{{ MATCH_STATUS_LABEL.FAILED }}</el-tag>
          <p>匹配评估失败，暂未生成评分与推荐理由；您仍可查看候选人简历并人工判断是否合适。</p>
        </div>
        <div v-else-if="matchState === 'PENDING'" class="match-placeholder">
          <el-tag type="info" effect="plain">{{ MATCH_STATUS_LABEL.PENDING }}</el-tag>
          <p>匹配评估尚未开始，请稍后刷新查看评分结果。</p>
        </div>
        <div v-else-if="matchState === 'NO_SCORE'" class="match-placeholder">
          <el-tag type="info" effect="plain">暂无评分</el-tag>
          <p>暂未获取到匹配评分结果。</p>
        </div>

        <div v-else class="match-content">
          <div class="match-overview">
            <div class="match-total">
              <span class="match-total-value" :style="{ color: scoreColor(detail.matchScore ?? 0) }">
                {{ detail.matchScore }}
              </span>
              <span class="match-total-unit">分</span>
            </div>
            <div class="match-total-label">综合匹配度（满分 100）</div>
          </div>

          <div class="match-dimensions">
            <div v-for="item in MATCH_DIMENSION_ITEMS" :key="item.key" class="dimension-row">
              <span class="dimension-label">{{ item.label }}</span>
              <el-progress
                class="dimension-progress"
                :percentage="dimensionPercent(item.key)"
                :stroke-width="10"
                :show-text="false"
                :color="progressColor(item.key)"
              />
              <span class="dimension-score">{{ dimensionScore(item.key) ?? '-' }}</span>
            </div>
          </div>

          <div class="match-reason">
            <div class="match-reason-label">推荐理由</div>
            <p v-if="detail.matchReason" class="match-reason-text">{{ detail.matchReason }}</p>
            <p v-else class="empty-text">暂无推荐理由</p>
          </div>
        </div>
      </el-card>

      <el-card shadow="never" class="section-card">
        <template #header>
          <span class="card-title">简历快照</span>
        </template>
        <ResumeSnapshotPanel :snapshot="detail.resumeSnapshot" />
      </el-card>

      <el-card shadow="never" class="section-card">
        <template #header>
          <span class="card-title">投递时间线</span>
        </template>
        <el-timeline v-if="timeline.length > 0">
          <el-timeline-item
            v-for="(item, index) in timeline"
            :key="item.id ?? index"
            :timestamp="formatDateTime(item.createdAt)"
            placement="top"
          >
            <div class="timeline-title">
              {{ applicationStatusLabel(item.toStatus) }}
              <span v-if="item.operatorType" class="timeline-operator">
                （{{ operatorLabel(item.operatorType) }}）
              </span>
            </div>
            <div v-if="item.remark" class="timeline-remark">{{ item.remark }}</div>
          </el-timeline-item>
        </el-timeline>
        <p v-else class="empty-text">暂无状态记录</p>
      </el-card>
    </template>

    <el-dialog
      v-model="rejectDialogVisible"
      title="标记不合适"
      width="480px"
      :close-on-click-modal="false"
      :close-on-press-escape="!rejecting"
      :show-close="!rejecting"
    >
      <p class="dialog-tip">
        标记后候选人投递状态将变更为「不合适」，并通知候选人。该操作不可撤销，请谨慎操作。
      </p>
      <el-form label-position="top" @submit.prevent>
        <el-form-item label="不合适原因（选填）">
          <el-input
            v-model="rejectRemark"
            type="textarea"
            :rows="4"
            maxlength="500"
            show-word-limit
            placeholder="可填写不合适的原因说明，将记录在投递时间线中"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="rejecting" @click="rejectDialogVisible = false">取消</el-button>
        <el-button type="danger" :loading="rejecting" @click="confirmReject">确认标记不合适</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.candidate-detail-page {
  min-height: 240px;
}

.page-header {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 16px;
}

.page-header-left {
  display: flex;
  align-items: center;
  gap: 12px;
}

.page-title {
  font-size: 16px;
  font-weight: 600;
  color: #1f2d3d;
}

.page-header-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.page-header-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

.section-card {
  margin-bottom: 16px;
}

.card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.card-title {
  font-size: 15px;
  font-weight: 600;
  color: #1f2d3d;
}

.match-placeholder {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
  padding: 20px 16px;
  text-align: center;
}

.match-placeholder p {
  max-width: 520px;
  margin: 0;
  font-size: 13px;
  line-height: 1.7;
  color: #909399;
}

.match-content {
  display: flex;
  flex-direction: column;
  gap: 20px;
}

.match-overview {
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 16px;
  background-color: #f5f7fa;
  border-radius: 6px;
}

.match-total {
  display: flex;
  align-items: baseline;
  gap: 4px;
  line-height: 1;
}

.match-total-value {
  font-size: 48px;
  font-weight: 700;
}

.match-total-unit {
  font-size: 16px;
  color: #606266;
}

.match-total-label {
  margin-top: 8px;
  font-size: 13px;
  color: #909399;
}

.match-dimensions {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(320px, 1fr));
  gap: 12px 32px;
}

.dimension-row {
  display: flex;
  align-items: center;
  gap: 12px;
}

.dimension-label {
  flex-shrink: 0;
  width: 40px;
  font-size: 13px;
  color: #606266;
}

.dimension-progress {
  flex: 1;
  min-width: 0;
}

.dimension-score {
  flex-shrink: 0;
  width: 36px;
  font-size: 14px;
  font-weight: 600;
  color: #303133;
  text-align: right;
}

.match-reason {
  padding: 12px 14px;
  background-color: #f5f7fa;
  border-radius: 6px;
}

.match-reason-label {
  margin-bottom: 6px;
  font-size: 13px;
  font-weight: 600;
  color: #1f2d3d;
}

.match-reason-text {
  margin: 0;
  font-size: 13px;
  line-height: 1.8;
  color: #606266;
  white-space: pre-wrap;
}

.empty-text {
  margin: 0;
  font-size: 13px;
  color: #909399;
}

.timeline-title {
  font-size: 14px;
  font-weight: 500;
  color: #1f2d3d;
}

.timeline-operator {
  font-size: 12px;
  font-weight: 400;
  color: #909399;
}

.timeline-remark {
  margin-top: 4px;
  font-size: 13px;
  line-height: 1.6;
  color: #606266;
  white-space: pre-wrap;
}

.dialog-tip {
  margin: 0 0 12px;
  font-size: 13px;
  line-height: 1.6;
  color: #606266;
}
</style>
