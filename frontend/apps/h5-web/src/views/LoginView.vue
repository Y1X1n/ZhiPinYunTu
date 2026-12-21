<script setup lang="ts">
import { computed, reactive, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { showToast } from 'vant';
import type { FieldRule, FormInstance } from 'vant';
import { ApiError, clearAuth, login, register, setAuth } from '@zpy/shared';
import type { UserRole } from '@zpy/shared';
import ForgotPasswordPopup from '../components/ForgotPasswordPopup.vue';

/**
 * 登录 / 注册（PRD 8.2，ACC-01 / ACC-02）：
 * - 登录：POST /api/user/auth/login；
 * - 注册：POST /api/user/auth/register（role=SEEKER，注册成功即自动登录）；
 * - 仅 SEEKER 角色可进入应聘端：角色不符时提示「该账号不可登录本端」且不保存 token（ACC-03）；
 * - 忘记密码（M8 ACC-02）：登录态下展示「忘记密码」入口 → ForgotPasswordPopup 弹层流程
 *   （发送验证码 → 重置密码），成功后回到登录并回填手机号（账号为手机号时）。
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
const forgotVisible = ref(false);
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
  mode.value === 'login' ? '手机号登录' : '手机号注册 · 求职者',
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

function openForgotPassword(): void {
  errorMessage.value = '';
  forgotVisible.value = true;
}

/** 找回密码成功：回到登录态；账号为手机号时回填到登录表单 */
function onForgotSuccess(account: string): void {
  mode.value = 'login';
  errorMessage.value = '';
  if (/^1[3-9]\d{9}$/.test(account)) {
    form.phone = account;
  }
  form.password = '';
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
    <!-- 品牌 hero（Moment）：等高线纹理 + 云图坐标环 + 宋体品牌字 + 一句定位 -->
    <header class="login-hero zpy-contour">
      <span class="zpy-mark login-mark" aria-hidden="true"></span>
      <h1 class="login-title zpy-display">智聘云图</h1>
      <p class="login-slogan">AI 驱动的智能招聘平台</p>
    </header>

    <section class="login-card">
      <div class="login-card-head">
        <h2 class="login-card-title">{{ mode === 'login' ? '登录' : '注册' }}</h2>
        <p class="login-card-sub">{{ subtitle }}</p>
      </div>
      <van-form ref="formRef" @submit="onSubmit">
        <van-cell-group>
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
        <div v-if="mode === 'login'" class="h5-login-forgot">
          <button type="button" class="h5-login-forgot-btn" @click="openForgotPassword">
            忘记密码？
          </button>
        </div>
        <div v-if="mode === 'register'" class="h5-login-agreement">
          <van-checkbox v-model="form.agreed" icon-size="16px">
            我已阅读并同意《用户协议》与《隐私政策》
          </van-checkbox>
        </div>
        <div class="h5-login-actions">
          <van-button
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
    </section>

    <p class="login-foot zpy-eyebrow">智聘云图 · 应聘端</p>

    <ForgotPasswordPopup v-model:show="forgotVisible" @success="onForgotSuccess" />
  </div>
</template>

<style scoped>
.h5-login {
  min-height: 100vh;
  padding-bottom: 24px;
  background-color: var(--zpy-paper);
}

.login-hero {
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 56px 24px 32px;
  text-align: center;
  background-color: var(--zpy-paper);
}

.login-mark {
  font-size: 32px;
  color: var(--zpy-accent);
}

.login-title {
  margin: 12px 0 0;
  font-size: 28px;
  line-height: 1.3;
  letter-spacing: 0.12em;
  color: var(--zpy-ink);
}

.login-slogan {
  margin: 8px 0 0;
  font-size: 13px;
  line-height: 1.6;
  color: var(--zpy-ink-2);
  letter-spacing: 0.08em;
}

.login-card {
  margin: 0 16px;
  padding: 20px;
  background-color: var(--zpy-surface);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius-xl);
  box-shadow: var(--zpy-shadow-sm);
}

.login-card-head {
  margin-bottom: 4px;
}

.login-card-title {
  margin: 0;
  font-size: 16px;
  font-weight: 600;
  line-height: 1.4;
  color: var(--zpy-ink);
}

.login-card-sub {
  margin: 4px 0 0;
  font-size: 12px;
  line-height: 1.5;
  color: var(--zpy-ink-3);
}

.login-card :deep(.van-cell-group) {
  background-color: transparent;
}

.login-card :deep(.van-cell) {
  padding: 12px 0;
  background-color: transparent;
}

.login-card :deep(.van-cell::after) {
  right: 0;
  left: 0;
  border-color: var(--zpy-line);
}

.login-card :deep(.van-cell:last-child::after) {
  display: none;
}

.login-card :deep(.van-field__label) {
  width: 5em;
  color: var(--zpy-ink-2);
}

.login-card :deep(.van-field__control) {
  font-size: 14px;
  color: var(--zpy-ink);
}

.h5-login-forgot {
  display: flex;
  justify-content: flex-end;
  padding-top: 10px;
}

.h5-login-forgot-btn {
  padding: 2px 4px;
  font-family: inherit;
  font-size: 13px;
  color: var(--zpy-accent);
  cursor: pointer;
  background: transparent;
  border: none;
}

.h5-login-forgot-btn:active {
  color: var(--zpy-accent-strong);
}

.h5-login-agreement {
  padding-top: 16px;
}

.h5-login-agreement :deep(.van-checkbox__label) {
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.h5-login-actions {
  padding-top: 20px;
}

.h5-login-actions .van-button {
  height: 44px;
  font-size: 15px;
  border-radius: var(--van-radius-md);
}

.h5-login-error {
  margin: 12px 0 0;
  font-size: 13px;
  line-height: 1.5;
  color: var(--zpy-danger);
  text-align: center;
}

.h5-login-switch {
  margin-top: 12px;
  text-align: center;
}

.h5-login-switch-btn {
  padding: 4px 8px;
  font-family: inherit;
  font-size: 13px;
  color: var(--zpy-accent);
  cursor: pointer;
  background: transparent;
  border: none;
}

.h5-login-switch-btn:active {
  color: var(--zpy-accent-strong);
}

.login-foot {
  margin: 24px 0 0;
  text-align: center;
}
</style>
