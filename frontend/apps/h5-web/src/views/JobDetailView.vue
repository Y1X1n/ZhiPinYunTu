<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { showToast } from 'vant';
import { ApiError, getToken } from '@zpy/shared';
import {
  applyForJob,
  favoriteJob,
  getJobDetail,
  getMyFavorites,
  getMyResumes,
  reportJob,
  unfavoriteJob,
} from '../api';
import type { JobDetail, Resume } from '../api';
import ZpyEmpty from '../components/ZpyEmpty.vue';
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
 * - 收藏职位（M4_CONTRACTS §1、§5.1）：进入详情后用 GET /api/job/favorites/mine?page=1&pageSize=100
 *   判断当前职位是否已收藏（失败忽略，按未收藏展示）；点击「收藏 / 已收藏」→ POST / DELETE
 *   /api/job/jobs/{id}/favorite → 成功切换态并 toast「已收藏 / 已取消收藏」，失败 toast ApiError.message；
 * - 举报职位（M3_CONTRACTS §3、§6.1）：职位详情加载成功且有登录 token 时展示「举报该职位」按钮 →
 *   底部弹层选择举报原因（默认第一项）+ 补充说明（选填，≤200 字）→ POST /api/job/jobs/{id}/report
 *   {reason, detail} → 成功 toast「举报已提交，平台将尽快核实」并关闭弹层；失败 toast 后端 message。
 */
const JOB_GONE_CODES = [40002, 40010];
const DEFAULT_REPORT_REASON = JOB_REPORT_REASONS[0] ?? '';
/** 进入详情时用于判断「是否已收藏」的拉取条数（契约建议 pageSize=100） */
const FAVORITE_CHECK_PAGE_SIZE = 100;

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

/** 收藏态：进入详情时查询一次（失败按未收藏展示），点击收藏/取消收藏后更新 */
const favorited = ref(false);
const favoriteToggling = ref(false);
/** 用户本次进入详情后是否已操作过收藏（避免迟到的初始查询覆盖用户操作） */
let favoriteTouched = false;

const jobIdParam = computed(() => String(route.params.id ?? ''));

/** 当前职位 id（优先详情数据，其次路由参数） */
const currentJobId = computed(() => {
  const id = job.value?.id;
  return id === null || id === undefined ? jobIdParam.value : String(id);
});

/** 举报入口：仅在职位数据存在且本地有登录 token 时展示（页面本身已由路由守卫要求登录） */
const canReport = computed(() => Boolean(job.value) && !gone.value && Boolean(getToken()));

/** 收藏入口：与举报入口同条件（职位存在且已登录） */
const canFavorite = computed(() => Boolean(job.value) && !gone.value && Boolean(getToken()));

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
  favorited.value = false;
  favoriteTouched = false;
  try {
    job.value = await getJobDetail(jobIdParam.value);
    void loadFavoriteState(currentJobId.value);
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

/**
 * 查询当前职位是否已收藏：GET /api/job/favorites/mine?page=1&pageSize=100。
 * 接口失败忽略（按未收藏展示）；若用户已在本页操作过收藏则不再回写，避免覆盖用户操作。
 */
async function loadFavoriteState(jobId: string): Promise<void> {
  if (!jobId) {
    return;
  }
  try {
    const result = await getMyFavorites({ page: 1, pageSize: FAVORITE_CHECK_PAGE_SIZE });
    if (favoriteTouched) {
      return;
    }
    const list = Array.isArray(result?.items) ? result.items : [];
    favorited.value = list.some((item) => String(item.id) === jobId);
  } catch {
    // 收藏状态查询失败：忽略，按未收藏展示
    if (!favoriteTouched) {
      favorited.value = false;
    }
  }
}

async function toggleFavorite(): Promise<void> {
  const current = job.value;
  if (!current || favoriteToggling.value) {
    return;
  }
  const targetId = currentJobId.value;
  if (!targetId) {
    return;
  }
  favoriteToggling.value = true;
  try {
    if (favorited.value) {
      await unfavoriteJob(targetId);
      favorited.value = false;
      favoriteTouched = true;
      showToast('已取消收藏');
    } else {
      await favoriteJob(targetId);
      favorited.value = true;
      favoriteTouched = true;
      showToast('已收藏');
    }
  } catch (err) {
    // 40002 职位已下线 / 40010 职位不存在 等：统一展示后端 message
    showToast(getErrorMessage(err, '操作失败，请稍后重试'));
  } finally {
    favoriteToggling.value = false;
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

    <ZpyEmpty
      v-else-if="gone"
      description="职位不存在或已下线"
      tip="看看其他在招职位"
      action-text="看看其他职位"
      @action="goJobs"
    />

    <div v-else-if="loadError" class="state-block">
      <p class="error-text">{{ loadError }}</p>
      <van-button class="quiet-btn" size="small" plain type="primary" @click="loadJob">
        重试
      </van-button>
    </div>

    <template v-else-if="job">
      <section class="card job-hero">
        <div class="job-hero-head">
          <h1 class="job-title">{{ job.title }}</h1>
          <span class="job-salary zpy-num">{{ salaryText }}</span>
        </div>
        <div v-if="metaTags.length > 0" class="job-tags">
          <span v-for="tag in metaTags" :key="tag" class="outline-tag">{{ tag }}</span>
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
            <span v-for="skill in profileSkills" :key="skill" class="outline-tag">{{ skill }}</span>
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

      <div v-if="canReport" class="job-actions-row">
        <van-button
          v-if="canFavorite"
          size="small"
          plain
          class="job-action-btn job-favorite-btn"
          :class="{ 'is-active': favorited }"
          :icon="favorited ? 'star' : 'star-o'"
          :loading="favoriteToggling"
          :disabled="favoriteToggling"
          @click="toggleFavorite"
        >
          {{ favorited ? '已收藏' : '收藏' }}
        </van-button>
        <van-button size="small" plain class="job-action-btn job-report-btn" @click="openReport">
          举报该职位
        </van-button>
      </div>
    </template>

    <div v-if="job && !gone" class="action-bar">
      <van-button
        block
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
  padding-bottom: 88px;
}

.job-hero-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.job-title {
  flex: 1;
  min-width: 0;
  margin: 0;
  font-size: 20px;
  font-weight: 600;
  line-height: 1.4;
  color: var(--zpy-ink);
  word-break: break-word;
}

.job-salary {
  flex-shrink: 0;
  font-size: 18px;
  font-weight: 600;
  line-height: 1.5;
  color: var(--zpy-accent);
  text-align: right;
}

.job-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 12px;
}

.job-headcount {
  margin: 12px 0 0;
  font-size: 13px;
  color: var(--zpy-ink-2);
}

.company-card {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.company-card.clickable {
  cursor: pointer;
  transition:
    background-color var(--zpy-dur-fast) var(--zpy-ease),
    border-color var(--zpy-dur-fast) var(--zpy-ease);
}

@media (hover: hover) {
  .company-card.clickable:hover {
    background-color: var(--zpy-surface-2);
    border-color: var(--zpy-line-strong);
  }
}

.company-card.clickable:active {
  background-color: var(--zpy-surface-3);
}

.company-card-main {
  min-width: 0;
}

.company-card-name {
  margin: 0;
  overflow: hidden;
  font-size: 15px;
  font-weight: 600;
  color: var(--zpy-ink);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.company-card-meta {
  margin: 4px 0 0;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.company-card-arrow {
  flex-shrink: 0;
  font-size: 14px;
  color: var(--zpy-ink-3);
}

.job-description {
  margin: 0;
  font-size: 14px;
  line-height: 1.8;
  color: var(--zpy-ink-2);
  white-space: pre-wrap;
  word-break: break-word;
}

.profile-block + .profile-block {
  margin-top: 16px;
  padding-top: 16px;
  border-top: 1px solid var(--zpy-line);
}

.profile-label {
  margin: 0 0 8px;
  font-size: 13px;
  font-weight: 600;
  color: var(--zpy-ink-2);
  letter-spacing: 0.02em;
}

.profile-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.dimension-list {
  margin: 0;
  padding: 0;
  list-style: none;
}

.dimension-item + .dimension-item {
  margin-top: 12px;
}

.dimension-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.dimension-name {
  font-size: 14px;
  font-weight: 500;
  color: var(--zpy-ink);
}

.dimension-weight {
  flex-shrink: 0;
  font-size: 12px;
  color: var(--zpy-accent);
}

.dimension-req {
  margin: 4px 0 0;
  font-size: 13px;
  line-height: 1.6;
  color: var(--zpy-ink-2);
  white-space: pre-wrap;
  word-break: break-word;
}

.profile-summary {
  margin: 0;
  font-size: 14px;
  line-height: 1.7;
  color: var(--zpy-ink-2);
  white-space: pre-wrap;
  word-break: break-word;
}

.resume-sheet {
  padding: 4px 12px 16px;
}

.resume-sheet-tip {
  margin: 0 4px 10px;
  font-size: 13px;
  color: var(--zpy-ink-3);
}

.resume-sheet-actions {
  margin-top: 16px;
  padding: 0 4px;
}

.resume-sheet-actions .van-button,
.report-sheet-actions .van-button {
  height: 44px;
  font-size: 15px;
  border-radius: var(--van-radius-md);
}

.job-actions-row {
  display: flex;
  justify-content: center;
  gap: 12px;
  padding: 16px 16px 0;
}

.job-action-btn.van-button {
  height: 32px;
  margin-left: 0;
  padding: 0 12px;
  font-size: 12px;
  color: var(--zpy-ink-2);
  background-color: var(--zpy-surface);
  border-color: var(--zpy-line-strong);
  border-radius: var(--van-radius-md);
}

.job-report-btn.van-button:active {
  background-color: var(--zpy-surface-3);
}

.job-favorite-btn.is-active.van-button {
  color: var(--zpy-accent);
  background-color: var(--zpy-accent-soft);
  border-color: var(--zpy-accent-line);
}

.report-sheet {
  padding: 4px 12px 16px;
}

.report-sheet-tip {
  margin: 0 4px 8px;
  font-size: 13px;
  color: var(--zpy-ink-3);
}

.report-detail {
  margin-top: 12px;
  padding: 0 4px;
}

.report-detail-field {
  padding: 8px 12px;
  background-color: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--van-radius-md);
}

.report-sheet-actions {
  margin-top: 16px;
  padding: 0 4px;
}
</style>
