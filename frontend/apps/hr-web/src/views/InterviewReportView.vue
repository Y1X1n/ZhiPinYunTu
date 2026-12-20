<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import { fetchInterviewInviteDetail } from '../api';
import type {
  InterviewInviteDetail,
  InterviewReportItem,
  InterviewReportScoreItem,
  ReportItemScoreDetail,
} from '../api';
import {
  inviteStatusLabel,
  inviteStatusTag,
  suggestionLabel,
  suggestionTag,
  type TagType,
} from '../constants/labels';
import { formatDateTime, getErrorMessage } from '../utils/format';

/**
 * 面试评估报告（HR-INT-03）：
 * - GET /api/application/interview-invites/{id}（HR 视角：含 seekerName / sessionProgress / report）；
 * - reportReady !== true 或 report 为空 → 展示「评估中，请稍后刷新」+ 刷新按钮（不展示报告内容）；
 * - 有 report 时展示：综合评分 overallScore、结论 suggestion（HIRE 绿 / CONSIDER 蓝 / NO_HIRE 红）、
 *   维度评分 dimensionScores、优势 strengths、风险提示 risks、综合评语 summary、逐题明细
 *   （兼容 report.items || detail.items，并兼容嵌套 score 对象与 itemScores 平铺评分）。
 */
interface NormalizedReportItem {
  key: string;
  indexLabel: string;
  dimension: string;
  question: string;
  answer: string;
  followupQuestion: string;
  followupAnswer: string;
  score: number | null;
  comment: string;
}

interface DimensionScoreRow {
  dimension: string;
  score: number | null;
  percent: number;
}

const route = useRoute();
const router = useRouter();

const inviteId = computed<string>(() => {
  const raw = route.params.id;
  const value = Array.isArray(raw) ? raw[0] : raw;
  return value ?? '';
});

const loading = ref(false);
const loadError = ref('');
const detail = ref<InterviewInviteDetail | null>(null);

async function loadDetail(): Promise<void> {
  if (!inviteId.value) {
    detail.value = null;
    loadError.value = '缺少面试邀约编号';
    return;
  }
  loading.value = true;
  loadError.value = '';
  try {
    detail.value = await fetchInterviewInviteDetail(inviteId.value);
  } catch (err) {
    detail.value = null;
    loadError.value = getErrorMessage(err, '面试评估报告加载失败，请稍后重试');
    ElMessage.error(loadError.value);
  } finally {
    loading.value = false;
  }
}

watch(
  inviteId,
  () => {
    void loadDetail();
  },
  { immediate: true },
);

function asText(value: unknown): string {
  return typeof value === 'string' ? value.trim() : '';
}

function asNumber(value: unknown): number | null {
  if (typeof value === 'number' && !Number.isNaN(value)) {
    return value;
  }
  if (typeof value === 'string' && value.trim() !== '') {
    const parsed = Number(value);
    return Number.isNaN(parsed) ? null : parsed;
  }
  return null;
}

function isScoreDetail(value: unknown): value is ReportItemScoreDetail {
  return typeof value === 'object' && value !== null;
}

function toStringList(value: unknown): string[] {
  if (!Array.isArray(value)) {
    return [];
  }
  return value.map((entry) => asText(entry)).filter((entry) => entry.length > 0);
}

/** 仅当 reportReady === true 且 report 非空时才展示报告内容 */
const report = computed(() => {
  const current = detail.value;
  if (!current || current.reportReady !== true || !current.report) {
    return null;
  }
  return current.report;
});

const seekerName = computed(() => detail.value?.seekerName || '未命名候选人');

const completedAt = computed<string | null>(() => {
  const current = detail.value;
  if (!current) {
    return null;
  }
  if (current.sessionProgress?.completedAt) {
    return current.sessionProgress.completedAt;
  }
  return current.status === 'COMPLETED' ? (current.updatedAt ?? null) : null;
});

const progressText = computed(() => {
  const progress = detail.value?.sessionProgress;
  if (!progress) {
    return '-';
  }
  return `已作答 ${progress.answeredCount ?? 0}/${progress.total ?? 0} 题`;
});

const overallScore = computed<number | null>(() => {
  const value = asNumber(report.value?.overallScore);
  return value === null ? null : Math.round(value);
});

const suggestionCode = computed(() => asText(report.value?.suggestion).toUpperCase());
const suggestionLabelValue = computed(() => suggestionLabel(suggestionCode.value));
const suggestionTagValue = computed<TagType>(() => suggestionTag(suggestionCode.value));

const dimensionScores = computed<DimensionScoreRow[]>(() => {
  const list = report.value?.dimensionScores;
  if (!Array.isArray(list)) {
    return [];
  }
  return list
    .filter((item) => item && typeof item === 'object')
    .map((item) => {
      const score = asNumber(item.score);
      return {
        dimension: asText(item.dimension) || '未命名维度',
        score,
        percent: score === null ? 0 : Math.max(0, Math.min(100, Math.round(score))),
      };
    });
});

const strengths = computed(() => toStringList(report.value?.strengths));
const risks = computed(() => toStringList(report.value?.risks));
const summaryText = computed(() => asText(report.value?.summary));

function normalizeItems(current: InterviewInviteDetail): NormalizedReportItem[] {
  const currentReport = current.report;
  const reportItemsRaw: InterviewReportItem[] = Array.isArray(currentReport?.items)
    ? currentReport.items
    : [];
  const detailItemsRaw: InterviewReportItem[] = Array.isArray(current.items) ? current.items : [];
  const rawItems = reportItemsRaw.length > 0 ? reportItemsRaw : detailItemsRaw;

  const scoreSource: InterviewReportScoreItem[] =
    Array.isArray(currentReport?.itemScores) && currentReport.itemScores.length > 0
      ? currentReport.itemScores
      : Array.isArray(current.itemScores)
        ? current.itemScores
        : [];
  const scoreByIndex = new Map<number, InterviewReportScoreItem>();
  scoreSource.forEach((entry, position) => {
    const idx = typeof entry.index === 'number' ? entry.index : position;
    scoreByIndex.set(idx, entry);
  });

  if (rawItems.length > 0) {
    return rawItems.map((item, position) => {
      const idx = typeof item.index === 'number' ? item.index : position;
      const scoreEntry = scoreByIndex.get(idx);
      let dimension = asText(item.dimension) || asText(scoreEntry?.dimension) || '未分类维度';
      let comment = asText(item.comment) || asText(scoreEntry?.comment);
      let score: number | null = null;
      if (typeof item.score === 'number') {
        score = asNumber(item.score);
      } else if (isScoreDetail(item.score)) {
        score = asNumber(item.score.score);
        dimension = asText(item.score.dimension) || dimension;
        comment = asText(item.score.comment) || comment;
      }
      if (score === null) {
        score = asNumber(scoreEntry?.score);
      }
      if (!comment) {
        comment = asText(scoreEntry?.comment);
      }
      return {
        key: `item-${idx}-${position}`,
        indexLabel: `第 ${idx + 1} 题`,
        dimension,
        question: asText(item.question),
        answer: asText(item.answer),
        followupQuestion: asText(item.followupQuestion),
        followupAnswer: asText(item.followupAnswer),
        score,
        comment,
      };
    });
  }

  // 兼容：仅返回 itemScores（题库文本缺失）时仍展示维度得分与评语
  return scoreSource.map((entry, position) => {
    const idx = typeof entry.index === 'number' ? entry.index : position;
    return {
      key: `score-${idx}-${position}`,
      indexLabel: `第 ${idx + 1} 题`,
      dimension: asText(entry.dimension) || '未分类维度',
      question: '',
      answer: '',
      followupQuestion: '',
      followupAnswer: '',
      score: asNumber(entry.score),
      comment: asText(entry.comment),
    };
  });
}

const reportItems = computed<NormalizedReportItem[]>(() => {
  const current = detail.value;
  if (!current || !report.value) {
    return [];
  }
  return normalizeItems(current);
});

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

const overallScoreColor = computed(() =>
  overallScore.value === null ? '#606266' : scoreColor(overallScore.value),
);

function itemScoreColor(item: NormalizedReportItem): string {
  return item.score === null ? '#909399' : scoreColor(item.score);
}

function goList(): void {
  void router.push('/interviews');
}
</script>

<template>
  <div class="report-page" v-loading="loading">
    <el-result
      v-if="loadError && !loading"
      icon="error"
      title="面试评估报告加载失败"
      :sub-title="loadError"
    >
      <template #extra>
        <el-button @click="goList">返回面试列表</el-button>
        <el-button type="primary" @click="loadDetail">重新加载</el-button>
      </template>
    </el-result>

    <template v-else-if="detail">
      <div class="page-header">
        <div class="page-header-left">
          <el-button @click="goList">返回面试列表</el-button>
          <span class="page-title">{{ seekerName }} · 面试评估报告</span>
          <el-tag :type="inviteStatusTag(detail.status)" effect="light">
            {{ inviteStatusLabel(detail.status) }}
          </el-tag>
        </div>
        <div class="page-header-actions">
          <el-button :loading="loading" @click="loadDetail">刷新</el-button>
        </div>
      </div>

      <el-card shadow="never" class="section-card">
        <template #header>
          <span class="card-title">面试信息</span>
        </template>
        <el-descriptions :column="3" border size="small">
          <el-descriptions-item label="候选人">{{ seekerName }}</el-descriptions-item>
          <el-descriptions-item label="应聘职位">{{ detail.jobTitle || '-' }}</el-descriptions-item>
          <el-descriptions-item label="完成时间">{{ formatDateTime(completedAt) }}</el-descriptions-item>
          <el-descriptions-item label="确认截止">
            {{ formatDateTime(detail.confirmDeadline) }}
          </el-descriptions-item>
          <el-descriptions-item label="作答截止">
            {{ formatDateTime(detail.answerDeadline) }}
          </el-descriptions-item>
          <el-descriptions-item label="作答进度">{{ progressText }}</el-descriptions-item>
          <el-descriptions-item v-if="detail.note" label="邀约说明" :span="3">
            {{ detail.note }}
          </el-descriptions-item>
          <el-descriptions-item v-if="detail.focus" label="考察重点" :span="3">
            {{ detail.focus }}
          </el-descriptions-item>
        </el-descriptions>
      </el-card>

      <el-card v-if="!report" shadow="never" class="section-card">
        <div class="evaluating">
          <el-tag type="warning" effect="plain">评估中</el-tag>
          <p class="evaluating-title">评估中，请稍后刷新</p>
          <p class="evaluating-tip">
            AI 正在逐题评分并生成综合评估报告，报告生成后刷新本页即可查看完整结果。
          </p>
          <el-button type="primary" :loading="loading" @click="loadDetail">刷新</el-button>
        </div>
      </el-card>

      <template v-else>
        <el-card shadow="never" class="section-card">
          <div class="overview">
            <div class="overview-score">
              <div class="overview-score-line">
                <span class="overview-score-value" :style="{ color: overallScoreColor }">
                  {{ overallScore ?? '-' }}
                </span>
                <span class="overview-score-unit">分</span>
              </div>
              <div class="overview-score-label">综合评分（满分 100）</div>
            </div>
            <div class="overview-conclusion">
              <div class="conclusion-label">评估结论</div>
              <el-tag :type="suggestionTagValue" effect="dark" size="large">
                {{ suggestionLabelValue }}
              </el-tag>
              <p class="conclusion-tip">结论由 AI 结合逐题评分与综合评语生成，仅供招聘决策参考。</p>
            </div>
          </div>
        </el-card>

        <el-card shadow="never" class="section-card">
          <template #header>
            <span class="card-title">维度评分</span>
          </template>
          <div v-if="dimensionScores.length > 0" class="dimension-list">
            <div v-for="item in dimensionScores" :key="item.dimension" class="dimension-row">
              <span class="dimension-label">{{ item.dimension }}</span>
              <el-progress
                class="dimension-progress"
                :percentage="item.percent"
                :stroke-width="10"
                :show-text="false"
                :color="scoreColor(item.score ?? 0)"
              />
              <span class="dimension-score">{{ item.score ?? '-' }}</span>
            </div>
          </div>
          <p v-else class="empty-text">暂无维度评分</p>
        </el-card>

        <el-row :gutter="16">
          <el-col :span="12">
            <el-card shadow="never" class="section-card">
              <template #header>
                <span class="card-title">优势</span>
              </template>
              <ul v-if="strengths.length > 0" class="bullet-list strength-list">
                <li v-for="(text, index) in strengths" :key="index">{{ text }}</li>
              </ul>
              <p v-else class="empty-text">暂无优势分析</p>
            </el-card>
          </el-col>
          <el-col :span="12">
            <el-card shadow="never" class="section-card">
              <template #header>
                <span class="card-title">风险提示</span>
              </template>
              <ul v-if="risks.length > 0" class="bullet-list risk-list">
                <li v-for="(text, index) in risks" :key="index">{{ text }}</li>
              </ul>
              <p v-else class="empty-text">暂无风险提示</p>
            </el-card>
          </el-col>
        </el-row>

        <el-card shadow="never" class="section-card">
          <template #header>
            <span class="card-title">综合评语</span>
          </template>
          <p v-if="summaryText" class="summary-text">{{ summaryText }}</p>
          <p v-else class="empty-text">暂无综合评语</p>
        </el-card>

        <el-card shadow="never" class="section-card">
          <template #header>
            <span class="card-title">逐题明细</span>
          </template>
          <div v-if="reportItems.length > 0" class="item-list">
            <div v-for="item in reportItems" :key="item.key" class="item-card">
              <div class="item-header">
                <div class="item-header-left">
                  <span class="item-index">{{ item.indexLabel }}</span>
                  <el-tag size="small" effect="plain">{{ item.dimension }}</el-tag>
                </div>
                <div class="item-score">
                  得分：<span class="item-score-value" :style="{ color: itemScoreColor(item) }">
                    {{ item.score ?? '-' }}
                  </span>
                  <span v-if="item.score !== null" class="item-score-unit">分</span>
                </div>
              </div>

              <div v-if="item.question" class="item-block">
                <div class="item-block-label">题目</div>
                <p class="item-block-text">{{ item.question }}</p>
              </div>
              <div v-if="item.answer" class="item-block">
                <div class="item-block-label">候选人回答</div>
                <p class="item-block-text">{{ item.answer }}</p>
              </div>
              <div v-if="item.followupQuestion" class="item-block followup-block">
                <div class="item-block-label">追问</div>
                <p class="item-block-text">{{ item.followupQuestion }}</p>
                <template v-if="item.followupAnswer">
                  <div class="item-block-label followup-answer-label">追问回答</div>
                  <p class="item-block-text">{{ item.followupAnswer }}</p>
                </template>
              </div>
              <div v-if="item.comment" class="item-block">
                <div class="item-block-label">评语</div>
                <p class="item-block-text">{{ item.comment }}</p>
              </div>
            </div>
          </div>
          <p v-else class="empty-text">暂无逐题明细</p>
        </el-card>
      </template>
    </template>
  </div>
</template>

<style scoped>
.report-page {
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
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
}

.page-title {
  font-size: 16px;
  font-weight: 600;
  color: #1f2d3d;
}

.page-header-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}

.section-card {
  margin-bottom: 16px;
}

.card-title {
  font-size: 15px;
  font-weight: 600;
  color: #1f2d3d;
}

.evaluating {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
  padding: 24px 16px;
  text-align: center;
}

.evaluating-title {
  margin: 0;
  font-size: 16px;
  font-weight: 600;
  color: #1f2d3d;
}

.evaluating-tip {
  max-width: 460px;
  margin: 0 0 4px;
  font-size: 13px;
  line-height: 1.7;
  color: #909399;
}

.overview {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: center;
  gap: 24px 64px;
  padding: 12px 8px;
  background-color: #f5f7fa;
  border-radius: 6px;
}

.overview-score {
  display: flex;
  flex-direction: column;
  align-items: center;
}

.overview-score-line {
  display: flex;
  align-items: baseline;
  gap: 4px;
  line-height: 1;
}

.overview-score-value {
  font-size: 56px;
  font-weight: 700;
}

.overview-score-unit {
  font-size: 16px;
  color: #606266;
}

.overview-score-label {
  margin-top: 8px;
  font-size: 13px;
  color: #909399;
}

.overview-conclusion {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
  max-width: 420px;
}

.conclusion-label {
  font-size: 13px;
  color: #909399;
}

.conclusion-tip {
  margin: 0;
  font-size: 12px;
  line-height: 1.6;
  color: #909399;
  text-align: center;
}

.dimension-list {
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
  width: 84px;
  overflow: hidden;
  font-size: 13px;
  color: #606266;
  text-overflow: ellipsis;
  white-space: nowrap;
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

.bullet-list {
  margin: 0;
  padding-left: 18px;
}

.bullet-list li {
  margin-bottom: 6px;
  font-size: 13px;
  line-height: 1.8;
  color: #606266;
}

.bullet-list li:last-child {
  margin-bottom: 0;
}

.strength-list li::marker {
  color: #67c23a;
}

.risk-list li::marker {
  color: #e6a23c;
}

.summary-text {
  margin: 0;
  font-size: 13px;
  line-height: 1.9;
  color: #606266;
  white-space: pre-wrap;
}

.item-list {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.item-card {
  padding: 14px 16px;
  border: 1px solid #e4e7ed;
  border-radius: 6px;
}

.item-header {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 10px;
}

.item-header-left {
  display: flex;
  align-items: center;
  gap: 8px;
}

.item-index {
  font-size: 14px;
  font-weight: 600;
  color: #1f2d3d;
}

.item-score {
  font-size: 13px;
  color: #606266;
}

.item-score-value {
  font-size: 18px;
  font-weight: 700;
}

.item-score-unit {
  color: #909399;
}

.item-block {
  margin-top: 10px;
}

.item-block-label {
  margin-bottom: 4px;
  font-size: 12px;
  font-weight: 600;
  color: #909399;
}

.item-block-text {
  margin: 0;
  font-size: 13px;
  line-height: 1.8;
  color: #303133;
  white-space: pre-wrap;
  word-break: break-word;
}

.followup-block {
  padding: 10px 12px;
  background-color: #f5f7fa;
  border-radius: 6px;
}

.followup-answer-label {
  margin-top: 8px;
}

.empty-text {
  margin: 0;
  font-size: 13px;
  color: #909399;
}
</style>
