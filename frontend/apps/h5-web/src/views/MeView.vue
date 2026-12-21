<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { useRouter } from 'vue-router';
import { showToast } from 'vant';
import { ApiError, UNAUTHENTICATED_CODE, clearAuth, getToken, getUser, setAuth, setUser } from '@zpy/shared';
import type { AuthUser, UserRole } from '@zpy/shared';
import {
  changePassword,
  deactivateAccount,
  getMyProfile,
  getNotificationPreferences,
  updateNotificationPreferences,
  updatePhone,
  updateProfile,
  uploadAvatar,
} from '../api';
import type { NotificationPreference, UpdateProfilePayload } from '../api';
import { getErrorMessage, toText } from '../utils/format';

/**
 * 个人中心（`/h5/me`，PRD 8.2，M8_CONTRACTS §1.2 / §1.3 / §3.2 / §12.3）：
 * - 头像：点击头像或「更换头像」选择图片（jpg/jpeg/png/webp ≤ 2MB）→ POST /api/user/me/avatar
 *   （multipart 字段 file）→ 成功后 setUser 更新本地登录态并刷新展示；
 * - 资料编辑：昵称 + 邮箱弹窗 → PUT /api/user/me {nickname, email}（email 留空 = 清空；21010 等展示后端 message）；
 * - 更换手机号：弹窗（新手机号 + 当前密码）→ PUT /api/user/me/phone；
 * - 修改密码：弹窗（旧密码 + 新密码 + 确认）→ PUT /api/user/me/password；
 * - 通知偏好：GET /api/notify/preferences 展示 5 个开关，切换即 PUT /api/notify/preferences
 *   {items:[{category, enabled}]}（乐观更新，失败回滚 + toast）；
 * - 账号注销（危险操作）：弹窗含数据删除说明 + 输入密码 → POST /api/user/me/deactivate
 *   → clearAuth() → 回登录页 /h5/login；
 * - 保留既有头像/昵称/手机号/角色/状态展示、功能入口与退出登录；进入页面经 GET /api/user/me
 *   刷新一次用户信息（401 / 20001 视为登录失效，清除登录态并回登录页；其它错误保留本地缓存展示）。
 */
const ROLE_LABELS: Record<UserRole, string> = {
  SEEKER: '求职者',
  HR: 'HR',
  ADMIN: '管理员',
};

const STATUS_LABELS: Record<string, string> = {
  ACTIVE: '正常',
  DISABLED: '已禁用',
};

const PHONE_PATTERN = /^1[3-9]\d{9}$/;
const EMAIL_PATTERN = /^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}$/;
const AVATAR_MAX_BYTES = 2 * 1024 * 1024;
const AVATAR_TYPES = ['image/jpeg', 'image/png', 'image/webp'];

const router = useRouter();
const user = ref<AuthUser | null>(getUser());
const refreshing = ref(false);

/* ---------- 头像上传 ---------- */
const avatarInputRef = ref<HTMLInputElement | null>(null);
const avatarUploading = ref(false);

/* ---------- 资料编辑（昵称 / 邮箱） ---------- */
const profileDialogVisible = ref(false);
const profileForm = reactive({ nickname: '', email: '' });
const profileSaving = ref(false);
const profileError = ref('');

/* ---------- 更换手机号 ---------- */
const phoneDialogVisible = ref(false);
const phoneForm = reactive({ newPhone: '', password: '' });
const phoneSaving = ref(false);
const phoneError = ref('');

/* ---------- 修改密码 ---------- */
const passwordDialogVisible = ref(false);
const passwordForm = reactive({ oldPassword: '', newPassword: '', confirmPassword: '' });
const passwordSaving = ref(false);
const passwordError = ref('');

/* ---------- 账号注销 ---------- */
const deactivateVisible = ref(false);
const deactivatePassword = ref('');
const deactivating = ref(false);
const deactivateError = ref('');

/* ---------- 通知偏好 ---------- */
const preferences = ref<NotificationPreference[]>([]);
const preferencesLoading = ref(true);
const preferencesError = ref('');
const preferenceSaving = ref<Record<string, boolean>>({});

const displayName = computed(() => user.value?.nickname || user.value?.phone || '未登录');
const avatarText = computed(() => displayName.value.slice(0, 1));
const nicknameText = computed(() => user.value?.nickname || '未设置');
const emailText = computed(() => {
  const email = toText(user.value?.email);
  if (email) {
    return email;
  }
  // 本地缓存不含 email（共享 getUser 未读取）时，首次刷新完成前显示同步中，避免误显示「未绑定」
  return user.value?.email === undefined && refreshing.value ? '同步中…' : '未绑定';
});
const phoneText = computed(() => maskPhone(user.value?.phone ?? ''));
const roleText = computed(() => {
  const role = user.value?.role;
  if (!role) {
    return '-';
  }
  return ROLE_LABELS[role] ?? role;
});
const statusText = computed(() => {
  const status = user.value?.status;
  if (!status) {
    return '-';
  }
  return STATUS_LABELS[status] ?? status;
});

function maskPhone(phone: string): string {
  const masked = phone.replace(/^(\d{3})\d{4}(\d{4})$/, '$1****$2');
  return masked || '-';
}

/** 更新本地用户状态并同步登录态存储（token 存在走 setAuth，否则仅 setUser） */
function applyUser(updated: AuthUser): void {
  user.value = updated;
  const token = getToken();
  if (token) {
    setAuth(token, updated);
  } else {
    setUser(updated);
  }
}

async function refreshProfile(): Promise<void> {
  const token = getToken();
  if (!token) {
    return;
  }
  refreshing.value = true;
  try {
    const me = await getMyProfile();
    applyUser(me);
  } catch (err) {
    if (err instanceof ApiError && (err.httpStatus === 401 || err.code === UNAUTHENTICATED_CODE)) {
      clearAuth();
      showToast('登录已失效，请重新登录');
      void router.replace('/h5/login');
    }
    // 其它错误（网络异常 / 服务暂不可用）：保留本地缓存的用户信息，不打断页面
  } finally {
    refreshing.value = false;
  }
}

/* ============================== 头像上传 ============================== */

function pickAvatar(): void {
  if (avatarUploading.value) {
    return;
  }
  const input = avatarInputRef.value;
  if (!input) {
    return;
  }
  input.value = '';
  input.click();
}

function isAcceptedAvatar(file: File): boolean {
  if (AVATAR_TYPES.includes(file.type.toLowerCase())) {
    return true;
  }
  // 个别环境 file.type 为空：按扩展名兜底（最终仍由服务端校验类型）
  return /\.(jpe?g|png|webp)$/i.test(file.name);
}

async function onAvatarSelected(event: Event): Promise<void> {
  const input = event.target as HTMLInputElement | null;
  const file = input?.files?.[0] ?? null;
  if (input) {
    input.value = '';
  }
  if (!file) {
    return;
  }
  if (!isAcceptedAvatar(file)) {
    showToast('仅支持 JPG、PNG、WebP 格式的图片');
    return;
  }
  if (file.size > AVATAR_MAX_BYTES) {
    showToast('图片大小不能超过 2MB');
    return;
  }
  if (file.size === 0) {
    showToast('图片内容为空，请重新选择');
    return;
  }
  avatarUploading.value = true;
  try {
    const updated = await uploadAvatar(file);
    applyUser(updated);
    showToast('头像已更新');
  } catch (err) {
    showToast(getErrorMessage(err, '头像上传失败，请稍后重试'));
  } finally {
    avatarUploading.value = false;
  }
}

/* ============================== 资料编辑（昵称 / 邮箱） ============================== */

function openProfileEdit(): void {
  profileForm.nickname = user.value?.nickname ?? '';
  profileForm.email = toText(user.value?.email);
  profileError.value = '';
  profileDialogVisible.value = true;
}

async function saveProfile(): Promise<void> {
  if (profileSaving.value) {
    return;
  }
  profileError.value = '';
  const nickname = profileForm.nickname.trim();
  if (nickname.length < 2 || nickname.length > 20) {
    profileError.value = '昵称长度为 2-20 个字符';
    return;
  }
  const email = profileForm.email.trim();
  if (email && (email.length > 100 || !EMAIL_PATTERN.test(email))) {
    profileError.value = '请输入正确的邮箱地址';
    return;
  }
  profileSaving.value = true;
  try {
    // email 传空串表示清空（后端归一为 null）；非空由后端归一为小写。
    // 本地用户尚未从服务端加载（email === undefined）且表单为空时不提交 email 字段，
    // 避免仅改昵称时误清空服务端已绑定邮箱；此时若表单填了非空邮箱则提交以完成绑定。
    const payload: UpdateProfilePayload = { nickname };
    if (user.value?.email !== undefined || email) {
      payload.email = email.toLowerCase();
    }
    const updated = await updateProfile(payload);
    applyUser(updated);
    profileDialogVisible.value = false;
    showToast('资料已保存');
  } catch (err) {
    profileError.value = getErrorMessage(err, '资料保存失败，请稍后重试');
  } finally {
    profileSaving.value = false;
  }
}

/* ============================== 更换手机号 ============================== */

function openPhoneDialog(): void {
  phoneForm.newPhone = '';
  phoneForm.password = '';
  phoneError.value = '';
  phoneDialogVisible.value = true;
}

async function savePhone(): Promise<void> {
  if (phoneSaving.value) {
    return;
  }
  phoneError.value = '';
  const newPhone = phoneForm.newPhone.trim();
  if (!PHONE_PATTERN.test(newPhone)) {
    phoneError.value = '请输入正确的 11 位手机号';
    return;
  }
  if (newPhone === user.value?.phone) {
    phoneError.value = '新手机号不能与当前手机号相同';
    return;
  }
  if (!phoneForm.password) {
    phoneError.value = '请输入当前密码';
    return;
  }
  phoneSaving.value = true;
  try {
    const updated = await updatePhone({ newPhone, password: phoneForm.password });
    applyUser(updated);
    phoneDialogVisible.value = false;
    showToast('手机号已更换');
  } catch (err) {
    phoneError.value = getErrorMessage(err, '更换手机号失败，请稍后重试');
  } finally {
    phoneSaving.value = false;
  }
}

/* ============================== 修改密码 ============================== */

function openPasswordDialog(): void {
  passwordForm.oldPassword = '';
  passwordForm.newPassword = '';
  passwordForm.confirmPassword = '';
  passwordError.value = '';
  passwordDialogVisible.value = true;
}

async function savePassword(): Promise<void> {
  if (passwordSaving.value) {
    return;
  }
  passwordError.value = '';
  if (!passwordForm.oldPassword) {
    passwordError.value = '请输入旧密码';
    return;
  }
  if (passwordForm.newPassword.length < 8 || passwordForm.newPassword.length > 64) {
    passwordError.value = '新密码长度需为 8-64 位';
    return;
  }
  if (passwordForm.newPassword !== passwordForm.confirmPassword) {
    passwordError.value = '两次输入的新密码不一致';
    return;
  }
  passwordSaving.value = true;
  try {
    await changePassword({
      oldPassword: passwordForm.oldPassword,
      newPassword: passwordForm.newPassword,
    });
    passwordDialogVisible.value = false;
    showToast('密码修改成功');
  } catch (err) {
    passwordError.value = getErrorMessage(err, '密码修改失败，请稍后重试');
  } finally {
    passwordSaving.value = false;
  }
}

/* ============================== 通知偏好 ============================== */

async function loadPreferences(): Promise<void> {
  preferencesLoading.value = true;
  preferencesError.value = '';
  try {
    const list = await getNotificationPreferences();
    preferences.value = (Array.isArray(list) ? list : []).map((item) => ({
      category: item.category,
      name: toText(item.name) || String(item.category ?? ''),
      description: toText(item.description),
      enabled: item.enabled !== false,
    }));
  } catch (err) {
    preferences.value = [];
    preferencesError.value = getErrorMessage(err, '通知偏好加载失败，请稍后重试');
  } finally {
    preferencesLoading.value = false;
  }
}

async function onTogglePreference(item: NotificationPreference, nextValue: boolean): Promise<void> {
  const category = String(item.category ?? '');
  if (!category || preferenceSaving.value[category]) {
    return;
  }
  const target = preferences.value.find((pref) => String(pref.category) === category);
  if (!target || target.enabled === nextValue) {
    return;
  }
  const previous = target.enabled;
  preferenceSaving.value = { ...preferenceSaving.value, [category]: true };
  target.enabled = nextValue; // 乐观更新
  try {
    const updated = await updateNotificationPreferences([
      { category: target.category, enabled: nextValue },
    ]);
    if (Array.isArray(updated)) {
      const matched = updated.find((pref) => String(pref.category) === category);
      const current = preferences.value.find((pref) => String(pref.category) === category);
      if (matched && current) {
        current.enabled = matched.enabled !== false;
      }
    }
  } catch (err) {
    const current = preferences.value.find((pref) => String(pref.category) === category);
    if (current) {
      current.enabled = previous; // 失败回滚
    }
    showToast(getErrorMessage(err, '通知偏好保存失败，请稍后重试'));
  } finally {
    const nextSaving = { ...preferenceSaving.value };
    delete nextSaving[category];
    preferenceSaving.value = nextSaving;
  }
}

/* ============================== 账号注销 ============================== */

function openDeactivate(): void {
  deactivatePassword.value = '';
  deactivateError.value = '';
  deactivateVisible.value = true;
}

async function confirmDeactivate(): Promise<void> {
  if (deactivating.value) {
    return;
  }
  deactivateError.value = '';
  if (!deactivatePassword.value) {
    deactivateError.value = '请输入登录密码';
    return;
  }
  deactivating.value = true;
  try {
    await deactivateAccount(deactivatePassword.value);
    deactivateVisible.value = false;
    clearAuth();
    showToast('账号已注销');
    await router.replace('/h5/login');
  } catch (err) {
    deactivateError.value = getErrorMessage(err, '账号注销失败，请稍后重试');
  } finally {
    deactivating.value = false;
  }
}

function onLogout(): void {
  clearAuth();
  showToast('已退出登录');
  void router.replace('/h5/login');
}

onMounted(() => {
  void refreshProfile();
  void loadPreferences();
});
</script>

<template>
  <div class="page-shell me-page">
    <section class="me-profile">
      <button
        type="button"
        class="me-avatar-btn"
        :disabled="avatarUploading"
        aria-label="更换头像"
        @click="pickAvatar"
      >
        <van-image
          v-if="user?.avatarUrl"
          class="me-avatar-img"
          width="56"
          height="56"
          fit="cover"
          :src="user.avatarUrl"
          alt="头像"
        />
        <span v-else class="me-avatar" aria-hidden="true">{{ avatarText }}</span>
        <span class="me-avatar-badge" aria-hidden="true">
          <van-loading v-if="avatarUploading" size="12px" color="#fff" />
          <van-icon v-else name="photograph" />
        </span>
      </button>
      <input
        ref="avatarInputRef"
        class="me-avatar-input"
        type="file"
        accept="image/jpeg,image/png,image/webp,image/*"
        aria-label="选择头像图片"
        @change="onAvatarSelected"
      />
      <div class="me-profile-info">
        <p class="me-name">{{ displayName }}</p>
        <p class="me-role">{{ roleText }} · {{ refreshing ? '同步中…' : phoneText }}</p>
      </div>
      <button
        type="button"
        class="me-avatar-edit"
        :disabled="avatarUploading"
        @click="pickAvatar"
      >
        {{ avatarUploading ? '上传中…' : '更换头像' }}
      </button>
    </section>

    <van-cell-group inset class="me-cells">
      <van-cell
        title="我的简历"
        icon="description"
        is-link
        @click="router.push('/h5/resume')"
      />
      <van-cell
        title="我的收藏"
        icon="star-o"
        is-link
        @click="router.push('/h5/favorites')"
      />
      <van-cell
        title="AI 简历诊断"
        icon="bulb-o"
        is-link
        @click="router.push('/h5/resume/diagnosis')"
      />
      <van-cell
        title="求职助手"
        icon="chat-o"
        is-link
        @click="router.push('/h5/assistant')"
      />
      <van-cell
        title="我的 Offer"
        icon="bill-o"
        is-link
        @click="router.push('/h5/offers')"
      />
    </van-cell-group>

    <h2 class="me-section-title zpy-eyebrow">账号资料</h2>
    <van-cell-group inset class="me-cells">
      <van-cell title="昵称" :value="nicknameText" is-link @click="openProfileEdit" />
      <van-cell title="邮箱" :value="emailText" is-link @click="openProfileEdit" />
      <van-cell title="手机号" :value="phoneText" is-link @click="openPhoneDialog" />
      <van-cell title="账号角色" :value="roleText" />
      <van-cell title="账号状态" :value="statusText" />
    </van-cell-group>

    <h2 class="me-section-title zpy-eyebrow">账号安全</h2>
    <van-cell-group inset class="me-cells">
      <van-cell title="修改密码" icon="lock" is-link @click="openPasswordDialog" />
    </van-cell-group>

    <h2 class="me-section-title zpy-eyebrow">通知偏好</h2>
    <van-cell-group inset class="me-cells">
      <van-cell v-if="preferencesLoading" title="正在加载通知偏好…" />
      <template v-else-if="preferencesError">
        <van-cell>
          <template #title>
            <div class="me-pref-error">
              <span class="me-error-text">{{ preferencesError }}</span>
              <van-button class="quiet-btn" size="small" plain type="primary" @click="loadPreferences">
                重试
              </van-button>
            </div>
          </template>
        </van-cell>
      </template>
      <template v-else>
        <van-cell
          v-for="item in preferences"
          :key="String(item.category)"
          :title="item.name"
          :label="toText(item.description)"
          center
        >
          <template #right-icon>
            <van-switch
              :model-value="item.enabled"
              :disabled="Boolean(preferenceSaving[String(item.category)])"
              size="20px"
              @update:model-value="(value: boolean) => onTogglePreference(item, value)"
            />
          </template>
        </van-cell>
      </template>
    </van-cell-group>

    <div class="me-actions">
      <van-button class="me-logout" block plain type="danger" @click="onLogout">退出登录</van-button>
    </div>

    <section class="me-danger">
      <h2 class="me-section-title me-danger-title zpy-eyebrow">危险操作</h2>
      <div class="me-danger-box">
        <p class="me-danger-desc">
          注销账号后，该账号将无法登录；您的简历、投递记录、收藏等数据将被删除且不可恢复，请谨慎操作。
        </p>
        <van-button class="me-danger-btn" block plain @click="openDeactivate">注销账号</van-button>
      </div>
    </section>

    <p class="me-foot zpy-eyebrow">智聘云图 · 应聘端</p>

    <!-- 资料编辑（昵称 / 邮箱） -->
    <van-popup
      v-model:show="profileDialogVisible"
      round
      class="me-dialog"
      :close-on-click-overlay="!profileSaving"
    >
      <div class="me-dialog-body">
        <h3 class="me-dialog-title">编辑资料</h3>
        <div class="me-dialog-fields">
          <van-field
            v-model="profileForm.nickname"
            name="nickname"
            label="昵称"
            placeholder="请输入昵称（2-20 个字符）"
            maxlength="20"
          />
          <van-field
            v-model="profileForm.email"
            name="email"
            type="email"
            label="邮箱"
            placeholder="请输入邮箱（留空表示解除绑定）"
            maxlength="100"
          />
        </div>
        <p v-if="profileError" class="me-dialog-error" role="alert">{{ profileError }}</p>
        <div class="me-dialog-actions">
          <van-button
            class="me-dialog-cancel"
            block
            plain
            :disabled="profileSaving"
            @click="profileDialogVisible = false"
          >
            取消
          </van-button>
          <van-button
            block
            type="primary"
            :loading="profileSaving"
            loading-text="保存中..."
            :disabled="profileSaving"
            @click="saveProfile"
          >
            保存
          </van-button>
        </div>
      </div>
    </van-popup>

    <!-- 更换手机号 -->
    <van-popup
      v-model:show="phoneDialogVisible"
      round
      class="me-dialog"
      :close-on-click-overlay="!phoneSaving"
    >
      <div class="me-dialog-body">
        <h3 class="me-dialog-title">更换手机号</h3>
        <div class="me-dialog-fields">
          <van-field
            v-model="phoneForm.newPhone"
            name="newPhone"
            type="tel"
            label="新手机号"
            placeholder="请输入 11 位新手机号"
            maxlength="11"
          />
          <van-field
            v-model="phoneForm.password"
            name="phonePassword"
            type="password"
            label="当前密码"
            placeholder="请输入当前登录密码"
            autocomplete="current-password"
          />
        </div>
        <p v-if="phoneError" class="me-dialog-error" role="alert">{{ phoneError }}</p>
        <div class="me-dialog-actions">
          <van-button
            class="me-dialog-cancel"
            block
            plain
            :disabled="phoneSaving"
            @click="phoneDialogVisible = false"
          >
            取消
          </van-button>
          <van-button
            block
            type="primary"
            :loading="phoneSaving"
            loading-text="提交中..."
            :disabled="phoneSaving"
            @click="savePhone"
          >
            确认更换
          </van-button>
        </div>
      </div>
    </van-popup>

    <!-- 修改密码 -->
    <van-popup
      v-model:show="passwordDialogVisible"
      round
      class="me-dialog"
      :close-on-click-overlay="!passwordSaving"
    >
      <div class="me-dialog-body">
        <h3 class="me-dialog-title">修改密码</h3>
        <div class="me-dialog-fields">
          <van-field
            v-model="passwordForm.oldPassword"
            name="oldPassword"
            type="password"
            label="旧密码"
            placeholder="请输入当前密码"
            autocomplete="current-password"
          />
          <van-field
            v-model="passwordForm.newPassword"
            name="newPassword"
            type="password"
            label="新密码"
            placeholder="请输入新密码（8-64 位）"
            maxlength="64"
            autocomplete="new-password"
          />
          <van-field
            v-model="passwordForm.confirmPassword"
            name="confirmPassword"
            type="password"
            label="确认密码"
            placeholder="请再次输入新密码"
            maxlength="64"
            autocomplete="new-password"
          />
        </div>
        <p v-if="passwordError" class="me-dialog-error" role="alert">{{ passwordError }}</p>
        <div class="me-dialog-actions">
          <van-button
            class="me-dialog-cancel"
            block
            plain
            :disabled="passwordSaving"
            @click="passwordDialogVisible = false"
          >
            取消
          </van-button>
          <van-button
            block
            type="primary"
            :loading="passwordSaving"
            loading-text="提交中..."
            :disabled="passwordSaving"
            @click="savePassword"
          >
            确认修改
          </van-button>
        </div>
      </div>
    </van-popup>

    <!-- 账号注销 -->
    <van-popup
      v-model:show="deactivateVisible"
      round
      class="me-dialog"
      :close-on-click-overlay="!deactivating"
    >
      <div class="me-dialog-body">
        <h3 class="me-dialog-title me-dialog-title-danger">注销账号</h3>
        <p class="me-dialog-warning">
          注销后账号将无法再次登录，您的简历、投递记录、收藏等数据将被删除且不可恢复。
        </p>
        <div class="me-dialog-fields">
          <van-field
            v-model="deactivatePassword"
            name="deactivatePassword"
            type="password"
            label="登录密码"
            placeholder="请输入登录密码以确认注销"
            autocomplete="current-password"
          />
        </div>
        <p v-if="deactivateError" class="me-dialog-error" role="alert">{{ deactivateError }}</p>
        <div class="me-dialog-actions">
          <van-button
            class="me-dialog-cancel"
            block
            plain
            :disabled="deactivating"
            @click="deactivateVisible = false"
          >
            取消
          </van-button>
          <van-button
            block
            type="danger"
            :loading="deactivating"
            loading-text="注销中..."
            :disabled="deactivating"
            @click="confirmDeactivate"
          >
            确认注销
          </van-button>
        </div>
      </div>
    </van-popup>
  </div>
</template>

<style scoped>
.me-page {
  padding-bottom: 24px;
}

.me-profile {
  display: flex;
  align-items: center;
  gap: 16px;
  padding: 24px 20px 12px;
}

.me-avatar-btn {
  position: relative;
  flex-shrink: 0;
  width: 56px;
  height: 56px;
  padding: 0;
  cursor: pointer;
  background: transparent;
  border: none;
  border-radius: var(--zpy-radius-lg);
}

.me-avatar-btn:disabled {
  cursor: default;
  opacity: 0.7;
}

.me-avatar,
.me-avatar-img {
  display: block;
  flex-shrink: 0;
  width: 56px;
  height: 56px;
  border-radius: var(--zpy-radius-lg);
}

.me-avatar {
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 22px;
  font-weight: 600;
  color: var(--zpy-accent);
  background-color: var(--zpy-accent-soft);
  border: 1px solid var(--zpy-accent-line);
}

.me-avatar-img {
  overflow: hidden;
  border: 1px solid var(--zpy-line);
}

.me-avatar-badge {
  position: absolute;
  right: -4px;
  bottom: -4px;
  display: flex;
  align-items: center;
  justify-content: center;
  width: 20px;
  height: 20px;
  font-size: 11px;
  color: #fff;
  background-color: var(--zpy-accent);
  border: 2px solid var(--zpy-paper);
  border-radius: 50%;
}

.me-avatar-input {
  display: none;
}

.me-profile-info {
  flex: 1;
  min-width: 0;
}

.me-name {
  margin: 0;
  overflow: hidden;
  font-size: 20px;
  font-weight: 600;
  line-height: 1.4;
  color: var(--zpy-ink);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.me-role {
  margin: 4px 0 0;
  font-size: 13px;
  color: var(--zpy-ink-3);
}

.me-avatar-edit {
  flex-shrink: 0;
  padding: 4px 8px;
  font-family: inherit;
  font-size: 12px;
  color: var(--zpy-accent);
  cursor: pointer;
  background: transparent;
  border: 1px solid var(--zpy-accent-line);
  border-radius: var(--van-radius-md);
}

.me-avatar-edit:disabled {
  cursor: default;
  opacity: 0.6;
}

.me-avatar-edit:active {
  background-color: var(--zpy-accent-soft);
}

.me-section-title {
  margin: 20px 20px 8px;
  font-weight: 500;
}

.me-cells {
  border: 1px solid var(--zpy-line);
}

.me-cells + .me-cells {
  margin-top: 12px;
}

.me-cells :deep(.van-cell) {
  padding: 14px 20px;
  font-size: 14px;
  color: var(--zpy-ink);
  background-color: var(--zpy-surface);
}

.me-cells :deep(.van-cell::after) {
  right: 20px;
  left: 20px;
  border-color: var(--zpy-line);
}

.me-cells :deep(.van-cell__left-icon) {
  margin-right: 12px;
  font-size: 18px;
  color: var(--zpy-ink-3);
}

.me-cells :deep(.van-cell__title) {
  color: var(--zpy-ink);
}

.me-cells :deep(.van-cell__label) {
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.5;
  color: var(--zpy-ink-3);
}

.me-cells :deep(.van-cell__value) {
  font-size: 13px;
  color: var(--zpy-ink-2);
}

.me-cells :deep(.van-cell__right-icon) {
  font-size: 14px;
  color: var(--zpy-ink-3);
}

.me-pref-error {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.me-error-text {
  font-size: 13px;
  line-height: 1.5;
  color: var(--zpy-danger);
}

.me-actions {
  padding: 24px 16px 0;
}

.me-logout.van-button {
  height: 44px;
  font-size: 14px;
  color: var(--zpy-danger);
  background-color: var(--zpy-surface);
  border-color: var(--zpy-line-strong);
  border-radius: var(--van-radius-md);
}

.me-logout.van-button:active {
  background-color: var(--zpy-danger-soft);
}

.me-danger {
  margin-top: 4px;
}

.me-danger-title {
  color: var(--zpy-danger);
  opacity: 0.75;
}

.me-danger-box {
  margin: 0 16px;
  padding: 14px 16px;
  background-color: var(--zpy-surface-2);
  border: 1px dashed var(--zpy-line-strong);
  border-radius: var(--zpy-radius-lg);
}

.me-danger-desc {
  margin: 0 0 12px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--zpy-ink-3);
}

.me-danger-btn.van-button {
  height: 38px;
  font-size: 13px;
  color: var(--zpy-danger);
  background-color: transparent;
  border-color: rgba(180, 60, 54, 0.28);
  border-radius: var(--van-radius-md);
}

.me-danger-btn.van-button:active {
  background-color: var(--zpy-danger-soft);
}

.me-foot {
  margin: 24px 0 0;
  text-align: center;
}

/* ============================== 弹窗 ============================== */

.me-dialog {
  width: calc(100vw - 56px);
  max-width: 340px;
  overflow: hidden;
}

.me-dialog-body {
  padding: 20px 16px 16px;
}

.me-dialog-title {
  margin: 0 4px 12px;
  font-size: 16px;
  font-weight: 600;
  line-height: 1.4;
  color: var(--zpy-ink);
}

.me-dialog-title-danger {
  color: var(--zpy-danger);
}

.me-dialog-warning {
  margin: 0 4px 10px;
  font-size: 13px;
  line-height: 1.6;
  color: var(--zpy-ink-2);
}

.me-dialog-fields :deep(.van-cell) {
  padding: 12px 4px;
  background-color: transparent;
}

.me-dialog-fields :deep(.van-cell::after) {
  right: 0;
  left: 0;
  border-color: var(--zpy-line);
}

.me-dialog-fields :deep(.van-field__label) {
  width: 4.8em;
  color: var(--zpy-ink-2);
}

.me-dialog-fields :deep(.van-field__control) {
  font-size: 14px;
  color: var(--zpy-ink);
}

.me-dialog-error {
  margin: 12px 4px 0;
  font-size: 13px;
  line-height: 1.5;
  color: var(--zpy-danger);
}

.me-dialog-actions {
  display: flex;
  gap: 10px;
  margin-top: 18px;
}

.me-dialog-actions .van-button {
  height: 40px;
  margin: 0;
  font-size: 14px;
  border-radius: var(--van-radius-md);
}

.me-dialog-cancel.van-button {
  color: var(--zpy-ink-2);
  background-color: var(--zpy-surface);
  border-color: var(--zpy-line-strong);
}

.me-dialog-cancel.van-button:active {
  background-color: var(--zpy-surface-3);
}
</style>
