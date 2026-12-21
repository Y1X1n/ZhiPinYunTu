<script setup lang="ts">
import { computed, ref } from 'vue';
import { useRouter } from 'vue-router';
import { showToast } from 'vant';
import type { UploaderFileListItem } from 'vant';
import { createResume, getMyResumes, updateResume, uploadResumeAttachment } from '../api';
import type { ResumeParsed, ResumeAttachmentParseResult } from '../api';
import { formatSalary, formatWorkType, getErrorMessage, toText } from '../utils/format';
import { goBackOr } from '../utils/navigation';
import {
  getResumeId,
  mergeParsedIntoResume,
  pickDefaultResume,
  toResumePayload,
} from '../utils/resume';

/**
 * 附件解析（`/h5/resume/upload`）：
 * - 选择文件（pdf / doc / docx，≤10MB）→ POST /api/resume/attachments（multipart 字段 `file`）→ loading；
 * - 展示解析结果（基本信息 / 求职意向 / 教育 / 工作 / 项目 / 技能 / 自我评价）；
 * - 「确认回填到简历」：取当前简历（无则创建）合并 parsed 字段后保存 → 成功跳 `/h5/resume`；
 * - 失败展示 ApiError.message（如 41004 简历解析失败）。
 */
const MAX_FILE_SIZE = 10 * 1024 * 1024;
const ALLOWED_EXTENSIONS = ['pdf', 'doc', 'docx'];

interface InfoRow {
  label: string;
  value: string;
}

const router = useRouter();

/** 当前选择 / 正在解析的文件名（Uploader 受控列表保持为空，避免预览区占位） */
const selectedFileName = ref('');
const uploading = ref(false);
const confirming = ref(false);
const errorMessage = ref('');
const result = ref<ResumeAttachmentParseResult | null>(null);

const parsed = computed<ResumeParsed | null>(() => {
  const value = result.value?.parsed;
  return value && typeof value === 'object' ? value : null;
});

const basicRows = computed<InfoRow[]>(() => {
  const basic = parsed.value?.basic;
  if (!basic) {
    return [];
  }
  return [
    { label: '姓名', value: toText(basic.name) },
    { label: '手机号', value: toText(basic.phone) },
    { label: '邮箱', value: toText(basic.email) },
    { label: '性别', value: toText(basic.gender) },
    { label: '生日', value: toText(basic.birthday) },
  ].filter((row) => row.value.length > 0);
});

const intentRows = computed<InfoRow[]>(() => {
  const intent = parsed.value?.intent;
  if (!intent) {
    return [];
  }
  const salaryMin = typeof intent.expectedSalaryMin === 'number' ? intent.expectedSalaryMin : null;
  const salaryMax = typeof intent.expectedSalaryMax === 'number' ? intent.expectedSalaryMax : null;
  const hasSalary = (salaryMin !== null && salaryMin > 0) || (salaryMax !== null && salaryMax > 0);
  const workType = toText(intent.workType);
  return [
    { label: '期望城市', value: toText(intent.expectedCity) },
    { label: '期望职位', value: toText(intent.expectedCategory) },
    { label: '期望薪资', value: hasSalary ? formatSalary(salaryMin, salaryMax, false) : '' },
    { label: '工作类型', value: workType ? formatWorkType(workType) : '' },
  ].filter((row) => row.value.length > 0);
});

const parsedEducations = computed(() =>
  (parsed.value?.educations ?? []).filter((item) =>
    Boolean(
      item &&
        (toText(item.school) ||
          toText(item.major) ||
          toText(item.degree) ||
          toText(item.startDate) ||
          toText(item.endDate)),
    ),
  ),
);

const parsedExperiences = computed(() =>
  (parsed.value?.experiences ?? []).filter((item) =>
    Boolean(
      item &&
        (toText(item.company) ||
          toText(item.title) ||
          toText(item.startDate) ||
          toText(item.endDate) ||
          toText(item.description)),
    ),
  ),
);

const parsedProjects = computed(() =>
  (parsed.value?.projects ?? []).filter((item) =>
    Boolean(
      item &&
        (toText(item.name) ||
          toText(item.role) ||
          toText(item.startDate) ||
          toText(item.endDate) ||
          toText(item.description)),
    ),
  ),
);

const parsedSkills = computed(() =>
  (parsed.value?.skills ?? []).map((skill) => toText(skill)).filter((skill) => skill.length > 0),
);

const parsedSelfEvaluation = computed(() => toText(parsed.value?.selfEvaluation));

const hasParsed = computed(
  () =>
    basicRows.value.length > 0 ||
    intentRows.value.length > 0 ||
    parsedEducations.value.length > 0 ||
    parsedExperiences.value.length > 0 ||
    parsedProjects.value.length > 0 ||
    parsedSkills.value.length > 0 ||
    parsedSelfEvaluation.value.length > 0,
);

function fileExtension(name: string): string {
  const lower = name.toLowerCase();
  const dotIndex = lower.lastIndexOf('.');
  return dotIndex >= 0 ? lower.slice(dotIndex + 1) : '';
}

function validateFile(file: File): string {
  if (!ALLOWED_EXTENSIONS.includes(fileExtension(file.name))) {
    return '仅支持 PDF、DOC、DOCX 格式的简历文件';
  }
  if (file.size > MAX_FILE_SIZE) {
    return '文件大小不能超过 10MB';
  }
  if (file.size === 0) {
    return '文件内容为空，请重新选择';
  }
  return '';
}

async function handleUpload(file: File): Promise<void> {
  errorMessage.value = '';
  result.value = null;
  selectedFileName.value = file.name;
  const invalidMessage = validateFile(file);
  if (invalidMessage) {
    errorMessage.value = invalidMessage;
    selectedFileName.value = '';
    showToast(invalidMessage);
    return;
  }
  uploading.value = true;
  try {
    result.value = await uploadResumeAttachment(file);
    showToast('简历解析成功');
  } catch (err) {
    result.value = null;
    errorMessage.value = getErrorMessage(err, '简历解析失败，请检查文件内容');
    showToast(errorMessage.value);
  } finally {
    uploading.value = false;
  }
}

function onAfterRead(items: UploaderFileListItem | UploaderFileListItem[]): void {
  const list = Array.isArray(items) ? items : [items];
  const first = list[0];
  if (!first?.file) {
    return;
  }
  void handleUpload(first.file);
}

function onOversize(): void {
  errorMessage.value = '文件大小不能超过 10MB';
  showToast(errorMessage.value);
}

async function onConfirmBackfill(): Promise<void> {
  if (!result.value || confirming.value) {
    return;
  }
  const parseResult = result.value;
  confirming.value = true;
  try {
    const list = await getMyResumes();
    const valid = (Array.isArray(list) ? list : []).filter((item) => getResumeId(item));
    const existing = pickDefaultResume(valid);
    const merged = mergeParsedIntoResume(
      parseResult.parsed ?? {},
      existing,
      { fileKey: parseResult.fileKey, fileName: parseResult.fileName },
    );
    const payload = toResumePayload(merged);
    if (existing) {
      await updateResume(getResumeId(existing), payload);
    } else {
      await createResume(payload);
    }
    showToast('已回填并保存到简历');
    await router.replace('/h5/resume');
  } catch (err) {
    errorMessage.value = getErrorMessage(err, '回填失败，请稍后重试');
    showToast(errorMessage.value);
  } finally {
    confirming.value = false;
  }
}

function goResume(): void {
  void router.push('/h5/resume');
}

function goBack(): void {
  goBackOr(router, '/h5/resume');
}
</script>

<template>
  <div class="page-shell upload-page" :class="{ 'has-action-bar': Boolean(result) && !uploading }">
    <van-nav-bar title="附件解析" left-arrow safe-area-inset-top @click-left="goBack" />

    <div class="upload-tips">
      <van-icon name="info-o" />
      <span>支持 PDF / DOC / DOCX 格式，文件大小不超过 10MB；解析结果确认后将回填到在线简历。</span>
    </div>

    <section class="card upload-card">
      <van-uploader
        accept=".pdf,.doc,.docx"
        :max-count="1"
        :max-size="MAX_FILE_SIZE"
        :preview-image="false"
        result-type="file"
        :disabled="uploading || confirming"
        upload-text="选择简历附件"
        @after-read="onAfterRead"
        @oversize="onOversize"
      />
      <p class="upload-hint">点击上方区域选择简历文件，AI 将自动解析并提取关键信息</p>
    </section>

    <div v-if="uploading" class="state-block">
      <van-loading size="24px" vertical>正在上传并解析简历，请稍候…</van-loading>
      <p v-if="selectedFileName" class="upload-file-name">{{ selectedFileName }}</p>
    </div>

    <div v-if="errorMessage && !uploading" class="upload-error">
      <van-icon name="warning-o" />
      <span>{{ errorMessage }}</span>
    </div>

    <template v-if="result && !uploading">
      <section class="card result-card">
        <h2 class="section-title">解析结果</h2>
        <p class="result-file">
          <van-icon name="description" />
          <span>{{ result.fileName }}</span>
        </p>

        <div v-if="!hasParsed" class="result-empty">
          未解析到有效的简历信息，请检查文件内容后重新上传
        </div>

        <template v-else>
          <div v-if="basicRows.length > 0" class="result-block">
            <h3 class="result-block-title">基本信息</h3>
            <dl class="result-rows">
              <div v-for="row in basicRows" :key="row.label" class="result-row">
                <dt class="result-row-label">{{ row.label }}</dt>
                <dd class="result-row-value">{{ row.value }}</dd>
              </div>
            </dl>
          </div>

          <div v-if="intentRows.length > 0" class="result-block">
            <h3 class="result-block-title">求职意向</h3>
            <dl class="result-rows">
              <div v-for="row in intentRows" :key="row.label" class="result-row">
                <dt class="result-row-label">{{ row.label }}</dt>
                <dd class="result-row-value">{{ row.value }}</dd>
              </div>
            </dl>
          </div>

          <div v-if="parsedEducations.length > 0" class="result-block">
            <h3 class="result-block-title">教育经历</h3>
            <div
              v-for="(edu, index) in parsedEducations"
              :key="`edu-${index}`"
              class="result-item"
            >
              <div class="result-item-head">
                <span class="result-item-title">{{ toText(edu.school) || '未填写学校' }}</span>
                <span class="result-item-time zpy-num">
                  {{ [toText(edu.startDate), toText(edu.endDate)].filter(Boolean).join(' ~ ') }}
                </span>
              </div>
              <p
                v-if="toText(edu.major) || toText(edu.degree)"
                class="result-item-sub"
              >
                {{ [toText(edu.major), toText(edu.degree)].filter(Boolean).join(' · ') }}
              </p>
            </div>
          </div>

          <div v-if="parsedExperiences.length > 0" class="result-block">
            <h3 class="result-block-title">工作经历</h3>
            <div
              v-for="(exp, index) in parsedExperiences"
              :key="`exp-${index}`"
              class="result-item"
            >
              <div class="result-item-head">
                <span class="result-item-title">{{ toText(exp.company) || '未填写公司' }}</span>
                <span class="result-item-time zpy-num">
                  {{ [toText(exp.startDate), toText(exp.endDate)].filter(Boolean).join(' ~ ') }}
                </span>
              </div>
              <p v-if="toText(exp.title)" class="result-item-sub">{{ exp.title }}</p>
              <p v-if="toText(exp.description)" class="result-item-desc">{{ exp.description }}</p>
            </div>
          </div>

          <div v-if="parsedProjects.length > 0" class="result-block">
            <h3 class="result-block-title">项目经历</h3>
            <div
              v-for="(project, index) in parsedProjects"
              :key="`project-${index}`"
              class="result-item"
            >
              <div class="result-item-head">
                <span class="result-item-title">{{ toText(project.name) || '未填写项目名称' }}</span>
                <span class="result-item-time zpy-num">
                  {{ [toText(project.startDate), toText(project.endDate)].filter(Boolean).join(' ~ ') }}
                </span>
              </div>
              <p v-if="toText(project.role)" class="result-item-sub">{{ project.role }}</p>
              <p v-if="toText(project.description)" class="result-item-desc">
                {{ project.description }}
              </p>
            </div>
          </div>

          <div v-if="parsedSkills.length > 0" class="result-block">
            <h3 class="result-block-title">专业技能</h3>
            <div class="result-tags">
              <span v-for="skill in parsedSkills" :key="skill" class="outline-tag">{{ skill }}</span>
            </div>
          </div>

          <div v-if="parsedSelfEvaluation" class="result-block">
            <h3 class="result-block-title">自我评价</h3>
            <p class="result-desc">{{ parsedSelfEvaluation }}</p>
          </div>
        </template>
      </section>
    </template>

    <div v-if="result && !uploading" class="action-bar">
      <van-button
        class="confirm-btn"
        block
        type="primary"
        :loading="confirming"
        loading-text="保存中..."
        :disabled="!hasParsed"
        @click="onConfirmBackfill"
      >
        确认回填到简历
      </van-button>
    </div>

    <div v-if="!result && !uploading" class="upload-back">
      <van-button class="quiet-btn" size="small" plain @click="goResume">返回我的简历</van-button>
    </div>
  </div>
</template>

<style scoped>
.upload-tips {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  margin: 12px 16px 0;
  padding: 10px 12px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--zpy-ink-2);
  background-color: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.upload-tips .van-icon {
  flex-shrink: 0;
  margin-top: 2px;
  font-size: 14px;
  color: var(--zpy-ink-3);
}

.upload-card {
  margin-top: 12px;
}

.upload-hint {
  margin: 12px 0 0;
  font-size: 12px;
  line-height: 1.6;
  color: var(--zpy-ink-3);
}

.upload-file-name {
  margin: 0;
  font-size: 12px;
  color: var(--zpy-ink-3);
  word-break: break-all;
}

.upload-card :deep(.van-uploader) {
  display: block;
  width: 100%;
}

.upload-card :deep(.van-uploader__upload) {
  width: 100%;
  height: 112px;
  margin: 0;
  background-color: var(--zpy-surface-2);
  border: 1px dashed var(--zpy-line-strong);
  border-radius: var(--zpy-radius-lg);
  transition:
    background-color var(--zpy-dur-fast) var(--zpy-ease),
    border-color var(--zpy-dur-fast) var(--zpy-ease);
}

.upload-card :deep(.van-uploader__upload:active) {
  background-color: var(--zpy-accent-soft);
  border-color: var(--zpy-accent-line);
}

.upload-card :deep(.van-uploader__upload-icon) {
  font-size: 24px;
  color: var(--zpy-accent);
}

.upload-card :deep(.van-uploader__upload-text) {
  margin-top: 8px;
  font-size: 13px;
  color: var(--zpy-ink-2);
}

.upload-error {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  margin: 12px 16px 0;
  padding: 10px 12px;
  font-size: 13px;
  line-height: 1.6;
  color: var(--zpy-danger);
  background-color: var(--zpy-danger-soft);
  border-radius: var(--zpy-radius);
}

.upload-error .van-icon {
  flex-shrink: 0;
  margin-top: 2px;
  font-size: 14px;
}

.result-file {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 0;
  font-size: 13px;
  color: var(--zpy-ink-2);
  word-break: break-all;
}

.result-file .van-icon {
  flex-shrink: 0;
  color: var(--zpy-ink-3);
}

.result-empty {
  padding: 20px 0 4px;
  font-size: 13px;
  color: var(--zpy-ink-3);
  text-align: center;
}

.result-block {
  margin-top: 16px;
  padding-top: 16px;
  border-top: 1px solid var(--zpy-line);
}

.result-block-title {
  margin: 0 0 8px;
  font-size: 15px;
  font-weight: 600;
  line-height: 1.4;
  color: var(--zpy-ink);
}

.result-rows {
  margin: 0;
}

.result-row {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 16px;
  padding: 6px 0;
  font-size: 13px;
  line-height: 1.6;
}

.result-row-label {
  flex-shrink: 0;
  color: var(--zpy-ink-3);
}

.result-row-value {
  margin: 0;
  color: var(--zpy-ink);
  text-align: right;
  word-break: break-word;
}

.result-item {
  padding: 10px 0;
}

.result-item + .result-item {
  border-top: 1px dashed var(--zpy-line);
}

.result-item-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
}

.result-item-title {
  flex: 1;
  min-width: 0;
  font-size: 14px;
  font-weight: 600;
  line-height: 1.5;
  color: var(--zpy-ink);
  word-break: break-word;
}

.result-item-time {
  flex-shrink: 0;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.result-item-sub {
  margin: 4px 0 0;
  font-size: 13px;
  color: var(--zpy-ink-2);
  word-break: break-word;
}

.result-item-desc {
  margin: 4px 0 0;
  font-size: 13px;
  line-height: 1.6;
  color: var(--zpy-ink-2);
  white-space: pre-wrap;
  word-break: break-word;
}

.result-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.result-desc {
  margin: 0;
  font-size: 13px;
  line-height: 1.7;
  color: var(--zpy-ink-2);
  white-space: pre-wrap;
  word-break: break-word;
}

.upload-back {
  display: flex;
  justify-content: center;
  padding: 20px 16px 8px;
}

.confirm-btn.van-button {
  height: 44px;
  font-size: 15px;
  border-radius: var(--van-radius-md);
}
</style>
