<script setup lang="ts">
import { computed, reactive, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import type { FormInstance, FormRules } from 'element-plus';
import { ApiError, clearAuth, login, register, setAuth } from '@zpy/shared';
import type { UserRole } from '@zpy/shared';
import ForgotPasswordDialog from '../components/ForgotPasswordDialog.vue';
import { demoBuild as showDemoFill } from '../components/talent/delivery';
import { getTalentContext } from '../api/talentMember';

/**
 * 登录 / 注册（PRD 8.1，ACC-01 / ACC-02）：
 * - 登录：POST /api/user/auth/login；
 * - 注册：POST /api/user/auth/register（role=HR，注册成功即自动登录）；
 * - 仅 HR 角色可进入招聘端：角色不符时提示「该账号不可登录本端」且不保存 token（ACC-03）；
 * - 忘记密码入口（ACC-06 / M8）：打开 ForgotPasswordDialog（验证码找回密码，成功后回填账号）。
 */
const EXPECTED_ROLE: UserRole = 'HR';

const demoAccounts = showDemoFill ? [
  { label: '王人力 · HR管理', phone: '13988000001' },
  { label: '李投行 · 业务主管', phone: '13988000002' },
  { label: '张面试 · 面试官/员工', phone: '13988000003' },
  { label: '赵复核 · 审批人', phone: '13988000004' },
  { label: '陈研究 · 主管兼审批', phone: '13988000005' },
] : [];

function fillDemoAccount(phone: string): void {
  if (!showDemoFill) return;
  form.phone = phone;
  form.password = 'Zpy@123456';
  errorMessage.value = '';
  formRef.value?.clearValidate();
}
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
const forgotVisible = ref(false);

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
  mode.value === 'login' ? '使用手机号登录企业招聘账号' : '注册企业 HR 账号，注册成功即自动登录',
);

const heading = computed(() => (mode.value === 'login' ? '登录招聘端' : '注册招聘端'));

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

/** 打开忘记密码对话框 */
function openForgot(): void {
  errorMessage.value = '';
  forgotVisible.value = true;
}

/** 密码重置成功：若账号为手机号则回填登录表单，清空密码等待重新登录 */
function onResetSuccess(account: string): void {
  if (PHONE_PATTERN.test(account)) {
    form.phone = account;
  }
  form.password = '';
  errorMessage.value = '';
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
    if (!route.query.redirect && mode.value === 'login') {
      try {
        const ctx = await getTalentContext();
        if (ctx && ctx.roles && ctx.roles.length > 0) {
          await router.replace('/talent/dashboard');
          return;
        }
      } catch {
        // 未分配人才角色或人才服务不可用：回退原工作台
      }
    }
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
    <!-- 左品牌区：纸底 + 云图等高线纹理 + 宋体品牌字 -->
    <aside class="login-brand zpy-contour">
      <div class="brand-strip">
        <span class="zpy-mark strip-mark" aria-hidden="true"></span>
        <span class="strip-name zpy-display">智聘云图</span>
        <span class="strip-role">招聘端</span>
      </div>

      <div class="brand-hero">
        <span class="zpy-mark hero-mark" aria-hidden="true"></span>
        <h1 class="brand-title zpy-display">智聘云图</h1>
        <p class="brand-slogan">AI 驱动的智能招聘平台</p>
        <ul class="brand-capabilities">
          <li>
            <span class="cap-index zpy-num">01</span>
            <div class="cap-body">
              <div class="cap-title">AI 职位画像</div>
              <div class="cap-desc">自动生成职位描述与岗位能力维度</div>
            </div>
          </li>
          <li>
            <span class="cap-index zpy-num">02</span>
            <div class="cap-body">
              <div class="cap-title">匹配评分与推荐</div>
              <div class="cap-desc">五维匹配评分，按职位推荐公开简历</div>
            </div>
          </li>
          <li>
            <span class="cap-index zpy-num">03</span>
            <div class="cap-body">
              <div class="cap-title">AI 面试与评估报告</div>
              <div class="cap-desc">邀约作答、逐题评分与录用建议</div>
            </div>
          </li>
        </ul>
      </div>
    </aside>

    <!-- 右侧表单区：登录 / 注册切换与全部校验、接口逻辑保持不变 -->
    <main class="login-main">
      <el-card class="login-card" shadow="never">
        <h2 class="login-heading">{{ heading }}</h2>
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
            <el-button v-if="mode === 'login'" link type="primary" @click="openForgot">
              忘记密码？
            </el-button>
            <span v-if="mode === 'login'" class="login-switch-sep" aria-hidden="true">·</span>
            <el-button link type="primary" @click="switchMode">{{ switchText }}</el-button>
          </div>
        </el-form>
        <div v-if="showDemoFill" style="margin-top: 14px; padding: 12px; border: 1px dashed var(--zpy-line, #d8d2c4); border-radius: 8px;">
          <div style="font-size: 12px; color: var(--zpy-ink-3, #6b675f); margin-bottom: 8px;">演示账号一键填充（虚构演示账号，点击后仍走真实登录）</div>
          <div style="display: flex; flex-wrap: wrap; gap: 6px;">
            <el-button v-for="item in demoAccounts" :key="item.phone" size="small" @click="fillDemoAccount(item.phone)">{{ item.label }}</el-button>
          </div>
        </div>
      </el-card>
    </main>

    <!-- 忘记密码对话框（M8 ACC-06） -->
    <ForgotPasswordDialog
      v-model="forgotVisible"
      :initial-account="form.phone"
      @success="onResetSuccess"
    />
  </div>
</template>

<style scoped>
.login-page {
  display: grid;
  grid-template-columns: minmax(0, 1.08fr) minmax(0, 0.92fr);
  min-height: 100vh;
  background-color: var(--zpy-paper);
}

/* ---------- 左品牌区 ---------- */
.login-brand {
  display: flex;
  flex-direction: column;
  justify-content: center;
  padding: 64px clamp(40px, 6vw, 88px);
  overflow: hidden;
  background-color: var(--zpy-paper);
  border-right: 1px solid var(--zpy-line);
}

.brand-strip {
  display: none;
  align-items: center;
  gap: 10px;
}

.strip-mark {
  font-size: 24px;
  color: var(--zpy-accent);
}

.strip-name {
  font-size: 18px;
  line-height: 1;
  color: var(--zpy-ink);
}

.strip-role {
  padding: 2px 6px;
  font-size: 11px;
  line-height: 1.4;
  color: var(--zpy-ink-3);
  background-color: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius-sm);
}

.brand-hero {
  max-width: 460px;
}

.hero-mark {
  font-size: 44px;
  color: var(--zpy-accent);
}

.brand-title {
  margin: 20px 0 0;
  font-size: 46px;
  line-height: 1.15;
  color: var(--zpy-ink);
  letter-spacing: 0.08em;
}

.brand-slogan {
  margin: 16px 0 0;
  font-size: 15px;
  line-height: 1.6;
  color: var(--zpy-ink-2);
  letter-spacing: 0.02em;
}

.brand-capabilities {
  display: flex;
  flex-direction: column;
  padding: 0;
  margin: 44px 0 0;
  list-style: none;
}

.brand-capabilities li {
  display: flex;
  gap: 14px;
  padding: 14px 0;
  border-top: 1px solid var(--zpy-line);
}

.brand-capabilities li:last-child {
  border-bottom: 1px solid var(--zpy-line);
}

.cap-index {
  flex: none;
  width: 22px;
  font-size: 12px;
  line-height: 1.9;
  color: var(--zpy-accent);
}

.cap-body {
  min-width: 0;
}

.cap-title {
  font-size: 14px;
  font-weight: 500;
  line-height: 1.5;
  color: var(--zpy-ink);
}

.cap-desc {
  margin-top: 2px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--zpy-ink-3);
}

/* ---------- 右表单区 ---------- */
.login-main {
  display: flex;
  flex: 1;
  align-items: center;
  justify-content: center;
  padding: 48px 32px;
  background-color: var(--zpy-surface-2);
}

.login-card {
  width: 100%;
  max-width: 420px;
  box-shadow: var(--zpy-shadow-sm);
}

.login-card :deep(.el-card__body) {
  padding: 24px 24px 20px;
}

.login-heading {
  margin: 0;
  font-size: 20px;
  font-weight: 500;
  line-height: 1.4;
  color: var(--zpy-ink);
}

.login-subtitle {
  margin: 8px 0 24px;
  font-size: 13px;
  line-height: 1.5;
  color: var(--zpy-ink-3);
}

.login-submit {
  width: 100%;
  height: 40px;
  margin-top: 4px;
}

.login-error {
  margin: 12px 0 0;
  font-size: 13px;
  line-height: 1.5;
  color: var(--zpy-danger);
  text-align: center;
}

.login-switch {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 4px;
  margin-top: 12px;
}

.login-switch :deep(.el-button + .el-button) {
  margin-left: 0;
}

.login-switch-sep {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.login-agreement :deep(.el-checkbox__label) {
  font-size: 13px;
  color: var(--zpy-ink-2);
}

/* 窄屏：品牌区收为顶部品牌条 */
@media (max-width: 1023px) {
  .login-page {
    display: flex;
    flex-direction: column;
  }

  .login-brand {
    justify-content: flex-start;
    padding: 20px 24px;
    border-right: none;
    border-bottom: 1px solid var(--zpy-line);
  }

  .brand-strip {
    display: flex;
  }

  .brand-hero {
    display: none;
  }

  .login-main {
    align-items: flex-start;
    padding: 32px 20px 48px;
  }
}
</style>
