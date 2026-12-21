<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import type { FormInstance, FormRules, UploadRawFile, UploadRequestOptions } from 'element-plus';
import { clearAuth, getUser, setUser } from '@zpy/shared';
import type { AuthUser } from '@zpy/shared';
import {
  changePassword,
  deactivateAccount,
  getNotificationPreferences,
  fetchProfile,
  updateNotificationPreferences,
  updatePhone,
  updateProfile,
  uploadAvatar,
} from '../api';
import type { NotificationCategory, NotificationPreferenceItem, UpdateProfilePayload } from '../api';
import ZpyEmpty from '../components/ZpyEmpty.vue';
import { getErrorMessage } from '../utils/format';

/**
 * 账号设置（ACC-04 / ACC-05 / ACC-06 / NTF-06，见 docs/M8_CONTRACTS.md §1.2、§3.2、§12.2）：
 * - 个人资料：头像上传 POST /user/me/avatar（multipart，成功后 setUser 更新本地登录态）、
 *   昵称 / 邮箱保存 PUT /user/me（email 空=清空，错误展示后端 message）；
 * - 更换手机号 PUT /user/me/phone（新手机号 + 当前密码，成功后保留登录态）；
 * - 修改密码 PUT /user/me/password（旧密码 + 新密码 + 确认，8-64 位）；
 * - 通知偏好 GET/PUT /notify/preferences（5 类开关，切换即保存，失败回滚 + 提示）；
 * - 成员管理入口 router-link → /members；
 * - 账号注销 POST /user/me/deactivate（二次确认 + 密码）→ clearAuth() → /login。
 */
const PHONE_PATTERN = /^1[3-9]\d{9}$/;
const EMAIL_PATTERN = /^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}$/;
const ALLOWED_AVATAR_EXTENSIONS = ['jpg', 'jpeg', 'png', 'webp'];
const MAX_AVATAR_SIZE = 2 * 1024 * 1024;

const PREFERENCE_FALLBACK: Record<NotificationCategory, { name: string; description: string }> = {
  APPLICATION: { name: '投递与面试', description: '投递进展、面试邀约与面试报告通知' },
  OFFER: { name: 'Offer 与入职', description: 'Offer 发放、接受与入职相关通知' },
  MESSAGE: { name: '沟通消息', description: '候选人与招聘方的沟通消息提醒' },
  COMPANY: { name: '企业与职位', description: '企业认证、职位审核、招聘会与成员通知' },
  SYSTEM: { name: '平台与系统', description: '违规警告与其他平台系统通知' },
};

const router = useRouter();

/* ------------------------------ 个人资料 ------------------------------ */

const profileLoading = ref(false);
const profileLoadError = ref('');
const profile = ref<AuthUser | null>(getUser());
const avatarUploading = ref(false);
const avatarBroken = ref(false);
const profileFormRef = ref<FormInstance>();
const profileSaving = ref(false);
const profileError = ref('');

const profileForm = reactive({
  nickname: profile.value?.nickname ?? '',
  email: profile.value?.email ?? '',
});

const profileRules: FormRules = {
  nickname: [
    { required: true, message: '请输入昵称', trigger: 'blur' },
    { max: 64, message: '昵称不超过 64 个字符', trigger: 'blur' },
  ],
  email: [
    {
      validator: (_rule, value, callback) => {
        const text = typeof value === 'string' ? value.trim() : '';
        if (!text) {
          callback();
        } else if (text.length > 100) {
          callback(new Error('邮箱不超过 100 个字符'));
        } else if (!EMAIL_PATTERN.test(text)) {
          callback(new Error('请输入正确的邮箱地址'));
        } else {
          callback();
        }
      },
      trigger: 'blur',
    },
  ],
};

const avatarUrl = computed(() => profile.value?.avatarUrl?.trim() || '');
const showAvatarImage = computed(() => avatarUrl.value.length > 0 && !avatarBroken.value);
const avatarText = computed(() => {
  const name = profile.value?.nickname?.trim() || profile.value?.phone?.trim() || '';
  return name.slice(0, 1) || '我';
});

watch(avatarUrl, () => {
  avatarBroken.value = false;
});

/** 合并 email 字段并写入本地登录态（setUser），同时通知顶栏刷新展示 */
function applyProfile(user: AuthUser, syncForm = false): void {
  const merged: AuthUser = { ...user, email: user.email ?? null };
  profile.value = merged;
  setUser(merged);
  avatarBroken.value = false;
  if (syncForm) {
    profileForm.nickname = merged.nickname ?? '';
    profileForm.email = merged.email ?? '';
  }
  window.dispatchEvent(new Event('zpy:user-updated'));
}

async function loadProfile(): Promise<void> {
  if (profileLoading.value) {
    return;
  }
  profileLoading.value = true;
  profileLoadError.value = '';
  try {
    const data = await fetchProfile();
    const merged: AuthUser = { ...data, email: data.email ?? null };
    profile.value = merged;
    setUser(merged);
    profileForm.nickname = merged.nickname ?? '';
    profileForm.email = merged.email ?? '';
    avatarBroken.value = false;
    window.dispatchEvent(new Event('zpy:user-updated'));
  } catch (err) {
    profileLoadError.value = getErrorMessage(err, '个人资料加载失败，请稍后重试');
  } finally {
    profileLoading.value = false;
  }
}

/** 头像上传前校验：仅 jpg/jpeg/png/webp，≤2MB */
function beforeAvatarUpload(rawFile: UploadRawFile): boolean {
  const dotIndex = rawFile.name.lastIndexOf('.');
  const ext = dotIndex >= 0 ? rawFile.name.slice(dotIndex + 1).toLowerCase() : '';
  if (!ALLOWED_AVATAR_EXTENSIONS.includes(ext)) {
    ElMessage.error('仅支持 jpg / jpeg / png / webp 格式的图片');
    return false;
  }
  if (rawFile.size > MAX_AVATAR_SIZE) {
    ElMessage.error('头像图片大小不能超过 2MB');
    return false;
  }
  return true;
}

/** el-upload 自定义上传：POST /api/user/me/avatar（multipart 字段名 file）→ 返回 UserResponse */
async function handleAvatarUpload(options: UploadRequestOptions): Promise<void> {
  avatarUploading.value = true;
  try {
    const updated = await uploadAvatar(options.file);
    applyProfile(updated);
    ElMessage.success('头像已更新');
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '头像上传失败，请稍后重试'));
  } finally {
    avatarUploading.value = false;
  }
}

async function onSaveProfile(): Promise<void> {
  if (profileSaving.value) {
    return;
  }
  profileError.value = '';
  const formEl = profileFormRef.value;
  if (formEl) {
    try {
      await formEl.validate();
    } catch {
      return;
    }
  }
  profileSaving.value = true;
  try {
    // email 传空串表示清空（后端置为 null）；仅提交 nickname / email。
    // 资料尚未从服务端加载成功（email === undefined）且表单为空时不提交 email 字段，
    // 避免加载失败时误清空服务端已绑定邮箱；此时表单填了非空邮箱则提交以完成绑定。
    const nickname = profileForm.nickname.trim();
    const email = profileForm.email.trim();
    const payload: UpdateProfilePayload = { nickname };
    if (profile.value?.email !== undefined || email) {
      payload.email = email;
    }
    const updated = await updateProfile(payload);
    applyProfile(updated, true);
    ElMessage.success('个人资料已保存');
  } catch (err) {
    profileError.value = getErrorMessage(err, '保存失败，请稍后重试');
    ElMessage.error(profileError.value);
  } finally {
    profileSaving.value = false;
  }
}

/* ------------------------------ 更换手机号 ------------------------------ */

const phoneDialogVisible = ref(false);
const phoneSaving = ref(false);
const phoneError = ref('');
const phoneFormRef = ref<FormInstance>();
const phoneForm = reactive({
  newPhone: '',
  password: '',
});

const phoneRules: FormRules = {
  newPhone: [
    { required: true, message: '请输入新手机号', trigger: 'blur' },
    { pattern: PHONE_PATTERN, message: '请输入正确的 11 位手机号', trigger: 'blur' },
  ],
  password: [{ required: true, message: '请输入当前密码', trigger: 'blur' }],
};

function openPhoneDialog(): void {
  phoneForm.newPhone = '';
  phoneForm.password = '';
  phoneError.value = '';
  phoneDialogVisible.value = true;
}

function onPhoneInput(value: string): void {
  phoneForm.newPhone = value.replace(/\D/g, '').slice(0, 11);
  phoneError.value = '';
}

async function onSubmitPhone(): Promise<void> {
  if (phoneSaving.value) {
    return;
  }
  phoneError.value = '';
  const formEl = phoneFormRef.value;
  if (formEl) {
    try {
      await formEl.validate();
    } catch {
      return;
    }
  }
  phoneSaving.value = true;
  try {
    const updated = await updatePhone({
      newPhone: phoneForm.newPhone.trim(),
      password: phoneForm.password,
    });
    applyProfile(updated);
    ElMessage.success('手机号已更换，当前登录态保持有效');
    phoneDialogVisible.value = false;
  } catch (err) {
    // 密码错误 20004 / 手机号已被占用 20006 / 格式不合法 10002：展示后端 message
    phoneError.value = getErrorMessage(err, '手机号更换失败，请稍后重试');
    ElMessage.error(phoneError.value);
  } finally {
    phoneSaving.value = false;
  }
}

/* ------------------------------ 修改密码 ------------------------------ */

const passwordDialogVisible = ref(false);
const passwordSaving = ref(false);
const passwordError = ref('');
const passwordFormRef = ref<FormInstance>();
const passwordForm = reactive({
  oldPassword: '',
  newPassword: '',
  confirmPassword: '',
});

const passwordRules: FormRules = {
  oldPassword: [{ required: true, message: '请输入当前密码', trigger: 'blur' }],
  newPassword: [
    { required: true, message: '请输入新密码', trigger: 'blur' },
    { min: 8, max: 64, message: '新密码长度需为 8-64 位', trigger: 'blur' },
  ],
  confirmPassword: [
    { required: true, message: '请再次输入新密码', trigger: 'blur' },
    {
      validator: (_rule, value, callback) => {
        if (value !== passwordForm.newPassword) {
          callback(new Error('两次输入的新密码不一致'));
        } else {
          callback();
        }
      },
      trigger: 'blur',
    },
  ],
};

function openPasswordDialog(): void {
  passwordForm.oldPassword = '';
  passwordForm.newPassword = '';
  passwordForm.confirmPassword = '';
  passwordError.value = '';
  passwordDialogVisible.value = true;
}

async function onSubmitPassword(): Promise<void> {
  if (passwordSaving.value) {
    return;
  }
  passwordError.value = '';
  const formEl = passwordFormRef.value;
  if (formEl) {
    try {
      await formEl.validate();
    } catch {
      return;
    }
  }
  passwordSaving.value = true;
  try {
    await changePassword({
      oldPassword: passwordForm.oldPassword,
      newPassword: passwordForm.newPassword,
    });
    ElMessage.success('登录密码已修改，当前登录态保持有效');
    passwordDialogVisible.value = false;
  } catch (err) {
    // 旧密码错误 20004 等：展示后端 message
    passwordError.value = getErrorMessage(err, '密码修改失败，请稍后重试');
    ElMessage.error(passwordError.value);
  } finally {
    passwordSaving.value = false;
  }
}

/* ------------------------------ 通知偏好 ------------------------------ */

const prefs = ref<NotificationPreferenceItem[]>([]);
const prefsLoading = ref(false);
const prefsLoadError = ref('');
const prefsSaving = ref(false);
const pendingCategory = ref<NotificationCategory | null>(null);

function normalizePreferences(raw: unknown): NotificationPreferenceItem[] {
  if (!Array.isArray(raw)) {
    return [];
  }
  const list: NotificationPreferenceItem[] = [];
  for (const entry of raw) {
    if (!entry || typeof entry !== 'object') {
      continue;
    }
    const item = entry as Partial<NotificationPreferenceItem>;
    if (typeof item.category !== 'string') {
      continue;
    }
    const category = item.category as NotificationCategory;
    const fallback = PREFERENCE_FALLBACK[category];
    const name = typeof item.name === 'string' && item.name.trim() ? item.name : fallback?.name;
    const description =
      typeof item.description === 'string' && item.description.trim()
        ? item.description
        : (fallback?.description ?? '');
    list.push({
      category,
      name: name ?? category,
      description,
      enabled: item.enabled !== false,
    });
  }
  return list;
}

async function loadPreferences(): Promise<void> {
  if (prefsLoading.value) {
    return;
  }
  prefsLoading.value = true;
  prefsLoadError.value = '';
  try {
    const data = await getNotificationPreferences();
    prefs.value = normalizePreferences(data);
  } catch (err) {
    prefsLoadError.value = getErrorMessage(err, '通知偏好加载失败，请稍后重试');
  } finally {
    prefsLoading.value = false;
  }
}

/** el-switch change 事件入口（事件值类型为 boolean | string | number） */
function onPreferenceChange(item: NotificationPreferenceItem, value: unknown): void {
  void onTogglePreference(item, Boolean(value));
}

/** 切换通知偏好：先乐观更新，提交全量 items；失败回滚开关并提示后端 message */
async function onTogglePreference(item: NotificationPreferenceItem, value: boolean): Promise<void> {
  if (prefsSaving.value) {
    return;
  }
  const previous = item.enabled;
  if (previous === value) {
    return;
  }
  item.enabled = value;
  prefsSaving.value = true;
  pendingCategory.value = item.category;
  try {
    const items = prefs.value.map((pref) => ({
      category: pref.category,
      enabled: pref.category === item.category ? value : pref.enabled,
    }));
    const updated = await updateNotificationPreferences(items);
    const normalized = normalizePreferences(updated);
    if (normalized.length > 0) {
      prefs.value = normalized;
    }
  } catch (err) {
    item.enabled = previous;
    ElMessage.error(getErrorMessage(err, '通知偏好保存失败，请稍后重试'));
  } finally {
    prefsSaving.value = false;
    pendingCategory.value = null;
  }
}

/* ------------------------------ 账号注销 ------------------------------ */

const deactivateDialogVisible = ref(false);
const deactivateSaving = ref(false);
const deactivateError = ref('');
const deactivatePassword = ref('');

function openDeactivateDialog(): void {
  deactivatePassword.value = '';
  deactivateError.value = '';
  deactivateDialogVisible.value = true;
}

async function onConfirmDeactivate(): Promise<void> {
  if (deactivateSaving.value) {
    return;
  }
  if (!deactivatePassword.value) {
    deactivateError.value = '请输入当前密码以确认注销';
    return;
  }
  deactivateSaving.value = true;
  deactivateError.value = '';
  try {
    await deactivateAccount({ password: deactivatePassword.value });
    ElMessage.success('账号已注销');
    clearAuth();
    deactivateDialogVisible.value = false;
    await router.replace('/login');
  } catch (err) {
    deactivateError.value = getErrorMessage(err, '账号注销失败，请稍后重试');
    ElMessage.error(deactivateError.value);
  } finally {
    deactivateSaving.value = false;
  }
}

onMounted(() => {
  void loadProfile();
  void loadPreferences();
});
</script>

<template>
  <div class="settings-page">
    <div class="page-head">
      <div class="page-head-main">
        <h2 class="page-head-title zpy-display">账号设置</h2>
        <p class="page-head-desc">管理个人资料、登录安全、通知偏好与企业成员入口</p>
      </div>
    </div>

    <div class="settings-grid">
      <!-- 左列：个人资料 -->
      <div class="settings-column">
        <el-card shadow="never" class="section-card profile-card">
          <template #header>
            <div class="card-header">
              <span class="card-title">个人资料</span>
              <span class="card-extra">用于招聘端与求职端的账号展示</span>
            </div>
          </template>

          <el-alert
            v-if="profileLoadError"
            class="profile-alert"
            type="warning"
            :closable="false"
            show-icon
            :title="profileLoadError"
          >
            <el-button link type="primary" size="small" @click="loadProfile">重新加载</el-button>
          </el-alert>

          <div class="avatar-row">
            <div class="avatar-box">
              <img
                v-if="showAvatarImage"
                :src="avatarUrl"
                alt="头像"
                class="avatar-img"
                @error="avatarBroken = true"
              />
              <span v-else class="avatar-fallback zpy-display" aria-hidden="true">
                {{ avatarText }}
              </span>
            </div>
            <div class="avatar-side">
              <el-upload
                action="#"
                accept="image/*"
                :show-file-list="false"
                :before-upload="beforeAvatarUpload"
                :http-request="handleAvatarUpload"
                :disabled="avatarUploading"
              >
                <el-button plain :loading="avatarUploading">更换头像</el-button>
              </el-upload>
              <p class="field-tip">支持 jpg / jpeg / png / webp，不超过 2MB；上传成功后立即生效。</p>
            </div>
          </div>

          <div class="card-divider"></div>

          <el-form
            ref="profileFormRef"
            :model="profileForm"
            :rules="profileRules"
            label-position="top"
            @submit.prevent="onSaveProfile"
          >
            <el-form-item label="昵称" prop="nickname">
              <el-input
                v-model="profileForm.nickname"
                placeholder="请输入昵称"
                maxlength="64"
                show-word-limit
              />
            </el-form-item>
            <el-form-item label="邮箱" prop="email">
              <el-input
                v-model="profileForm.email"
                placeholder="选填，用于接收通知与找回密码（留空表示清空）"
                maxlength="100"
                clearable
              />
            </el-form-item>
            <p v-if="profileError" class="form-error" role="alert">{{ profileError }}</p>
            <div class="profile-actions">
              <el-button type="primary" :loading="profileSaving" @click="onSaveProfile">
                保存个人资料
              </el-button>
            </div>
          </el-form>

          <div class="card-divider"></div>

          <div class="security-list">
            <div class="security-row">
              <div class="security-main">
                <div class="security-label">手机号</div>
                <div class="security-value zpy-num">{{ profile?.phone || '-' }}</div>
              </div>
              <el-button link type="primary" @click="openPhoneDialog">更换手机号</el-button>
            </div>
            <div class="security-row">
              <div class="security-main">
                <div class="security-label">登录密码</div>
                <div class="security-value">已设置，建议定期更换登录密码</div>
              </div>
              <el-button link type="primary" @click="openPasswordDialog">修改密码</el-button>
            </div>
          </div>
        </el-card>
      </div>

      <!-- 右列：通知偏好 / 成员入口 / 账号注销 -->
      <div class="settings-column">
        <el-card shadow="never" class="section-card prefs-card">
          <template #header>
            <div class="card-header">
              <span class="card-title">通知偏好</span>
              <span class="card-extra">关闭后不再接收对应分类的站内信、邮件与短信</span>
            </div>
          </template>

          <div v-if="prefsLoading && prefs.length === 0" class="prefs-skeleton">
            <el-skeleton :rows="4" animated />
          </div>
          <div v-else-if="prefsLoadError && prefs.length === 0" class="prefs-error">
            <p class="form-error">{{ prefsLoadError }}</p>
            <el-button size="small" :loading="prefsLoading" @click="loadPreferences">
              重新加载
            </el-button>
          </div>
          <div v-else-if="prefs.length > 0" class="prefs-list">
            <div v-for="item in prefs" :key="item.category" class="pref-row">
              <div class="pref-main">
                <div class="pref-name">{{ item.name }}</div>
                <div class="pref-desc">{{ item.description }}</div>
              </div>
              <el-switch
                :model-value="item.enabled"
                :loading="prefsSaving && pendingCategory === item.category"
                :disabled="prefsSaving"
                @change="onPreferenceChange(item, $event)"
              />
            </div>
          </div>
          <ZpyEmpty v-else compact description="暂无通知偏好配置" :size="32" />
        </el-card>

        <div class="zpy-card entry-card">
          <div class="entry-main">
            <div class="entry-title">企业成员</div>
            <div class="entry-desc">邀请或移除企业成员，共享本企业职位与候选人数据</div>
          </div>
          <router-link to="/members" class="entry-link">
            成员管理
            <span aria-hidden="true">→</span>
          </router-link>
        </div>

        <div class="zpy-card danger-card">
          <div class="danger-main">
            <div class="danger-title">账号注销</div>
            <p class="danger-desc">
              注销后账号将无法登录，个人资料与联系方式（手机号、邮箱）将被清除，且不可恢复。请谨慎操作。
            </p>
          </div>
          <el-button type="danger" plain @click="openDeactivateDialog">注销账号</el-button>
        </div>
      </div>
    </div>

    <!-- 更换手机号弹窗 -->
    <el-dialog
      v-model="phoneDialogVisible"
      title="更换手机号"
      width="440px"
      append-to-body
      :close-on-click-modal="false"
      :close-on-press-escape="!phoneSaving"
      :show-close="!phoneSaving"
    >
      <p class="dialog-tip">更换后需使用新手机号登录，当前登录态保持不变。</p>
      <el-form
        ref="phoneFormRef"
        :model="phoneForm"
        :rules="phoneRules"
        label-position="top"
        @submit.prevent="onSubmitPhone"
      >
        <el-form-item label="新手机号" prop="newPhone">
          <el-input
            :model-value="phoneForm.newPhone"
            placeholder="请输入 11 位新手机号"
            maxlength="11"
            inputmode="numeric"
            autocomplete="tel"
            @update:model-value="onPhoneInput"
          />
        </el-form-item>
        <el-form-item label="当前密码" prop="password">
          <el-input
            v-model="phoneForm.password"
            type="password"
            show-password
            placeholder="请输入当前登录密码"
            autocomplete="current-password"
          />
        </el-form-item>
        <p v-if="phoneError" class="form-error" role="alert">{{ phoneError }}</p>
      </el-form>
      <template #footer>
        <el-button :disabled="phoneSaving" @click="phoneDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="phoneSaving" @click="onSubmitPhone">确认更换</el-button>
      </template>
    </el-dialog>

    <!-- 修改密码弹窗 -->
    <el-dialog
      v-model="passwordDialogVisible"
      title="修改密码"
      width="440px"
      append-to-body
      :close-on-click-modal="false"
      :close-on-press-escape="!passwordSaving"
      :show-close="!passwordSaving"
    >
      <p class="dialog-tip">新密码长度为 8-64 位，修改成功后当前登录态保持有效。</p>
      <el-form
        ref="passwordFormRef"
        :model="passwordForm"
        :rules="passwordRules"
        label-position="top"
        @submit.prevent="onSubmitPassword"
      >
        <el-form-item label="当前密码" prop="oldPassword">
          <el-input
            v-model="passwordForm.oldPassword"
            type="password"
            show-password
            placeholder="请输入当前密码"
            autocomplete="current-password"
          />
        </el-form-item>
        <el-form-item label="新密码" prop="newPassword">
          <el-input
            v-model="passwordForm.newPassword"
            type="password"
            show-password
            placeholder="请输入 8-64 位新密码"
            maxlength="64"
            autocomplete="new-password"
          />
        </el-form-item>
        <el-form-item label="确认新密码" prop="confirmPassword">
          <el-input
            v-model="passwordForm.confirmPassword"
            type="password"
            show-password
            placeholder="请再次输入新密码"
            maxlength="64"
            autocomplete="new-password"
          />
        </el-form-item>
        <p v-if="passwordError" class="form-error" role="alert">{{ passwordError }}</p>
      </el-form>
      <template #footer>
        <el-button :disabled="passwordSaving" @click="passwordDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="passwordSaving" @click="onSubmitPassword">
          确认修改
        </el-button>
      </template>
    </el-dialog>

    <!-- 账号注销确认弹窗（二次确认 + 密码） -->
    <el-dialog
      v-model="deactivateDialogVisible"
      title="注销账号"
      width="460px"
      append-to-body
      :close-on-click-modal="false"
      :close-on-press-escape="!deactivateSaving"
      :show-close="!deactivateSaving"
    >
      <el-alert
        type="error"
        :closable="false"
        show-icon
        title="注销后账号将无法登录且不可恢复"
        description="您的个人资料与联系方式（手机号、邮箱）将被清除，当前登录态将立即失效。如企业下仍有在招职位或成员，请先妥善处理。"
      />
      <p class="dialog-tip">请输入当前登录密码以确认注销账号。</p>
      <el-form label-position="top" @submit.prevent="onConfirmDeactivate">
        <el-form-item label="当前密码">
          <el-input
            v-model="deactivatePassword"
            type="password"
            show-password
            placeholder="请输入当前登录密码"
            autocomplete="current-password"
          />
        </el-form-item>
        <p v-if="deactivateError" class="form-error" role="alert">{{ deactivateError }}</p>
      </el-form>
      <template #footer>
        <el-button :disabled="deactivateSaving" @click="deactivateDialogVisible = false">
          取消
        </el-button>
        <el-button type="danger" :loading="deactivateSaving" @click="onConfirmDeactivate">
          确认注销
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<style scoped>
.settings-page {
  min-height: 240px;
}

.settings-grid {
  display: grid;
  grid-template-columns: minmax(0, 1.12fr) minmax(0, 0.88fr);
  gap: 20px;
  align-items: start;
}

.settings-column {
  min-width: 0;
}

.profile-alert {
  margin-bottom: 16px;
}

/* ---------- 头像 ---------- */
.avatar-row {
  display: flex;
  align-items: center;
  gap: 18px;
  margin-bottom: 18px;
}

.avatar-box {
  display: flex;
  flex: none;
  align-items: center;
  justify-content: center;
  width: 72px;
  height: 72px;
  overflow: hidden;
  background-color: var(--zpy-accent-soft);
  border: 1px solid var(--zpy-line-strong);
  border-radius: 50%;
}

.avatar-img {
  width: 100%;
  height: 100%;
  object-fit: cover;
}

.avatar-fallback {
  font-size: 28px;
  color: var(--zpy-accent);
}

.avatar-side {
  display: flex;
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

.card-divider {
  height: 1px;
  margin: 18px 0;
  background-color: var(--zpy-line);
}

.form-error {
  margin: 2px 0 0;
  font-size: 13px;
  line-height: 1.6;
  color: var(--zpy-danger);
}

.profile-actions {
  display: flex;
  justify-content: flex-end;
  margin-top: 4px;
}

/* ---------- 登录与安全 ---------- */
.security-list {
  display: flex;
  flex-direction: column;
}

.security-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 12px 0;
  border-top: 1px solid var(--zpy-line);
}

.security-row:first-child {
  padding-top: 0;
  border-top: none;
}

.security-row:last-child {
  padding-bottom: 0;
}

.security-main {
  min-width: 0;
}

.security-label {
  font-size: 13px;
  font-weight: 500;
  color: var(--zpy-ink);
}

.security-value {
  margin-top: 2px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--zpy-ink-3);
  word-break: break-all;
}

/* ---------- 通知偏好 ---------- */
.prefs-skeleton {
  padding: 4px 0;
}

.prefs-error {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 10px;
}

.prefs-list {
  display: flex;
  flex-direction: column;
}

.pref-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 14px 0;
  border-top: 1px solid var(--zpy-line);
}

.pref-row:first-child {
  padding-top: 0;
  border-top: none;
}

.pref-row:last-child {
  padding-bottom: 0;
}

.pref-main {
  min-width: 0;
}

.pref-name {
  font-size: 13px;
  font-weight: 500;
  line-height: 1.5;
  color: var(--zpy-ink);
}

.pref-desc {
  margin-top: 2px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--zpy-ink-3);
}

/* ---------- 成员入口 / 注销危险区 ---------- */
.entry-card {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 18px 22px;
  margin-bottom: 16px;
}

.entry-main {
  min-width: 0;
}

.entry-title {
  font-size: 14px;
  font-weight: 500;
  color: var(--zpy-ink);
}

.entry-desc {
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--zpy-ink-3);
}

.entry-link {
  display: inline-flex;
  flex: none;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  font-weight: 500;
  color: var(--zpy-accent);
  text-decoration: none;
}

.entry-link:hover {
  color: var(--zpy-accent-strong);
  text-decoration: underline;
}

.danger-card {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 20px;
  padding: 18px 22px;
  background-color: var(--zpy-danger-soft);
  border-color: rgba(180, 60, 54, 0.24);
}

.danger-main {
  min-width: 0;
}

.danger-title {
  font-size: 14px;
  font-weight: 500;
  color: var(--zpy-danger);
}

.danger-desc {
  margin: 6px 0 0;
  font-size: 12px;
  line-height: 1.7;
  color: var(--zpy-ink-2);
}

.dialog-tip {
  margin: 12px 0 16px;
  font-size: 13px;
  line-height: 1.7;
  color: var(--zpy-ink-2);
}

@media (max-width: 1100px) {
  .settings-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}

@media (max-width: 640px) {
  .entry-card,
  .danger-card {
    flex-direction: column;
    align-items: flex-start;
  }
}
</style>
