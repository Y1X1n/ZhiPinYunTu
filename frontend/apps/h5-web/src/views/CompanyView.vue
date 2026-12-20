<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { showToast } from 'vant';
import { ApiError } from '@zpy/shared';
import { getCompanyPublic } from '../api';
import type { CompanyPublic } from '../api';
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

    <van-empty v-else-if="notFound" image="error" description="企业信息不存在或暂未通过认证">
      <van-button round type="primary" size="small" @click="goJobs">看看其他职位</van-button>
    </van-empty>

    <div v-else-if="errorMessage" class="state-block">
      <p class="error-text">{{ errorMessage }}</p>
      <van-button size="small" round type="primary" plain @click="loadCompany">重试</van-button>
    </div>

    <template v-else-if="company">
      <section class="card company-hero">
        <van-image
          v-if="toText(company.logoUrl)"
          round
          width="56"
          height="56"
          :src="company.logoUrl || ''"
          fit="cover"
          alt="企业 Logo"
        />
        <div v-else class="company-logo-fallback" aria-hidden="true">{{ logoText }}</div>
        <div class="company-hero-info">
          <h1 class="company-hero-name">{{ companyName }}</h1>
          <div v-if="companyTags.length > 0" class="company-tags">
            <van-tag v-for="tag in companyTags" :key="tag" type="primary" plain round>
              {{ tag }}
            </van-tag>
          </div>
        </div>
      </section>

      <section class="card company-section">
        <h2 class="section-title">企业信息</h2>
        <van-cell-group :border="false">
          <van-cell title="所属行业" :value="toText(company.industry) || '-'" />
          <van-cell title="企业规模" :value="toText(company.scale) || '-'" />
          <van-cell title="所在城市" :value="toText(company.city) || '-'" />
          <van-cell title="企业地址" :value="toText(company.address) || '-'" />
        </van-cell-group>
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
  gap: 12px;
  margin-top: 10px;
}

.company-logo-fallback {
  display: flex;
  flex-shrink: 0;
  align-items: center;
  justify-content: center;
  width: 56px;
  height: 56px;
  font-size: 22px;
  font-weight: 600;
  color: #ffffff;
  background: linear-gradient(135deg, #1989fa 0%, #5aa9ff 100%);
  border-radius: 50%;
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
  color: #323233;
  word-break: break-word;
}

.company-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 8px;
}

.company-section :deep(.van-cell) {
  padding-right: 0;
  padding-left: 0;
  font-size: 13px;
}

.company-desc {
  margin: 0;
  font-size: 14px;
  line-height: 1.8;
  color: #3c3d3f;
  white-space: pre-wrap;
  word-break: break-word;
}
</style>
