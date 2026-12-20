<script setup lang="ts">
import { reactive, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import type { FormInstance, FormRules } from 'element-plus';
import { ApiError, clearAuth, login, setAuth } from '@zpy/shared';
import type { UserRole } from '@zpy/shared';

/**
 * 管理员登录（PRD 8.3，ACC-02 / ACC-03）：
 * - 登录：POST /api/user/auth/login（管理端不提供注册入口）；
 * - 仅 ADMIN 角色可进入管理端：角色不符时提示「该账号不可登录本端」且不保存 token。
 */
const EXPECTED_ROLE: UserRole = 'ADMIN';
const HOME_PATH = '/admin/dashboard';
const LOGIN_PATH = '/admin/login';

const route = useRoute();
const router = useRouter();

const submitting = ref(false);
const errorMessage = ref('');
const formRef = ref<FormInstance>();

const form = reactive({
  phone: '',
  password: '',
});

const rules: FormRules = {
  phone: [
    { required: true, message: '请输入手机号', trigger: 'blur' },
    { pattern: /^1[3-9]\d{9}$/, message: '请输入正确的 11 位手机号', trigger: 'blur' },
  ],
  password: [
    { required: true, message: '请输入密码', trigger: 'blur' },
    { min: 8, message: '密码至少 8 位', trigger: 'blur' },
  ],
};

/** 登录成功后的跳转目标：仅接受管理端站内相对路径（优先使用守卫带过来的 redirect） */
function resolveRedirect(): string {
  const raw = route.query.redirect;
  const isAdminPath =
    typeof raw === 'string' &&
    (raw === '/admin' || raw.startsWith('/admin/') || raw.startsWith('/admin?'));
  if (
    isAdminPath &&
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
    const result = await login(form.phone.trim(), form.password);

    if (result.user.role !== EXPECTED_ROLE) {
      // 角色与本端不匹配：不保存 token，并清掉可能残留的本地凭据
      clearAuth();
      showError('该账号不可登录本端');
      return;
    }

    setAuth(result.token, result.user);
    ElMessage.success('登录成功');
    await router.replace(resolveRedirect());
  } catch (err) {
    showError(err instanceof ApiError ? err.message : '登录失败，请检查网络后重试');
  } finally {
    submitting.value = false;
  }
}
</script>

<template>
  <div class="login-page">
    <el-card class="login-card" shadow="never">
      <h1 class="login-title">智聘云图 · 管理端</h1>
      <p class="login-subtitle">管理员登录（ACC-02、ACC-03）</p>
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
        <el-form-item label="密码" prop="password">
          <el-input
            v-model="form.password"
            type="password"
            placeholder="请输入密码"
            show-password
            autocomplete="current-password"
          />
        </el-form-item>
        <el-button type="primary" native-type="submit" class="login-submit" :loading="submitting">
          登录
        </el-button>
        <p v-if="errorMessage" class="login-error" role="alert">{{ errorMessage }}</p>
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
</style>
