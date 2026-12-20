<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { showToast } from 'vant';
import { ApiError, getToken } from '@zpy/shared';
import { applyForJob, getJobDetail, getMyResumes, reportJob } from '../api';
import type { JobDetail, Resume } from '../api';
import { JOB_REPORT_REASONS } from '../utils/constants';
import { formatDateTime, formatSalary, formatWorkType, formatWeight, getErrorMessage, toText } from '../utils/format';
import { goBackOr } from '../utils/navigation';
import { getResumeId, pickDefaultResume } from '../utils/resume';

/**
 * 职位详情（`/h5/jobs/:id`）：
 * - GET /api/job/jobs/{id}：标题、薪资、标签、公司卡片、招聘人数、职位描述（保留换行）、岗位画像；
 * - 底部固定「投递简历」：弹出 ActionSheet 选择本人简历（GET /api/resume/resumes/mine，默认选中默认简历；
 *   无简历 → 提示并跳 `/h5/resume`）→ 确认 → POST /api/application/applications {jobId, resumeId}
 *   → 成功 toast + replace `/h5/applications`；失败展示 ApiError.message（40001 已投递过、40002 已下线等）；
 * - 职位不存在（40010）/ 已下线（40002）展示空态；
 * - 举报职位（M3_CONTRACTS §3、§6.1）：职位详情加载成功且有登录 token 时展示「举报该职位」按钮 →
 *   底部弹层选择举报原因（默认第一项）+ 补充说明（选填，≤200 字）→ POST /api/job/jobs/{id}/report
 *   {reason, detail} → 成功 toast「举报已提交，平台将尽快核实」并关闭弹层；失败 toast 后端 message。
 */
const JOB_GONE_CODES = [40002, 40010];
const DEFAULT_REPORT_REASON = JOB_REPORT_REASONS[0] ?? '';

const route = useRoute();
const router = useRouter();

const loading = ref(true);
const loadError = ref('');
const gone = ref(false);
const job = ref<JobDetail | null>(null);

const resumesLoading = ref(false);
const resumeSheetVisible = ref(false);
const resumes = ref<Resume[]>([]);
const selectedResumeId = ref('');
const applying = ref(false);

const reportVisible = ref(false);
const reportReason = ref(DEFAULT_REPORT_REASON);
const reportDetail = ref('');
const reportSubmitting = ref(false);

const jobIdParam = computed(() => String(route.params.id ?? ''));

/** 举报入口：仅在职位数据存在且本地有登录 token 时展示（页面本身已由路由守卫要求登录） */
const canReport = computed(() => Boolean(job.value) && !gone.value && Boolean(getToken()));

const salaryText = computed(() =>
  job.value
    ? formatSalary(job.value.salaryMin, job.value.salaryMax, job.value.salaryNegotiable)
    : '',
);

const metaTags = computed(() => {
  const current = job.value;
  if (!current) {
    return [];
  }
  return [
    toText(current.city),
    toText(current.experience),
    toText(current.education),
    formatWorkType(current.workType),
  ].filter((tag) => tag.length > 0);
});

const profile = computed(() => job.value?.profile ?? null);

const profileSkills = computed(() =>
  (profile.value?.skills ?? []).map((skill) => toText(skill)).filter((skill) => skill.length > 0),
);

const profileDimensions = computed(() =>
  (profile.value?.dimensions ?? []).filter(
    (dimension) => dimension && toText(dimension.name).length > 0,
  ),
);

const profileSummary = computed(() => toText(profile.value?.summary));

const hasProfile = computed(
  () =>
    profileSkills.value.length > 0 ||
    profileDimensions.value.length > 0 ||
    profileSummary.value.length > 0,
);

const companyId = computed(() => {
  const id = job.value?.companyId;
  if (id === null || id === undefined) {
    return '';
  }
  return String(id);
});

async function loadJob(): Promise<void> {
  loading.value = true;
  loadError.value = '';
  gone.value = false;
  try {
    job.value = await getJobDetail(jobIdParam.value);
  } catch (err) {
    job.value = null;
    if (err instanceof ApiError && JOB_GONE_CODES.includes(err.code)) {
      gone.value = true;
    } else {
      loadError.value = getErrorMessage(err, '职位加载失败，请稍后重试');
      showToast(loadError.value);
    }
  } finally {
    loading.value = false;
  }
}

function resumeIdOf(resume: Resume): string {
  return getResumeId(resume);
}

function resumeTitle(resume: Resume): string {
  const name = toText(resume.basic?.name) || '未命名简历';
  return resume.isDefault ? `${name}（默认）` : name;
}

function resumeSubtitle(resume: Resume): string {
  const parts: string[] = [];
  const intent = resume.intent;
  const city = toText(intent?.expectedCity);
  const category = toText(intent?.expectedCategory);
  if (city) {
    parts.push(city);
  }
  if (category) {
    parts.push(category);
  }
  if (resume.updatedAt) {
    parts.push(`更新于 ${formatDateTime(resume.updatedAt)}`);
  }
  return parts.join(' · ') || '点击选择此简历';
}

function selectResume(resume: Resume): void {
  const id = resumeIdOf(resume);
  if (id) {
    selectedResumeId.value = id;
  }
}

async function onApplyClick(): Promise<void> {
  if (resumesLoading.value || applying.value) {
    return;
  }
  resumesLoading.value = true;
  try {
    const list = await getMyResumes();
    const valid = (Array.isArray(list) ? list : []).filter((item) => getResumeId(item));
    resumes.value = valid;
    if (valid.length === 0) {
      showToast('请先创建在线简历后再投递');
      await router.push('/h5/resume');
      return;
    }
    const preferred = pickDefaultResume(valid) ?? valid[0];
    selectedResumeId.value = preferred ? resumeIdOf(preferred) : '';
    resumeSheetVisible.value = true;
  } catch (err) {
    showToast(getErrorMessage(err, '获取简历失败，请稍后重试'));
  } finally {
    resumesLoading.value = false;
  }
}

async function confirmApply(): Promise<void> {
  const current = job.value;
  if (!current || applying.value) {
    return;
  }
  const resumeId = selectedResumeId.value;
  if (!resumeId) {
    showToast('请选择一份简历');
    return;
  }
  applying.value = true;
  try {
    await applyForJob({ jobId: current.id ?? jobIdParam.value, resumeId });
    resumeSheetVisible.value = false;
    showToast('投递成功');
    await router.replace('/h5/applications');
  } catch (err) {
    // 40001 已投递过 / 40002 已下线 等：统一展示后端 message
    showToast(getErrorMessage(err, '投递失败，请稍后重试'));
  } finally {
    applying.value = false;
  }
}

function openReport(): void {
  if (!canReport.value) {
    return;
  }
  reportReason.value = DEFAULT_REPORT_REASON;
  reportDetail.value = '';
  reportVisible.value = true;
}

function selectReportReason(reason: string): void {
  reportReason.value = reason;
}

async function submitReport(): Promise<void> {
  const current = job.value;
  if (!current || reportSubmitting.value) {
    return;
  }
  const reason = reportReason.value.trim();
  if (!reason) {
    showToast('请选择举报原因');
    return;
  }
  reportSubmitting.value = true;
  try {
    await reportJob(current.id ?? jobIdParam.value, {
      reason,
      detail: reportDetail.value.trim() || undefined,
    });
    reportVisible.value = false;
    showToast('举报已提交，平台将尽快核实');
  } catch (err) {
    // 40010 职位不存在等：展示后端 message
    showToast(getErrorMessage(err, '举报失败，请稍后重试'));
  } finally {
    reportSubmitting.value = false;
  }
}

function goCompany(): void {
  if (companyId.value) {
    void router.push(`/h5/companies/${companyId.value}`);
  }
}

function goJobs(): void {
  void router.replace('/h5/jobs');
}

function goBack(): void {
  goBackOr(router, '/h5/jobs');
}

onMounted(() => {
  void loadJob();
});
</script>

<template>
  <div class="page-shell has-action-bar job-detail-page">
    <van-nav-bar title="职位详情" left-arrow safe-area-inset-top @click-left="goBack" />

    <div v-if="loading" class="state-block">
      <van-loading size="24px" vertical>职位加载中…</van-loading>
    </div>

    <van-empty v-else-if="gone" image="error" description="职位不存在或已下线">
      <van-button round type="primary" size="small" @click="goJobs">看看其他职位</van-button>
    </van-empty>

    <div v-else-if="loadError" class="state-block">
      <p class="error-text">{{ loadError }}</p>
      <van-button size="small" round type="primary" plain @click="loadJob">重试</van-button>
    </div>

    <template v-else-if="job">
      <section class="card job-hero">
        <div class="job-hero-head">
          <h1 class="job-title">{{ job.title }}</h1>
          <span class="job-salary">{{ salaryText }}</span>
        </div>
        <div v-if="metaTags.length > 0" class="job-tags">
          <van-tag v-for="tag in metaTags" :key="tag" plain type="primary" round>
            {{ tag }}
          </van-tag>
        </div>
        <p v-if="job.headcount && job.headcount > 0" class="job-headcount">
          招聘 {{ job.headcount }} 人
        </p>
      </section>

      <section
        class="card company-card"
        :class="{ clickable: Boolean(companyId) }"
        role="button"
        tabindex="0"
        @click="goCompany"
        @keyup.enter="goCompany"
      >
        <div class="company-card-main">
          <p class="company-card-name">{{ toText(job.companyName) || '企业名称待完善' }}</p>
          <p class="company-card-meta">
            {{
              [toText(job.city), companyId ? '查看企业主页' : ''].filter(Boolean).join(' · ') ||
              '企业信息'
            }}
          </p>
        </div>
        <van-icon v-if="companyId" name="arrow" class="company-card-arrow" />
      </section>

      <section class="card job-section">
        <h2 class="section-title">职位描述</h2>
        <p v-if="toText(job.description)" class="job-description">{{ job.description }}</p>
        <p v-else class="muted-text">暂无职位描述</p>
      </section>

      <section v-if="hasProfile" class="card job-section">
        <h2 class="section-title">岗位画像</h2>

        <div v-if="profileSkills.length > 0" class="profile-block">
          <h3 class="profile-label">技能要求</h3>
          <div class="profile-tags">
            <van-tag v-for="skill in profileSkills" :key="skill" type="primary" plain size="medium">
              {{ skill }}
            </van-tag>
          </div>
        </div>

        <div v-if="profileDimensions.length > 0" class="profile-block">
          <h3 class="profile-label">能力维度</h3>
          <ul class="dimension-list">
            <li
              v-for="(dimension, index) in profileDimensions"
              :key="`${dimension.name}-${index}`"
              class="dimension-item"
            >
              <div class="dimension-head">
                <span class="dimension-name">{{ dimension.name }}</span>
                <span v-if="formatWeight(dimension.weight)" class="dimension-weight">
                  权重 {{ formatWeight(dimension.weight) }}
                </span>
              </div>
              <p v-if="toText(dimension.requirement)" class="dimension-req">
                {{ dimension.requirement }}
              </p>
            </li>
          </ul>
        </div>

        <div v-if="profileSummary" class="profile-block">
          <h3 class="profile-label">画像总结</h3>
          <p class="profile-summary">{{ profileSummary }}</p>
        </div>
      </section>

      <div v-if="canReport" class="job-report-row">
        <van-button size="small" plain round class="job-report-btn" @click="openReport">
          举报该职位
        </van-button>
      </div>
    </template>

    <div v-if="job && !gone" class="action-bar">
      <van-button
        block
        round
        type="primary"
        :loading="resumesLoading"
        loading-text="加载简历..."
        :disabled="applying"
        @click="onApplyClick"
      >
        投递简历
      </van-button>
    </div>

    <van-action-sheet
      v-model:show="resumeSheetVisible"
      title="选择投递简历"
      cancel-text="取消"
      round
      safe-area-inset-bottom
      :close-on-click-overlay="!applying"
    >
      <div class="resume-sheet">
        <p class="resume-sheet-tip">请选择用于本次投递的简历</p>
        <van-radio-group v-model="selectedResumeId">
          <van-cell-group :border="false">
            <van-cell
              v-for="resume in resumes"
              :key="resumeIdOf(resume)"
              :title="resumeTitle(resume)"
              :label="resumeSubtitle(resume)"
              clickable
              center
              @click="selectResume(resume)"
            >
              <template #right-icon>
                <van-radio :name="resumeIdOf(resume)" icon-size="18px" />
              </template>
            </van-cell>
          </van-cell-group>
        </van-radio-group>
        <div class="resume-sheet-actions">
          <van-button
            block
            round
            type="primary"
            :loading="applying"
            loading-text="投递中..."
            @click="confirmApply"
          >
            确认投递
          </van-button>
        </div>
      </div>
    </van-action-sheet>

    <van-action-sheet
      v-model:show="reportVisible"
      title="举报该职位"
      cancel-text="取消"
      round
      safe-area-inset-bottom
      :close-on-click-overlay="!reportSubmitting"
    >
      <div class="report-sheet">
        <p class="report-sheet-tip">请选择举报原因</p>
        <van-radio-group v-model="reportReason">
          <van-cell-group :border="false">
            <van-cell
              v-for="reason in JOB_REPORT_REASONS"
              :key="reason"
              :title="reason"
              clickable
              center
              @click="selectReportReason(reason)"
            >
              <template #right-icon>
                <van-radio :name="reason" icon-size="18px" />
              </template>
            </van-cell>
          </van-cell-group>
        </van-radio-group>
        <div class="report-detail">
          <van-field
            v-model="reportDetail"
            type="textarea"
            maxlength="200"
            show-word-limit
            :autosize="{ minHeight: 72, maxHeight: 140 }"
            placeholder="可补充具体问题（选填）"
            class="report-detail-field"
          />
        </div>
        <div class="report-sheet-actions">
          <van-button
            block
            round
            type="primary"
            :loading="reportSubmitting"
            loading-text="提交中..."
            :disabled="reportSubmitting"
            @click="submitReport"
          >
            提交举报
          </van-button>
        </div>
      </div>
    </van-action-sheet>
  </div>
</template>

<style scoped>
.job-detail-page {
  padding-bottom: 84px;
}

.job-hero {
  margin-top: 10px;
}

.job-hero-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
}

.job-title {
  flex: 1;
  min-width: 0;
  margin: 0;
  font-size: 20px;
  font-weight: 700;
  line-height: 1.4;
  color: #323233;
  word-break: break-word;
}

.job-salary {
  flex-shrink: 0;
  font-size: 18px;
  font-weight: 700;
  line-height: 1.5;
  color: #ff6b00;
}

.job-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 10px;
}

.job-headcount {
  margin: 10px 0 0;
  font-size: 13px;
  color: #646566;
}

.company-card {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.company-card.clickable {
  cursor: pointer;
}

.company-card-main {
  min-width: 0;
}

.company-card-name {
  margin: 0;
  overflow: hidden;
  font-size: 15px;
  font-weight: 600;
  color: #323233;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.company-card-meta {
  margin: 4px 0 0;
  font-size: 12px;
  color: #969799;
}

.company-card-arrow {
  flex-shrink: 0;
  color: #c8c9cc;
}

.job-section {
  padding-bottom: 16px;
}

.job-description {
  margin: 0;
  font-size: 14px;
  line-height: 1.8;
  color: #3c3d3f;
  white-space: pre-wrap;
  word-break: break-word;
}

.profile-block + .profile-block {
  margin-top: 14px;
  padding-top: 12px;
  border-top: 1px solid #f2f3f5;
}

.profile-label {
  margin: 0 0 8px;
  font-size: 13px;
  font-weight: 600;
  color: #646566;
}

.profile-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.dimension-list {
  margin: 0;
  padding: 0;
  list-style: none;
}

.dimension-item + .dimension-item {
  margin-top: 10px;
}

.dimension-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.dimension-name {
  font-size: 14px;
  font-weight: 600;
  color: #323233;
}

.dimension-weight {
  flex-shrink: 0;
  font-size: 12px;
  color: #1989fa;
}

.dimension-req {
  margin: 4px 0 0;
  font-size: 13px;
  line-height: 1.6;
  color: #646566;
  white-space: pre-wrap;
  word-break: break-word;
}

.profile-summary {
  margin: 0;
  font-size: 14px;
  line-height: 1.7;
  color: #3c3d3f;
  white-space: pre-wrap;
  word-break: break-word;
}

.resume-sheet {
  padding: 4px 12px 16px;
}

.resume-sheet-tip {
  margin: 0 4px 10px;
  font-size: 13px;
  color: #969799;
}

.resume-sheet-actions {
  margin-top: 16px;
  padding: 0 4px;
}

.job-report-row {
  display: flex;
  justify-content: center;
  padding: 14px 12px 0;
}

.job-report-btn {
  color: #969799;
  border-color: #dcdee0;
}

.report-sheet {
  padding: 4px 12px 16px;
}

.report-sheet-tip {
  margin: 0 4px 8px;
  font-size: 13px;
  color: #969799;
}

.report-detail {
  margin-top: 12px;
  padding: 0 4px;
}

.report-detail-field {
  padding: 8px 10px;
  background-color: #f7f8fa;
  border-radius: 8px;
}

.report-sheet-actions {
  margin-top: 16px;
  padding: 0 4px;
}
</style>
