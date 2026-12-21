<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref, watch } from 'vue';
import { showToast } from 'vant';
import { resetPassword, sendAuthCode } from '../api';
import { getErrorMessage, toText } from '../utils/format';

/**
 * 找回密码弹层（ACC-02，M8_CONTRACTS §1.3 / §12.3）：
 * 1. 输入账号（手机号或邮箱）→「发送验证码」POST /api/user/auth/code {scene:'RESET_PASSWORD', account}
 *    → 成功提示发送渠道「验证码已发送至邮箱 / 验证码已发送至手机」并开始 60s 倒计时；
 *    失败（21008 邮件未配置 / 21009 短信未配置 / 20008 账号不存在 / 20010 发送频繁等）展示后端 message；
 * 2. 输入验证码 + 新密码 + 确认（前端校验 8–64 位一致）→ POST /api/user/auth/password/reset
 *    → 成功 toast 并通知父组件回到登录。
 */
const props = defineProps<{ show: boolean }>();

const emit = defineEmits<{
  (e: 'update:show', value: boolean): void;
  (e: 'success', account: string): void;
}>();

const PHONE_PATTERN = /^1[3-9]\d{9}$/;
const EMAIL_PATTERN = /^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}$/;
const CODE_PATTERN = /^\d{6}$/;
const DEFAULT_COOLDOWN_SECONDS = 60;

const form = reactive({
  account: '',
  code: '',
  newPassword: '',
  confirmPassword: '',
});

const sendingCode = ref(false);
const submitting = ref(false);
const cooldown = ref(0);
const hintText = ref('');
const errorMessage = ref('');
let timer: ReturnType<typeof setInterval> | null = null;

const visible = computed({
  get: () => props.show,
  set: (value: boolean) => emit('update:show', value),
});

const busy = computed(() => sendingCode.value || submitting.value);

const sendButtonText = computed(() => {
  if (sendingCode.value) {
    return '发送中…';
  }
  if (cooldown.value > 0) {
    return `${cooldown.value}s 后重发`;
  }
  return '发送验证码';
});

function clearTimer(): void {
  if (timer !== null) {
    clearInterval(timer);
    timer = null;
  }
}

function resetState(): void {
  clearTimer();
  cooldown.value = 0;
  form.account = '';
  form.code = '';
  form.newPassword = '';
  form.confirmPassword = '';
  hintText.value = '';
  errorMessage.value = '';
  sendingCode.value = false;
  submitting.value = false;
}

watch(
  () => props.show,
  (value) => {
    if (value) {
      resetState();
    } else {
      clearTimer();
    }
  },
);

onBeforeUnmount(() => {
  clearTimer();
});

function validateAccount(): string {
  const account = form.account.trim();
  if (!account) {
    return '请输入手机号或邮箱';
  }
  if (!PHONE_PATTERN.test(account) && !EMAIL_PATTERN.test(account)) {
    return '请输入正确的手机号或邮箱';
  }
  return '';
}

function startCooldown(seconds: unknown): void {
  clearTimer();
  const total =
    typeof seconds === 'number' && Number.isFinite(seconds) && seconds > 0
      ? Math.ceil(seconds)
      : DEFAULT_COOLDOWN_SECONDS;
  cooldown.value = total;
  timer = setInterval(() => {
    cooldown.value -= 1;
    if (cooldown.value <= 0) {
      cooldown.value = 0;
      clearTimer();
    }
  }, 1000);
}

async function onSendCode(): Promise<void> {
  if (sendingCode.value || cooldown.value > 0) {
    return;
  }
  errorMessage.value = '';
  const invalid = validateAccount();
  if (invalid) {
    errorMessage.value = invalid;
    return;
  }
  sendingCode.value = true;
  try {
    const result = await sendAuthCode({
      scene: 'RESET_PASSWORD',
      account: form.account.trim(),
    });
    const channel = toText(result?.channel).toUpperCase();
    hintText.value = channel === 'EMAIL' ? '验证码已发送至邮箱' : '验证码已发送至手机';
    showToast(hintText.value);
    startCooldown(result?.cooldownSeconds);
  } catch (err) {
    hintText.value = '';
    errorMessage.value = getErrorMessage(err, '验证码发送失败，请稍后重试');
  } finally {
    sendingCode.value = false;
  }
}

async function onSubmit(): Promise<void> {
  if (submitting.value) {
    return;
  }
  errorMessage.value = '';
  const accountInvalid = validateAccount();
  if (accountInvalid) {
    errorMessage.value = accountInvalid;
    return;
  }
  const code = form.code.trim();
  if (!CODE_PATTERN.test(code)) {
    errorMessage.value = '请输入 6 位数字验证码';
    return;
  }
  if (form.newPassword.length < 8 || form.newPassword.length > 64) {
    errorMessage.value = '新密码长度需为 8-64 位';
    return;
  }
  if (form.newPassword !== form.confirmPassword) {
    errorMessage.value = '两次输入的密码不一致';
    return;
  }
  submitting.value = true;
  try {
    const account = form.account.trim();
    await resetPassword({ account, code, newPassword: form.newPassword });
    showToast('密码重置成功，请使用新密码登录');
    emit('success', account);
    emit('update:show', false);
  } catch (err) {
    errorMessage.value = getErrorMessage(err, '密码重置失败，请稍后重试');
  } finally {
    submitting.value = false;
  }
}
</script>

<template>
  <van-action-sheet
    v-model:show="visible"
    title="找回密码"
    cancel-text="取消"
    round
    safe-area-inset-bottom
    :close-on-click-overlay="!busy"
  >
    <div class="forgot-sheet">
      <p class="forgot-desc">输入注册时的手机号或邮箱，通过验证码重置登录密码</p>
      <van-cell-group class="forgot-fields">
        <van-field
          v-model="form.account"
          name="account"
          label="账号"
          placeholder="请输入手机号或邮箱"
          maxlength="100"
          clearable
          autocomplete="username"
        />
        <van-field
          v-model="form.code"
          name="code"
          type="digit"
          label="验证码"
          placeholder="请输入 6 位验证码"
          maxlength="6"
          autocomplete="one-time-code"
        >
          <template #button>
            <van-button
              class="forgot-code-btn"
              size="small"
              type="primary"
              plain
              :loading="sendingCode"
              :disabled="sendingCode || cooldown > 0"
              @click="onSendCode"
            >
              {{ sendButtonText }}
            </van-button>
          </template>
        </van-field>
        <van-field
          v-model="form.newPassword"
          name="newPassword"
          type="password"
          label="新密码"
          placeholder="请输入新密码（8-64 位）"
          maxlength="64"
          autocomplete="new-password"
        />
        <van-field
          v-model="form.confirmPassword"
          name="confirmPassword"
          type="password"
          label="确认密码"
          placeholder="请再次输入新密码"
          maxlength="64"
          autocomplete="new-password"
        />
      </van-cell-group>
      <p v-if="hintText" class="forgot-hint" role="status">{{ hintText }}</p>
      <p v-if="errorMessage" class="forgot-error" role="alert">{{ errorMessage }}</p>
      <div class="forgot-actions">
        <van-button
          block
          type="primary"
          :loading="submitting"
          loading-text="提交中..."
          :disabled="submitting"
          @click="onSubmit"
        >
          重置密码
        </van-button>
      </div>
    </div>
  </van-action-sheet>
</template>

<style scoped>
.forgot-sheet {
  padding: 4px 16px 20px;
}

.forgot-desc {
  margin: 0 4px 10px;
  font-size: 13px;
  line-height: 1.6;
  color: var(--zpy-ink-3);
}

.forgot-fields :deep(.van-cell) {
  padding: 12px 4px;
  background-color: transparent;
}

.forgot-fields :deep(.van-cell::after) {
  right: 0;
  left: 0;
  border-color: var(--zpy-line);
}

.forgot-fields :deep(.van-field__label) {
  width: 4.5em;
  color: var(--zpy-ink-2);
}

.forgot-fields :deep(.van-field__control) {
  font-size: 14px;
  color: var(--zpy-ink);
}

.forgot-code-btn.van-button {
  height: 30px;
  margin-left: 0;
  padding: 0 10px;
  font-size: 12px;
  border-radius: var(--van-radius-md);
}

.forgot-hint {
  margin: 12px 4px 0;
  font-size: 13px;
  line-height: 1.5;
  color: var(--zpy-success);
}

.forgot-error {
  margin: 12px 4px 0;
  font-size: 13px;
  line-height: 1.5;
  color: var(--zpy-danger);
}

.forgot-actions {
  margin-top: 18px;
}

.forgot-actions .van-button {
  height: 44px;
  font-size: 15px;
  border-radius: var(--van-radius-md);
}
</style>
