<script setup lang="ts">
import { onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { showToast } from 'vant';
import { fetchActiveAnnouncements, getRecommendJobs } from '../api';
import type { ActiveAnnouncement, EntityId, JobCard } from '../api';
import JobCardItem from '../components/JobCard.vue';
import ZpyEmpty from '../components/ZpyEmpty.vue';
import { recommendStrategyLabel } from '../utils/constants';
import { getErrorMessage } from '../utils/format';

/**
 * 应聘端首页（`/h5`）：
 * - 顶部搜索框：点击 / 回车跳转 `/h5/jobs?keyword=`；
 * - 平台公告（M7）：GET /api/user/announcements/active，生效公告展示在头部与招聘会入口之间
 *   （BANNER 横幅卡片 / NOTICE 公告条；linkUrl 为 `/` 走站内路由、`http(s)` 新窗口打开）；
 *   接口失败静默忽略、不弹错误 toast，不阻塞推荐加载；无生效公告时不渲染占位；
 * - 「招聘会」入口卡片（M3）：跳转 `/h5/fairs`；
 * - 「为你推荐」：GET /api/job/jobs/recommend?limit=10，展示 strategy 标签 + 职位卡片；
 * - 加载失败展示错误信息 + 重试；卡片点击进入 `/h5/jobs/:id`。
 */
const RECOMMEND_LIMIT = 10;

const router = useRouter();

const keyword = ref('');
const loading = ref(true);
const errorMessage = ref('');
const jobs = ref<JobCard[]>([]);
const strategy = ref('');
const announcements = ref<ActiveAnnouncement[]>([]);

async function loadAnnouncements(): Promise<void> {
  try {
    const result = await fetchActiveAnnouncements();
    announcements.value = Array.isArray(result) ? result : [];
  } catch {
    // 公告接口失败静默忽略：不弹错误 toast、不阻塞推荐加载
    announcements.value = [];
  }
}

/** 解析公告链接：仅 `/` 开头（站内）与 `http(s)://` 开头（站外）视为可点击 */
function resolveAnnouncementLink(item: ActiveAnnouncement): string {
  const raw = typeof item.linkUrl === 'string' ? item.linkUrl.trim() : '';
  if (!raw) {
    return '';
  }
  if (raw.startsWith('/') || /^https?:\/\//i.test(raw)) {
    return raw;
  }
  return '';
}

function isAnnouncementClickable(item: ActiveAnnouncement): boolean {
  return resolveAnnouncementLink(item) !== '';
}

function openAnnouncement(item: ActiveAnnouncement): void {
  const url = resolveAnnouncementLink(item);
  if (!url) {
    return;
  }
  if (url.startsWith('/')) {
    void router.push(url);
    return;
  }
  window.open(url, '_blank', 'noopener');
}

async function loadRecommend(): Promise<void> {
  loading.value = true;
  errorMessage.value = '';
  try {
    const result = await getRecommendJobs(RECOMMEND_LIMIT);
    jobs.value = Array.isArray(result.items) ? result.items : [];
    strategy.value = result.strategy ?? '';
  } catch (err) {
    jobs.value = [];
    strategy.value = '';
    errorMessage.value = getErrorMessage(err, '推荐职位加载失败，请稍后重试');
    showToast(errorMessage.value);
  } finally {
    loading.value = false;
  }
}

function goSearch(): void {
  const kw = keyword.value.trim();
  void router.push({ path: '/h5/jobs', query: { keyword: kw } });
}

function goJobs(): void {
  void router.push('/h5/jobs');
}

function goFairs(): void {
  void router.push('/h5/fairs');
}

function openJob(id: EntityId): void {
  void router.push(`/h5/jobs/${id}`);
}

onMounted(() => {
  // 公告与推荐并行请求；公告失败静默忽略
  void loadAnnouncements();
  void loadRecommend();
});
</script>

<template>
  <div class="page-shell home-page">
    <header class="home-header">
      <div class="home-brand">
        <span class="zpy-mark home-brand-mark" aria-hidden="true"></span>
        <span class="home-brand-name">智聘云图</span>
      </div>
      <h1 class="home-title zpy-display">发现更适合你的工作机会</h1>
      <p class="home-subtitle">AI 匹配推荐 · 在线简历 · 与 HR 直接沟通</p>
      <div class="home-search" role="search" @click="goSearch" @keyup.enter="goSearch">
        <van-search
          v-model="keyword"
          readonly
          shape="round"
          background="transparent"
          placeholder="搜索职位 / 公司"
          @search="goSearch"
        />
      </div>
    </header>

    <!-- 平台公告（M7）：BANNER 横幅卡片 / NOTICE 轻公告条；无生效公告时不渲染 -->
    <section
      v-if="announcements.length > 0"
      class="home-announcements"
      aria-label="平台公告"
    >
      <component
        :is="isAnnouncementClickable(item) ? 'button' : 'div'"
        v-for="item in announcements"
        :key="item.id"
        class="home-announce"
        :class="[
          item.type === 'BANNER' ? 'home-announce--banner' : 'home-announce--notice',
          { 'is-clickable': isAnnouncementClickable(item) },
        ]"
        :type="isAnnouncementClickable(item) ? 'button' : undefined"
        @click="openAnnouncement(item)"
      >
        <template v-if="item.type === 'BANNER'">
          <span class="announce-banner-head">
            <span class="soft-tag soft-tag--primary">公告</span>
            <span v-if="isAnnouncementClickable(item)" class="announce-go" aria-hidden="true">
              <van-icon name="arrow" />
            </span>
          </span>
          <span class="announce-banner-title zpy-display">{{ item.title }}</span>
          <span v-if="item.content" class="announce-banner-content">{{ item.content }}</span>
        </template>
        <template v-else>
          <span class="announce-dot" aria-hidden="true"></span>
          <span class="announce-notice-body">
            <span class="announce-notice-title">
              <span class="announce-notice-label">公告</span>
              <span class="announce-notice-text">{{ item.title }}</span>
            </span>
            <span v-if="item.content" class="announce-notice-summary">{{ item.content }}</span>
          </span>
          <span v-if="isAnnouncementClickable(item)" class="announce-go" aria-hidden="true">
            <van-icon name="arrow" />
          </span>
        </template>
      </component>
    </section>

    <!-- 招聘会入口（Moment）：墨蓝描边 + 等高线小纹理 -->
    <section
      class="home-fair-entry zpy-contour"
      role="button"
      tabindex="0"
      @click="goFairs"
      @keyup.enter="goFairs"
    >
      <div class="home-fair-text">
        <p class="home-fair-title">招聘会</p>
        <p class="home-fair-desc">校园招聘会 · 社会招聘会，集中浏览参展企业与职位</p>
      </div>
      <span class="home-fair-go">
        <span>查看</span>
        <van-icon name="arrow" />
      </span>
    </section>

    <section class="home-section">
      <div class="home-section-head">
        <h2 class="home-section-title">为你推荐</h2>
        <span v-if="strategy" class="soft-tag soft-tag--primary">
          {{ recommendStrategyLabel(strategy) }}
        </span>
      </div>

      <div v-if="loading" class="state-block">
        <van-loading size="24px" vertical>正在加载推荐职位…</van-loading>
      </div>

      <div v-else-if="errorMessage" class="state-block">
        <p class="error-text">{{ errorMessage }}</p>
        <van-button class="quiet-btn" size="small" plain type="primary" @click="loadRecommend">
          重试
        </van-button>
      </div>

      <ZpyEmpty
        v-else-if="jobs.length === 0"
        description="暂无推荐职位"
        tip="去职位列表看看更多机会"
        action-text="浏览全部职位"
        @action="goJobs"
      />

      <div v-else class="home-job-list">
        <JobCardItem
          v-for="job in jobs"
          :key="job.id"
          :job="job"
          @click="openJob(job.id)"
        />
      </div>
    </section>
  </div>
</template>

<style scoped>
.home-header {
  padding: 20px 20px 12px;
}

.home-brand {
  display: flex;
  align-items: center;
  gap: 8px;
  color: var(--zpy-accent);
}

.home-brand-mark {
  font-size: 16px;
}

.home-brand-name {
  font-size: 12px;
  font-weight: 500;
  line-height: 1.4;
  color: var(--zpy-ink-2);
  letter-spacing: 0.08em;
}

.home-title {
  margin: 8px 0 0;
  font-size: 22px;
  line-height: 1.4;
  color: var(--zpy-ink);
}

.home-subtitle {
  margin: 4px 0 0;
  font-size: 12px;
  line-height: 1.6;
  color: var(--zpy-ink-3);
}

.home-search {
  margin-top: 16px;
  cursor: pointer;
}

.home-search :deep(.van-search) {
  padding: 0;
  background: transparent;
}

.home-search :deep(.van-search__content) {
  align-items: center;
  padding: 0 16px;
  background-color: var(--zpy-surface);
  border: 1px solid var(--zpy-line);
  transition: border-color var(--zpy-dur-fast) var(--zpy-ease);
}

.home-search:active :deep(.van-search__content) {
  border-color: var(--zpy-line-strong);
}

.home-search :deep(.van-search__field) {
  background-color: transparent;
}

.home-search :deep(.van-field__left-icon) {
  margin-right: 8px;
  font-size: 16px;
  color: var(--zpy-ink-3);
}

.home-search :deep(.van-field__control) {
  font-size: 14px;
  color: var(--zpy-ink-2);
}

.home-announcements {
  display: flex;
  flex-direction: column;
  gap: 10px;
  margin: 12px 16px 0;
}

.home-announce {
  display: block;
  width: 100%;
  margin: 0;
  font-family: inherit;
  color: inherit;
  text-align: left;
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius-lg);
  transition:
    background-color var(--zpy-dur-fast) var(--zpy-ease),
    border-color var(--zpy-dur-fast) var(--zpy-ease);
}

button.home-announce {
  cursor: pointer;
  appearance: none;
}

@media (hover: hover) {
  button.home-announce:hover {
    border-color: var(--zpy-accent-line);
  }
}

button.home-announce:active {
  background-color: var(--zpy-surface-3);
}

/* BANNER：暖纸底上的白色卡片 + 墨蓝细描边 */
.home-announce--banner {
  padding: 14px 16px;
  background-color: var(--zpy-surface);
  border-color: var(--zpy-accent-line);
}

.announce-banner-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.announce-banner-title {
  display: block;
  margin: 8px 0 0;
  font-size: 16px;
  line-height: 1.45;
  color: var(--zpy-ink);
  overflow-wrap: anywhere;
}

.announce-banner-content {
  display: -webkit-box;
  margin: 6px 0 0;
  overflow: hidden;
  font-size: 13px;
  line-height: 1.7;
  color: var(--zpy-ink-2);
  white-space: pre-line;
  overflow-wrap: anywhere;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
  line-clamp: 2;
}

/* NOTICE：更轻的公告条（小圆点 + 「公告」标记 + 标题 + 可选摘要） */
.home-announce--notice {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 11px 14px;
  background-color: var(--zpy-surface-2);
  border-radius: var(--zpy-radius);
}

.announce-dot {
  flex: none;
  width: 6px;
  height: 6px;
  margin-top: 7px;
  background-color: var(--zpy-accent);
  border-radius: 50%;
}

.announce-notice-body {
  display: block;
  flex: 1;
  min-width: 0;
}

.announce-notice-title {
  display: flex;
  align-items: baseline;
  gap: 6px;
  margin: 0;
  font-size: 13px;
  font-weight: 500;
  line-height: 1.5;
  color: var(--zpy-ink);
}

.announce-notice-label {
  flex: none;
  font-size: 12px;
  font-weight: 500;
  color: var(--zpy-accent);
}

.announce-notice-text {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.announce-notice-summary {
  display: block;
  margin: 2px 0 0;
  overflow: hidden;
  font-size: 12px;
  line-height: 1.5;
  color: var(--zpy-ink-3);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.announce-go {
  display: inline-flex;
  flex: none;
  align-items: center;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.home-announce--notice .announce-go {
  align-self: center;
}

.home-fair-entry {
  display: flex;
  align-items: center;
  gap: 12px;
  margin: 12px 16px 0;
  padding: 16px 20px;
  cursor: pointer;
  background-color: var(--zpy-surface);
  background-position: 0 -140px;
  border: 1px solid var(--zpy-accent-line);
  border-radius: var(--zpy-radius-lg);
  transition:
    background-color var(--zpy-dur-fast) var(--zpy-ease),
    border-color var(--zpy-dur-fast) var(--zpy-ease);
}

@media (hover: hover) {
  .home-fair-entry:hover {
    border-color: var(--zpy-accent);
  }
}

.home-fair-entry:active {
  background-color: var(--zpy-accent-soft);
}

.home-fair-text {
  flex: 1;
  min-width: 0;
}

.home-fair-title {
  margin: 0;
  font-size: 16px;
  font-weight: 600;
  line-height: 1.4;
  color: var(--zpy-ink);
}

.home-fair-desc {
  margin: 4px 0 0;
  font-size: 12px;
  line-height: 1.5;
  color: var(--zpy-ink-2);
}

.home-fair-go {
  display: inline-flex;
  flex-shrink: 0;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  color: var(--zpy-accent);
}

.home-section {
  padding: 20px 16px 0;
}

.home-section-head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 0 4px 12px;
}

.home-section-title {
  margin: 0;
  font-size: 16px;
  font-weight: 600;
  line-height: 1.4;
  color: var(--zpy-ink);
}

.home-job-list {
  padding-bottom: 4px;
}
</style>
