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
  <div class="me-page">
    <section class="me-profile">
      <van-image
        v-if="user?.avatarUrl"
        round
        width="64"
        height="64"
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
      <van-button round block type="danger" plain @click="onLogout">退出登录</van-button>
    </div>
  </div>
</template>

<style scoped>
.me-page {
  padding: 24px 0 24px;
}

.me-profile {
  display: flex;
  align-items: center;
  gap: 16px;
  padding: 16px 24px 24px;
}

.me-avatar {
  display: flex;
  flex-shrink: 0;
  align-items: center;
  justify-content: center;
  width: 64px;
  height: 64px;
  font-size: 24px;
  font-weight: 600;
  color: #ffffff;
  background: linear-gradient(135deg, #1989fa 0%, #5aa9ff 100%);
  border-radius: 50%;
}

.me-profile-info {
  min-width: 0;
}

.me-name {
  margin: 0 0 6px;
  overflow: hidden;
  font-size: 20px;
  font-weight: 600;
  color: #323233;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.me-role {
  margin: 0;
  font-size: 13px;
  color: #969799;
}

.me-cells {
  margin-top: 8px;
}

.me-actions {
  padding: 24px 16px 0;
}
</style>
