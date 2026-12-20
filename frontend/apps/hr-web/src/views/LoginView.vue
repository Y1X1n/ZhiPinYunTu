<script setup lang="ts">
import { computed, reactive, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import type { FormInstance, FormRules } from 'element-plus';
import { ApiError, clearAuth, login, register, setAuth } from '@zpy/shared';
import type { UserRole } from '@zpy/shared';

/**
 * 登录 / 注册（PRD 8.1，ACC-01 / ACC-02）：
 * - 登录：POST /api/user/auth/login；
 * - 注册：POST /api/user/auth/register（role=HR，注册成功即自动登录）；
 * - 仅 HR 角色可进入招聘端：角色不符时提示「该账号不可登录本端」且不保存 token（ACC-03）。
 */
const EXPECTED_ROLE: UserRole = 'HR';
const HOME_PATH = '/dashboard';
const LOGIN_PATH = '/login';
const PHONE_PATTERN = /^1[3-9]\d{9}$/;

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

const rules = computed<FormRules>(() => {
  const base: FormRules = {
    phone: [
      { required: true, message: '请输入手机号', trigger: 'blur' },
      { pattern: PHONE_PATTERN, message: '请输入正确的 11 位手机号', trigger: 'blur' },
    ],
    password: [
      { required: true, message: '请输入密码', trigger: 'blur' },
      { min: 8, message: '密码至少 8 位', trigger: 'blur' },
    ],
  };
  if (mode.value === 'login') {
    return base;
  }
  return {
    ...base,
    nickname: [
      { required: true, message: '请输入昵称', trigger: 'blur' },
      { min: 2, max: 20, message: '昵称长度为 2-20 个字符', trigger: 'blur' },
    ],
    confirmPassword: [
      { required: true, message: '请再次输入密码', trigger: 'blur' },
      {
        validator: (_rule, value, callback) => {
          if (value !== form.password) {
            callback(new Error('两次输入的密码不一致'));
          } else {
            callback();
          }
        },
        trigger: 'blur',
      },
    ],
    agreed: [
      {
        validator: (_rule, value, callback) => {
          if (value === true) {
            callback();
          } else {
            callback(new Error('请先阅读并同意用户协议与隐私政策'));
          }
        },
        trigger: 'change',
      },
    ],
  };
});

const subtitle = computed(() =>
  mode.value === 'login' ? '企业 HR 登录（ACC-01、ACC-02）' : '企业 HR 注册（ACC-01）',
);

const submitText = computed(() => (mode.value === 'login' ? '登录' : '注册并登录'));

const switchText = computed(() =>
  mode.value === 'login' ? '还没有账号？立即注册' : '已有账号？去登录',
);

/** 登录成功后的跳转目标：仅接受站内相对路径（优先使用守卫带过来的 redirect） */
function resolveRedirect(): string {
  const raw = route.query.redirect;
  if (
    typeof raw === 'string' &&
    raw.startsWith('/') &&
    !raw.startsWith('//') &&
    raw !== LOGIN_PATH &&
    !raw.startsWith(`${LOGIN_PATH}?`) &&
    !raw.startsWith(`${LOGIN_PATH}/`)
  ) {
    return raw;
  }
  return HOME_PATH;
}

function switchMode(): void {
  mode.value = mode.value === 'login' ? 'register' : 'login';
  errorMessage.value = '';
  form.confirmPassword = '';
  form.agreed = false;
  formRef.value?.clearValidate();
}

function showError(message: string): void {
  errorMessage.value = message;
  ElMessage.error(message);
}

async function onSubmit(): Promise<void> {
  if (submitting.value) {
    return;
  }
  errorMessage.value = '';

  const formEl = formRef.value;
  if (!formEl) {
    return;
  }
  try {
    await formEl.validate();
  } catch {
    // 表单校验未通过：错误信息由各 el-form-item 内联展示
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
            role: 'HR',
          });

    if (result.user.role !== EXPECTED_ROLE) {
      // 角色与本端不匹配：不保存 token，并清掉可能残留的本地凭据
      clearAuth();
      showError('该账号不可登录本端');
      return;
    }

    setAuth(result.token, result.user);
    ElMessage.success(mode.value === 'login' ? '登录成功' : '注册成功');
    await router.replace(resolveRedirect());
  } catch (err) {
    showError(err instanceof ApiError ? err.message : '操作失败，请检查网络后重试');
  } finally {
    submitting.value = false;
  }
}
</script>

<template>
  <div class="login-page">
    <el-card class="login-card" shadow="never">
      <h1 class="login-title">智聘云图 · 招聘端</h1>
      <p class="login-subtitle">{{ subtitle }}</p>
      <el-form
        ref="formRef"
        :model="form"
        :rules="rules"
        label-position="top"
        @submit.prevent="onSubmit"
      >
        <el-form-item label="手机号" prop="phone">
          <el-input
            v-model="form.phone"
            placeholder="请输入手机号"
            maxlength="11"
            autocomplete="tel"
          />
        </el-form-item>
        <el-form-item v-if="mode === 'register'" label="昵称" prop="nickname">
          <el-input
            v-model="form.nickname"
            placeholder="请输入昵称（2-20 个字符）"
            maxlength="20"
            autocomplete="nickname"
          />
        </el-form-item>
        <el-form-item label="密码" prop="password">
          <el-input
            v-model="form.password"
            type="password"
            placeholder="请输入密码（至少 8 位）"
            show-password
            :autocomplete="mode === 'login' ? 'current-password' : 'new-password'"
          />
        </el-form-item>
        <el-form-item v-if="mode === 'register'" label="确认密码" prop="confirmPassword">
          <el-input
            v-model="form.confirmPassword"
            type="password"
            placeholder="请再次输入密码"
            show-password
            autocomplete="new-password"
          />
        </el-form-item>
        <el-form-item v-if="mode === 'register'" prop="agreed" class="login-agreement">
          <el-checkbox v-model="form.agreed">我已阅读并同意《用户协议》与《隐私政策》</el-checkbox>
        </el-form-item>
        <el-button type="primary" native-type="submit" class="login-submit" :loading="submitting">
          {{ submitText }}
        </el-button>
        <p v-if="errorMessage" class="login-error" role="alert">{{ errorMessage }}</p>
        <div class="login-switch">
          <el-button link type="primary" @click="switchMode">{{ switchText }}</el-button>
        </div>
      </el-form>
    </el-card>
  </div>
</template>

<style scoped>
.login-page {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 100vh;
  padding: 24px;
  background: linear-gradient(180deg, #eef3ff 0%, #f5f7fa 100%);
}

.login-card {
  width: 100%;
  max-width: 400px;
  padding: 12px 8px;
}

.login-title {
  margin: 0 0 8px;
  font-size: 22px;
  font-weight: 600;
  color: #1f2d3d;
  text-align: center;
}

.login-subtitle {
  margin: 0 0 24px;
  font-size: 13px;
  color: #909399;
  text-align: center;
}

.login-submit {
  width: 100%;
  margin-top: 8px;
}

.login-error {
  margin: 12px 0 0;
  font-size: 13px;
  color: #f56c6c;
  text-align: center;
}

.login-switch {
  margin-top: 8px;
  text-align: center;
}

.login-agreement :deep(.el-checkbox__label) {
  font-size: 13px;
  color: #606266;
}
</style>
