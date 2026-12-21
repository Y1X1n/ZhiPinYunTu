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
    <aside class="login-brand zpy-contour">
      <div class="brand-inner">
        <div class="brand-lockup">
          <span class="zpy-mark brand-mark" aria-hidden="true" />
          <span class="brand-name zpy-display">智聘云图</span>
          <span class="brand-tag">管理端</span>
        </div>
        <p class="brand-statement">平台审核、内容风控与运营数据</p>
        <ul class="brand-notes">
          <li>
            <span class="note-label">认证审核</span>
            <span class="note-text">企业资质与招聘会报名逐项核验</span>
          </li>
          <li>
            <span class="note-label">内容风控</span>
            <span class="note-text">职位信息风险识别与人工复核</span>
          </li>
          <li>
            <span class="note-label">运营数据</span>
            <span class="note-text">核心指标趋势与 AI 运营分析</span>
          </li>
        </ul>
      </div>
      <div class="brand-foot zpy-eyebrow">智聘云图 · AI 驱动的智能招聘平台</div>
    </aside>

    <main class="login-form-panel">
      <div class="login-card zpy-card">
        <div class="login-head">
          <span class="zpy-eyebrow">管理端登录</span>
          <h1 class="login-title zpy-display">管理员登录</h1>
          <p class="login-subtitle">仅管理员账号可进入管理端，登录后用于审核、风控与运营操作</p>
        </div>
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
      </div>
    </main>
  </div>
</template>

<style scoped>
.login-page {
  display: grid;
  grid-template-columns: minmax(0, 1.08fr) minmax(440px, 0.92fr);
  min-height: 100vh;
  background-color: var(--zpy-paper);
}

/* 左侧品牌区（Moment）：等高线纹理 + 宋体品牌字 + 定位句 + 三条安静说明 */
.login-brand {
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  gap: 32px;
  padding: 56px 64px 40px;
  overflow: hidden;
  background-color: var(--zpy-surface-2);
  border-right: 1px solid var(--zpy-line);
}

.brand-inner {
  display: flex;
  flex-direction: column;
  max-width: 460px;
  margin: auto 0;
}

.brand-lockup {
  display: flex;
  align-items: center;
  gap: 14px;
}

.brand-mark {
  font-size: 42px;
  line-height: 1;
  color: var(--zpy-accent);
}

.brand-name {
  font-size: 42px;
  line-height: 1.2;
  color: var(--zpy-ink);
  letter-spacing: 0.08em;
  white-space: nowrap;
}

.brand-tag {
  align-self: center;
  padding: 2px 8px;
  font-size: 12px;
  line-height: 1.5;
  color: var(--zpy-ink-2);
  letter-spacing: 0.08em;
  border: 1px solid var(--zpy-line-strong);
  border-radius: var(--zpy-radius-sm);
}

.brand-statement {
  margin: 28px 0 0;
  font-size: 18px;
  line-height: 1.6;
  color: var(--zpy-ink-2);
  letter-spacing: 0.04em;
}

.brand-notes {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 24px 0 0;
  margin: 32px 0 0;
  list-style: none;
  border-top: 1px solid var(--zpy-line);
}

.brand-notes li {
  display: flex;
  align-items: baseline;
  gap: 16px;
  font-size: 13px;
  line-height: 1.6;
}

.note-label {
  flex: none;
  width: 64px;
  font-weight: 500;
  color: var(--zpy-ink);
}

.note-text {
  color: var(--zpy-ink-2);
}

.brand-foot {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

/* 右侧表单区 */
.login-form-panel {
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 48px 32px;
}

.login-card {
  width: 100%;
  max-width: 400px;
  padding: 32px;
  box-shadow: var(--zpy-shadow-sm);
}

.login-head {
  margin-bottom: 24px;
}

.login-title {
  margin: 6px 0 0;
  font-size: 22px;
  line-height: 1.3;
  color: var(--zpy-ink);
}

.login-subtitle {
  margin: 8px 0 0;
  font-size: 13px;
  line-height: 1.6;
  color: var(--zpy-ink-3);
}

.login-submit {
  width: 100%;
  margin-top: 8px;
}

.login-error {
  margin: 12px 0 0;
  font-size: 13px;
  line-height: 1.5;
  color: var(--zpy-danger);
}

/* 窄屏：品牌区收为顶部品牌条 */
@media (max-width: 1023px) {
  .login-page {
    display: flex;
    flex-direction: column;
  }

  .login-brand {
    flex: none;
    gap: 0;
    padding: 14px 24px;
    border-right: none;
    border-bottom: 1px solid var(--zpy-line);
  }

  .brand-inner {
    max-width: none;
    margin: 0;
  }

  .brand-lockup {
    gap: 10px;
  }

  .brand-mark {
    font-size: 24px;
  }

  .brand-name {
    font-size: 20px;
  }

  .brand-statement,
  .brand-notes,
  .brand-foot {
    display: none;
  }

  .login-form-panel {
    flex: 1;
    align-items: flex-start;
    padding: 32px 20px 48px;
  }

  .login-card {
    max-width: 420px;
    padding: 24px;
  }
}
</style>
