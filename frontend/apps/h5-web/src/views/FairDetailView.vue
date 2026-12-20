<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { showToast } from 'vant';
import { ApiError } from '@zpy/shared';
import { getFairDetail } from '../api';
import type { EntityId, FairCompany, FairDetail, FairJob } from '../api';
import JobCardItem from '../components/JobCard.vue';
import { fairTypeLabel, fairTypeTagType } from '../utils/constants';
import { formatDateTime, getErrorMessage, toText } from '../utils/format';
import { goBackOr } from '../utils/navigation';

/**
 * 招聘会详情（`/h5/fairs/:id`，M3_CONTRACTS §1、§6.1）：
 * - GET /api/fair/fairs/{id}：标题 / 类型 / 时间 / 地点或线上链接 / 简介；
 * - 参展企业：companies 公司名标签列表；招聘职位：jobs（字段与 JobCard 对齐）复用 JobCard 组件，
 *   点击职位进入 `/h5/jobs/:id`；
 * - 招聘会不存在或已下线（42001）展示空态 + 返回按钮；其它失败展示错误与重试。
 */
const FAIR_NOT_FOUND_CODE = 42001;

const route = useRoute();
const router = useRouter();

const loading = ref(true);
const loadError = ref('');
const notFound = ref(false);
const fair = ref<FairDetail | null>(null);

const fairId = computed(() => String(route.params.id ?? ''));

const titleText = computed(() => toText(fair.value?.title) || '招聘会详情');
const timeRangeText = computed(() => {
  const current = fair.value;
  if (!current) {
    return '-';
  }
  return `${formatDateTime(current.startAt)} ~ ${formatDateTime(current.endAt)}`;
});
const locationText = computed(() => toText(fair.value?.location));
const onlineUrlText = computed(() => toText(fair.value?.onlineUrl));
const isOnlineVenue = computed(() => locationText.value.length === 0);
const venueText = computed(() => {
  if (locationText.value) {
    return locationText.value;
  }
  return onlineUrlText.value ? '线上' : '待定';
});
/** 仅允许 http(s) 链接作为可点击 href，避免非预期协议 */
const onlineLink = computed(() => {
  const url = onlineUrlText.value;
  return /^https?:\/\//i.test(url) ? url : '';
});
const descriptionText = computed(() => toText(fair.value?.description));

const companies = computed<FairCompany[]>(() => {
  const list = fair.value?.companies;
  if (!Array.isArray(list)) {
    return [];
  }
  return list.filter((item) => item && typeof item === 'object');
});

const jobs = computed<FairJob[]>(() => {
  const list = fair.value?.jobs;
  if (!Array.isArray(list)) {
    return [];
  }
  return list.filter((item) => item && typeof item === 'object');
});

function companyNameOf(company: FairCompany): string {
  return toText(company.companyName) || '企业名称待完善';
}

async function loadFair(): Promise<void> {
  loading.value = true;
  loadError.value = '';
  notFound.value = false;
  if (!fairId.value) {
    fair.value = null;
    notFound.value = true;
    loading.value = false;
    return;
  }
  try {
    fair.value = await getFairDetail(fairId.value);
  } catch (err) {
    fair.value = null;
    if (err instanceof ApiError && err.code === FAIR_NOT_FOUND_CODE) {
      notFound.value = true;
    } else {
      loadError.value = getErrorMessage(err, '招聘会加载失败，请稍后重试');
      showToast(loadError.value);
    }
  } finally {
    loading.value = false;
  }
}

function openJob(id: EntityId): void {
  void router.push(`/h5/jobs/${id}`);
}

function goFairs(): void {
  void router.replace('/h5/fairs');
}

function goBack(): void {
  goBackOr(router, '/h5/fairs');
}

onMounted(() => {
  void loadFair();
});
</script>

<template>
  <div class="page-shell fair-detail-page">
    <van-nav-bar title="招聘会详情" left-arrow safe-area-inset-top @click-left="goBack" />

    <div v-if="loading" class="state-block">
      <van-loading size="24px" vertical>招聘会加载中…</van-loading>
    </div>

    <van-empty v-else-if="notFound" image="error" description="招聘会不存在或已下线">
      <van-button round type="primary" size="small" @click="goFairs">返回招聘会列表</van-button>
    </van-empty>

    <div v-else-if="loadError" class="state-block">
      <p class="error-text">{{ loadError }}</p>
      <van-button size="small" round type="primary" plain @click="loadFair">重试</van-button>
    </div>

    <template v-else-if="fair">
      <section class="card fair-hero">
        <div class="fair-hero-head">
          <h1 class="fair-hero-title">{{ titleText }}</h1>
          <van-tag :type="fairTypeTagType(fair.type)" plain round class="fair-hero-type">
            {{ fairTypeLabel(fair.type) }}
          </van-tag>
        </div>
        <p class="fair-hero-meta">
          <van-icon name="clock-o" class="fair-hero-icon" />
          <span>{{ timeRangeText }}</span>
        </p>
        <p class="fair-hero-meta">
          <van-icon :name="isOnlineVenue ? 'desktop-o' : 'location-o'" class="fair-hero-icon" />
          <span>{{ venueText }}</span>
        </p>
        <p v-if="onlineUrlText" class="fair-hero-meta">
          <van-icon name="link-o" class="fair-hero-icon" />
          <a
            v-if="onlineLink"
            class="fair-online-link"
            :href="onlineLink"
            target="_blank"
            rel="noopener noreferrer"
          >
            {{ onlineUrlText }}
          </a>
          <span v-else>{{ onlineUrlText }}</span>
        </p>
      </section>

      <section class="card fair-section">
        <h2 class="section-title">招聘会简介</h2>
        <p v-if="descriptionText" class="fair-description">{{ fair.description }}</p>
        <p v-else class="muted-text">暂无简介</p>
      </section>

      <section class="card fair-section">
        <h2 class="section-title">参展企业（{{ companies.length }}）</h2>
        <div v-if="companies.length > 0" class="fair-company-tags">
          <van-tag
            v-for="company in companies"
            :key="String(company.companyId)"
            type="primary"
            plain
            round
            size="medium"
          >
            {{ companyNameOf(company) }}
          </van-tag>
        </div>
        <p v-else class="muted-text">暂无参展企业</p>
      </section>

      <section class="fair-jobs-section">
        <h2 class="section-title fair-jobs-title">招聘职位（{{ jobs.length }}）</h2>
        <template v-if="jobs.length > 0">
          <JobCardItem
            v-for="(job, index) in jobs"
            :key="`${job.id}-${index}`"
            :job="job"
            @click="openJob(job.id)"
          />
        </template>
        <p v-else class="muted-text fair-jobs-empty">暂无招聘职位</p>
      </section>
    </template>
  </div>
</template>

<style scoped>
.fair-detail-page {
  padding-bottom: 16px;
}

.fair-hero {
  margin-top: 10px;
}

.fair-hero-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px;
}

.fair-hero-title {
  flex: 1;
  min-width: 0;
  margin: 0;
  font-size: 20px;
  font-weight: 700;
  line-height: 1.4;
  color: #323233;
  word-break: break-word;
}

.fair-hero-type {
  flex-shrink: 0;
  margin-top: 4px;
}

.fair-hero-meta {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  margin: 10px 0 0;
  font-size: 13px;
  line-height: 1.5;
  color: #646566;
  word-break: break-word;
}

.fair-hero-icon {
  flex-shrink: 0;
  margin-top: 2px;
  font-size: 14px;
  color: #969799;
}

.fair-online-link {
  color: #1989fa;
  text-decoration: underline;
  word-break: break-all;
}

.fair-section {
  padding-bottom: 16px;
}

.fair-description {
  margin: 0;
  font-size: 14px;
  line-height: 1.8;
  color: #3c3d3f;
  white-space: pre-wrap;
  word-break: break-word;
}

.fair-company-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.fair-jobs-section {
  margin: 14px 12px 0;
}

.fair-jobs-title {
  margin: 0 2px 10px;
}

.fair-jobs-empty {
  padding: 4px 2px;
}
</style>
