<script setup lang="ts">
import { computed, nextTick, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import type { FormInstance, FormRules } from 'element-plus';
import {
  ApiError,
  approveCompanyAudit,
  fetchCompanyAuditDetail,
  freezeCompany,
  rejectCompanyAudit,
  unfreezeCompany,
} from '../api';
import type { CompanyAuditDetail, CompanyQualFileUrl } from '../api';
import { auditActionMeta, certStatusMeta } from '../utils/dict';
import { displayText, formatDateTime } from '../utils/format';

/**
 * 企业认证审核详情（PRD 8.3 / ADM-AUD-02 / ADM-AUD-03 / ADM-AUD-04，M1_CONTRACTS §2、§9.3；
 * M6_CONTRACTS §3 企业冻结/解冻）：
 * - GET /api/company/admin/audits/{id} → 企业资料全字段 + 资质文件（presigned URL）+ 审核记录；
 * - certStatus=REVIEWING 时可「通过」（confirm → POST .../approve）或「驳回」（reason* → POST .../reject）；
 * - certStatus=APPROVED 时显示冻结状态与「冻结 / 解冻」按钮（冻结弹窗可填原因 → POST .../freeze，解冻 confirm → POST .../unfreeze）；
 * - 操作成功后提示并刷新详情；非 REVIEWING 不显示审核通过/驳回按钮。
 */

const LIST_PATH = '/admin/company-audits';

const route = useRoute();
const router = useRouter();

const companyId = computed(() => {
  const raw = route.params.id;
  return Array.isArray(raw) ? (raw[0] ?? '') : (raw ?? '');
});

const loading = ref(false);
const loadError = ref('');
const detail = ref<CompanyAuditDetail | null>(null);

const approving = ref(false);
const rejecting = ref(false);
const rejectDialogVisible = ref(false);
const rejectFormRef = ref<FormInstance>();
const rejectForm = reactive({ reason: '' });

/** 冻结 / 解冻状态（M6_CONTRACTS §3） */
const freezing = ref(false);
const unfreezing = ref(false);
const freezeDialogVisible = ref(false);
const freezeReason = ref('');

const rejectRules: FormRules = {
  reason: [
    {
      required: true,
      message: '请输入驳回原因',
      trigger: 'blur',
      validator: (_rule, value, callback) => {
        if (typeof value === 'string' && value.trim() !== '') {
          callback();
        } else {
          callback(new Error('请输入驳回原因'));
        }
      },
    },
  ],
};

function errorMessage(err: unknown, fallback: string): string {
  return err instanceof ApiError ? err.message : fallback;
}

const company = computed(() => detail.value?.company ?? null);
const qualFiles = computed<CompanyQualFileUrl[]>(() => {
  const files = detail.value?.qualFileUrls;
  return Array.isArray(files) ? files : [];
});
const audits = computed(() => {
  const list = detail.value?.audits;
  return Array.isArray(list) ? list : [];
});
const isReviewing = computed(() => company.value?.certStatus === 'REVIEWING');
const isApproved = computed(() => company.value?.certStatus === 'APPROVED');
const isFrozen = computed(() => company.value?.frozen === true);
const statusMeta = computed(() => certStatusMeta(company.value?.certStatus));
const busy = computed(
  () => approving.value || rejecting.value || freezing.value || unfreezing.value,
);

/** 冻结说明：原因（未填写回退「平台风控」）+ 冻结时间 */
const freezeSummary = computed(() => {
  const current = company.value;
  if (!current) {
    return '';
  }
  const parts = [`冻结原因：${current.frozenReason || '平台风控'}`];
  if (current.frozenAt) {
    parts.push(`冻结时间：${formatDateTime(current.frozenAt)}`);
  }
  return parts.join('；');
});

const imagePreviewUrls = computed(() =>
  qualFiles.value.filter((file) => Boolean(file.url) && isImageFile(file)).map((file) => file.url),
);

let requestSeq = 0;

async function loadDetail(): Promise<void> {
  const id = companyId.value;
  if (!id) {
    detail.value = null;
    loadError.value = '缺少企业 ID，无法加载审核详情';
    return;
  }
  const seq = ++requestSeq;
  loading.value = true;
  loadError.value = '';
  try {
    const data = await fetchCompanyAuditDetail(id);
    if (seq !== requestSeq) {
      return;
    }
    detail.value = data;
  } catch (err) {
    if (seq !== requestSeq) {
      return;
    }
    detail.value = null;
    const message = errorMessage(err, '加载审核详情失败，请稍后重试');
    loadError.value = message;
    ElMessage.error(message);
  } finally {
    if (seq === requestSeq) {
      loading.value = false;
    }
  }
}

watch(
  companyId,
  () => {
    rejectDialogVisible.value = false;
    rejectForm.reason = '';
    freezeDialogVisible.value = false;
    freezeReason.value = '';
    void loadDetail();
  },
  { immediate: true },
);

/* -------------------- 资质文件辅助 -------------------- */

function fileExtension(file: CompanyQualFileUrl): string {
  const candidates = [file.fileName, file.fileKey, file.url];
  for (const candidate of candidates) {
    if (!candidate) {
      continue;
    }
    const clean = candidate.split(/[?#]/)[0] ?? '';
    const base = clean.slice(clean.lastIndexOf('/') + 1);
    const dot = base.lastIndexOf('.');
    if (dot >= 0 && dot < base.length - 1) {
      return base.slice(dot + 1).toLowerCase();
    }
  }
  return '';
}

function isImageFile(file: CompanyQualFileUrl): boolean {
  return ['jpg', 'jpeg', 'png', 'gif', 'webp', 'bmp', 'svg'].includes(fileExtension(file));
}

function fileTypeLabel(file: CompanyQualFileUrl): string {
  const ext = fileExtension(file);
  return ext ? ext.toUpperCase() : '文件';
}

function imageInitialIndex(file: CompanyQualFileUrl): number {
  const index = imagePreviewUrls.value.indexOf(file.url);
  return index >= 0 ? index : 0;
}

/** 新窗口打开预签名 URL（预览 / 下载） */
function openFile(url: string): void {
  if (!url) {
    return;
  }
  window.open(url, '_blank');
}

/* -------------------- 审核操作 -------------------- */

function goList(): void {
  void router.push(LIST_PATH);
}

async function onApprove(): Promise<void> {
  const target = company.value;
  if (!target || busy.value) {
    return;
  }
  try {
    await ElMessageBox.confirm(
      `确认通过「${target.name}」的企业认证申请吗？通过后企业状态将变为已认证，并通知企业 HR。`,
      '通过认证',
      {
        type: 'warning',
        confirmButtonText: '确认通过',
        cancelButtonText: '取消',
      },
    );
  } catch {
    return;
  }

  approving.value = true;
  try {
    await approveCompanyAudit(companyId.value);
    ElMessage.success('审核已通过');
    await router.push(LIST_PATH);
  } catch (err) {
    ElMessage.error(errorMessage(err, '操作失败，请稍后重试'));
    if (err instanceof ApiError && err.code === 30005) {
      // 状态已变化（如已被其他管理员处理）：刷新详情展示最新状态
      await loadDetail();
    }
  } finally {
    approving.value = false;
  }
}

function openRejectDialog(): void {
  if (busy.value) {
    return;
  }
  rejectForm.reason = '';
  rejectDialogVisible.value = true;
  void nextTick(() => {
    rejectFormRef.value?.clearValidate();
  });
}

async function submitReject(): Promise<void> {
  if (rejecting.value) {
    return;
  }
  const formEl = rejectFormRef.value;
  if (!formEl) {
    return;
  }
  try {
    await formEl.validate();
  } catch {
    // 校验未通过：错误信息由 el-form-item 内联展示
    return;
  }
  const reason = rejectForm.reason.trim();
  if (!reason) {
    return;
  }

  rejecting.value = true;
  try {
    await rejectCompanyAudit(companyId.value, reason);
    rejectDialogVisible.value = false;
    ElMessage.success('已驳回该企业的认证申请');
    await router.push(LIST_PATH);
  } catch (err) {
    ElMessage.error(errorMessage(err, '操作失败，请稍后重试'));
    if (err instanceof ApiError && err.code === 30005) {
      rejectDialogVisible.value = false;
      await loadDetail();
    }
  } finally {
    rejecting.value = false;
  }
}

/* -------------------- 冻结 / 解冻（M6_CONTRACTS §3） -------------------- */

function openFreezeDialog(): void {
  if (busy.value) {
    return;
  }
  freezeReason.value = '';
  freezeDialogVisible.value = true;
}

async function submitFreeze(): Promise<void> {
  const target = company.value;
  if (!target || freezing.value) {
    return;
  }
  freezing.value = true;
  try {
    await freezeCompany(companyId.value, freezeReason.value);
    freezeDialogVisible.value = false;
    ElMessage.success('已冻结该企业');
    await loadDetail();
  } catch (err) {
    ElMessage.error(errorMessage(err, '冻结失败，请稍后重试'));
  } finally {
    freezing.value = false;
  }
}

async function onUnfreeze(): Promise<void> {
  const target = company.value;
  if (!target || unfreezing.value) {
    return;
  }
  try {
    await ElMessageBox.confirm(
      `确认解冻「${target.name}」吗？解冻后企业主页恢复对外展示，并可重新发布职位。`,
      '解冻企业',
      {
        type: 'warning',
        confirmButtonText: '确认解冻',
        cancelButtonText: '取消',
      },
    );
  } catch {
    return;
  }

  unfreezing.value = true;
  try {
    await unfreezeCompany(companyId.value);
    ElMessage.success('企业已解冻');
    await loadDetail();
  } catch (err) {
    ElMessage.error(errorMessage(err, '解冻失败，请稍后重试'));
  } finally {
    unfreezing.value = false;
  }
}
</script>

<template>
  <div v-loading="loading" class="audit-detail-page">
    <div class="page-toolbar">
      <div class="toolbar-left">
        <el-button @click="goList">返回列表</el-button>
        <span class="toolbar-title">认证审核详情</span>
      </div>
      <el-button :loading="loading" @click="loadDetail">刷新</el-button>
    </div>

    <el-result
      v-if="loadError && !detail"
      icon="error"
      title="审核详情加载失败"
      :sub-title="loadError"
      class="state-card"
    >
      <template #extra>
        <el-button type="primary" @click="loadDetail">重试</el-button>
        <el-button @click="goList">返回列表</el-button>
      </template>
    </el-result>

    <template v-else-if="detail && company">
      <!-- 当前状态 / 审核操作区 -->
      <el-card shadow="never" class="detail-card">
        <template #header>
          <div class="card-header">
            <span class="card-title">审核状态</span>
            <el-tag :type="statusMeta.type" effect="light">{{ statusMeta.label }}</el-tag>
          </div>
        </template>

        <template v-if="isReviewing">
          <p class="action-tip">
            该企业已提交认证申请，请核对企业资料与资质文件后作出审核结论；通过或驳回后结果将实时通知企业 HR。
          </p>
          <div class="action-buttons">
            <el-button type="success" :loading="approving" :disabled="busy" @click="onApprove">
              通过
            </el-button>
            <el-button type="danger" :loading="rejecting" :disabled="busy" @click="openRejectDialog">
              驳回
            </el-button>
          </div>
        </template>

        <template v-else>
          <div class="state-line">
            <span class="state-label">当前认证状态：</span>
            <el-tag :type="statusMeta.type" effect="light">{{ statusMeta.label }}</el-tag>
            <template v-if="isApproved">
              <span class="state-label">冻结状态：</span>
              <el-tag :type="isFrozen ? 'danger' : 'success'" effect="light">
                {{ isFrozen ? '已冻结' : '正常' }}
              </el-tag>
            </template>
            <span v-else class="state-tip">当前状态不可执行审核操作。</span>
          </div>

          <template v-if="isApproved">
            <el-alert
              v-if="isFrozen"
              class="state-alert"
              type="error"
              :closable="false"
              title="企业账号已被冻结"
              :description="`${freezeSummary}。冻结期间企业主页对外不可见、不可发布新职位（已在架职位不自动下架）。`"
              show-icon
            />
            <p v-else class="action-tip freeze-tip">
              该企业已通过认证。冻结后企业主页对外不可见、不可发布新职位；解冻后恢复正常。
            </p>
            <div class="action-buttons">
              <el-button
                v-if="!isFrozen"
                type="danger"
                :loading="freezing"
                :disabled="busy"
                @click="openFreezeDialog"
              >
                冻结企业
              </el-button>
              <el-button
                v-else
                type="success"
                :loading="unfreezing"
                :disabled="busy"
                @click="onUnfreeze"
              >
                解冻企业
              </el-button>
            </div>
          </template>

          <el-alert
            v-if="company.certStatus === 'REJECTED' || company.rejectReason"
            class="state-alert"
            type="error"
            :closable="false"
            title="驳回原因"
            :description="company.rejectReason || '（未填写驳回原因）'"
            show-icon
          />
        </template>
      </el-card>

      <!-- 企业资料 -->
      <el-card shadow="never" class="detail-card">
        <template #header>
          <div class="card-header">
            <span class="card-title">企业资料</span>
            <el-tag :type="statusMeta.type" effect="plain" size="small">
              {{ statusMeta.label }}
            </el-tag>
          </div>
        </template>
        <el-descriptions :column="2" border>
          <el-descriptions-item label="企业名称">
            {{ displayText(company.name) }}
          </el-descriptions-item>
          <el-descriptions-item label="统一社会信用代码">
            {{ displayText(company.creditCode) }}
          </el-descriptions-item>
          <el-descriptions-item label="行业">
            {{ displayText(company.industry) }}
          </el-descriptions-item>
          <el-descriptions-item label="规模">
            {{ displayText(company.scale) }}
          </el-descriptions-item>
          <el-descriptions-item label="城市">
            {{ displayText(company.city) }}
          </el-descriptions-item>
          <el-descriptions-item label="提交时间">
            {{ formatDateTime(company.submittedAt) }}
          </el-descriptions-item>
          <el-descriptions-item label="审核时间">
            {{ formatDateTime(company.reviewedAt) }}
          </el-descriptions-item>
          <el-descriptions-item label="认证状态">
            <el-tag :type="statusMeta.type" effect="light">{{ statusMeta.label }}</el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="冻结状态">
            <el-tag v-if="isFrozen" type="danger" effect="light">已冻结</el-tag>
            <el-tag v-else type="success" effect="light">正常</el-tag>
            <span v-if="isFrozen" class="freeze-detail">{{ freezeSummary }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="详细地址" :span="2">
            {{ displayText(company.address) }}
          </el-descriptions-item>
          <el-descriptions-item label="企业简介" :span="2">
            <span class="pre-text">{{ displayText(company.description) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="Logo URL" :span="2">
            <div v-if="company.logoUrl" class="logo-cell">
              <el-image
                :src="company.logoUrl"
                :preview-src-list="[company.logoUrl]"
                fit="contain"
                class="logo-image"
                preview-teleported
                hide-on-click-modal
              >
                <template #error>
                  <span class="logo-fallback">加载失败</span>
                </template>
              </el-image>
              <span class="logo-url">{{ company.logoUrl }}</span>
            </div>
            <span v-else>-</span>
          </el-descriptions-item>
        </el-descriptions>
      </el-card>

      <!-- 资质文件 -->
      <el-card shadow="never" class="detail-card">
        <template #header>
          <div class="card-header">
            <span class="card-title">资质文件</span>
            <span class="card-subtitle">共 {{ qualFiles.length }} 个</span>
          </div>
        </template>
        <ul v-if="qualFiles.length > 0" class="qual-list">
          <li v-for="(file, index) in qualFiles" :key="file.fileKey || file.url || `${file.fileName}-${index}`" class="qual-item">
            <div class="qual-main">
              <el-image
                v-if="isImageFile(file) && file.url"
                :src="file.url"
                :preview-src-list="imagePreviewUrls"
                :initial-index="imageInitialIndex(file)"
                fit="cover"
                class="qual-thumb"
                preview-teleported
                hide-on-click-modal
              >
                <template #error>
                  <span class="qual-thumb-fallback">图片</span>
                </template>
              </el-image>
              <el-tag v-else type="info" effect="plain" size="small" class="qual-type">
                {{ fileTypeLabel(file) }}
              </el-tag>
              <span class="qual-name" :title="file.fileName">
                {{ file.fileName || file.fileKey || '未命名文件' }}
              </span>
            </div>
            <el-button link type="primary" :disabled="!file.url" @click="openFile(file.url)">
              预览/下载
            </el-button>
          </li>
        </ul>
        <el-empty v-else description="暂无资质文件" :image-size="64" />
      </el-card>

      <!-- 审核记录 -->
      <el-card shadow="never" class="detail-card">
        <template #header>
          <div class="card-header">
            <span class="card-title">审核记录</span>
            <span class="card-subtitle">共 {{ audits.length }} 条</span>
          </div>
        </template>
        <el-timeline v-if="audits.length > 0" class="audit-timeline">
          <el-timeline-item
            v-for="audit in audits"
            :key="audit.id"
            :timestamp="formatDateTime(audit.createdAt)"
            placement="top"
            :type="auditActionMeta(audit.action).type"
          >
            <div class="audit-line">
              <el-tag :type="auditActionMeta(audit.action).type" size="small" effect="light">
                {{ auditActionMeta(audit.action).label }}
              </el-tag>
              <span v-if="audit.auditorId !== null && audit.auditorId !== undefined" class="audit-actor">
                审核人 ID：{{ audit.auditorId }}
              </span>
            </div>
            <p v-if="audit.reason" class="audit-reason">原因：{{ audit.reason }}</p>
          </el-timeline-item>
        </el-timeline>
        <el-empty v-else description="暂无审核记录" :image-size="64" />
      </el-card>
    </template>

    <el-card v-else-if="loading" shadow="never" class="detail-card">
      <el-skeleton :rows="8" animated />
    </el-card>

    <el-card v-else shadow="never" class="detail-card">
      <el-empty description="暂无审核详情数据" />
    </el-card>

    <!-- 驳回弹窗：reason 必填 -->
    <el-dialog
      v-model="rejectDialogVisible"
      title="驳回企业认证"
      width="480px"
      append-to-body
      :close-on-click-modal="false"
      :close-on-press-escape="!rejecting"
      :show-close="!rejecting"
    >
      <el-form
        ref="rejectFormRef"
        :model="rejectForm"
        :rules="rejectRules"
        label-position="top"
        @submit.prevent
      >
        <el-form-item label="驳回原因" prop="reason">
          <el-input
            v-model="rejectForm.reason"
            type="textarea"
            :rows="4"
            maxlength="500"
            show-word-limit
            placeholder="请填写驳回原因（必填），将通知企业 HR"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="rejecting" @click="rejectDialogVisible = false">取消</el-button>
        <el-button type="danger" :loading="rejecting" @click="submitReject">确认驳回</el-button>
      </template>
    </el-dialog>

    <!-- 冻结弹窗：原因选填（未填写时按「平台风控」通知企业） -->
    <el-dialog
      v-model="freezeDialogVisible"
      title="冻结企业"
      width="480px"
      append-to-body
      :close-on-click-modal="false"
      :close-on-press-escape="!freezing"
      :show-close="!freezing"
    >
      <p class="freeze-dialog-tip">
        冻结「{{ company ? displayText(company.name) : '' }}」后：企业主页对外不可见，且不可发布新职位；已在架职位不自动下架。将通知企业 HR。
      </p>
      <el-form label-position="top" @submit.prevent>
        <el-form-item label="冻结原因（选填）">
          <el-input
            v-model="freezeReason"
            type="textarea"
            :rows="4"
            maxlength="500"
            show-word-limit
            placeholder="请填写冻结原因（选填），未填写将按「平台风控」通知企业 HR"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="freezing" @click="freezeDialogVisible = false">取消</el-button>
        <el-button type="danger" :loading="freezing" @click="submitFreeze">确认冻结</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.audit-detail-page {
  display: flex;
  flex-direction: column;
  gap: 16px;
  min-height: 240px;
}

.page-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.toolbar-left {
  display: flex;
  align-items: center;
  gap: 12px;
}

.toolbar-title {
  font-size: 15px;
  font-weight: 600;
  color: #1f2d3d;
}

.state-card {
  padding: 24px 0;
}

.detail-card {
  border-radius: 6px;
}

.card-header {
  display: flex;
  align-items: center;
  gap: 10px;
}

.card-title {
  font-size: 15px;
  font-weight: 600;
  color: #1f2d3d;
}

.card-subtitle {
  font-size: 12px;
  color: #909399;
}

.action-tip {
  margin: 0 0 14px;
  font-size: 13px;
  line-height: 1.7;
  color: #606266;
}

.action-buttons {
  display: flex;
  gap: 8px;
}

.state-line {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.state-label {
  font-size: 13px;
  color: #606266;
}

.state-tip {
  font-size: 13px;
  color: #909399;
}

.state-alert {
  margin-top: 14px;
}

.freeze-tip {
  margin: 14px 0 0;
  font-size: 13px;
  line-height: 1.7;
  color: #606266;
}

.freeze-detail {
  margin-left: 8px;
  font-size: 12px;
  color: #909399;
}

.freeze-dialog-tip {
  margin: 0 0 14px;
  font-size: 13px;
  line-height: 1.7;
  color: #606266;
}

.pre-text {
  white-space: pre-wrap;
  word-break: break-word;
}

.logo-cell {
  display: flex;
  align-items: center;
  gap: 12px;
  min-width: 0;
}

.logo-image {
  flex: none;
  width: 64px;
  height: 64px;
  border: 1px solid #e4e7ed;
  border-radius: 4px;
  background-color: #fafafa;
}

.logo-fallback {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 100%;
  height: 100%;
  font-size: 12px;
  color: #909399;
}

.logo-url {
  font-size: 13px;
  color: #606266;
  word-break: break-all;
}

.qual-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.qual-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 10px 12px;
  border: 1px solid #ebeef5;
  border-radius: 6px;
  background-color: #fafcff;
}

.qual-main {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
}

.qual-thumb {
  flex: none;
  width: 44px;
  height: 44px;
  border: 1px solid #e4e7ed;
  border-radius: 4px;
  cursor: pointer;
}

.qual-thumb-fallback {
  display: flex;
  align-items: center;
  justify-content: center;
  width: 100%;
  height: 100%;
  font-size: 12px;
  color: #909399;
  background-color: #f5f7fa;
}

.qual-type {
  flex: none;
  min-width: 44px;
  justify-content: center;
}

.qual-name {
  overflow: hidden;
  font-size: 14px;
  color: #303133;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.audit-timeline {
  padding-left: 4px;
}

.audit-line {
  display: flex;
  align-items: center;
  gap: 10px;
}

.audit-actor {
  font-size: 12px;
  color: #909399;
}

.audit-reason {
  margin: 6px 0 0;
  font-size: 13px;
  line-height: 1.6;
  color: #606266;
  white-space: pre-wrap;
  word-break: break-word;
}
</style>
