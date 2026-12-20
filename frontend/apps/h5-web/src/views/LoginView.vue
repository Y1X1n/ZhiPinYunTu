<script setup lang="ts">
import { computed, reactive, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { showToast } from 'vant';
import type { FieldRule, FormInstance } from 'vant';
import { ApiError, clearAuth, login, register, setAuth } from '@zpy/shared';
import type { UserRole } from '@zpy/shared';

/**
 * 登录 / 注册（PRD 8.2，ACC-01 / ACC-02）：
 * - 登录：POST /api/user/auth/login；
 * - 注册：POST /api/user/auth/register（role=SEEKER，注册成功即自动登录）；
 * - 仅 SEEKER 角色可进入应聘端：角色不符时提示「该账号不可登录本端」且不保存 token（ACC-03）。
 */
const EXPECTED_ROLE: UserRole = 'SEEKER';
const HOME_PATH = '/h5';
const LOGIN_PATH = '/h5/login';

type Mode = 'login' | 'register';

const route = useRoute();
const router = useRouter();

const mode = ref<Mode>('login');
const submitting = ref(false);
const errorMessage = ref('');
const formRef = ref<FormInstance>();

const form = reactive({
  phone: '',
  password: '',
  nickname: '',
  confirmPassword: '',
  agreed: false,
});

const phoneRules: FieldRule[] = [
  { required: true, message: '请输入手机号' },
  { pattern: /^1[3-9]\d{9}$/, message: '请输入正确的 11 位手机号' },
];

const passwordRules: FieldRule[] = [
  { required: true, message: '请输入密码' },
  {
    validator: (value: unknown) => typeof value === 'string' && value.length >= 8,
    message: '密码至少 8 位',
  },
];

const nicknameRules: FieldRule[] = [
  { required: true, message: '请输入昵称' },
  {
    validator: (value: unknown) => {
      const text = typeof value === 'string' ? value.trim() : '';
      return text.length >= 2 && text.length <= 20;
    },
    message: '昵称长度为 2-20 个字符',
  },
];

const confirmRules: FieldRule[] = [
  { required: true, message: '请再次输入密码' },
  {
    validator: (value: unknown) => value === form.password,
    message: '两次输入的密码不一致',
  },
];

const subtitle = computed(() =>
  mode.value === 'login' ? '手机号登录（ACC-01、ACC-02）' : '手机号注册 · 求职者（ACC-01）',
);

const submitText = computed(() => (mode.value === 'login' ? '登录' : '注册并登录'));

const switchText = computed(() =>
  mode.value === 'login' ? '没有账号？注册账号' : '已有账号？去登录',
);

/** 登录成功后的跳转目标：仅接受应聘端站内相对路径（优先使用守卫带过来的 redirect） */
function resolveRedirect(): string {
  const raw = route.query.redirect;
  const isH5Path =
    typeof raw === 'string' &&
    (raw === '/h5' || raw.startsWith('/h5/') || raw.startsWith('/h5?'));
  if (
    isH5Path &&
    raw !== LOGIN_PATH &&
    !raw.startsWith(`${LOGIN_PATH}?`) &&
    !raw.startsWith(`${LOGIN_PATH}/`)
  ) {
    return raw;
  }
  return HOME_PATH;
}

function showError(message: string): void {
  errorMessage.value = message;
  showToast(message);
}

function switchMode(): void {
  mode.value = mode.value === 'login' ? 'register' : 'login';
  errorMessage.value = '';
  form.confirmPassword = '';
  form.agreed = false;
  formRef.value?.resetValidation();
}

async function onSubmit(): Promise<void> {
  if (submitting.value) {
    return;
  }
  errorMessage.value = '';

  if (mode.value === 'register' && !form.agreed) {
    showError('请先阅读并同意用户协议与隐私政策');
    return;
  }

  submitting.value = true;
  try {
    const phone = form.phone.trim();
    const result =
      mode.value === 'login'
        ? await login(phone, form.password)
        : await register({
            phone,
            password: form.password,
            nickname: form.nickname.trim(),
            role: 'SEEKER',
          });

    if (result.user.role !== EXPECTED_ROLE) {
      // 角色与本端不匹配：不保存 token，并清掉可能残留的本地凭据
      clearAuth();
      showError('该账号不可登录本端');
      return;
    }

    setAuth(result.token, result.user);
    showToast(mode.value === 'login' ? '登录成功' : '注册成功');
    await router.replace(resolveRedirect());
  } catch (err) {
    showError(err instanceof ApiError ? err.message : '操作失败，请检查网络后重试');
  } finally {
    submitting.value = false;
  }
}
</script>

<template>
  <div class="h5-login">
    <div class="h5-login-header">
      <h1 class="h5-login-title">智聘云图</h1>
      <p class="h5-login-subtitle">{{ subtitle }}</p>
    </div>
    <van-form ref="formRef" @submit="onSubmit">
      <van-cell-group inset>
        <van-field
          v-model="form.phone"
          name="phone"
          type="tel"
          label="手机号"
          placeholder="请输入手机号"
          maxlength="11"
          autocomplete="tel"
          :rules="phoneRules"
        />
        <van-field
          v-if="mode === 'register'"
          v-model="form.nickname"
          name="nickname"
          label="昵称"
          placeholder="请输入昵称（2-20 个字符）"
          maxlength="20"
          :rules="nicknameRules"
        />
        <van-field
          v-model="form.password"
          name="password"
          type="password"
          label="密码"
          placeholder="请输入密码（至少 8 位）"
          :autocomplete="mode === 'login' ? 'current-password' : 'new-password'"
          :rules="passwordRules"
        />
        <van-field
          v-if="mode === 'register'"
          v-model="form.confirmPassword"
          name="confirmPassword"
          type="password"
          label="确认密码"
          placeholder="请再次输入密码"
          autocomplete="new-password"
          :rules="confirmRules"
        />
      </van-cell-group>
      <div v-if="mode === 'register'" class="h5-login-agreement">
        <van-checkbox v-model="form.agreed" icon-size="16px">
          我已阅读并同意《用户协议》与《隐私政策》
        </van-checkbox>
      </div>
      <div class="h5-login-actions">
        <van-button
          round
          block
          type="primary"
          native-type="submit"
          :loading="submitting"
          loading-text="提交中..."
        >
          {{ submitText }}
        </van-button>
        <p v-if="errorMessage" class="h5-login-error" role="alert">{{ errorMessage }}</p>
        <div class="h5-login-switch">
          <button type="button" class="h5-login-switch-btn" @click="switchMode">
            {{ switchText }}
          </button>
        </div>
      </div>
    </van-form>
  </div>
</template>

<style scoped>
.h5-login {
  min-height: 100vh;
  padding-top: 64px;
}

.h5-login-header {
  padding: 0 24px 24px;
  text-align: center;
}

.h5-login-title {
  margin: 0 0 8px;
  font-size: 24px;
  font-weight: 600;
  color: #323233;
}

.h5-login-subtitle {
  margin: 0;
  font-size: 13px;
  color: #969799;
}

.h5-login-agreement {
  padding: 16px 24px 0;
}

.h5-login-agreement :deep(.van-checkbox__label) {
  font-size: 12px;
  color: #646566;
}

.h5-login-actions {
  padding: 24px 16px 0;
}

.h5-login-error {
  margin: 12px 0 0;
  font-size: 13px;
  color: #ee0a24;
  text-align: center;
}

.h5-login-switch {
  margin-top: 12px;
  text-align: center;
}

.h5-login-switch-btn {
  padding: 4px 8px;
  font-size: 13px;
  color: #1989fa;
  background: transparent;
  border: none;
  cursor: pointer;
}
</style>
