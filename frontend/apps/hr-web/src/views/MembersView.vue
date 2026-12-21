<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { ApiError, getMembers, inviteMember, removeMember } from '../api';
import type { CompanyMember, CompanyMembersResult } from '../api';
import ZpyEmpty from '../components/ZpyEmpty.vue';
import { memberRoleLabel, memberRoleTag } from '../constants/labels';
import { formatDateTime, getErrorMessage } from '../utils/format';

/**
 * 企业成员（HR-ENT-05，见 docs/M5_CONTRACTS.md §1.2、§3）：
 * - GET /api/company/members → { companyId, ownerUserId, myRole, members }（members 不含 owner）；
 *   无公司（30003）时展示空态并引导去 /onboarding 企业认证；
 * - OWNER：按 11 位手机号邀请成员（POST /api/company/members { phone }；21001 / 30010 / 30012
 *   直接展示后端 ApiError.message），确认后移除成员（DELETE /api/company/members/{userId}）；
 * - MEMBER：隐藏邀请区与移除按钮，仅查看成员列表；成员可共享本企业职位与候选人数据。
 */
const NO_COMPANY_CODE = 30003;
const PHONE_PATTERN = /^1[3-9]\d{9}$/;

const router = useRouter();

/* ------------------------------ 列表状态 ------------------------------ */

const loading = ref(true);
const loadError = ref('');
/** 无公司（30003）：展示引导去企业认证的空态 */
const noCompany = ref(false);
const data = ref<CompanyMembersResult | null>(null);

const isOwner = computed(() => data.value?.myRole === 'OWNER');
const members = computed<CompanyMember[]>(() => {
  const list = data.value?.members;
  return Array.isArray(list) ? list : [];
});

/**
 * 加载成员列表：
 * - silent=false：整页 loading，失败进入错误重试状态（30003 转为无公司引导）；
 * - silent=true：邀请 / 移除成功后的静默刷新，失败保留当前列表并 toast。
 */
async function loadMembers(silent = false): Promise<void> {
  if (!silent) {
    loading.value = true;
    loadError.value = '';
    noCompany.value = false;
  }
  try {
    const res = await getMembers();
    data.value = res;
    noCompany.value = false;
  } catch (err) {
    if (err instanceof ApiError && err.code === NO_COMPANY_CODE) {
      data.value = null;
      noCompany.value = true;
      loadError.value = '';
      return;
    }
    if (silent) {
      ElMessage.error(getErrorMessage(err, '成员列表刷新失败，请稍后重试'));
      return;
    }
    data.value = null;
    loadError.value = getErrorMessage(err, '企业成员加载失败，请稍后重试');
    ElMessage.error(loadError.value);
  } finally {
    loading.value = false;
  }
}

function goOnboarding(): void {
  void router.push('/onboarding');
}

/* ------------------------------ 邀请成员（仅 owner） ------------------------------ */

const invitePhone = ref('');
const phoneTouched = ref(false);
const inviting = ref(false);

const phoneTrimmed = computed(() => invitePhone.value.trim());
const phoneError = computed(() => {
  if (!phoneTrimmed.value) {
    return '请输入手机号';
  }
  if (!PHONE_PATTERN.test(phoneTrimmed.value)) {
    return '请输入正确的 11 位手机号';
  }
  return '';
});

/** 输入时仅保留数字并截断为 11 位 */
function onPhoneInput(value: string): void {
  const digits = value.replace(/\D/g, '').slice(0, 11);
  invitePhone.value = digits;
}

async function onInvite(): Promise<void> {
  if (inviting.value) {
    return;
  }
  phoneTouched.value = true;
  const phone = phoneTrimmed.value;
  if (phoneError.value || !PHONE_PATTERN.test(phone)) {
    ElMessage.warning(phoneError.value || '请输入正确的 11 位手机号');
    return;
  }
  inviting.value = true;
  try {
    const invited = await inviteMember(phone);
    const who = invited?.nickname || invited?.phone || phone;
    ElMessage.success(`已邀请 ${who} 加入企业`);
    invitePhone.value = '';
    phoneTouched.value = false;
    await loadMembers(true);
  } catch (err) {
    // 21001 用户不存在 / 30012 仅 HR 账号可加入 / 30010 已是成员：展示后端 message
    ElMessage.error(getErrorMessage(err, '邀请失败，请稍后重试'));
  } finally {
    inviting.value = false;
  }
}

/* ------------------------------ 移除成员（仅 owner） ------------------------------ */

const removingUserId = ref<number | null>(null);

async function onRemove(row: CompanyMember): Promise<void> {
  if (removingUserId.value !== null) {
    return;
  }
  const who = row.nickname || row.phone || `用户 ${row.userId}`;
  try {
    await ElMessageBox.confirm(
      `移除后「${who}」将无法访问本企业的职位与候选人数据，确定移除该成员吗？`,
      '移除成员',
      {
        type: 'warning',
        confirmButtonText: '移除',
        cancelButtonText: '取消',
        closeOnClickModal: false,
      },
    );
  } catch {
    // 用户取消 / 关闭弹窗
    return;
  }
  removingUserId.value = row.userId;
  try {
    await removeMember(row.userId);
    ElMessage.success('已移除成员');
    await loadMembers(true);
  } catch (err) {
    ElMessage.error(getErrorMessage(err, '移除成员失败，请稍后重试'));
  } finally {
    removingUserId.value = null;
  }
}

onMounted(() => {
  void loadMembers();
});
</script>

<template>
  <div class="members-page" v-loading="loading">
    <!-- 无公司（30003）：引导去企业认证 -->
    <div v-if="!loading && noCompany" class="zpy-card state-card">
      <ZpyEmpty description="尚未创建企业，无法查看企业成员">
        <el-button type="primary" @click="goOnboarding">去企业认证</el-button>
      </ZpyEmpty>
    </div>

    <!-- 加载失败：错误与重试 -->
    <div v-else-if="!loading && loadError" class="zpy-card state-card">
      <ZpyEmpty title="企业成员加载失败" :description="loadError">
        <el-button type="primary" @click="loadMembers()">重新加载</el-button>
      </ZpyEmpty>
    </div>

    <template v-else-if="data">
      <div class="page-head">
        <div class="page-head-main">
          <h2 class="page-head-title zpy-display">企业成员</h2>
          <p class="page-head-desc">
            公司 ID {{ data.companyId }} · 成员可共享本企业职位与候选人数据
          </p>
        </div>
        <div class="page-head-actions">
          <el-tag :type="memberRoleTag(data.myRole)" effect="light">
            我的角色：{{ memberRoleLabel(data.myRole) }}
          </el-tag>
        </div>
      </div>

      <el-card shadow="never" class="section-card">
        <template #header>
          <div class="card-header">
            <span class="card-title">成员列表</span>
            <span class="card-count">共 {{ members.length }} 人（不含主账号）</span>
          </div>
        </template>

        <el-table v-if="members.length > 0" :data="members" row-key="userId">
          <el-table-column label="昵称" min-width="180">
            <template #default="{ row }">{{ row.nickname || '-' }}</template>
          </el-table-column>
          <el-table-column label="手机号" min-width="160">
            <template #default="{ row }">
              <span class="zpy-num">{{ row.phone || '-' }}</span>
            </template>
          </el-table-column>
          <el-table-column label="加入时间" width="180">
            <template #default="{ row }">
              <span class="time-num zpy-num">{{ formatDateTime(row.joinedAt) }}</span>
            </template>
          </el-table-column>
          <el-table-column v-if="isOwner" label="操作" width="100" align="center">
            <template #default="{ row }">
              <el-button
                link
                type="danger"
                :loading="removingUserId === row.userId"
                :disabled="removingUserId !== null && removingUserId !== row.userId"
                @click="onRemove(row)"
              >
                移除
              </el-button>
            </template>
          </el-table-column>
        </el-table>

        <ZpyEmpty v-else compact description="还没有其他成员" :size="40">
          <span v-if="isOwner" class="empty-tip">可在下方输入手机号邀请同事加入企业</span>
        </ZpyEmpty>
      </el-card>

      <!-- OWNER：邀请成员 -->
      <el-card v-if="isOwner" shadow="never" class="section-card">
        <template #header>
          <span class="card-title">邀请成员</span>
        </template>
        <div class="invite-bar">
          <div class="invite-field">
            <el-input
              v-model="invitePhone"
              class="invite-input"
              placeholder="请输入成员手机号（11 位）"
              maxlength="11"
              clearable
              :disabled="inviting"
              @input="onPhoneInput"
              @blur="phoneTouched = true"
              @keyup.enter="onInvite"
            />
            <div v-if="phoneTouched && phoneError" class="invite-error">{{ phoneError }}</div>
          </div>
          <el-button type="primary" :loading="inviting" @click="onInvite">邀请</el-button>
        </div>
        <p class="invite-hint">
          被邀请人须为已注册的招聘端 HR 账号；邀请成功后，对方可共享本企业的职位与候选人数据。
        </p>
      </el-card>

      <!-- MEMBER：隐藏邀请区，仅展示说明 -->
      <el-alert
        v-else
        class="member-alert"
        type="info"
        :closable="false"
        show-icon
        title="当前为成员账号"
        description="仅主账号可邀请或移除成员；成员可共享本企业职位与候选人数据。"
      />
    </template>
  </div>
</template>

<style scoped>
.members-page {
  min-height: 240px;
}

.state-card {
  padding: 16px;
}

.empty-tip {
  font-size: 13px;
  color: var(--zpy-ink-3);
}

.invite-bar {
  display: flex;
  align-items: flex-start;
  gap: 12px;
}

.invite-field {
  width: 280px;
  max-width: 100%;
}

.invite-input {
  width: 100%;
}

.invite-error {
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.4;
  color: var(--zpy-danger);
}

.invite-hint {
  margin: 12px 0 0;
  font-size: 13px;
  line-height: 1.7;
  color: var(--zpy-ink-3);
}

.member-alert {
  margin-bottom: 16px;
}

.time-num {
  font-size: 12px;
  color: var(--zpy-ink-2);
}
</style>
