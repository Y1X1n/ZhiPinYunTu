<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { showToast } from 'vant';
import { diagnoseResume, getMyResumes } from '../api';
import type { DiagnosisIssue, DiagnosisSuggestion, Resume, ResumeDiagnosis } from '../api';
import { diagnosisSeverityMeta } from '../utils/constants';
import { formatDateTime, getErrorMessage, toText } from '../utils/format';
import { goBackOr } from '../utils/navigation';
import { getResumeId, pickDefaultResume } from '../utils/resume';

/**
 * AI 简历诊断（`/h5/resume/diagnosis`）：
 * - 加载当前简历（GET /api/resume/resumes/mine，取默认简历；无简历提示并引导返回）；
 * - 「开始 AI 诊断」→ POST /api/resume/resumes/{id}/diagnose → 展示完整度分数、summary、
 *   issues（severity 标签 HIGH 红 / MEDIUM 橙 / LOW 灰 + field + message）、suggestions、matchAdvice；
 * - 可重复点击诊断刷新结果；首次进入若有 lastDiagnosis 则直接展示最近一次结果。
 */
const router = useRouter();

const loading = ref(true);
const loadError = ref('');
const resume = ref<Resume | null>(null);
const diagnosis = ref<ResumeDiagnosis | null>(null);
const diagnosedAt = ref('');
const diagnosing = ref(false);

const resumeName = computed(() => toText(resume.value?.basic?.name) || '未命名简历');
const resumeSubtitle = computed(() => {
  const current = resume.value;
  if (!current) {
    return '';
  }
  const parts = [current.isDefault ? '默认简历' : '在线简历'];
  const category = toText(current.intent?.expectedCategory);
  parts.push(category || '未填写期望职位');
  return parts.join(' · ');
});

const score = computed(() => {
  const raw = diagnosis.value?.completenessScore;
  const value = typeof raw === 'number' && Number.isFinite(raw) ? raw : 0;
  return Math.min(100, Math.max(0, Math.round(value)));
});

const scoreText = computed(() => `${score.value}分`);
const summaryText = computed(() => toText(diagnosis.value?.summary));
const matchAdviceText = computed(() => toText(diagnosis.value?.matchAdvice));

const issues = computed<DiagnosisIssue[]>(() => {
  const list = diagnosis.value?.issues;
  return Array.isArray(list) ? list.filter((item) => item && (item.message || item.field)) : [];
});

const suggestions = computed<DiagnosisSuggestion[]>(() => {
  const list = diagnosis.value?.suggestions;
  return Array.isArray(list) ? list.filter((item) => item && (item.suggestion || item.field)) : [];
});

async function loadResume(): Promise<void> {
  loading.value = true;
  loadError.value = '';
  try {
    const list = await getMyResumes();
    const valid = (Array.isArray(list) ? list : []).filter((item) => getResumeId(item));
    const target = pickDefaultResume(valid);
    resume.value = target;
    if (target?.lastDiagnosis) {
      diagnosis.value = target.lastDiagnosis;
      diagnosedAt.value = target.diagnosedAt ?? '';
    } else {
      diagnosis.value = null;
      diagnosedAt.value = '';
    }
  } catch (err) {
    loadError.value = getErrorMessage(err, '简历加载失败，请稍后重试');
    showToast(loadError.value);
  } finally {
    loading.value = false;
  }
}

async function onDiagnose(): Promise<void> {
  if (diagnosing.value) {
    return;
  }
  const current = resume.value;
  const id = current ? getResumeId(current) : '';
  if (!id) {
    showToast('请先创建在线简历');
    await router.push('/h5/resume');
    return;
  }
  diagnosing.value = true;
  try {
    const result = await diagnoseResume(id);
    diagnosis.value = result;
    diagnosedAt.value = new Date().toISOString();
    if (current) {
      resume.value = { ...current, lastDiagnosis: result, diagnosedAt: diagnosedAt.value };
    }
    showToast('诊断完成');
  } catch (err) {
    // 41003 等错误统一展示后端 message
    showToast(getErrorMessage(err, '简历诊断失败，请稍后重试'));
  } finally {
    diagnosing.value = false;
  }
}

function goResume(): void {
  void router.push('/h5/resume');
}

function goBack(): void {
  goBackOr(router, '/h5/resume');
}

onMounted(() => {
  void loadResume();
});
</script>

<template>
  <div class="page-shell diagnosis-page">
    <van-nav-bar title="AI 简历诊断" left-arrow safe-area-inset-top @click-left="goBack" />

    <div v-if="loading" class="state-block">
      <van-loading size="24px" vertical>简历加载中…</van-loading>
    </div>

    <div v-else-if="loadError" class="state-block">
      <p class="error-text">{{ loadError }}</p>
      <van-button size="small" round type="primary" plain @click="loadResume">重试</van-button>
    </div>

    <van-empty v-else-if="!resume" description="还没有在线简历，请先创建简历再诊断">
      <van-button round type="primary" @click="goResume">去创建简历</van-button>
    </van-empty>

    <template v-else>
      <section class="card resume-bar">
        <div class="resume-bar-info">
          <p class="resume-bar-name">{{ resumeName }}</p>
          <p class="resume-bar-sub">{{ resumeSubtitle }}</p>
        </div>
        <van-button
          round
          type="primary"
          size="small"
          class="diagnose-btn"
          :loading="diagnosing"
          loading-text="诊断中..."
          @click="onDiagnose"
        >
          开始 AI 诊断
        </van-button>
      </section>

      <div v-if="diagnosing && !diagnosis" class="state-block">
        <van-loading size="24px" vertical>AI 正在分析你的简历，请稍候…</van-loading>
      </div>

      <template v-if="diagnosis">
        <section class="card score-card">
          <div class="score-circle">
            <van-circle
              :current-rate="score"
              :rate="score"
              :speed="60"
              :text="scoreText"
              :stroke-width="8"
              size="116px"
              color="#1989fa"
              layer-color="#ebedf0"
            />
          </div>
          <div class="score-info">
            <p class="score-title">简历完整度</p>
            <p class="score-summary">{{ summaryText || '暂无诊断总结' }}</p>
            <p v-if="diagnosedAt" class="score-time">诊断时间：{{ formatDateTime(diagnosedAt) }}</p>
          </div>
        </section>

        <section class="card detail-card">
          <h2 class="section-title">
            发现的问题
            <span class="count-badge">{{ issues.length }}</span>
          </h2>
          <p v-if="issues.length === 0" class="muted-text">未发现明显问题，简历状态良好</p>
          <ul v-else class="issue-list">
            <li
              v-for="(issue, index) in issues"
              :key="`${issue.field}-${index}`"
              class="issue-item"
            >
              <div class="issue-head">
                <van-tag :color="diagnosisSeverityMeta(issue.severity).color" round>
                  {{ diagnosisSeverityMeta(issue.severity).label }}
                </van-tag>
                <span v-if="toText(issue.field)" class="issue-field">{{ issue.field }}</span>
              </div>
              <p class="issue-message">{{ issue.message }}</p>
            </li>
          </ul>
        </section>

        <section class="card detail-card">
          <h2 class="section-title">
            优化建议
            <span class="count-badge">{{ suggestions.length }}</span>
          </h2>
          <p v-if="suggestions.length === 0" class="muted-text">暂无优化建议</p>
          <ul v-else class="suggestion-list">
            <li
              v-for="(item, index) in suggestions"
              :key="`${item.field}-${index}`"
              class="suggestion-item"
            >
              <span class="suggestion-index">{{ index + 1 }}</span>
              <div class="suggestion-body">
                <p v-if="toText(item.field)" class="suggestion-field">{{ item.field }}</p>
                <p class="suggestion-text">{{ item.suggestion }}</p>
              </div>
            </li>
          </ul>
        </section>

        <section v-if="matchAdviceText" class="card detail-card">
          <h2 class="section-title">求职匹配建议</h2>
          <p class="match-advice">{{ matchAdviceText }}</p>
        </section>
      </template>

      <section v-else-if="!diagnosing" class="card diagnosis-empty">
        <van-icon name="bulb-o" class="diagnosis-empty-icon" />
        <p class="diagnosis-empty-text">
          还没有诊断记录。点击上方「开始 AI 诊断」，AI 将从简历完整度、存在问题与优化方向为你生成诊断报告。
        </p>
      </section>
    </template>
  </div>
</template>

<style scoped>
.resume-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-top: 10px;
}

.resume-bar-info {
  flex: 1;
  min-width: 0;
}

.resume-bar-name {
  margin: 0;
  overflow: hidden;
  font-size: 16px;
  font-weight: 600;
  color: #323233;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.resume-bar-sub {
  margin: 4px 0 0;
  overflow: hidden;
  font-size: 12px;
  color: #969799;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.diagnose-btn {
  flex-shrink: 0;
  min-width: 108px;
}

.score-card {
  display: flex;
  align-items: center;
  gap: 14px;
}

.score-circle {
  flex-shrink: 0;
}

.score-info {
  flex: 1;
  min-width: 0;
}

.score-title {
  margin: 0;
  font-size: 13px;
  color: #969799;
}

.score-summary {
  margin: 6px 0 0;
  font-size: 14px;
  line-height: 1.6;
  color: #323233;
  white-space: pre-wrap;
  word-break: break-word;
}

.score-time {
  margin: 6px 0 0;
  font-size: 12px;
  color: #969799;
}

.detail-card {
  padding-bottom: 14px;
}

.count-badge {
  display: inline-block;
  min-width: 18px;
  margin-left: 4px;
  padding: 0 5px;
  font-size: 12px;
  font-weight: 500;
  line-height: 18px;
  color: #1989fa;
  text-align: center;
  background-color: #e8f3ff;
  border-radius: 9px;
}

.issue-list,
.suggestion-list {
  margin: 0;
  padding: 0;
  list-style: none;
}

.issue-item + .issue-item {
  margin-top: 12px;
  padding-top: 12px;
  border-top: 1px solid #f2f3f5;
}

.issue-head {
  display: flex;
  align-items: center;
  gap: 8px;
}

.issue-field {
  overflow: hidden;
  font-size: 12px;
  color: #969799;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.issue-message {
  margin: 6px 0 0;
  font-size: 14px;
  line-height: 1.6;
  color: #3c3d3f;
  white-space: pre-wrap;
  word-break: break-word;
}

.suggestion-item {
  display: flex;
  gap: 10px;
}

.suggestion-item + .suggestion-item {
  margin-top: 12px;
  padding-top: 12px;
  border-top: 1px solid #f2f3f5;
}

.suggestion-index {
  display: flex;
  flex: 0 0 20px;
  align-items: center;
  justify-content: center;
  width: 20px;
  height: 20px;
  margin-top: 1px;
  font-size: 12px;
  font-weight: 600;
  color: #1989fa;
  background-color: #e8f3ff;
  border-radius: 50%;
}

.suggestion-body {
  flex: 1;
  min-width: 0;
}

.suggestion-field {
  margin: 0 0 2px;
  font-size: 13px;
  font-weight: 600;
  color: #323233;
}

.suggestion-text {
  margin: 0;
  font-size: 14px;
  line-height: 1.6;
  color: #3c3d3f;
  white-space: pre-wrap;
  word-break: break-word;
}

.match-advice {
  margin: 0;
  font-size: 14px;
  line-height: 1.7;
  color: #3c3d3f;
  white-space: pre-wrap;
  word-break: break-word;
}

.diagnosis-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
  margin-top: 10px;
  padding: 28px 20px;
  text-align: center;
}

.diagnosis-empty-icon {
  font-size: 32px;
  color: #1989fa;
}

.diagnosis-empty-text {
  margin: 0;
  font-size: 13px;
  line-height: 1.7;
  color: #646566;
}
</style>
