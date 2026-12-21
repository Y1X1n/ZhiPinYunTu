<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import type { FormInstance, FormRules, UploadRawFile, UploadRequestOptions } from 'element-plus';
import { fetchMyCompany, updateCompanyHomepage, uploadCompanyLogo } from '../api';
import type { Company, CompanyHomepagePayload, PublicDicts } from '../api';
import ZpyEmpty from '../components/ZpyEmpty.vue';
import { CERT_STATUS_LABEL, CERT_STATUS_TAG, COMPANY_SCALE_OPTIONS } from '../constants/labels';
import { createEmptyDicts, loadDictOptions } from '../utils/dicts';
import { formatDateTime, getErrorMessage } from '../utils/format';

/**
 * 企业主页管理（HR-ENT-04，见 docs/M8_CONTRACTS.md §2、§12.2）：
 * - GET  /api/company/companies/mine：无企业 / DRAFT / REVIEWING / REJECTED / 冻结 → 状态说明卡片与入口（不自造假数据）；
 * - APPROVED 且未冻结：主页展示信息表单（Logo 上传 POST /api/company/files/logo + 预览、
 *   简介 ≤2000、地址 ≤300、规模 COMPANY_SCALE_OPTIONS、行业 / 城市来自公共字典）
 *   → PUT /api/company/companies/mine/homepage（仅提交 logoUrl/description/address/scale/industry/city 6 个字段）；
 * - 右侧主页预览卡（Logo / 企业名 / 行业 · 规模 · 城市 / 地址 / 简介）+「在求职端查看」链接
 *   `{H5 base}/h5/companies/{id}` 新窗口打开（H5 base 优先 VITE_H5_BASE_URL，未配置时 DEV 用
 *   http://localhost:5174，生产回退 window.location.origin）。
 */
const ALLOWED_LOGO_EXTENSIONS = ['jpg', 'jpeg', 'png', 'webp'];
const MAX_LOGO_SIZE = 2 * 1024 * 1024;

interface HomepageFormState {
  logoUrl: string;
  description: string;
  address: string;
  scale: string;
  industry: string;
  city: string;
}

interface StatusCardInfo {
  eyebrow: string;
  title: string;
  description: string;
  meta?: string;
  actionText: string;
  actionPath: string;
}

type CompanyPageState = 'none' | 'frozen' | 'draft' | 'reviewing' | 'rejected' | 'ready';

const router = useRouter();

const loading = ref(true);
const loadError = ref('');
const saving = ref(false);
const uploading = ref(false);
const company = ref<Company | null>(null);
const formRef = ref<FormInstance>();
/** 公共数据字典选项（加载失败时为空，el-select allow-create 仍可自由输入） */
const dicts = reactive<PublicDicts>(createEmptyDicts());
const logoPreviewBroken = ref(false);

const form = reactive<HomepageFormState>({
  logoUrl: '',
  description: '',
  address: '',
  scale: '',
  industry: '',
  city: '',
});

const rules: FormRules = {
  description: [{ max: 2000, message: '企业简介不超过 2000 个字符', trigger: 'blur' }],
  address: [{ max: 300, message: '企业地址不超过 300 个字符', trigger: 'blur' }],
};

const pageState = computed<CompanyPageState>(() => {
  const current = company.value;
  if (!current) {
    return 'none';
  }
  if (current.frozen === true) {
    return 'frozen';
  }
  switch (current.certStatus) {
    case 'APPROVED':
      return 'ready';
    case 'REVIEWING':
      return 'reviewing';
    case 'REJECTED':
      return 'rejected';
    default:
      return 'draft';
  }
});

/** 企业成员仅可查看，主页展示信息仅主账号（owner）可改 */
const isMember = computed(() => company.value?.myRole === 'MEMBER');
const editable = computed(() => pageState.value === 'ready' && !isMember.value);

const statusCard = computed<StatusCardInfo | null>(() => {
  const current = company.value;
  if (!current) {
    return {
      eyebrow: '尚未入驻',
      title: '尚未创建企业资料',
      description:
        '您还没有完成企业入驻。提交企业资料与资质文件并通过平台审核后，即可在此维护企业主页的 Logo、简介、地址等展示信息。',
      actionText: '去完成企业入驻',
      actionPath: '/onboarding',
    };
  }
  switch (pageState.value) {
    case 'frozen': {
      const reason = current.frozenReason?.trim();
      return {
        eyebrow: '企业已冻结',
        title: '企业主页展示信息暂不可编辑',
        description: reason
          ? `企业已被平台冻结：${reason}。冻结期间暂不可编辑企业主页展示信息，如需恢复请联系平台管理员。`
          : '企业已被平台冻结，冻结期间暂不可编辑企业主页展示信息，如需恢复请联系平台管理员。',
        meta: current.frozenAt ? `冻结时间：${formatDateTime(current.frozenAt)}` : undefined,
        actionText: '查看企业认证资料',
        actionPath: '/onboarding',
      };
    }
    case 'draft':
      return {
        eyebrow: '未提交认证',
        title: '企业认证通过后可配置企业主页',
        description:
          '企业资料尚未提交认证。请先完善企业资料并上传资质文件、提交平台审核，审核通过后即可编辑企业主页展示信息。',
        actionText: '去完善企业认证',
        actionPath: '/onboarding',
      };
    case 'reviewing':
      return {
        eyebrow: '审核中',
        title: '企业认证审核中',
        description:
          '平台正在审核您的企业认证资料，审核期间暂不可编辑企业主页展示信息；审核通过后即可在此配置并预览企业主页。',
        meta: current.submittedAt ? `提交时间：${formatDateTime(current.submittedAt)}` : undefined,
        actionText: '查看审核状态',
        actionPath: '/onboarding',
      };
    case 'rejected':
      return {
        eyebrow: '认证未通过',
        title: '企业认证被驳回',
        description: `驳回原因：${current.rejectReason || '平台未填写驳回原因'}。请修改企业资料后重新提交认证，审核通过后即可编辑企业主页展示信息。`,
        meta: current.reviewedAt ? `审核时间：${formatDateTime(current.reviewedAt)}` : undefined,
        actionText: '去修改并重新提交',
        actionPath: '/onboarding',
      };
    default:
      return null;
  }
});

/* ------------------------------ 预览展示（随表单实时更新） ------------------------------ */

const previewName = computed(() => company.value?.name ?? '');
const previewInitial = computed(() => previewName.value.trim().slice(0, 1) || '企');
const previewTags = computed(() =>
  [form.industry, form.scale, form.city]
    .map((value) => value.trim())
    .filter((value) => value.length > 0),
);
const previewAddress = computed(() => form.address.trim());
const previewDescription = computed(() => form.description.trim());
const showLogoPreview = computed(() => form.logoUrl.trim().length > 0 && !logoPreviewBroken.value);
/** H5 应聘端 base URL：优先 VITE_H5_BASE_URL（去尾部 /）；DEV 未配置回退 5174；生产回退当前源 */
function resolveH5BaseUrl(): string {
  const configured = import.meta.env.VITE_H5_BASE_URL;
  if (typeof configured === 'string' && configured.trim()) {
    return configured.trim().replace(/\/+$/, '');
  }
  if (import.meta.env.DEV) {
    return 'http://localhost:5174';
  }
  return window.location.origin;
}

const h5HomepageUrl = computed(() => {
  const id = company.value?.id;
  if (id === undefined || id === null) {
    return '';
  }
  return `${resolveH5BaseUrl()}/h5/companies/${id}`;
});

watch(
  () => form.logoUrl,
  () => {
    logoPreviewBroken.value = false;
  },
);

function applyCompany(data: Company | null): void {
  company.value = data;
  logoPreviewBroken.value = false;
  form.logoUrl = data?.logoUrl ?? '';
  form.description = data?.description ?? '';
  form.address = data?.address ?? '';
  form.scale = data?.scale ?? '';
  form.industry = data?.industry ?? '';
  form.city = data?.city ?? '';
  formRef.value?.clearValidate();
}

async function loadCompany(): Promise<void> {
  loading.value = true;
  loadError.value = '';
  try {
    const data = await fetchMyCompany();
    applyCompany(data);
  } catch (err) {
    company.value = null;
    loadError.value = getErrorMessage(err, '企业资料加载失败，请稍后重试');
    ElMessage.error(loadError.value);
  } finally {
    loading.value = false;
  }
}

function buildPayload(): CompanyHomepagePayload {
  return {
    logoUrl: form.logoUrl.trim(),
    description: form.description.trim(),
    address: form.address.trim(),
    scale: form.scale.trim(),
    industry: form.industry.trim(),
    city: form.city.trim(),
  };
}

async function onSave(): Promise<void> {
  if (saving.value || !editable.value) {
    return;
  }
  const formEl = formRef.value;
  if (formEl) {
    try {
      await formEl.validate();
    } catch {
      return;
    }
  }
  saving.value = true;
  try {
    const saved = await updateCompanyHomepage(buildPayload());
    applyCompany(saved);
    ElMessage.success('企业主页信息已保存');
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '保存失败，请稍后重试'));
  } finally {
    saving.value = false;
  }
}

/** 上传前校验：仅 jpg/jpeg/png/webp，≤2MB */
function beforeLogoUpload(rawFile: UploadRawFile): boolean {
  const dotIndex = rawFile.name.lastIndexOf('.');
  const ext = dotIndex >= 0 ? rawFile.name.slice(dotIndex + 1).toLowerCase() : '';
  if (!ALLOWED_LOGO_EXTENSIONS.includes(ext)) {
    ElMessage.error('仅支持 jpg / jpeg / png / webp 格式的图片');
    return false;
  }
  if (rawFile.size > MAX_LOGO_SIZE) {
    ElMessage.error('Logo 图片大小不能超过 2MB');
    return false;
  }
  return true;
}

/** el-upload 自定义上传：POST /api/company/files/logo（multipart 字段名 file）→ 回填 logoUrl */
async function handleLogoUpload(options: UploadRequestOptions): Promise<void> {
  uploading.value = true;
  try {
    const result = await uploadCompanyLogo(options.file);
    form.logoUrl = result?.logoUrl ?? '';
    ElMessage.success('Logo 上传成功，请点击「保存主页信息」保存');
  } catch (err) {
    ElMessage.error(getErrorMessage(err, 'Logo 上传失败，请稍后重试'));
  } finally {
    uploading.value = false;
  }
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
  <div class="company-page" v-loading="loading">
    <div class="page-head">
      <div class="page-head-main">
        <h2 class="page-head-title zpy-display">企业主页管理</h2>
        <p class="page-head-desc">
          维护企业主页对外展示的 Logo、简介、地址与基本信息，求职端企业主页同步可见
        </p>
      </div>
      <div v-if="company" class="page-head-actions">
        <el-tag v-if="company.frozen" type="danger" effect="light" size="large">已冻结</el-tag>
        <el-tag
          v-else
          :type="CERT_STATUS_TAG[company.certStatus]"
          effect="light"
          size="large"
        >
          {{ CERT_STATUS_LABEL[company.certStatus] }}
        </el-tag>
      </div>
    </div>

    <!-- 初始加载骨架 -->
    <div v-if="loading && !company" class="zpy-card state-card">
      <el-skeleton :rows="8" animated />
    </div>

    <!-- 首次加载失败：错误状态与重试 -->
    <div v-else-if="loadError && !company" class="zpy-card state-card">
      <ZpyEmpty title="企业资料加载失败" :description="loadError">
        <el-button type="primary" :loading="loading" @click="loadCompany()">重新加载</el-button>
      </ZpyEmpty>
    </div>

    <template v-else>
      <!-- 无企业 / 未认证 / 审核中 / 已驳回 / 冻结：状态说明卡片（不展示假数据） -->
      <div v-if="statusCard" class="zpy-card status-card">
        <span class="zpy-mark status-mark" aria-hidden="true"></span>
        <div class="status-eyebrow zpy-eyebrow">{{ statusCard.eyebrow }}</div>
        <h3 class="status-title zpy-display">{{ statusCard.title }}</h3>
        <p class="status-desc">{{ statusCard.description }}</p>
        <p v-if="statusCard.meta" class="status-meta zpy-num">{{ statusCard.meta }}</p>
        <div class="status-actions">
          <el-button type="primary" @click="router.push(statusCard.actionPath)">
            {{ statusCard.actionText }}
          </el-button>
        </div>
      </div>

      <!-- APPROVED 且未冻结：左侧展示信息表单 + 右侧主页预览卡 -->
      <div v-else class="company-layout">
        <el-card shadow="never" class="form-card">
          <template #header>
            <div class="card-header">
              <span class="card-title">主页展示信息</span>
              <span class="card-extra">仅展示字段，不修改企业名称与认证资质</span>
            </div>
          </template>

          <el-alert
            v-if="isMember"
            class="member-alert"
            type="info"
            :closable="false"
            show-icon
            title="仅主账号可编辑"
            description="您当前为企业成员，仅可查看企业主页展示信息；如需修改请联系企业主账号。"
          />

          <el-form
            ref="formRef"
            :model="form"
            :rules="rules"
            :disabled="!editable"
            label-position="top"
            class="homepage-form"
            @submit.prevent="onSave"
          >
            <el-form-item label="企业 Logo" prop="logoUrl">
              <div class="logo-field">
                <div class="logo-box">
                  <img
                    v-if="showLogoPreview"
                    :src="form.logoUrl"
                    alt="企业 Logo 预览"
                    class="logo-img"
                    @error="logoPreviewBroken = true"
                  />
                  <span v-else class="logo-fallback zpy-display" aria-hidden="true">
                    {{ previewInitial }}
                  </span>
                </div>
                <div class="logo-side">
                  <el-upload
                    action="#"
                    accept=".jpg,.jpeg,.png,.webp"
                    :show-file-list="false"
                    :before-upload="beforeLogoUpload"
                    :http-request="handleLogoUpload"
                    :disabled="uploading || !editable"
                  >
                    <el-button type="primary" plain :loading="uploading" :disabled="!editable">
                      {{ form.logoUrl ? '更换 Logo' : '上传 Logo' }}
                    </el-button>
                  </el-upload>
                  <p class="field-tip">
                    支持 jpg / jpeg / png / webp，不超过 2MB；上传后请点击「保存主页信息」。
                  </p>
                  <p v-if="form.logoUrl" class="logo-url zpy-num" :title="form.logoUrl">
                    {{ form.logoUrl }}
                  </p>
                </div>
              </div>
            </el-form-item>

            <el-form-item label="企业简介" prop="description">
              <el-input
                v-model="form.description"
                type="textarea"
                :rows="5"
                maxlength="2000"
                show-word-limit
                placeholder="介绍企业发展历程、业务方向、团队氛围与在招岗位亮点等"
              />
            </el-form-item>

            <div class="field-grid">
              <el-form-item label="行业" prop="industry">
                <el-select
                  v-model="form.industry"
                  placeholder="选择或输入行业"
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
              <el-form-item label="企业规模" prop="scale">
                <el-select
                  v-model="form.scale"
                  placeholder="请选择企业规模"
                  clearable
                  value-on-clear=""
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
              <el-form-item label="所在城市" prop="city">
                <el-select
                  v-model="form.city"
                  placeholder="选择或输入城市"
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
            </div>

            <el-form-item label="企业地址" prop="address">
              <el-input
                v-model="form.address"
                placeholder="请输入企业办公地址"
                maxlength="300"
              />
            </el-form-item>
          </el-form>

          <div class="form-actions">
            <el-button
              type="primary"
              :loading="saving"
              :disabled="!editable || uploading"
              @click="onSave"
            >
              保存主页信息
            </el-button>
          </div>
        </el-card>

        <!-- 求职端主页预览卡 -->
        <aside class="preview-column">
          <div class="zpy-card preview-card">
            <div class="preview-eyebrow zpy-eyebrow">求职端主页预览</div>
            <div class="preview-head">
              <div class="preview-logo">
                <img
                  v-if="showLogoPreview"
                  :src="form.logoUrl"
                  alt="企业 Logo"
                  class="preview-logo-img"
                  @error="logoPreviewBroken = true"
                />
                <span v-else class="preview-logo-fallback zpy-display" aria-hidden="true">
                  {{ previewInitial }}
                </span>
              </div>
              <div class="preview-title-wrap">
                <h3 class="preview-name zpy-display">{{ previewName }}</h3>
                <div v-if="previewTags.length > 0" class="preview-tags">
                  <span v-for="tag in previewTags" :key="tag" class="preview-tag">{{ tag }}</span>
                </div>
                <div v-else class="preview-tag-empty">行业 · 规模 · 城市</div>
              </div>
            </div>

            <div class="preview-divider"></div>

            <div class="preview-section">
              <div class="preview-label">企业地址</div>
              <p :class="['preview-text', { 'is-empty': !previewAddress }]">
                {{ previewAddress || '暂未填写企业地址' }}
              </p>
            </div>
            <div class="preview-section">
              <div class="preview-label">企业简介</div>
              <p :class="['preview-desc', { 'is-empty': !previewDescription }]">
                {{ previewDescription || '暂未填写企业简介' }}
              </p>
            </div>

            <div class="preview-footer">
              <a
                :href="h5HomepageUrl"
                target="_blank"
                rel="noopener noreferrer"
                class="preview-link"
              >
                在求职端查看
                <span class="preview-link-arrow" aria-hidden="true">↗</span>
              </a>
            </div>
          </div>
          <p class="preview-note">保存后，求职端企业主页将同步展示以上信息。</p>
        </aside>
      </div>
    </template>
  </div>
</template>

<style scoped>
.company-page {
  min-height: 240px;
}

.state-card {
  padding: 16px;
}

/* ---------- 状态说明卡片 ---------- */
.status-card {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 10px;
  max-width: 640px;
  padding: 44px 40px;
  margin: 24px auto 0;
  text-align: center;
}

.status-mark {
  margin-bottom: 4px;
  font-size: 44px;
  color: var(--zpy-accent);
  opacity: 0.35;
}

.status-eyebrow {
  margin: 0;
}

.status-title {
  margin: 0;
  font-size: 18px;
  font-weight: 600;
  line-height: 1.4;
  color: var(--zpy-ink);
}

.status-desc {
  max-width: 520px;
  margin: 0;
  font-size: 13px;
  line-height: 1.8;
  color: var(--zpy-ink-2);
}

.status-meta {
  margin: 0;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.status-actions {
  margin-top: 10px;
}

/* ---------- 表单 + 预览布局 ---------- */
.company-layout {
  display: grid;
  grid-template-columns: minmax(0, 1.3fr) minmax(320px, 0.7fr);
  gap: 20px;
  align-items: start;
}

.form-card {
  margin-bottom: 0;
}

.member-alert {
  margin-bottom: 16px;
}

.logo-field {
  display: flex;
  align-items: flex-start;
  gap: 18px;
  width: 100%;
}

.logo-box {
  display: flex;
  flex: none;
  align-items: center;
  justify-content: center;
  width: 88px;
  height: 88px;
  overflow: hidden;
  background-color: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line-strong);
  border-radius: var(--zpy-radius);
}

.logo-img {
  width: 100%;
  height: 100%;
  object-fit: contain;
}

.logo-fallback {
  font-size: 34px;
  color: var(--zpy-accent);
}

.logo-side {
  display: flex;
  flex: 1;
  flex-direction: column;
  align-items: flex-start;
  gap: 8px;
  min-width: 0;
}

.field-tip {
  margin: 0;
  font-size: 12px;
  line-height: 1.6;
  color: var(--zpy-ink-3);
}

.logo-url {
  max-width: 100%;
  margin: 0;
  overflow: hidden;
  font-size: 11px;
  line-height: 1.5;
  color: var(--zpy-ink-3);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.field-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 0 16px;
}

.full-width {
  width: 100%;
}

.form-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  padding-top: 4px;
}

/* ---------- 右侧预览卡 ---------- */
.preview-column {
  position: sticky;
  top: 0;
  min-width: 0;
}

.preview-card {
  padding: 22px 22px 18px;
}

.preview-eyebrow {
  margin-bottom: 16px;
}

.preview-head {
  display: flex;
  gap: 14px;
  align-items: center;
}

.preview-logo {
  display: flex;
  flex: none;
  align-items: center;
  justify-content: center;
  width: 64px;
  height: 64px;
  overflow: hidden;
  background-color: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line-strong);
  border-radius: var(--zpy-radius);
}

.preview-logo-img {
  width: 100%;
  height: 100%;
  object-fit: contain;
}

.preview-logo-fallback {
  font-size: 26px;
  color: var(--zpy-accent);
}

.preview-title-wrap {
  min-width: 0;
}

.preview-name {
  margin: 0;
  font-size: 18px;
  font-weight: 600;
  line-height: 1.35;
  color: var(--zpy-ink);
  word-break: break-word;
}

.preview-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 8px;
}

.preview-tag {
  padding: 2px 8px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--zpy-ink-2);
  background-color: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius-sm);
}

.preview-tag-empty {
  margin-top: 8px;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.preview-divider {
  height: 1px;
  margin: 18px 0;
  background-color: var(--zpy-line);
}

.preview-section {
  margin-bottom: 14px;
}

.preview-label {
  margin-bottom: 4px;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.preview-text,
.preview-desc {
  margin: 0;
  font-size: 13px;
  line-height: 1.75;
  color: var(--zpy-ink);
  word-break: break-word;
  white-space: pre-wrap;
}

.preview-desc {
  max-height: 280px;
  overflow-y: auto;
}

.preview-text.is-empty,
.preview-desc.is-empty {
  color: var(--zpy-ink-3);
}

.preview-footer {
  padding-top: 14px;
  margin-top: 16px;
  border-top: 1px solid var(--zpy-line);
}

.preview-link {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  font-weight: 500;
  color: var(--zpy-accent);
  text-decoration: none;
}

.preview-link:hover {
  color: var(--zpy-accent-strong);
  text-decoration: underline;
}

.preview-link-arrow {
  font-size: 12px;
}

.preview-note {
  margin: 10px 4px 0;
  font-size: 12px;
  line-height: 1.6;
  color: var(--zpy-ink-3);
}

@media (max-width: 1100px) {
  .company-layout {
    grid-template-columns: minmax(0, 1fr);
  }

  .preview-column {
    position: static;
  }
}

@media (max-width: 760px) {
  .field-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}
</style>
