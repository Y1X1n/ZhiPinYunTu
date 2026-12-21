<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import type { FormInstance, FormRules, UploadRawFile, UploadRequestOptions } from 'element-plus';
import {
  fetchMyCompany,
  saveMyCompany,
  submitCompanyCert,
  uploadQualFile,
} from '../api';
import type {
  CertStatus,
  Company,
  CompanyUpsertPayload,
  PublicDicts,
  QualFile,
} from '../api';
import ZpyEmpty from '../components/ZpyEmpty.vue';
import { CERT_STATUS_LABEL, CERT_STATUS_TAG, COMPANY_SCALE_OPTIONS } from '../constants/labels';
import { createEmptyDicts, loadDictOptions } from '../utils/dicts';
import { formatDateTime, getErrorMessage, trimOrNull } from '../utils/format';

/**
 * 企业认证（HR-ENT-01 / HR-ENT-02 / HR-ENT-03）：
 * - 加载 GET /api/company/companies/mine（data 为 null 时按新建表单处理）；
 * - 保存资料 PUT /api/company/companies/mine；提交认证先保存再 POST .../mine/submit；
 * - 资质文件：el-upload 自定义 http-request 调 POST /api/company/files（multipart 字段 file，
 *   jpg/jpeg/png/pdf ≤10MB），成功后把 { fileKey, fileName } 维护到 qualFiles，可移除；
 * - 状态：REVIEWING 只读并提示审核中；APPROVED 展示已认证 + 「去发布职位」；
 *   REJECTED 展示驳回原因，可修改后重新提交。
 */
const ALLOWED_EXTENSIONS = ['jpg', 'jpeg', 'png', 'pdf'];
const MAX_FILE_SIZE = 10 * 1024 * 1024;

interface CompanyFormState {
  name: string;
  creditCode: string;
  industry: string;
  scale: string;
  city: string;
  address: string;
  description: string;
  logoUrl: string;
}

const router = useRouter();

const loading = ref(true);
const loadError = ref('');
const saving = ref(false);
const submitting = ref(false);
const uploading = ref(false);

const company = ref<Company | null>(null);
const qualFiles = ref<QualFile[]>([]);
const formRef = ref<FormInstance>();
/** 公共数据字典选项（加载失败时为空，el-select allow-create 仍可自由输入） */
const dicts = reactive<PublicDicts>(createEmptyDicts());

const form = reactive<CompanyFormState>({
  name: '',
  creditCode: '',
  industry: '',
  scale: '',
  city: '',
  address: '',
  description: '',
  logoUrl: '',
});

const rules: FormRules = {
  name: [{ required: true, message: '请输入企业名称', trigger: 'blur' }],
  creditCode: [{ required: true, message: '请输入统一社会信用代码', trigger: 'blur' }],
  city: [{ required: true, message: '请输入城市', trigger: 'blur' }],
};

const certStatus = computed<CertStatus>(() => company.value?.certStatus ?? 'DRAFT');
/** 仅 DRAFT / REJECTED 可编辑（PUT 约束）：REVIEWING 审核中只读，APPROVED 只读展示 */
const isReadonly = computed(() => certStatus.value === 'REVIEWING' || certStatus.value === 'APPROVED');
const busy = computed(() => saving.value || submitting.value);

function applyCompany(data: Company | null): void {
  company.value = data;
  qualFiles.value = (data?.qualFiles ?? []).map((file) => ({
    fileKey: file.fileKey,
    fileName: file.fileName,
  }));
  form.name = data?.name ?? '';
  form.creditCode = data?.creditCode ?? '';
  form.industry = data?.industry ?? '';
  form.scale = data?.scale ?? '';
  form.city = data?.city ?? '';
  form.address = data?.address ?? '';
  form.description = data?.description ?? '';
  form.logoUrl = data?.logoUrl ?? '';
  formRef.value?.clearValidate();
}

async function loadCompany(): Promise<void> {
  loading.value = true;
  loadError.value = '';
  try {
    const data = await fetchMyCompany();
    applyCompany(data);
  } catch (err) {
    loadError.value = getErrorMessage(err, '企业资料加载失败，请稍后重试');
    ElMessage.error(loadError.value);
  } finally {
    loading.value = false;
  }
}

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

function buildPayload(): CompanyUpsertPayload {
  return {
    name: form.name.trim(),
    creditCode: form.creditCode.trim(),
    industry: trimOrNull(form.industry),
    scale: trimOrNull(form.scale),
    city: form.city.trim(),
    address: trimOrNull(form.address),
    description: trimOrNull(form.description),
    logoUrl: trimOrNull(form.logoUrl),
    qualFiles: qualFiles.value.map((file) => ({ fileKey: file.fileKey, fileName: file.fileName })),
  };
}

/** 保存企业资料（PUT mine）并回填服务端返回的公司对象；失败抛出 ApiError 由调用方提示 */
async function persistCompany(): Promise<Company> {
  const saved = await saveMyCompany(buildPayload());
  applyCompany(saved);
  return saved;
}

async function onSave(): Promise<void> {
  if (busy.value) {
    return;
  }
  if (!(await validateForm())) {
    return;
  }
  saving.value = true;
  try {
    await persistCompany();
    ElMessage.success('企业资料已保存');
  } catch (err) {
    ElMessage.error(getErrorMessage(err));
  } finally {
    saving.value = false;
  }
}

async function onSubmit(): Promise<void> {
  if (busy.value) {
    return;
  }
  if (!(await validateForm())) {
    return;
  }
  if (qualFiles.value.length === 0) {
    ElMessage.warning('请至少上传一份资质文件后再提交认证');
    return;
  }
  submitting.value = true;
  try {
    // 契约要求：提交认证前先保存资料，再调用 submit
    await persistCompany();
    const submitted = await submitCompanyCert();
    applyCompany(submitted);
    ElMessage.success('已提交认证，请等待平台审核');
  } catch (err) {
    ElMessage.error(getErrorMessage(err));
  } finally {
    submitting.value = false;
  }
}

/** 上传前校验：格式 jpg/jpeg/png/pdf，大小 ≤10MB */
function beforeUpload(rawFile: UploadRawFile): boolean {
  const dotIndex = rawFile.name.lastIndexOf('.');
  const ext = dotIndex >= 0 ? rawFile.name.slice(dotIndex + 1).toLowerCase() : '';
  if (!ALLOWED_EXTENSIONS.includes(ext)) {
    ElMessage.error('仅支持 jpg / jpeg / png / pdf 格式的文件');
    return false;
  }
  if (rawFile.size > MAX_FILE_SIZE) {
    ElMessage.error('文件大小不能超过 10MB');
    return false;
  }
  return true;
}

/** el-upload 自定义上传：POST /api/company/files（multipart 字段名 file） */
async function handleUpload(options: UploadRequestOptions): Promise<void> {
  uploading.value = true;
  try {
    const uploaded = await uploadQualFile(options.file);
    qualFiles.value.push({
      fileKey: uploaded.fileKey,
      fileName: uploaded.fileName || options.file.name,
    });
    ElMessage.success('资质文件上传成功，请点击「保存资料」保存');
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '文件上传失败，请稍后重试'));
  } finally {
    uploading.value = false;
  }
}

function removeQualFile(index: number): void {
  qualFiles.value.splice(index, 1);
}

function goJobs(): void {
  void router.push('/jobs');
}

onMounted(() => {
  void loadCompany();
  // 字典加载失败静默降级（空选项），不阻塞表单
  void loadDictOptions().then((options) => {
    Object.assign(dicts, options);
  });
});
</script>

<template>
  <div class="onboarding-page" v-loading="loading">
    <div v-if="loadError && !loading" class="zpy-card state-card">
      <ZpyEmpty title="企业资料加载失败" :description="loadError">
        <el-button type="primary" @click="loadCompany">重新加载</el-button>
      </ZpyEmpty>
    </div>

    <template v-else>
      <div class="page-head">
        <div class="page-head-main">
          <h2 class="page-head-title zpy-display">企业认证</h2>
          <p class="page-head-desc">提交企业资料与资质文件，认证通过后可发布职位</p>
        </div>
        <div class="page-head-actions">
          <el-tag :type="CERT_STATUS_TAG[certStatus]" effect="light" size="large">
            {{ CERT_STATUS_LABEL[certStatus] }}
          </el-tag>
          <el-button v-if="certStatus === 'APPROVED'" type="primary" @click="goJobs">
            去发布职位
          </el-button>
        </div>
      </div>

      <el-card shadow="never" class="section-card">
        <div class="status-bar">
          <div class="status-info">
            <span class="status-label">认证进度</span>
            <span v-if="company?.submittedAt" class="status-meta zpy-num">
              提交时间：{{ formatDateTime(company.submittedAt) }}
            </span>
            <span v-if="company?.reviewedAt" class="status-meta zpy-num">
              审核时间：{{ formatDateTime(company.reviewedAt) }}
            </span>
            <span v-if="!company?.submittedAt" class="status-meta">尚未提交认证</span>
          </div>
        </div>

        <el-alert
          v-if="certStatus === 'REVIEWING'"
          class="status-alert"
          type="warning"
          :closable="false"
          show-icon
          title="企业认证审核中"
          description="您的认证资料已提交，平台正在审核中；审核期间资料只读不可修改，请耐心等待审核结果。"
        />
        <el-alert
          v-else-if="certStatus === 'APPROVED'"
          class="status-alert"
          type="success"
          :closable="false"
          show-icon
          title="企业已认证"
          description="企业认证已通过，您可前往「职位管理」发布职位。"
        />
        <el-alert
          v-else-if="certStatus === 'REJECTED'"
          class="status-alert"
          type="error"
          :closable="false"
          show-icon
          title="企业认证被驳回"
          :description="`驳回原因：${company?.rejectReason || '平台未填写驳回原因'}。请修改资料后重新提交认证。`"
        />
        <el-alert
          v-else
          class="status-alert"
          type="info"
          :closable="false"
          show-icon
          title="尚未提交认证"
          description="请完善企业资料并上传资质文件，点击「提交认证」；认证通过后方可发布职位。"
        />
      </el-card>

      <el-form
        ref="formRef"
        :model="form"
        :rules="rules"
        :disabled="isReadonly"
        label-width="150px"
        class="company-form"
      >
        <el-card shadow="never" class="section-card">
          <template #header>
            <span class="card-title">企业资料</span>
          </template>
          <el-row :gutter="20">
            <el-col :span="12">
              <el-form-item label="企业名称" prop="name">
                <el-input v-model="form.name" placeholder="请输入企业全称" maxlength="200" />
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="统一社会信用代码" prop="creditCode">
                <el-input
                  v-model="form.creditCode"
                  placeholder="请输入统一社会信用代码"
                  maxlength="50"
                />
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="行业" prop="industry">
                <el-select
                  v-model="form.industry"
                  placeholder="如：互联网 / 金融 / 制造业"
                  filterable
                  allow-create
                  default-first-option
                  clearable
                  value-on-clear=""
                  class="full-width"
                >
                  <el-option
                    v-for="item in dicts.industry"
                    :key="item"
                    :label="item"
                    :value="item"
                  />
                </el-select>
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="规模" prop="scale">
                <el-select
                  v-model="form.scale"
                  placeholder="请选择企业规模"
                  clearable
                  class="full-width"
                >
                  <el-option
                    v-for="item in COMPANY_SCALE_OPTIONS"
                    :key="item"
                    :label="item"
                    :value="item"
                  />
                </el-select>
              </el-form-item>
            </el-col>
            <el-col :span="12">
              <el-form-item label="城市" prop="city">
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
            <el-col :span="12">
              <el-form-item label="地址" prop="address">
                <el-input v-model="form.address" placeholder="请输入企业详细地址" maxlength="300" />
              </el-form-item>
            </el-col>
            <el-col :span="24">
              <el-form-item label="企业简介" prop="description">
                <el-input
                  v-model="form.description"
                  type="textarea"
                  :rows="4"
                  maxlength="1000"
                  show-word-limit
                  placeholder="请简要介绍企业发展历程、业务方向、团队氛围等"
                />
              </el-form-item>
            </el-col>
            <el-col :span="24">
              <el-form-item label="Logo URL" prop="logoUrl">
                <el-input
                  v-model="form.logoUrl"
                  placeholder="选填，企业 Logo 图片链接（https://...）"
                  maxlength="500"
                />
              </el-form-item>
            </el-col>
          </el-row>
        </el-card>
      </el-form>

      <el-card shadow="never" class="section-card">
        <template #header>
          <span class="card-title">资质文件</span>
        </template>

        <div v-if="!isReadonly" class="upload-bar">
          <el-upload
            action="#"
            accept=".jpg,.jpeg,.png,.pdf"
            :show-file-list="false"
            :before-upload="beforeUpload"
            :http-request="handleUpload"
            :disabled="uploading"
          >
            <el-button type="primary" plain :loading="uploading">上传资质文件</el-button>
          </el-upload>
          <span class="upload-tip">
            支持 jpg / jpeg / png / pdf，单个文件不超过 10MB；上传后请点击「保存资料」保存资质文件列表
          </span>
        </div>

        <el-table v-if="qualFiles.length > 0" :data="qualFiles" size="small">
          <el-table-column type="index" label="#" width="56" />
          <el-table-column prop="fileName" label="文件名称" min-width="220" />
          <el-table-column prop="fileKey" label="文件标识" min-width="260" show-overflow-tooltip>
            <template #default="{ row }">
              <span class="file-key zpy-num">{{ row.fileKey }}</span>
            </template>
          </el-table-column>
          <el-table-column v-if="!isReadonly" label="操作" width="90" align="center">
            <template #default="{ $index }">
              <el-button link type="danger" @click="removeQualFile($index)">移除</el-button>
            </template>
          </el-table-column>
        </el-table>
        <ZpyEmpty v-else compact description="暂无资质文件" :size="36" />
      </el-card>

      <div v-if="!isReadonly" class="form-actions">
        <el-button :loading="saving" :disabled="submitting" @click="onSave">保存资料</el-button>
        <el-button type="primary" :loading="submitting" :disabled="saving" @click="onSubmit">
          提交认证
        </el-button>
      </div>
    </template>
  </div>
</template>

<style scoped>
.onboarding-page {
  min-height: 240px;
}

.state-card {
  padding: 16px;
}

.status-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.status-info {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
}

.status-label {
  font-size: 14px;
  font-weight: 500;
  color: var(--zpy-ink);
}

.status-meta {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.status-alert {
  margin-top: 16px;
}

.full-width {
  width: 100%;
}

.upload-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;
  margin-bottom: 16px;
}

.upload-tip {
  font-size: 13px;
  color: var(--zpy-ink-3);
}

.file-key {
  font-size: 12px;
  color: var(--zpy-ink-2);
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
