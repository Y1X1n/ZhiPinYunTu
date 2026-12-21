<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { showToast } from 'vant';
import { ApiError, clearAuth, fetchMe, getToken, getUser, setAuth } from '@zpy/shared';
import type { AuthUser, UserRole } from '@zpy/shared';

/**
 * 我的（PRD 8.2 `/h5/me`，ACC-04 个人中心 / ACC-02 登出）：
 * 展示当前登录用户的昵称与手机号，提供退出登录；进入页面时经 GET /api/user/me 刷新一次用户信息
 * （401 / 20001 视为登录失效，清除登录态并回登录页；网络异常等保留本地缓存展示）。
 */
const ROLE_LABELS: Record<UserRole, string> = {
  SEEKER: '求职者',
  HR: 'HR',
  ADMIN: '管理员',
};

const STATUS_LABELS: Record<string, string> = {
  ACTIVE: '正常',
  DISABLED: '已禁用',
};

const router = useRouter();
const user = ref<AuthUser | null>(getUser());
const refreshing = ref(false);

const displayName = computed(() => user.value?.nickname || user.value?.phone || '未登录');
const avatarText = computed(() => displayName.value.slice(0, 1));
const nicknameText = computed(() => user.value?.nickname || '未设置');
const phoneText = computed(() => maskPhone(user.value?.phone ?? ''));
const roleText = computed(() => {
  const role = user.value?.role;
  if (!role) {
    return '-';
  }
  return ROLE_LABELS[role] ?? role;
});
const statusText = computed(() => {
  const status = user.value?.status;
  if (!status) {
    return '-';
  }
  return STATUS_LABELS[status] ?? status;
});

function maskPhone(phone: string): string {
  const masked = phone.replace(/^(\d{3})\d{4}(\d{4})$/, '$1****$2');
  return masked || '-';
}

async function refreshProfile(): Promise<void> {
  const token = getToken();
  if (!token) {
    return;
  }
  refreshing.value = true;
  try {
    const me = await fetchMe();
    user.value = me;
    setAuth(token, me);
  } catch (err) {
    if (err instanceof ApiError && (err.httpStatus === 401 || err.code === 20001)) {
      clearAuth();
      showToast('登录已失效，请重新登录');
      void router.replace('/h5/login');
    }
    // 其它错误（网络异常 / 服务暂不可用）：保留本地缓存的用户信息，不打断页面
  } finally {
    refreshing.value = false;
  }
}

function onLogout(): void {
  clearAuth();
  showToast('已退出登录');
  void router.replace('/h5/login');
}

onMounted(() => {
  void refreshProfile();
});
</script>

<template>
  <div class="page-shell me-page">
    <section class="me-profile">
      <van-image
        v-if="user?.avatarUrl"
        class="me-avatar-img"
        width="56"
        height="56"
        :src="user.avatarUrl"
        alt="头像"
      />
      <div v-else class="me-avatar" aria-hidden="true">{{ avatarText }}</div>
      <div class="me-profile-info">
        <p class="me-name">{{ displayName }}</p>
        <p class="me-role">{{ roleText }} · {{ refreshing ? '同步中…' : phoneText }}</p>
      </div>
    </section>

    <van-cell-group inset class="me-cells">
      <van-cell
        title="我的简历"
        icon="description"
        is-link
        @click="router.push('/h5/resume')"
      />
      <van-cell
        title="我的收藏"
        icon="star-o"
        is-link
        @click="router.push('/h5/favorites')"
      />
      <van-cell
        title="AI 简历诊断"
        icon="bulb-o"
        is-link
        @click="router.push('/h5/resume/diagnosis')"
      />
      <van-cell
        title="求职助手"
        icon="chat-o"
        is-link
        @click="router.push('/h5/assistant')"
      />
      <van-cell
        title="我的 Offer"
        icon="bill-o"
        is-link
        @click="router.push('/h5/offers')"
      />
    </van-cell-group>

    <van-cell-group inset class="me-cells">
      <van-cell title="昵称" :value="nicknameText" />
      <van-cell title="手机号" :value="phoneText" />
      <van-cell title="账号角色" :value="roleText" />
      <van-cell title="账号状态" :value="statusText" />
    </van-cell-group>

    <div class="me-actions">
      <van-button class="me-logout" block plain type="danger" @click="onLogout">退出登录</van-button>
    </div>
    <p class="me-foot zpy-eyebrow">智聘云图 · 应聘端</p>
  </div>
</template>

<style scoped>
.me-page {
  padding-bottom: 24px;
}

.me-profile {
  display: flex;
  align-items: center;
  gap: 16px;
  padding: 24px 20px 12px;
}

.me-avatar,
.me-avatar-img {
  flex-shrink: 0;
  width: 56px;
  height: 56px;
  border-radius: var(--zpy-radius-lg);
}

.me-avatar {
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 22px;
  font-weight: 600;
  color: var(--zpy-accent);
  background-color: var(--zpy-accent-soft);
  border: 1px solid var(--zpy-accent-line);
}

.me-avatar-img {
  overflow: hidden;
  border: 1px solid var(--zpy-line);
}

.me-profile-info {
  flex: 1;
  min-width: 0;
}

.me-name {
  margin: 0;
  overflow: hidden;
  font-size: 20px;
  font-weight: 600;
  line-height: 1.4;
  color: var(--zpy-ink);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.me-role {
  margin: 4px 0 0;
  font-size: 13px;
  color: var(--zpy-ink-3);
}

.me-cells {
  border: 1px solid var(--zpy-line);
}

.me-cells + .me-cells {
  margin-top: 12px;
}

.me-cells :deep(.van-cell) {
  padding: 14px 20px;
  font-size: 14px;
  color: var(--zpy-ink);
  background-color: var(--zpy-surface);
}

.me-cells :deep(.van-cell::after) {
  right: 20px;
  left: 20px;
  border-color: var(--zpy-line);
}

.me-cells :deep(.van-cell__left-icon) {
  margin-right: 12px;
  font-size: 18px;
  color: var(--zpy-ink-3);
}

.me-cells :deep(.van-cell__title) {
  color: var(--zpy-ink);
}

.me-cells :deep(.van-cell__value) {
  font-size: 13px;
  color: var(--zpy-ink-2);
}

.me-cells :deep(.van-cell__right-icon) {
  font-size: 14px;
  color: var(--zpy-ink-3);
}

.me-actions {
  padding: 24px 16px 0;
}

.me-logout.van-button {
  height: 44px;
  font-size: 14px;
  color: var(--zpy-danger);
  background-color: var(--zpy-surface);
  border-color: var(--zpy-line-strong);
  border-radius: var(--van-radius-md);
}

.me-logout.van-button:active {
  background-color: var(--zpy-danger-soft);
}

.me-foot {
  margin: 24px 0 0;
  text-align: center;
}
</style>
