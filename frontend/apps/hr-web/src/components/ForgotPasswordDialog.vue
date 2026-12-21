<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue';
import { ElMessage } from 'element-plus';
import { resetPassword, sendAuthCode } from '../api';
import { getErrorMessage } from '../utils/format';

/**
 * 忘记密码（ACC-02 / ACC-06，见 docs/M8_CONTRACTS.md §1.3、§12.2）：
 * 1. 输入账号（手机号或邮箱）→ POST /api/user/auth/code {scene:"RESET_PASSWORD", account}
 *    → 成功提示「验证码已发送至邮箱/短信」并 60s 倒计时；错误展示后端 message
 *    （如 21008/21009 通道未配置、20008 账号不存在、20010 发送过于频繁）；
 * 2. 验证码 + 新密码 + 确认新密码（前端校验 8-64 位且两次一致）
 *    → POST /api/user/auth/password/reset {account, code, newPassword} → 成功提示 + 关闭并回填账号。
 */
const PHONE_PATTERN = /^1[3-9]\d{9}$/;
const EMAIL_PATTERN = /^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}$/;

const props = defineProps<{
  modelValue: boolean;
  initialAccount?: string;
}>();

const emit = defineEmits<{
  (e: 'update:modelValue', value: boolean): void;
  (e: 'success', account: string): void;
}>();

const visible = computed({
  get: () => props.modelValue,
  set: (value: boolean) => emit('update:modelValue', value),
});

const account = ref('');
const code = ref('');
const newPassword = ref('');
const confirmPassword = ref('');
const formError = ref('');
const sentChannel = ref<'EMAIL' | 'SMS' | null>(null);
const sentExpiresMinutes = ref(10);
const sendingCode = ref(false);
const resetting = ref(false);
const cooldown = ref(0);
let cooldownTimer: number | null = null;

const channelText = computed(() => (sentChannel.value === 'EMAIL' ? '邮箱' : '短信'));

const sentMessage = computed(() => {
  if (!sentChannel.value) {
    return '';
  }
  return `验证码已发送至${channelText.value}，${sentExpiresMinutes.value} 分钟内有效`;
});

function stopCooldown(): void {
  if (cooldownTimer !== null) {
    window.clearInterval(cooldownTimer);
    cooldownTimer = null;
  }
}

function startCooldown(seconds: number): void {
  stopCooldown();
  const total = Number.isFinite(seconds) && seconds > 0 ? Math.floor(seconds) : 60;
  cooldown.value = total;
  cooldownTimer = window.setInterval(() => {
    cooldown.value -= 1;
    if (cooldown.value <= 0) {
      cooldown.value = 0;
      stopCooldown();
    }
  }, 1000);
}

function resetState(): void {
  stopCooldown();
  cooldown.value = 0;
  code.value = '';
  newPassword.value = '';
  confirmPassword.value = '';
  formError.value = '';
  sentChannel.value = null;
  sentExpiresMinutes.value = 10;
  sendingCode.value = false;
  resetting.value = false;
}

watch(
  () => props.modelValue,
  (open) => {
    if (open) {
      resetState();
      account.value = (props.initialAccount ?? '').trim();
    } else {
      stopCooldown();
    }
  },
);

onBeforeUnmount(stopCooldown);

function onAccountInput(): void {
  formError.value = '';
  if (sentChannel.value) {
    // 账号已修改：旧的发送渠道提示不再适用
    sentChannel.value = null;
  }
}

function onCodeInput(value: string): void {
  formError.value = '';
  code.value = value.replace(/\D/g, '').slice(0, 6);
}

function validateAccount(raw: string): string {
  const value = raw.trim();
  if (!value) {
    return '请输入手机号或邮箱';
  }
  if (value.length > 100) {
    return '账号长度不能超过 100 个字符';
  }
  if (value.includes('@')) {
    if (!EMAIL_PATTERN.test(value)) {
      return '请输入正确的邮箱地址';
    }
  } else if (!PHONE_PATTERN.test(value)) {
    return '请输入正确的 11 位手机号';
  }
  return '';
}

async function onSendCode(): Promise<void> {
  if (sendingCode.value || cooldown.value > 0) {
    return;
  }
  const accountError = validateAccount(account.value);
  if (accountError) {
    formError.value = accountError;
    return;
  }
  formError.value = '';
  sendingCode.value = true;
  try {
    const result = await sendAuthCode({
      scene: 'RESET_PASSWORD',
      account: account.value.trim(),
    });
    const channel: 'EMAIL' | 'SMS' = result?.channel === 'EMAIL' ? 'EMAIL' : 'SMS';
    sentChannel.value = channel;
    const expires = Number(result?.expiresInSeconds);
    sentExpiresMinutes.value =
      Number.isFinite(expires) && expires > 0 ? Math.max(1, Math.round(expires / 60)) : 10;
    const cooldownSeconds = Number(result?.cooldownSeconds);
    startCooldown(
      Number.isFinite(cooldownSeconds) && cooldownSeconds > 0
        ? Math.round(cooldownSeconds)
        : 60,
    );
    ElMessage.success(`验证码已发送至${channel === 'EMAIL' ? '邮箱' : '短信'}`);
  } catch (err) {
    // 21008 / 21009 通道未配置、20008 账号不存在、20010 发送过于频繁等：直接展示后端 message
    formError.value = getErrorMessage(err, '验证码发送失败，请稍后重试');
    ElMessage.error(formError.value);
  } finally {
    sendingCode.value = false;
  }
}

async function onReset(): Promise<void> {
  if (resetting.value) {
    return;
  }
  const accountError = validateAccount(account.value);
  if (accountError) {
    formError.value = accountError;
    return;
  }
  const codeValue = code.value.trim();
  if (!codeValue) {
    formError.value = '请输入验证码';
    return;
  }
  if (!/^\d{6}$/.test(codeValue)) {
    formError.value = '请输入 6 位数字验证码';
    return;
  }
  if (newPassword.value.length < 8 || newPassword.value.length > 64) {
    formError.value = '新密码长度需为 8-64 位';
    return;
  }
  if (newPassword.value !== confirmPassword.value) {
    formError.value = '两次输入的新密码不一致';
    return;
  }
  formError.value = '';
  resetting.value = true;
  const normalizedAccount = account.value.trim();
  try {
    await resetPassword({
      account: normalizedAccount,
      code: codeValue,
      newPassword: newPassword.value,
    });
    ElMessage.success('密码重置成功，请使用新密码登录');
    emit('success', normalizedAccount);
    visible.value = false;
    resetState();
  } catch (err) {
    // 20009 验证码错误或已过期、20008 账号不存在、10002 新密码不合法等：展示后端 message
    formError.value = getErrorMessage(err, '密码重置失败，请稍后重试');
    ElMessage.error(formError.value);
  } finally {
    resetting.value = false;
  }
}
</script>

<template>
  <el-dialog
    v-model="visible"
    title="忘记密码"
    width="440px"
    append-to-body
    :close-on-click-modal="false"
    :close-on-press-escape="!sendingCode && !resetting"
    :show-close="!sendingCode && !resetting"
  >
    <div class="forgot-dialog">
      <p class="forgot-tip">输入注册手机号或绑定的邮箱，验证身份后即可重置登录密码。</p>
      <el-form label-position="top" @submit.prevent="onReset">
        <el-form-item label="账号">
          <div class="account-row">
            <el-input
              v-model="account"
              placeholder="请输入手机号或邮箱"
              maxlength="100"
              clearable
              autocomplete="username"
              @input="onAccountInput"
            />
            <el-button
              type="primary"
              plain
              class="send-code-btn"
              :loading="sendingCode"
              :disabled="cooldown > 0 || resetting"
              @click="onSendCode"
            >
              {{ cooldown > 0 ? `${cooldown}s 后重发` : '发送验证码' }}
            </el-button>
          </div>
        </el-form-item>
        <p v-if="sentMessage" class="forgot-sent">{{ sentMessage }}</p>
        <el-form-item label="验证码">
          <el-input
            v-model="code"
            placeholder="请输入 6 位验证码"
            maxlength="6"
            inputmode="numeric"
            autocomplete="one-time-code"
            @input="onCodeInput"
          />
        </el-form-item>
        <el-form-item label="新密码">
          <el-input
            v-model="newPassword"
            type="password"
            show-password
            placeholder="8-64 位新密码"
            maxlength="64"
            autocomplete="new-password"
          />
        </el-form-item>
        <el-form-item label="确认新密码">
          <el-input
            v-model="confirmPassword"
            type="password"
            show-password
            placeholder="请再次输入新密码"
            maxlength="64"
            autocomplete="new-password"
          />
        </el-form-item>
        <p v-if="formError" class="forgot-error" role="alert">{{ formError }}</p>
      </el-form>
    </div>
    <template #footer>
      <el-button :disabled="sendingCode || resetting" @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="resetting" :disabled="sendingCode" @click="onReset">
        重置密码
      </el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.forgot-dialog {
  padding: 0 2px;
}

.forgot-tip {
  margin: 0 0 16px;
  font-size: 13px;
  line-height: 1.7;
  color: var(--zpy-ink-2);
}

.account-row {
  display: flex;
  gap: 10px;
  width: 100%;
}

.account-row :deep(.el-input) {
  flex: 1;
  min-width: 0;
}

.send-code-btn {
  flex: none;
  width: 112px;
}

.forgot-sent {
  padding: 8px 12px;
  margin: -6px 0 14px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--zpy-success);
  background-color: var(--zpy-success-soft);
  border: 1px solid rgba(46, 125, 91, 0.22);
  border-radius: var(--zpy-radius-sm);
}

.forgot-error {
  margin: 2px 0 0;
  font-size: 13px;
  line-height: 1.6;
  color: var(--zpy-danger);
}
</style>
