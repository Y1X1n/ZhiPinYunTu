<script setup lang="ts">
import { ref } from 'vue';
import { showToast } from 'vant';

/**
 * 登录 / 注册（PRD 8.2，ACC-01 / ACC-02）：
 * M0 仅最简表单骨架，不校验、不调用接口、不伪造登录成功逻辑。
 */
const phone = ref('');
const password = ref('');
const hint = ref('');

function onSubmit(): void {
  hint.value = 'M0 骨架，接口待接入';
  showToast(hint.value);
}
</script>

<template>
  <div class="h5-login">
    <div class="h5-login-header">
      <h1 class="h5-login-title">智聘云图</h1>
      <p class="h5-login-subtitle">手机号登录 / 注册（ACC-01、ACC-02）</p>
    </div>
    <van-form @submit="onSubmit">
      <van-cell-group inset>
        <van-field
          v-model="phone"
          name="phone"
          type="tel"
          label="手机号"
          placeholder="请输入手机号"
          maxlength="11"
        />
        <van-field
          v-model="password"
          name="password"
          type="password"
          label="密码"
          placeholder="请输入密码"
        />
      </van-cell-group>
      <div class="h5-login-actions">
        <van-button round block type="primary" native-type="submit">登录</van-button>
        <p v-if="hint" class="h5-login-hint" role="status">{{ hint }}</p>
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

.h5-login-actions {
  padding: 24px 16px 0;
}

.h5-login-hint {
  margin: 12px 0 0;
  font-size: 13px;
  color: #e6a23c;
  text-align: center;
}
</style>
