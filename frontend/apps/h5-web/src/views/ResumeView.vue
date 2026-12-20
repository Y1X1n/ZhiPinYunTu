<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { useRouter } from 'vue-router';
import { showConfirmDialog, showToast } from 'vant';
import {
  createResume,
  deleteResume,
  getMyResumes,
  getUser,
  setDefaultResume,
  setResumeVisibility,
  updateResume,
} from '../api';
import type { Resume, ResumePayload, ResumeVisibility, WorkType } from '../api';
import { WORK_TYPE_OPTIONS } from '../utils/constants';
import { formatDateTime, getErrorMessage, toText } from '../utils/format';
import { goBackOr } from '../utils/navigation';
import { getResumeId, isWorkType, pickDefaultResume, toResumePayload } from '../utils/resume';

/**
 * 在线简历编辑（`/h5/resume`）：
 * - 进入时 GET /api/resume/resumes/mine（默认简历排前）；无简历展示「创建简历」引导（保存时 POST 创建）；
 * - M4 多份简历（M4_CONTRACTS §2、§5.1）：顶部「我的简历」切换区（横向 chips，名称 `basic.name || '未命名简历'`，
 *   默认简历带「默认」标签）；点击切换 currentId 并重新填充编辑表单（不拦截未保存修改）；
 *   操作条：「新建简历」（确认 → POST 最小初始数据 → 刷新列表并切到新简历）、「设为默认」（当前非默认时显示
 *   → POST /{id}/default → 刷新列表 + toast）、「删除」（确认弹窗 → DELETE → 有剩余切到默认/第一份，否则回到空态）；
 * - 可见性开关（van-switch，编辑区上方，无已保存简历时不显示）：「允许 HR 搜索到我的简历」，
 *   值由当前简历 `visibility === 'OPEN_TO_RECOMMEND'` 驱动（缺省视同 APPLICATIONS_ONLY）；
 *   切换乐观更新 + PUT /{id}/visibility（loading 防重复），失败回滚并 toast；
 * - 表单分区：基础信息 / 求职意向 / 教育经历 / 工作经历 / 项目经历 / 技能标签 / 自我评价；
 * - 「保存简历」：新建 POST /api/resume/resumes，已有 PUT /api/resume/resumes/{id}（不主动改 visibility，后端保留）；
 * - 顶部展示最近诊断摘要（lastDiagnosis.summary / completenessScore，如有）与入口
 *   → `/h5/resume/diagnosis`、「上传附件解析」→ `/h5/resume/upload`。
 */
interface EducationForm {
  school: string;
  major: string;
  degree: string;
  startDate: string;
  endDate: string;
}

interface ExperienceForm {
  company: string;
  title: string;
  startDate: string;
  endDate: string;
  description: string;
}

interface ProjectForm {
  name: string;
  role: string;
  startDate: string;
  endDate: string;
  description: string;
}

const DATE_PATTERN = /^\d{4}-(0[1-9]|1[0-2])(-(0[1-9]|[12]\d|3[01]))?$/;
const END_DATE_PATTERN = /^(\d{4}-(0[1-9]|1[0-2])(-(0[1-9]|[12]\d|3[01]))?|至今)$/;
const EMAIL_PATTERN = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;
const MAX_SKILLS = 30;

const router = useRouter();

const loading = ref(true);
const loadError = ref('');
const saving = ref(false);
/** 是否展示编辑表单：已有简历自动为 true；无简历点击「创建简历」后为 true（保存时创建） */
const editing = ref(false);
/** 本人简历列表（GET /api/resume/resumes/mine，默认简历排前） */
const resumes = ref<Resume[]>([]);
/** 当前选中简历主键（currentId）：'' 表示尚未创建（保存时走 POST）或无简历 */
const currentId = ref('');
/** 已保存的当前简历文档（保留 lastDiagnosis / attachment / visibility 等非表单字段） */
const currentResume = ref<Resume | null>(null);
const skillInput = ref('');
/** 切换区操作 loading（防重复点击） */
const creating = ref(false);
const settingDefault = ref(false);
const deleting = ref(false);
const visibilitySaving = ref(false);

const form = reactive({
  name: '',
  phone: '',
  email: '',
  expectedCity: '',
  expectedCategory: '',
  expectedSalaryMin: '',
  expectedSalaryMax: '',
  workType: '' as WorkType | '',
  educations: [] as EducationForm[],
  experiences: [] as ExperienceForm[],
  projects: [] as ProjectForm[],
  skills: [] as string[],
  selfEvaluation: '',
});

const lastDiagnosis = computed(() => currentResume.value?.lastDiagnosis ?? null);
const diagnosedAt = computed(() => currentResume.value?.diagnosedAt ?? null);
const lastDiagnosisSummary = computed(() => toText(lastDiagnosis.value?.summary));
const lastDiagnosisScore = computed(() => {
  const score = lastDiagnosis.value?.completenessScore;
  return typeof score === 'number' && Number.isFinite(score) ? Math.round(score) : null;
});

/** 当前选中的是已保存且非默认的简历时，展示「设为默认」 */
const canSetDefault = computed(
  () =>
    Boolean(currentId.value) &&
    Boolean(currentResume.value) &&
    currentResume.value?.isDefault !== true,
);

/** 可见性开关值：当前简历 visibility === 'OPEN_TO_RECOMMEND'（缺省视同 APPLICATIONS_ONLY） */
const visibilityOpen = computed(
  () => currentResume.value?.visibility === 'OPEN_TO_RECOMMEND',
);

function numberToText(value: unknown): string {
  if (typeof value === 'number' && Number.isFinite(value)) {
    return String(value);
  }
  if (typeof value === 'string' && value.trim() !== '') {
    return value.trim();
  }
  return '';
}

function fillForm(resume: Resume): void {
  const basic = resume.basic ?? {};
  const intent = resume.intent ?? {};
  form.name = toText(basic.name);
  form.phone = toText(basic.phone);
  form.email = toText(basic.email);
  form.expectedCity = toText(intent.expectedCity);
  form.expectedCategory = toText(intent.expectedCategory);
  form.expectedSalaryMin = numberToText(intent.expectedSalaryMin);
  form.expectedSalaryMax = numberToText(intent.expectedSalaryMax);
  form.workType = isWorkType(intent.workType) ? intent.workType : '';
  form.educations = (resume.educations ?? []).map((item) => ({
    school: toText(item.school),
    major: toText(item.major),
    degree: toText(item.degree),
    startDate: toText(item.startDate),
    endDate: toText(item.endDate),
  }));
  form.experiences = (resume.experiences ?? []).map((item) => ({
    company: toText(item.company),
    title: toText(item.title),
    startDate: toText(item.startDate),
    endDate: toText(item.endDate),
    description: toText(item.description),
  }));
  form.projects = (resume.projects ?? []).map((item) => ({
    name: toText(item.name),
    role: toText(item.role),
    startDate: toText(item.startDate),
    endDate: toText(item.endDate),
    description: toText(item.description),
  }));
  form.skills = (resume.skills ?? [])
    .map((skill) => toText(skill))
    .filter((skill) => skill.length > 0);
  form.selfEvaluation = toText(resume.selfEvaluation);
  skillInput.value = '';
}

function resetForm(): void {
  fillForm({});
}

/** 拉取本人简历列表（过滤掉无主键的脏数据） */
async function fetchResumeList(): Promise<Resume[]> {
  const list = await getMyResumes();
  return (Array.isArray(list) ? list : []).filter((item) => getResumeId(item));
}

/** 简历展示名：`basic.name || '未命名简历'` */
function resumeDisplayName(resume?: Resume | null): string {
  return toText(resume?.basic?.name) || '未命名简历';
}

/** 新建简历的最小初始数据（POST /api/resume/resumes，M4_CONTRACTS §2） */
function minimalResumePayload(): ResumePayload {
  return {
    basic: { name: '' },
    intent: {},
    educations: [],
    experiences: [],
    projects: [],
    skills: [],
    selfEvaluation: '',
  };
}

/** 将指定简历设为当前编辑对象（切换 currentId 并重新填充编辑表单） */
function applyResume(resume: Resume): void {
  currentResume.value = resume;
  currentId.value = getResumeId(resume);
  fillForm(resume);
  editing.value = true;
}

/** 回到空态（无任何简历）：清空列表与表单，展示创建引导 */
function clearToEmpty(): void {
  resumes.value = [];
  currentResume.value = null;
  currentId.value = '';
  resetForm();
  editing.value = false;
}

/** 更新列表缓存中某份简历的字段（不触发网络请求、不改动编辑表单） */
function patchResumeInList(id: string, patch: Partial<Resume>): void {
  resumes.value = resumes.value.map((item) =>
    getResumeId(item) === id ? { ...item, ...patch } : item,
  );
}

async function loadResumes(): Promise<void> {
  loading.value = true;
  loadError.value = '';
  try {
    const valid = await fetchResumeList();
    resumes.value = valid;
    const target = pickDefaultResume(valid);
    if (target) {
      applyResume(target);
    } else {
      clearToEmpty();
    }
  } catch (err) {
    loadError.value = getErrorMessage(err, '简历加载失败，请稍后重试');
    showToast(loadError.value);
  } finally {
    loading.value = false;
  }
}

/**
 * 仅从服务端同步简历列表与当前简历的非表单字段（如 isDefault / visibility），不改动编辑表单；
 * 若当前简历已不存在则切到默认/第一份，无简历时回到空态。
 */
async function syncResumeList(): Promise<void> {
  const valid = await fetchResumeList();
  resumes.value = valid;
  const id = currentId.value;
  if (!id) {
    return;
  }
  const matched = valid.find((item) => getResumeId(item) === id);
  if (matched) {
    currentResume.value = {
      ...matched,
      visibility: matched.visibility ?? currentResume.value?.visibility,
    };
    return;
  }
  const fallback = pickDefaultResume(valid);
  if (fallback) {
    applyResume(fallback);
  } else {
    clearToEmpty();
  }
}

/** 点击切换区中的简历：直接切换（不拦截未保存修改）并重新填充编辑表单 */
function switchResume(resume: Resume): void {
  const id = getResumeId(resume);
  if (!id || creating.value || deleting.value || saving.value) {
    return;
  }
  if (id === currentId.value && editing.value && currentResume.value) {
    return;
  }
  applyResume(resume);
}

/** 新建简历：确认 → POST 最小初始数据 → 刷新列表并切到新简历 */
async function onNewResume(): Promise<void> {
  if (creating.value || deleting.value || saving.value) {
    return;
  }
  try {
    await showConfirmDialog({
      title: '新建简历',
      message: '将创建一份新的空白简历，创建后可继续编辑并保存。',
      confirmButtonText: '创建',
      cancelButtonText: '取消',
    });
  } catch {
    // 用户取消
    return;
  }
  creating.value = true;
  try {
    const created = await createResume(minimalResumePayload());
    const createdId = getResumeId(created);
    try {
      resumes.value = await fetchResumeList();
    } catch {
      // 列表刷新失败：沿用本地缓存，下方用创建返回体兜底
    }
    if (createdId && !resumes.value.some((item) => getResumeId(item) === createdId)) {
      // 列表未包含新简历（刷新失败或延迟）：用创建返回体兜底加入列表
      resumes.value = [...resumes.value, created];
    }
    if (createdId) {
      const target = resumes.value.find((item) => getResumeId(item) === createdId) ?? created;
      applyResume(target);
      showToast('新简历已创建');
    } else {
      // 后端未返回简历 ID：退回草稿模式（保存时再走 POST）
      currentResume.value = null;
      currentId.value = '';
      resetForm();
      editing.value = true;
    }
  } catch (err) {
    showToast(getErrorMessage(err, '新建简历失败，请稍后重试'));
  } finally {
    creating.value = false;
  }
}

/** 设为默认：POST /{id}/default → 刷新列表 + toast */
async function onSetDefault(): Promise<void> {
  const id = currentId.value;
  if (!id || settingDefault.value || currentResume.value?.isDefault === true) {
    return;
  }
  settingDefault.value = true;
  try {
    await setDefaultResume(id);
    // 本地先更新默认标记（列表 + 当前简历），再从服务端同步列表
    resumes.value = resumes.value.map((item) => ({
      ...item,
      isDefault: getResumeId(item) === id,
    }));
    if (currentResume.value && currentId.value === id) {
      currentResume.value = { ...currentResume.value, isDefault: true };
    }
    try {
      await syncResumeList();
    } catch {
      // 列表同步失败不回滚已成功的设置
    }
    showToast('已设为默认简历');
  } catch (err) {
    showToast(getErrorMessage(err, '设置默认简历失败，请稍后重试'));
  } finally {
    settingDefault.value = false;
  }
}

/** 删除当前简历：确认弹窗 → DELETE → 刷新列表；有剩余切到默认/第一份，无则回到空态 */
async function onDeleteResume(): Promise<void> {
  const id = currentId.value;
  if (!id || deleting.value || creating.value || saving.value) {
    return;
  }
  const name = resumeDisplayName(currentResume.value);
  try {
    await showConfirmDialog({
      title: '删除简历',
      message: `确定删除「${name}」吗？删除后不可恢复。`,
      confirmButtonText: '删除',
      cancelButtonText: '取消',
      confirmButtonColor: '#ee0a24',
    });
  } catch {
    // 用户取消
    return;
  }
  deleting.value = true;
  try {
    await deleteResume(id);
    let valid: Resume[];
    try {
      valid = await fetchResumeList();
    } catch {
      // 列表刷新失败：本地移除已删除简历，保证界面不残留已删除项
      valid = resumes.value.filter((item) => getResumeId(item) !== id);
    }
    resumes.value = valid;
    const next = pickDefaultResume(valid);
    if (next) {
      applyResume(next);
    } else {
      clearToEmpty();
    }
    showToast('简历已删除');
  } catch (err) {
    showToast(getErrorMessage(err, '删除失败，请稍后重试'));
  } finally {
    deleting.value = false;
  }
}

/**
 * 可见性开关切换：乐观更新 + PUT /{id}/visibility（loading 防重复）；
 * 成功以服务端返回为准并 toast，失败回滚开关并 toast。
 */
async function onToggleVisibility(value: boolean): Promise<void> {
  const id = currentId.value;
  const current = currentResume.value;
  if (!id || !current || visibilitySaving.value) {
    return;
  }
  const previous: ResumeVisibility =
    current.visibility === 'OPEN_TO_RECOMMEND' ? 'OPEN_TO_RECOMMEND' : 'APPLICATIONS_ONLY';
  const next: ResumeVisibility = value ? 'OPEN_TO_RECOMMEND' : 'APPLICATIONS_ONLY';
  if (previous === next) {
    return;
  }
  visibilitySaving.value = true;
  currentResume.value = { ...current, visibility: next };
  patchResumeInList(id, { visibility: next });
  try {
    const result = await setResumeVisibility(id, next);
    const confirmed: ResumeVisibility =
      result?.visibility === 'OPEN_TO_RECOMMEND' || result?.visibility === 'APPLICATIONS_ONLY'
        ? result.visibility
        : next;
    if (currentId.value === id && currentResume.value) {
      currentResume.value = { ...currentResume.value, visibility: confirmed };
    }
    patchResumeInList(id, { visibility: confirmed });
    showToast(
      confirmed === 'OPEN_TO_RECOMMEND'
        ? '已开启：HR 可在人才搜索中发现你'
        : '已关闭：简历仅对你投递的企业可见',
    );
  } catch (err) {
    if (currentId.value === id && currentResume.value) {
      currentResume.value = { ...currentResume.value, visibility: previous };
    }
    patchResumeInList(id, { visibility: previous });
    showToast(getErrorMessage(err, '可见性设置失败，请稍后重试'));
  } finally {
    visibilitySaving.value = false;
  }
}

function onCreateClick(): void {
  const user = getUser();
  currentResume.value = null;
  currentId.value = '';
  resetForm();
  form.name = toText(user?.nickname);
  form.phone = toText(user?.phone);
  editing.value = true;
}

function addEducation(): void {
  form.educations.push({ school: '', major: '', degree: '', startDate: '', endDate: '' });
}

function removeEducation(index: number): void {
  form.educations.splice(index, 1);
}

function addExperience(): void {
  form.experiences.push({
    company: '',
    title: '',
    startDate: '',
    endDate: '',
    description: '',
  });
}

function removeExperience(index: number): void {
  form.experiences.splice(index, 1);
}

function addProject(): void {
  form.projects.push({ name: '', role: '', startDate: '', endDate: '', description: '' });
}

function removeProject(index: number): void {
  form.projects.splice(index, 1);
}

function addSkill(): void {
  const raw = skillInput.value.trim();
  if (!raw) {
    showToast('请输入技能名称');
    return;
  }
  if (form.skills.includes(raw)) {
    showToast('该技能已添加');
    skillInput.value = '';
    return;
  }
  if (form.skills.length >= MAX_SKILLS) {
    showToast(`技能最多添加 ${MAX_SKILLS} 个`);
    return;
  }
  form.skills.push(raw);
  skillInput.value = '';
}

function removeSkill(index: number): void {
  form.skills.splice(index, 1);
}

function validateDateRange(
  items: { startDate: string; endDate: string }[],
  label: string,
): string {
  for (let index = 0; index < items.length; index += 1) {
    const item = items[index];
    if (!item) {
      continue;
    }
    const start = item.startDate.trim();
    const end = item.endDate.trim();
    if (start && !DATE_PATTERN.test(start)) {
      return `第 ${index + 1} 段${label}的开始时间格式应为 YYYY-MM（如 2018-09）`;
    }
    if (end && !END_DATE_PATTERN.test(end)) {
      return `第 ${index + 1} 段${label}的结束时间格式应为 YYYY-MM（如 2022-06）或「至今」`;
    }
  }
  return '';
}

function validateForm(): string {
  if (!form.name.trim()) {
    return '请填写姓名';
  }
  const email = form.email.trim();
  if (email && !EMAIL_PATTERN.test(email)) {
    return '邮箱格式不正确';
  }
  const minText = form.expectedSalaryMin.trim();
  const maxText = form.expectedSalaryMax.trim();
  if (minText && !/^\d+$/.test(minText)) {
    return '期望薪资下限请输入整数（元/月）';
  }
  if (maxText && !/^\d+$/.test(maxText)) {
    return '期望薪资上限请输入整数（元/月）';
  }
  if (minText && maxText && Number(minText) > Number(maxText)) {
    return '期望薪资下限不能大于上限';
  }
  const educationError = validateDateRange(form.educations, '教育经历');
  if (educationError) {
    return educationError;
  }
  const experienceError = validateDateRange(form.experiences, '工作经历');
  if (experienceError) {
    return experienceError;
  }
  return validateDateRange(form.projects, '项目经历');
}

function parseSalary(text: string): number | null {
  const value = text.trim();
  if (!value) {
    return null;
  }
  const num = Number(value);
  return Number.isFinite(num) ? num : null;
}

function buildPayload(): ResumePayload {
  const base = currentResume.value;
  const educations = form.educations
    .map((item) => ({
      school: item.school.trim(),
      major: item.major.trim(),
      degree: item.degree.trim(),
      startDate: item.startDate.trim(),
      endDate: item.endDate.trim(),
    }))
    .filter((item) =>
      Boolean(item.school || item.major || item.degree || item.startDate || item.endDate),
    );
  const experiences = form.experiences
    .map((item) => ({
      company: item.company.trim(),
      title: item.title.trim(),
      startDate: item.startDate.trim(),
      endDate: item.endDate.trim(),
      description: item.description.trim(),
    }))
    .filter((item) =>
      Boolean(item.company || item.title || item.startDate || item.endDate || item.description),
    );
  const projects = form.projects
    .map((item) => ({
      name: item.name.trim(),
      role: item.role.trim(),
      startDate: item.startDate.trim(),
      endDate: item.endDate.trim(),
      description: item.description.trim(),
    }))
    .filter((item) =>
      Boolean(item.name || item.role || item.startDate || item.endDate || item.description),
    );

  const payload: ResumePayload = {
    basic: {
      name: form.name.trim(),
      phone: form.phone.trim(),
      email: form.email.trim(),
      gender: base?.basic?.gender ?? null,
      birthday: base?.basic?.birthday ?? null,
    },
    intent: {
      expectedCity: form.expectedCity.trim(),
      expectedCategory: form.expectedCategory.trim(),
      expectedSalaryMin: parseSalary(form.expectedSalaryMin),
      expectedSalaryMax: parseSalary(form.expectedSalaryMax),
      workType: form.workType ? form.workType : null,
    },
    educations,
    experiences,
    projects,
    skills: [...form.skills],
    selfEvaluation: form.selfEvaluation.trim(),
  };
  if (base?.attachment) {
    payload.attachment = base.attachment;
  }
  if (base?.lastDiagnosis) {
    payload.lastDiagnosis = base.lastDiagnosis;
    payload.diagnosedAt = base.diagnosedAt ?? null;
  }
  return payload;
}

function mergeSavedResume(
  previous: Resume | null,
  payload: ResumePayload,
  saved: Resume | null,
  savedId: string,
): Resume {
  const merged: Resume = {
    id: savedId,
    _id: savedId,
    isDefault: saved?.isDefault ?? previous?.isDefault,
    // PUT 不携带 visibility（后端保留原值）；若保存响应带 visibility 则以服务端为准
    visibility: saved?.visibility ?? previous?.visibility ?? null,
    basic: saved?.basic ?? payload.basic,
    intent: saved?.intent ?? payload.intent,
    educations: saved?.educations ?? payload.educations,
    experiences: saved?.experiences ?? payload.experiences,
    projects: saved?.projects ?? payload.projects,
    skills: saved?.skills ?? payload.skills,
    selfEvaluation: saved?.selfEvaluation ?? payload.selfEvaluation,
    attachment:
      saved?.attachment !== undefined
        ? saved.attachment
        : (payload.attachment ?? previous?.attachment ?? null),
    lastDiagnosis:
      saved?.lastDiagnosis !== undefined
        ? saved.lastDiagnosis
        : (payload.lastDiagnosis ?? previous?.lastDiagnosis ?? null),
    diagnosedAt:
      saved?.diagnosedAt !== undefined
        ? saved.diagnosedAt
        : (payload.diagnosedAt ?? previous?.diagnosedAt ?? null),
    createdAt: saved?.createdAt ?? previous?.createdAt ?? null,
    updatedAt: saved?.updatedAt ?? previous?.updatedAt ?? null,
  };
  // 经过 toResumePayload 规范化后回填表单，确保表单与服务端保存内容一致
  const normalized = toResumePayload(merged);
  return {
    ...merged,
    basic: normalized.basic,
    intent: normalized.intent,
    educations: normalized.educations,
    experiences: normalized.experiences,
    projects: normalized.projects,
    skills: normalized.skills,
    selfEvaluation: normalized.selfEvaluation,
  };
}

async function onSave(): Promise<void> {
  if (saving.value) {
    return;
  }
  const validationError = validateForm();
  if (validationError) {
    showToast(validationError);
    return;
  }
  saving.value = true;
  const isCreate = !currentId.value;
  try {
    const payload = buildPayload();
    const previous = currentResume.value;
    const saved = currentId.value
      ? await updateResume(currentId.value, payload)
      : await createResume(payload);
    const savedId = (saved ? getResumeId(saved) : '') || currentId.value;
    if (!savedId) {
      showToast('保存失败：未获取到简历 ID，请稍后重试');
      return;
    }
    const merged = mergeSavedResume(previous, payload, saved ?? null, savedId);
    const exists = resumes.value.some((item) => getResumeId(item) === savedId);
    currentId.value = savedId;
    currentResume.value = merged;
    fillForm(merged);
    editing.value = true;
    // 同步切换区列表：替换已有项（名称等可能变化）或追加新建简历
    if (exists) {
      patchResumeInList(savedId, merged);
    } else {
      resumes.value = [...resumes.value, merged];
    }
    showToast(isCreate ? '简历创建成功' : '保存成功');
  } catch (err) {
    showToast(getErrorMessage(err, '保存失败，请稍后重试'));
  } finally {
    saving.value = false;
  }
}

function goDiagnosis(): void {
  void router.push('/h5/resume/diagnosis');
}

function goUpload(): void {
  void router.push('/h5/resume/upload');
}

function goBack(): void {
  goBackOr(router, '/h5');
}

onMounted(() => {
  void loadResumes();
});
</script>

<template>
  <div class="page-shell resume-page" :class="{ 'has-action-bar': editing && !loading && !loadError }">
    <van-nav-bar title="我的简历" left-arrow safe-area-inset-top @click-left="goBack" />

    <div v-if="loading" class="state-block">
      <van-loading size="24px" vertical>简历加载中…</van-loading>
    </div>

    <div v-else-if="loadError" class="state-block">
      <p class="error-text">{{ loadError }}</p>
      <van-button size="small" round type="primary" plain @click="loadResumes">重试</van-button>
    </div>

    <template v-else>
      <!-- 我的简历切换区（M4 §5.1：多份简历 / 默认 / 新建 / 删除） -->
      <section v-if="resumes.length > 0" class="resume-switcher">
        <div class="switcher-head">
          <h2 class="section-title section-title-inline">我的简历</h2>
          <span class="switcher-count">共 {{ resumes.length }} 份</span>
        </div>
        <div class="resume-chips" role="tablist" aria-label="我的简历列表">
          <button
            v-for="item in resumes"
            :key="getResumeId(item)"
            type="button"
            role="tab"
            class="resume-chip"
            :class="{ active: editing && getResumeId(item) === currentId }"
            :aria-selected="editing && getResumeId(item) === currentId"
            @click="switchResume(item)"
          >
            <span class="resume-chip-name">{{ resumeDisplayName(item) }}</span>
            <van-tag v-if="item.isDefault" type="primary" round class="resume-chip-tag">默认</van-tag>
          </button>
        </div>
        <div class="switcher-ops">
          <van-button
            size="small"
            round
            plain
            type="primary"
            icon="plus"
            :loading="creating"
            loading-text="创建中..."
            :disabled="creating || deleting || saving"
            @click="onNewResume"
          >
            新建简历
          </van-button>
          <van-button
            v-if="canSetDefault"
            size="small"
            round
            plain
            type="success"
            icon="passed"
            :loading="settingDefault"
            loading-text="设置中..."
            :disabled="settingDefault || deleting || creating || saving"
            @click="onSetDefault"
          >
            设为默认
          </van-button>
          <van-button
            v-if="currentId"
            size="small"
            round
            plain
            type="danger"
            icon="delete-o"
            :loading="deleting"
            loading-text="删除中..."
            :disabled="deleting || creating || saving"
            @click="onDeleteResume"
          >
            删除
          </van-button>
        </div>
      </section>

      <!-- 顶部：最近诊断摘要 + 入口 -->
      <section class="resume-top">
        <div v-if="lastDiagnosis" class="card diagnosis-summary-card">
          <div class="diagnosis-summary-head">
            <div>
              <p class="diagnosis-summary-label">最近一次 AI 诊断</p>
              <p class="diagnosis-summary-score">
                完整度 <span class="score-num">{{ lastDiagnosisScore ?? '-' }}</span> 分
              </p>
            </div>
            <van-button size="mini" round type="primary" plain @click="goDiagnosis">
              查看报告
            </van-button>
          </div>
          <p v-if="lastDiagnosisSummary" class="diagnosis-summary-text">
            {{ lastDiagnosisSummary }}
          </p>
          <p v-if="diagnosedAt" class="diagnosis-summary-time">
            诊断时间：{{ formatDateTime(diagnosedAt) }}
          </p>
        </div>

        <div class="resume-entries">
          <van-cell-group inset>
            <van-cell
              title="AI 简历诊断"
              icon="bulb-o"
              :label="lastDiagnosis ? '查看完整诊断报告与优化建议' : '诊断简历完整度、问题与优化建议'"
              is-link
              @click="goDiagnosis"
            />
            <van-cell
              title="上传附件解析"
              icon="description"
              label="支持 PDF / DOC / DOCX（≤10MB），解析后可一键回填"
              is-link
              @click="goUpload"
            />
          </van-cell-group>
        </div>
      </section>

      <!-- 无简历：引导创建 -->
      <div v-if="!editing" class="resume-empty">
        <van-empty description="还没有在线简历">
          <van-button round type="primary" icon="plus" @click="onCreateClick">创建简历</van-button>
        </van-empty>
        <p class="resume-empty-tip">也可以上传已有简历附件，AI 解析后自动回填生成在线简历</p>
      </div>

      <!-- 编辑表单 -->
      <template v-else>
        <div v-if="!currentId" class="resume-new-tip">
          <van-icon name="info-o" />
          <span>正在创建新简历，填写完成后点击底部「保存简历」生成在线简历</span>
        </div>

        <!-- 可见性开关（M4 §5.1：允许 HR 人才搜索；仅已保存的当前简历显示） -->
        <van-cell-group v-if="currentId && currentResume" inset class="visibility-group">
          <van-cell
            title="允许 HR 搜索到我的简历"
            label="开启后可被企业 HR 在人才搜索中发现（推荐机会）"
            center
            class="visibility-cell"
          >
            <template #right-icon>
              <van-switch
                :model-value="visibilityOpen"
                :loading="visibilitySaving"
                size="22px"
                active-color="#1989fa"
                aria-label="允许 HR 搜索到我的简历"
                @update:model-value="onToggleVisibility"
              />
            </template>
          </van-cell>
        </van-cell-group>

        <section class="card form-section">
          <h2 class="section-title">基础信息</h2>
          <van-field
            v-model="form.name"
            label="姓名"
            placeholder="请输入姓名"
            maxlength="30"
            clearable
          />
          <van-field
            v-model="form.phone"
            type="tel"
            label="手机号"
            placeholder="请输入手机号"
            maxlength="20"
            clearable
          />
          <van-field
            v-model="form.email"
            label="邮箱"
            placeholder="请输入邮箱"
            maxlength="60"
            clearable
          />
        </section>

        <section class="card form-section">
          <h2 class="section-title">求职意向</h2>
          <van-field
            v-model="form.expectedCity"
            label="期望城市"
            placeholder="如 上海"
            maxlength="30"
            clearable
          />
          <van-field
            v-model="form.expectedCategory"
            label="期望职位"
            placeholder="如 Java开发 / 产品经理"
            maxlength="40"
            clearable
          />
          <van-field
            v-model="form.expectedSalaryMin"
            type="digit"
            label="薪资下限"
            placeholder="月薪（元），如 15000"
            maxlength="8"
            clearable
          />
          <van-field
            v-model="form.expectedSalaryMax"
            type="digit"
            label="薪资上限"
            placeholder="月薪（元），如 25000"
            maxlength="8"
            clearable
          />
          <div class="worktype-row">
            <span class="worktype-label">工作类型</span>
            <div class="worktype-options">
              <button
                v-for="option in WORK_TYPE_OPTIONS"
                :key="option.value"
                type="button"
                class="worktype-chip"
                :class="{ active: form.workType === option.value }"
                @click="form.workType = form.workType === option.value ? '' : option.value"
              >
                {{ option.label }}
              </button>
            </div>
          </div>
        </section>

        <section class="card form-section">
          <div class="section-head">
            <h2 class="section-title section-title-inline">教育经历</h2>
            <van-button size="mini" round type="primary" plain icon="plus" @click="addEducation">
              添加
            </van-button>
          </div>
          <p v-if="form.educations.length === 0" class="empty-inline">
            暂无教育经历，点击「添加」填写
          </p>
          <div v-for="(edu, index) in form.educations" :key="`edu-${index}`" class="sub-card">
            <div class="sub-card-head">
              <span class="sub-card-title">教育经历 {{ index + 1 }}</span>
              <button type="button" class="remove-btn" @click="removeEducation(index)">
                <van-icon name="delete-o" /> 删除
              </button>
            </div>
            <van-field v-model="edu.school" label="学校" placeholder="请输入学校名称" maxlength="50" clearable />
            <van-field v-model="edu.major" label="专业" placeholder="请输入专业" maxlength="50" clearable />
            <van-field v-model="edu.degree" label="学历" placeholder="如 本科 / 硕士" maxlength="20" clearable />
            <van-field v-model="edu.startDate" label="开始时间" placeholder="如 2018-09" maxlength="10" clearable />
            <van-field v-model="edu.endDate" label="结束时间" placeholder="如 2022-06，可填 至今" maxlength="10" clearable />
          </div>
        </section>

        <section class="card form-section">
          <div class="section-head">
            <h2 class="section-title section-title-inline">工作经历</h2>
            <van-button size="mini" round type="primary" plain icon="plus" @click="addExperience">
              添加
            </van-button>
          </div>
          <p v-if="form.experiences.length === 0" class="empty-inline">
            暂无工作经历，点击「添加」填写
          </p>
          <div v-for="(exp, index) in form.experiences" :key="`exp-${index}`" class="sub-card">
            <div class="sub-card-head">
              <span class="sub-card-title">工作经历 {{ index + 1 }}</span>
              <button type="button" class="remove-btn" @click="removeExperience(index)">
                <van-icon name="delete-o" /> 删除
              </button>
            </div>
            <van-field v-model="exp.company" label="公司" placeholder="请输入公司名称" maxlength="60" clearable />
            <van-field v-model="exp.title" label="职位" placeholder="请输入职位名称" maxlength="40" clearable />
            <van-field v-model="exp.startDate" label="开始时间" placeholder="如 2022-07" maxlength="10" clearable />
            <van-field v-model="exp.endDate" label="结束时间" placeholder="如 2024-06，可填 至今" maxlength="10" clearable />
            <van-field
              v-model="exp.description"
              type="textarea"
              rows="3"
              autosize
              label="工作描述"
              placeholder="简述工作职责与业绩成果"
              maxlength="1000"
              show-word-limit
            />
          </div>
        </section>

        <section class="card form-section">
          <div class="section-head">
            <h2 class="section-title section-title-inline">项目经历</h2>
            <van-button size="mini" round type="primary" plain icon="plus" @click="addProject">
              添加
            </van-button>
          </div>
          <p v-if="form.projects.length === 0" class="empty-inline">
            暂无项目经历，点击「添加」填写
          </p>
          <div v-for="(project, index) in form.projects" :key="`project-${index}`" class="sub-card">
            <div class="sub-card-head">
              <span class="sub-card-title">项目经历 {{ index + 1 }}</span>
              <button type="button" class="remove-btn" @click="removeProject(index)">
                <van-icon name="delete-o" /> 删除
              </button>
            </div>
            <van-field v-model="project.name" label="项目名称" placeholder="请输入项目名称" maxlength="60" clearable />
            <van-field v-model="project.role" label="担任角色" placeholder="如 后端负责人" maxlength="40" clearable />
            <van-field v-model="project.startDate" label="开始时间" placeholder="如 2023-01" maxlength="10" clearable />
            <van-field v-model="project.endDate" label="结束时间" placeholder="如 2023-08，可填 至今" maxlength="10" clearable />
            <van-field
              v-model="project.description"
              type="textarea"
              rows="3"
              autosize
              label="项目描述"
              placeholder="简述项目背景、职责与成果"
              maxlength="1000"
              show-word-limit
            />
          </div>
        </section>

        <section class="card form-section">
          <h2 class="section-title">专业技能</h2>
          <form class="skill-input-row" @submit.prevent="addSkill">
            <van-field
              v-model="skillInput"
              class="skill-field"
              placeholder="输入技能后点击添加，如 Java"
              maxlength="30"
              clearable
              :border="false"
            />
            <van-button size="small" round type="primary" native-type="submit" class="skill-add-btn">
              添加
            </van-button>
          </form>
          <div v-if="form.skills.length > 0" class="skill-tags">
            <van-tag
              v-for="(skill, index) in form.skills"
              :key="`${skill}-${index}`"
              closeable
              type="primary"
              plain
              size="medium"
              @close="removeSkill(index)"
            >
              {{ skill }}
            </van-tag>
          </div>
          <p v-else class="empty-inline">暂无技能标签，添加后有助于职位推荐与匹配</p>
        </section>

        <section class="card form-section">
          <h2 class="section-title">自我评价</h2>
          <van-field
            v-model="form.selfEvaluation"
            type="textarea"
            rows="4"
            autosize
            placeholder="介绍你的优势、亮点与求职期望"
            maxlength="1000"
            show-word-limit
            :border="false"
          />
        </section>
      </template>
    </template>

    <div v-if="!loading && !loadError && editing" class="action-bar">
      <van-button
        block
        round
        type="primary"
        :loading="saving"
        loading-text="保存中..."
        @click="onSave"
      >
        保存简历
      </van-button>
    </div>
  </div>
</template>

<style scoped>
.resume-switcher {
  margin: 10px 12px 0;
  padding: 12px;
  background-color: #ffffff;
  border-radius: 10px;
}

.switcher-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
}

.switcher-count {
  font-size: 12px;
  color: #969799;
}

.resume-chips {
  display: flex;
  gap: 8px;
  padding-bottom: 2px;
  overflow-x: auto;
  -webkit-overflow-scrolling: touch;
}

.resume-chip {
  display: inline-flex;
  flex-shrink: 0;
  align-items: center;
  gap: 4px;
  max-width: 220px;
  padding: 7px 12px;
  font-size: 13px;
  line-height: 1.4;
  color: #646566;
  background-color: #f7f8fa;
  border: 1px solid transparent;
  border-radius: 999px;
  cursor: pointer;
}

.resume-chip.active {
  font-weight: 600;
  color: #1989fa;
  background-color: #e8f3ff;
  border-color: #1989fa;
}

.resume-chip-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.resume-chip-tag {
  flex-shrink: 0;
  transform: scale(0.85);
}

.switcher-ops {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 10px;
}

.switcher-ops .van-button {
  margin-left: 0;
}

.visibility-group {
  margin-top: 10px;
}

.visibility-cell :deep(.van-cell__label) {
  line-height: 1.5;
}

.resume-top {
  padding-top: 10px;
}

.diagnosis-summary-card {
  margin-top: 0;
}

.diagnosis-summary-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
}

.diagnosis-summary-label {
  margin: 0;
  font-size: 12px;
  color: #969799;
}

.diagnosis-summary-score {
  margin: 4px 0 0;
  font-size: 14px;
  color: #323233;
}

.score-num {
  font-size: 22px;
  font-weight: 700;
  color: #1989fa;
}

.diagnosis-summary-text {
  margin: 8px 0 0;
  overflow: hidden;
  font-size: 13px;
  line-height: 1.6;
  color: #646566;
  display: -webkit-box;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
}

.diagnosis-summary-time {
  margin: 6px 0 0;
  font-size: 12px;
  color: #969799;
}

.resume-entries {
  margin-top: 10px;
}

.resume-empty {
  padding-top: 8px;
}

.resume-empty-tip {
  margin: 0;
  padding: 0 32px;
  font-size: 12px;
  line-height: 1.6;
  color: #969799;
  text-align: center;
}

.resume-new-tip {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  margin: 10px 12px 0;
  padding: 10px 12px;
  font-size: 12px;
  line-height: 1.6;
  color: #1989fa;
  background-color: #e8f3ff;
  border-radius: 8px;
}

.form-section :deep(.van-cell) {
  padding-right: 0;
  padding-left: 0;
}

.form-section :deep(.van-field__label) {
  width: 6.2em;
}

.form-section :deep(.van-field__control) {
  font-size: 14px;
}

.worktype-row {
  display: flex;
  align-items: center;
  padding-top: 12px;
}

.worktype-label {
  flex: 0 0 6.2em;
  padding-right: 12px;
  font-size: 14px;
  color: #646566;
}

.worktype-options {
  display: flex;
  flex: 1;
  gap: 8px;
}

.worktype-chip {
  flex: 1;
  padding: 6px 0;
  font-size: 13px;
  color: #646566;
  background-color: #f7f8fa;
  border: 1px solid transparent;
  border-radius: 999px;
  cursor: pointer;
}

.worktype-chip.active {
  font-weight: 600;
  color: #1989fa;
  background-color: #e8f3ff;
  border-color: #1989fa;
}

.section-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 6px;
}

.section-title-inline {
  margin-bottom: 0;
}

.empty-inline {
  margin: 4px 0 0;
  font-size: 13px;
  color: #969799;
}

.sub-card {
  margin-top: 10px;
  padding: 4px 10px 2px;
  background-color: #f7f8fa;
  border-radius: 8px;
}

.sub-card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 8px 0 2px;
}

.sub-card-title {
  font-size: 13px;
  font-weight: 600;
  color: #646566;
}

.remove-btn {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 2px 4px;
  font-size: 12px;
  color: #ee0a24;
  background: transparent;
  border: none;
  cursor: pointer;
}

.sub-card :deep(.van-cell) {
  padding-right: 0;
  padding-left: 0;
  background-color: transparent;
}

.skill-input-row {
  display: flex;
  align-items: center;
  gap: 8px;
}

.skill-field {
  flex: 1;
  padding-right: 8px;
  padding-left: 8px;
  background-color: #f7f8fa;
  border-radius: 8px;
}

.skill-add-btn {
  flex-shrink: 0;
  min-width: 56px;
}

.skill-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 12px;
}
</style>
