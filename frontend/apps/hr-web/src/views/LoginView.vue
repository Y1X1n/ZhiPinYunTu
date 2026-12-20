<script setup lang="ts">
import { ref } from 'vue';
import { ElMessage } from 'element-plus';

/**
 * 登录 / 注册（PRD 8.1，ACC-01 / ACC-02）：
 * M0 仅最简表单骨架，不校验、不调用接口、不伪造登录成功逻辑。
 */
const phone = ref('');
const password = ref('');
const hint = ref('');

function onSubmit(): void {
  hint.value = 'M0 骨架，接口待接入';
  ElMessage.info(hint.value);
}
</script>

<template>
  <div class="login-page">
    <el-card class="login-card" shadow="never">
      <h1 class="login-title">智聘云图 · 招聘端</h1>
      <p class="login-subtitle">企业 HR 登录 / 注册（ACC-01、ACC-02）</p>
      <el-form label-position="top" @submit.prevent="onSubmit">
        <el-form-item label="手机号">
          <el-input v-model="phone" placeholder="请输入手机号" maxlength="11" autocomplete="tel" />
        </el-form-item>
        <el-form-item label="密码">
          <el-input
            v-model="password"
            type="password"
            placeholder="请输入密码"
            show-password
            autocomplete="current-password"
          />
        </el-form-item>
        <el-button type="primary" native-type="submit" class="login-submit">登录</el-button>
        <p v-if="hint" class="login-hint" role="status">{{ hint }}</p>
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

.login-hint {
  margin: 12px 0 0;
  font-size: 13px;
  color: #e6a23c;
  text-align: center;
}
</style>
