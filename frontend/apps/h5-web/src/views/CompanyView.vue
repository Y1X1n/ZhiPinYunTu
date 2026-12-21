<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { showToast } from 'vant';
import { ApiError } from '@zpy/shared';
import { getCompanyPublic } from '../api';
import type { CompanyPublic } from '../api';
import ZpyEmpty from '../components/ZpyEmpty.vue';
import { getErrorMessage, toText } from '../utils/format';
import { goBackOr } from '../utils/navigation';

/**
 * 企业主页（`/h5/companies/:id`）：
 * GET /api/company/companies/{id}（公开接口，仅 APPROVED 可见，否则 30003 → 空态）；
 * 展示企业名称 / Logo / 行业 / 规模 / 城市 / 地址 / 简介。
 */
const NOT_FOUND_CODE = 30003;

const route = useRoute();
const router = useRouter();

const loading = ref(true);
const errorMessage = ref('');
const notFound = ref(false);
const company = ref<CompanyPublic | null>(null);

const companyName = computed(() => toText(company.value?.name) || '企业名称待完善');
const logoText = computed(() => companyName.value.slice(0, 1) || '企');
const companyTags = computed(() => {
  const current = company.value;
  if (!current) {
    return [];
  }
  return [toText(current.industry), toText(current.scale), toText(current.city)].filter(
    (tag) => tag.length > 0,
  );
});
const descriptionText = computed(() => toText(company.value?.description));

async function loadCompany(): Promise<void> {
  loading.value = true;
  errorMessage.value = '';
  notFound.value = false;
  try {
    company.value = await getCompanyPublic(String(route.params.id ?? ''));
  } catch (err) {
    company.value = null;
    if (err instanceof ApiError && err.code === NOT_FOUND_CODE) {
      notFound.value = true;
    } else {
      errorMessage.value = getErrorMessage(err, '企业信息加载失败，请稍后重试');
      showToast(errorMessage.value);
    }
  } finally {
    loading.value = false;
  }
}

function goJobs(): void {
  void router.replace('/h5/jobs');
}

function goBack(): void {
  goBackOr(router, '/h5/jobs');
}

onMounted(() => {
  void loadCompany();
});
</script>

<template>
  <div class="page-shell company-page">
    <van-nav-bar title="企业主页" left-arrow safe-area-inset-top @click-left="goBack" />

    <div v-if="loading" class="state-block">
      <van-loading size="24px" vertical>企业信息加载中…</van-loading>
    </div>

    <ZpyEmpty
      v-else-if="notFound"
      description="企业信息不存在或暂未通过认证"
      tip="看看其他在招职位"
      action-text="看看其他职位"
      @action="goJobs"
    />

    <div v-else-if="errorMessage" class="state-block">
      <p class="error-text">{{ errorMessage }}</p>
      <van-button class="quiet-btn" size="small" plain type="primary" @click="loadCompany">
        重试
      </van-button>
    </div>

    <template v-else-if="company">
      <section class="card company-hero">
        <van-image
          v-if="toText(company.logoUrl)"
          class="company-logo"
          width="56"
          height="56"
          :src="company.logoUrl || ''"
          fit="cover"
          alt="企业 Logo"
        />
        <div v-else class="company-logo-fallback zpy-display" aria-hidden="true">{{ logoText }}</div>
        <div class="company-hero-info">
          <h1 class="company-hero-name">{{ companyName }}</h1>
          <div v-if="companyTags.length > 0" class="company-tags">
            <span v-for="tag in companyTags" :key="tag" class="outline-tag">{{ tag }}</span>
          </div>
        </div>
      </section>

      <section class="card company-section">
        <h2 class="section-title">企业信息</h2>
        <dl class="company-info">
          <div class="company-info-row">
            <dt>所属行业</dt>
            <dd>{{ toText(company.industry) || '-' }}</dd>
          </div>
          <div class="company-info-row">
            <dt>企业规模</dt>
            <dd>{{ toText(company.scale) || '-' }}</dd>
          </div>
          <div class="company-info-row">
            <dt>所在城市</dt>
            <dd>{{ toText(company.city) || '-' }}</dd>
          </div>
          <div class="company-info-row">
            <dt>企业地址</dt>
            <dd>{{ toText(company.address) || '-' }}</dd>
          </div>
        </dl>
      </section>

      <section class="card company-section">
        <h2 class="section-title">企业简介</h2>
        <p v-if="descriptionText" class="company-desc">{{ company.description }}</p>
        <p v-else class="muted-text">暂无企业简介</p>
      </section>
    </template>
  </div>
</template>

<style scoped>
.company-hero {
  display: flex;
  align-items: center;
  gap: 16px;
}

.company-logo {
  flex-shrink: 0;
  overflow: hidden;
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.company-logo-fallback {
  display: flex;
  flex-shrink: 0;
  align-items: center;
  justify-content: center;
  width: 56px;
  height: 56px;
  font-size: 22px;
  color: var(--zpy-ink-2);
  background-color: var(--zpy-surface-3);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.company-hero-info {
  flex: 1;
  min-width: 0;
}

.company-hero-name {
  margin: 0;
  font-size: 18px;
  font-weight: 600;
  line-height: 1.4;
  color: var(--zpy-ink);
  word-break: break-word;
}

.company-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 8px;
}

.company-info {
  margin: 0;
}

.company-info-row {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  padding: 10px 0;
  font-size: 13px;
  line-height: 1.6;
}

.company-info-row + .company-info-row {
  border-top: 1px solid var(--zpy-line);
}

.company-info-row dt {
  flex-shrink: 0;
  color: var(--zpy-ink-3);
}

.company-info-row dd {
  margin: 0;
  color: var(--zpy-ink);
  text-align: right;
  word-break: break-word;
}

.company-desc {
  margin: 0;
  font-size: 14px;
  line-height: 1.8;
  color: var(--zpy-ink-2);
  white-space: pre-wrap;
  word-break: break-word;
}
</style>
