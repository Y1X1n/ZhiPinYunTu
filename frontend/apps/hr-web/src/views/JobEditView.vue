<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import type { FormInstance, FormRules } from 'element-plus';
import {
  createJob,
  fetchJobManage,
  generateJobContent,
  submitJob,
  updateJob,
} from '../api';
import type {
  JobBasePayload,
  JobDetail,
  JobProfile,
  JobStatus,
  JobUpdatePayload,
  PublicDicts,
  WorkType,
} from '../api';
import ZpyEmpty from '../components/ZpyEmpty.vue';
import { JOB_STATUS_LABEL, JOB_STATUS_TAG, WORK_TYPE_OPTIONS } from '../constants/labels';
import { createEmptyDicts, loadDictOptions } from '../utils/dicts';
import { formatWeight, getErrorMessage, toDateInputValue, trimOrNull } from '../utils/format';

/**
 * 职位编辑（HR-JOB-01 / HR-JOB-02 / HR-JOB-03）：
 * - /jobs/new：新建职位；保存草稿 POST /api/job/jobs 成功后跳转 /jobs/:id/edit；
 * - /jobs/:id/edit：GET /api/job/jobs/{id}/manage 加载；保存草稿 PUT /api/job/jobs/{id}；
 * - 「AI 生成职位描述与画像」：编辑态 POST /api/job/jobs/{id}/generate（新建需先保存草稿，
 *   本页点击生成时自动保存草稿后再生成）→ 回填 description 与 profile，均可编辑后保存；
 * - 「保存并提交发布」：保存（POST/PUT）后调用 submit，成功提示并返回 /jobs；
 * - 仅 DRAFT / REJECTED 可编辑与提交（其他状态只读展示并提示）。
 */
interface JobFormState {
  title: string;
  category: string;
  city: string;
  /** 工作类型：'' 表示未选择，其余为 WorkType */
  workType: string;
  salaryMin: number | undefined;
  salaryMax: number | undefined;
  salaryNegotiable: boolean;
  experience: string;
  education: string;
  headcount: number | undefined;
  /** 截止日期 YYYY-MM-DD（可选） */
  deadline: string | null;
}

const route = useRoute();
const router = useRouter();

const rawJobId = computed<string | null>(() => {
  const raw = route.params.id;
  const value = Array.isArray(raw) ? raw[0] : raw;
  return value ?? null;
});

const jobId = computed<number | null>(() => {
  const value = rawJobId.value;
  if (!value) {
    return null;
  }
  const parsed = Number(value);
  return Number.isInteger(parsed) && parsed > 0 ? parsed : null;
});

const isEdit = computed(() => rawJobId.value !== null);

const loading = ref(false);
const loadError = ref('');
const saving = ref(false);
const submitting = ref(false);
const generating = ref(false);

/** 已加载 / 已创建的职位 id，避免新建跳转编辑态后重复请求 manage 详情 */
const loadedId = ref<number | null>(null);
const jobStatus = ref<JobStatus | null>(null);
const rejectReason = ref<string | null>(null);
const description = ref('');
const profile = ref<JobProfile | null>(null);
const formRef = ref<FormInstance>();
/** 公共数据字典选项（加载失败时为空，el-select allow-create 仍可自由输入） */
const dicts = reactive<PublicDicts>(createEmptyDicts());

const form = reactive<JobFormState>({
  title: '',
  category: '',
  city: '',
  workType: '',
  salaryMin: undefined,
  salaryMax: undefined,
  salaryNegotiable: false,
  experience: '',
  education: '',
  headcount: undefined,
  deadline: null,
});

/** 薪资上限校验：非面议时不得小于薪资下限 */
function validateSalaryMax(_rule: unknown, value: unknown, callback: (error?: Error) => void): void {
  if (
    !form.salaryNegotiable &&
    typeof value === 'number' &&
    typeof form.salaryMin === 'number' &&
    value < form.salaryMin
  ) {
    callback(new Error('薪资上限不能小于薪资下限'));
    return;
  }
  callback();
}

const rules: FormRules = {
  title: [{ required: true, message: '请输入职位名称', trigger: 'blur' }],
  city: [{ required: true, message: '请输入工作城市', trigger: 'blur' }],
  salaryMax: [{ validator: validateSalaryMax, trigger: 'blur' }],
};

/** 仅草稿 / 已驳回状态可编辑与提交（新建未保存时视为草稿） */
const editable = computed(
  () => jobStatus.value === null || jobStatus.value === 'DRAFT' || jobStatus.value === 'REJECTED',
);
const statusLabel = computed(() => (jobStatus.value ? JOB_STATUS_LABEL[jobStatus.value] : ''));
const statusTag = computed(() => (jobStatus.value ? JOB_STATUS_TAG[jobStatus.value] : 'info'));

function normalizeProfile(raw: JobProfile | null | undefined): JobProfile | null {
  if (!raw || typeof raw !== 'object') {
    return null;
  }
  const skills = Array.isArray(raw.skills)
    ? raw.skills.filter((item): item is string => typeof item === 'string' && item.trim() !== '')
    : [];
  const dimensions = Array.isArray(raw.dimensions)
    ? raw.dimensions.map((item) => ({
        name: typeof item?.name === 'string' ? item.name : '',
        weight:
          typeof item?.weight === 'number' && !Number.isNaN(item.weight)
            ? item.weight
            : Number(item?.weight ?? 0) || 0,
        requirement: typeof item?.requirement === 'string' ? item.requirement : '',
      }))
    : [];
  const summary = typeof raw.summary === 'string' ? raw.summary : '';
  if (skills.length === 0 && dimensions.length === 0 && !summary) {
    return null;
  }
  return { skills, dimensions, summary };
}

/** 回填服务端职位详情 */
function applyJob(job: JobDetail): void {
  loadedId.value = job.id;
  jobStatus.value = job.status;
  rejectReason.value = job.rejectReason ?? null;
  form.title = job.title ?? '';
  form.category = job.category ?? '';
  form.city = job.city ?? '';
  form.workType = job.workType ?? '';
  form.salaryMin = typeof job.salaryMin === 'number' ? job.salaryMin : undefined;
  form.salaryMax = typeof job.salaryMax === 'number' ? job.salaryMax : undefined;
  form.salaryNegotiable = Boolean(job.salaryNegotiable);
  form.experience = job.experience ?? '';
  form.education = job.education ?? '';
  form.headcount = typeof job.headcount === 'number' ? job.headcount : undefined;
  form.deadline = toDateInputValue(job.deadline);
  description.value = job.description ?? '';
  profile.value = normalizeProfile(job.profile);
  formRef.value?.clearValidate();
}

function resetState(): void {
  loadedId.value = null;
  jobStatus.value = null;
  rejectReason.value = null;
  loadError.value = '';
  description.value = '';
  profile.value = null;
  form.title = '';
  form.category = '';
  form.city = '';
  form.workType = '';
  form.salaryMin = undefined;
  form.salaryMax = undefined;
  form.salaryNegotiable = false;
  form.experience = '';
  form.education = '';
  form.headcount = undefined;
  form.deadline = null;
  formRef.value?.clearValidate();
}

async function loadJob(id: number): Promise<void> {
  loading.value = true;
  loadError.value = '';
  try {
    const job = await fetchJobManage(id);
    applyJob(job);
  } catch (err) {
    loadError.value = getErrorMessage(err, '职位信息加载失败，请稍后重试');
    ElMessage.error(loadError.value);
  } finally {
    loading.value = false;
  }
}

watch(
  rawJobId,
  (raw) => {
    if (raw === null) {
      resetState();
      return;
    }
    const id = jobId.value;
    if (id === null) {
      loadedId.value = null;
      jobStatus.value = null;
      loadError.value = '职位编号无效';
      return;
    }
    if (id !== loadedId.value) {
      void loadJob(id);
    }
  },
  { immediate: true },
);

async function validateForm(): Promise<boolean> {
  const formEl = formRef.value;
  if (!formEl) {
    return false;
  }
  try {
    await formEl.validate();
    return true;
  } catch {
    // 校验失败：错误信息由各 el-form-item 内联展示
    return false;
  }
}

function revalidateSalary(): void {
  const formEl = formRef.value;
  if (!formEl) {
    return;
  }
  void formEl.validateField('salaryMax').catch(() => undefined);
}

/** el-switch 更新薪资面议开关（避免 boolean | string | number 直接写入 boolean 字段） */
function onNegotiableUpdate(value: string | number | boolean): void {
  form.salaryNegotiable = Boolean(value);
  revalidateSalary();
}

function buildBasePayload(): JobBasePayload {
  return {
    title: form.title.trim(),
    category: trimOrNull(form.category),
    city: form.city.trim(),
    workType: (form.workType || null) as WorkType | null,
    salaryMin: form.salaryNegotiable ? null : (form.salaryMin ?? null),
    salaryMax: form.salaryNegotiable ? null : (form.salaryMax ?? null),
    salaryNegotiable: form.salaryNegotiable,
    experience: trimOrNull(form.experience),
    education: trimOrNull(form.education),
    headcount: form.headcount ?? null,
    deadline: form.deadline || null,
  };
}

function buildUpdatePayload(): JobUpdatePayload {
  return {
    ...buildBasePayload(),
    description: trimOrNull(description.value),
    profile: profile.value,
  };
}

/** 从接口返回的职位对象同步状态与驳回原因（不覆盖本地已填写的表单内容） */
function syncMeta(job: Partial<JobDetail> | null | undefined): void {
  if (!job) {
    return;
  }
  if (typeof job.status === 'string') {
    jobStatus.value = job.status;
  }
  if (job.rejectReason !== undefined) {
    rejectReason.value = job.rejectReason ?? null;
  }
}

/** 新建模式下先创建草稿并进入编辑态；已有职位直接返回 id */
async function ensureJobId(): Promise<number | null> {
  if (jobId.value !== null) {
    return jobId.value;
  }
  if (!(await validateForm())) {
    return null;
  }
  const created = await createJob(buildBasePayload());
  loadedId.value = created.id;
  jobStatus.value = created.status ?? 'DRAFT';
  rejectReason.value = created.rejectReason ?? null;
  await router.replace({ name: 'job-edit', params: { id: created.id } });
  return created.id;
}

async function onSaveDraft(): Promise<void> {
  if (saving.value || submitting.value || generating.value) {
    return;
  }
  if (!editable.value) {
    return;
  }
  if (!(await validateForm())) {
    return;
  }
  saving.value = true;
  try {
    if (jobId.value === null) {
      // 新建：POST 契约仅含基础字段，创建后进入编辑态；如已手动填写描述 / 画像则补充 PUT 保存
      const created = await createJob(buildBasePayload());
      loadedId.value = created.id;
      jobStatus.value = created.status ?? 'DRAFT';
      rejectReason.value = created.rejectReason ?? null;
      await router.replace({ name: 'job-edit', params: { id: created.id } });
      if (description.value.trim() || profile.value) {
        syncMeta(await updateJob(created.id, buildUpdatePayload()));
      }
    } else {
      syncMeta(await updateJob(jobId.value, buildUpdatePayload()));
    }
    ElMessage.success('草稿已保存');
  } catch (err) {
    ElMessage.error(getErrorMessage(err));
  } finally {
    saving.value = false;
  }
}

async function onGenerate(): Promise<void> {
  if (generating.value || saving.value || submitting.value) {
    return;
  }
  if (!editable.value) {
    return;
  }
  generating.value = true;
  try {
    // 新建时先自动保存草稿（POST）并进入编辑态，再调用 AI 生成
    const id = await ensureJobId();
    if (id === null) {
      return;
    }
    const result = await generateJobContent(id);
    description.value = result.description ?? '';
    profile.value = normalizeProfile(result.profile);
    ElMessage.success('AI 已生成职位描述与岗位画像，可编辑确认后保存');
  } catch (err) {
    ElMessage.error(getErrorMessage(err));
  } finally {
    generating.value = false;
  }
}

async function onSaveAndSubmit(): Promise<void> {
  if (saving.value || submitting.value || generating.value) {
    return;
  }
  if (!editable.value) {
    return;
  }
  if (!(await validateForm())) {
    return;
  }
  if (!description.value.trim()) {
    ElMessage.warning('请先填写职位描述（可使用「AI 生成职位描述与画像」）后再提交发布');
    return;
  }
  submitting.value = true;
  try {
    let id = jobId.value;
    if (id === null) {
      const created = await createJob(buildBasePayload());
      loadedId.value = created.id;
      jobStatus.value = created.status ?? 'DRAFT';
      rejectReason.value = created.rejectReason ?? null;
      await router.replace({ name: 'job-edit', params: { id: created.id } });
      id = created.id;
    }
    // 保存全部字段（含可编辑的 description / profile）；新建时 POST 契约不含描述与画像，故补充一次 PUT
    syncMeta(await updateJob(id, buildUpdatePayload()));
    // 提交发布（触发内容风控审核）
    const submitted = await submitJob(id);
    syncMeta(submitted);
    ElMessage.success('已提交风控审核');
    await router.push('/jobs');
  } catch (err) {
    ElMessage.error(getErrorMessage(err));
  } finally {
    submitting.value = false;
  }
}

function goBack(): void {
  void router.push('/jobs');
}

function onReload(): void {
  const id = jobId.value;
  if (id !== null) {
    void loadJob(id);
  }
}

onMounted(() => {
  // 字典加载失败静默降级（空选项），不阻塞表单
  void loadDictOptions().then((options) => {
    Object.assign(dicts, options);
  });
});
</script>

<template>
  <div class="job-edit-page" v-loading="loading">
    <div v-if="loadError && !loading" class="zpy-card state-card">
      <ZpyEmpty title="职位信息加载失败" :description="loadError">
        <el-button @click="goBack">返回列表</el-button>
        <el-button v-if="jobId !== null" type="primary" @click="onReload">重新加载</el-button>
      </ZpyEmpty>
    </div>

    <template v-else>
      <div class="page-head">
        <div class="page-head-main">
          <div class="page-head-side">
            <el-button @click="goBack">返回列表</el-button>
            <h2 class="page-head-title zpy-display">{{ isEdit ? '编辑职位' : '新建职位' }}</h2>
            <el-tag v-if="jobStatus" :type="statusTag" effect="light">{{ statusLabel }}</el-tag>
          </div>
          <p class="page-head-desc">完善职位信息，可使用 AI 生成职位描述与岗位画像</p>
        </div>
      </div>

      <el-alert
        v-if="!editable"
        class="page-alert"
        type="warning"
        :closable="false"
        show-icon
        :title="`当前职位状态为「${statusLabel}」，仅草稿或已驳回状态可编辑与提交发布`"
        description="已提交审核或已上线的职位不可修改；已上线职位可返回列表进行暂停 / 恢复 / 下线操作。"
      />
      <el-alert
        v-else-if="jobStatus === 'REJECTED'"
        class="page-alert"
        type="error"
        :closable="false"
        show-icon
        title="职位审核被驳回"
        :description="`驳回原因：${rejectReason || '平台未填写驳回原因'}。可修改职位内容后重新提交发布。`"
      />

      <el-form ref="formRef" :model="form" :rules="rules" :disabled="!editable" label-width="110px">
        <el-card shadow="never" class="section-card">
          <template #header>
            <span class="card-title">职位基础信息</span>
          </template>
          <el-row :gutter="20">
            <el-col :span="12">
              <el-form-item label="职位名称" prop="title">
                <el-input
                  v-model="form.title"
                  placeholder="如：Java 后端开发工程师"
                  maxlength="200"
                />
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="职位类别" prop="category">
                <el-select
                  v-model="form.category"
                  placeholder="如：技术 / 产品 / 设计"
                  filterable
                  allow-create
                  default-first-option
                  clearable
                  value-on-clear=""
                  class="full-width"
                >
                  <el-option
                    v-for="item in dicts.job_category"
                    :key="item"
                    :label="item"
                    :value="item"
                  />
                </el-select>
              </el-form-item>
            </el-col>
            <el-col :span="8">
              <el-form-item label="工作城市" prop="city">
                <el-select
                  v-model="form.city"
                  placeholder="如：上海"
                  filterable
                  allow-create
                  default-first-option
                  clearable
                  value-on-clear=""
                  class="full-width"
                >
                  <el-option v-for="item in dicts.city" :key="item" :label="item" :value="item" />
                </el-select>
              </el-form-item>
            </el-col>
            <el-col :span="8">
              <el-form-item label="工作类型" prop="workType">
                <el-select
                  v-model="form.workType"
                  placeholder="请选择工作类型"
                  clearable
                  class="full-width"
                >
                  <el-option
                    v-for="opt in WORK_TYPE_OPTIONS"
                    :key="opt.value"
                    :label="opt.label"
                    :value="opt.value"
                  />
                </el-select>
              </el-form-item>
            </el-col>
            <el-col :span="8">
              <el-form-item label="招聘人数" prop="headcount">
                <el-input-number
                  v-model="form.headcount"
                  :min="1"
                  :max="9999"
                  :step="1"
                  controls-position="right"
                  placeholder="人数"
                  class="full-width"
                />
              </el-form-item>
            </el-col>
            <el-col :span="8">
              <el-form-item label="薪资下限" prop="salaryMin">
                <el-input-number
                  v-model="form.salaryMin"
                  :min="0"
                  :max="9999999"
                  :step="1000"
                  :disabled="form.salaryNegotiable"
                  controls-position="right"
                  placeholder="元/月"
                  class="full-width"
                  @change="revalidateSalary"
                />
              </el-form-item>
            </el-col>
            <el-col :span="8">
              <el-form-item label="薪资上限" prop="salaryMax">
                <el-input-number
                  v-model="form.salaryMax"
                  :min="0"
                  :max="9999999"
                  :step="1000"
                  :disabled="form.salaryNegotiable"
                  controls-position="right"
                  placeholder="元/月"
                  class="full-width"
                  @change="revalidateSalary"
                />
              </el-form-item>
            </el-col>
            <el-col :span="8">
              <el-form-item label="薪资面议" prop="salaryNegotiable">
                <el-switch
                  :model-value="form.salaryNegotiable"
                  active-text="面议"
                  @update:model-value="onNegotiableUpdate"
                />
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="经验要求" prop="experience">
                <el-select
                  v-model="form.experience"
                  placeholder="如：3-5年 / 不限"
                  filterable
                  allow-create
                  default-first-option
                  clearable
                  value-on-clear=""
                  class="full-width"
                >
                  <el-option
                    v-for="item in dicts.experience"
                    :key="item"
                    :label="item"
                    :value="item"
                  />
                </el-select>
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="学历要求" prop="education">
                <el-select
                  v-model="form.education"
                  placeholder="如：本科 / 不限"
                  filterable
                  allow-create
                  default-first-option
                  clearable
                  value-on-clear=""
                  class="full-width"
                >
                  <el-option
                    v-for="item in dicts.education"
                    :key="item"
                    :label="item"
                    :value="item"
                  />
                </el-select>
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="截止日期" prop="deadline">
                <el-date-picker
                  v-model="form.deadline"
                  type="date"
                  value-format="YYYY-MM-DD"
                  format="YYYY-MM-DD"
                  placeholder="选填，截止投递日期"
                  clearable
                  class="full-width"
                />
              </el-form-item>
            </el-col>
          </el-row>
        </el-card>

        <el-card
          shadow="never"
          class="section-card"
          v-loading="generating"
          element-loading-text="AI 生成中，请稍候…"
        >
          <template #header>
            <div class="card-header">
              <div class="card-header-left">
                <span class="card-title">职位描述与岗位画像</span>
                <span v-if="!isEdit" class="ai-hint">新建职位点击生成时会先自动保存草稿</span>
              </div>
              <el-button
                type="primary"
                plain
                :loading="generating"
                :disabled="!editable || saving || submitting"
                @click="onGenerate"
              >
                AI 生成职位描述与画像
              </el-button>
            </div>
          </template>

          <el-form-item label="职位描述">
            <el-input
              v-model="description"
              type="textarea"
              :autosize="{ minRows: 8, maxRows: 20 }"
              placeholder="请填写岗位职责与任职要求，或点击右上角「AI 生成职位描述与画像」生成后编辑确认；提交发布前需人工确认内容。"
            />
          </el-form-item>

          <div class="profile-section">
            <div class="profile-title">岗位画像</div>
            <template v-if="profile">
              <div class="profile-block">
                <div class="profile-label">技能标签</div>
                <div v-if="profile.skills.length > 0" class="skill-tags">
                  <el-tag v-for="(skill, index) in profile.skills" :key="index" type="info" effect="plain">
                    {{ skill }}
                  </el-tag>
                </div>
                <span v-else class="empty-text">暂无技能标签</span>
              </div>

              <div class="profile-block">
                <div class="profile-label">能力维度</div>
                <el-table v-if="profile.dimensions.length > 0" :data="profile.dimensions" size="small">
                  <el-table-column prop="name" label="维度" width="180" />
                  <el-table-column label="权重" width="100" align="center">
                    <template #default="{ row }">
                      <span class="zpy-num">{{ formatWeight(row.weight) }}</span>
                    </template>
                  </el-table-column>
                  <el-table-column prop="requirement" label="要求说明" min-width="260" />
                </el-table>
                <span v-else class="empty-text">暂无能力维度</span>
              </div>

              <div class="profile-block">
                <div class="profile-label">画像总结</div>
                <p v-if="profile.summary" class="profile-summary">{{ profile.summary }}</p>
                <span v-else class="empty-text">暂无画像总结</span>
              </div>
            </template>
            <ZpyEmpty
              v-else
              compact
              description="尚未生成岗位画像，点击右上角「AI 生成职位描述与画像」生成"
              :size="40"
            />
          </div>
        </el-card>
      </el-form>

      <div class="form-actions">
        <template v-if="editable">
          <el-button @click="goBack">返回列表</el-button>
          <el-button :loading="saving" :disabled="submitting || generating" @click="onSaveDraft">
            保存草稿
          </el-button>
          <el-button
            type="primary"
            :loading="submitting"
            :disabled="saving || generating"
            @click="onSaveAndSubmit"
          >
            保存并提交发布
          </el-button>
        </template>
        <el-button v-else type="primary" @click="goBack">返回列表</el-button>
      </div>
    </template>
  </div>
</template>

<style scoped>
.job-edit-page {
  min-height: 240px;
}

.state-card {
  padding: 16px;
}

.page-alert {
  margin-bottom: 16px;
}

.card-header-left {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}

.ai-hint {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.full-width {
  width: 100%;
}

.profile-section {
  padding-top: 4px;
}

.profile-title {
  margin-bottom: 16px;
  font-size: 14px;
  font-weight: 500;
  color: var(--zpy-ink);
}

.profile-block {
  margin-bottom: 16px;
}

.profile-block:last-child {
  margin-bottom: 0;
}

.profile-label {
  margin-bottom: 8px;
  font-size: 12px;
  line-height: 1.4;
  color: var(--zpy-ink-3);
}

.skill-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.profile-summary {
  padding: 12px 16px;
  margin: 0;
  font-size: 13px;
  line-height: 1.8;
  color: var(--zpy-ink-2);
  white-space: pre-wrap;
  background-color: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.form-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  padding: 4px 0 8px;
}

.form-actions :deep(.el-button + .el-button) {
  margin-left: 0;
}
</style>
