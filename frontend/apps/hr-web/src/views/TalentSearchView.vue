<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import { fetchMyJobs, recommendTalent, searchTalent } from '../api';
import type {
  JobCard,
  TalentRecommendItem,
  TalentRecommendResult,
  TalentSearchItem,
} from '../api';
import TalentCard from '../components/TalentCard.vue';
import { getErrorMessage } from '../utils/format';

/**
 * 人才搜索（HR-CAND-06，见 docs/M4_CONTRACTS.md §2、§5.2）+ 按职位推荐（HR-CAND-07，见 docs/M5_CONTRACTS.md §2、§3）：
 * - Tab「手动搜索」（原有功能不变）：GET /api/resume/talent/search?keyword=&city=&category=&page=&pageSize=10，
 *   搜索栏（关键词 / 城市 / 职位类别 + 搜索 / 重置）、结果卡片、空态 / 错误重试 / 分页；
 * - Tab「按职位推荐」：首次切换时 GET /api/job/jobs/mine?status=PUBLISHED&page=1&pageSize=100 加载在招职位，
 *   选择职位点击「推荐」→ GET /api/resume/talent/recommend?jobId=&limit=10，展示岗位关键词与推荐卡片
 *   （高亮 matchCount「匹配 N 项」与 matchedSkills 绿色标签）；空态「暂无匹配的公开简历」；
 * - 仅检索 / 推荐开启公开（visibility=OPEN_TO_RECOMMEND）的简历，只展示脱敏摘要。
 */
const PAGE_SIZE = 10;
const EMPTY_TEXT = '暂无公开简历 —— 候选人在简历中开启『允许 HR 搜索』后会出现在这里';
const RECOMMEND_LIMIT = 10;
const RECOMMEND_EMPTY_TEXT = '暂无匹配的公开简历';
const JOB_OPTION_PAGE_SIZE = 100;

const router = useRouter();

/** 当前 Tab：search 手动搜索 / recommend 按职位推荐 */
const activeTab = ref<string | number>('search');

/* ------------------------------ 手动搜索：搜索条件 ------------------------------ */

const keyword = ref('');
const city = ref('');
const category = ref('');

/** 已生效（点击搜索 / 重置后）的查询条件：翻页沿用已生效条件，避免输入未提交导致条件漂移 */
const applied = reactive({ keyword: '', city: '', category: '' });

/* ------------------------------ 手动搜索：结果状态 ------------------------------ */

const page = ref(1);
const total = ref(0);
const items = ref<TalentSearchItem[]>([]);
const loading = ref(false);
const loadError = ref<string | null>(null);

/** 请求序号：仅采纳最后一次请求的响应，避免慢响应覆盖新结果 */
let requestSeq = 0;

async function loadTalents(): Promise<void> {
  const seq = ++requestSeq;
  loading.value = true;
  loadError.value = null;
  try {
    const res = await searchTalent({
      keyword: applied.keyword,
      city: applied.city,
      category: applied.category,
      page: page.value,
      pageSize: PAGE_SIZE,
    });
    if (seq !== requestSeq) {
      return;
    }
    items.value = res.items ?? [];
    total.value = res.total ?? 0;
  } catch (err) {
    if (seq !== requestSeq) {
      return;
    }
    items.value = [];
    total.value = 0;
    loadError.value = getErrorMessage(err, '人才搜索失败，请稍后重试');
    ElMessage.error(loadError.value);
  } finally {
    if (seq === requestSeq) {
      loading.value = false;
    }
  }
}

function applyFilters(): void {
  applied.keyword = keyword.value.trim();
  applied.city = city.value.trim();
  applied.category = category.value.trim();
}

function onSearch(): void {
  applyFilters();
  page.value = 1;
  void loadTalents();
}

function onReset(): void {
  keyword.value = '';
  city.value = '';
  category.value = '';
  applyFilters();
  page.value = 1;
  void loadTalents();
}

function onPageChange(nextPage: number): void {
  page.value = nextPage;
  void loadTalents();
}

function onRetry(): void {
  void loadTalents();
}

/* ------------------------------ 按职位推荐：在招职位 ------------------------------ */

const publishedJobs = ref<JobCard[]>([]);
const jobsLoading = ref(false);
const jobsLoaded = ref(false);
const jobsError = ref('');

/** 已选的招聘中职位 id（undefined 表示未选择） */
const selectedJobId = ref<number | undefined>(undefined);

function jobOptionLabel(job: JobCard): string {
  return `${job.title}（${job.city || '城市未填写'}）`;
}

async function loadPublishedJobs(): Promise<void> {
  if (jobsLoading.value) {
    return;
  }
  jobsLoading.value = true;
  jobsError.value = '';
  try {
    const res = await fetchMyJobs({
      status: 'PUBLISHED',
      page: 1,
      pageSize: JOB_OPTION_PAGE_SIZE,
    });
    publishedJobs.value = Array.isArray(res.items) ? res.items : [];
    jobsLoaded.value = true;
    // 已选职位不在最新列表中时清空选择，避免对无效职位发起推荐
    if (
      selectedJobId.value !== undefined &&
      !publishedJobs.value.some((job) => job.id === selectedJobId.value)
    ) {
      selectedJobId.value = undefined;
    }
  } catch (err) {
    publishedJobs.value = [];
    jobsError.value = getErrorMessage(err, '招聘中职位加载失败，请稍后重试');
    ElMessage.error(jobsError.value);
  } finally {
    jobsLoading.value = false;
  }
}

/* ------------------------------ 按职位推荐：推荐结果 ------------------------------ */

const recommendLoading = ref(false);
const recommendError = ref('');
const recommendResult = ref<TalentRecommendResult | null>(null);

/** 推荐请求序号：仅采纳最后一次请求的响应 */
let recommendSeq = 0;

const recommendItems = computed<TalentRecommendItem[]>(() => {
  const list = recommendResult.value?.items;
  return Array.isArray(list) ? list : [];
});

const recommendKeywords = computed<string[]>(() => {
  const list = recommendResult.value?.keywords;
  if (!Array.isArray(list)) {
    return [];
  }
  return list
    .map((keywordItem) => (typeof keywordItem === 'string' ? keywordItem.trim() : ''))
    .filter((keywordItem) => keywordItem !== '');
});

async function onRecommend(): Promise<void> {
  if (recommendLoading.value) {
    return;
  }
  const jobId = selectedJobId.value;
  if (jobId === undefined) {
    ElMessage.warning('请先选择招聘中的职位');
    return;
  }
  const seq = ++recommendSeq;
  recommendLoading.value = true;
  recommendError.value = '';
  try {
    const res = await recommendTalent({ jobId, limit: RECOMMEND_LIMIT });
    if (seq !== recommendSeq) {
      return;
    }
    recommendResult.value = {
      jobId: res.jobId ?? jobId,
      jobTitle: res.jobTitle ?? '',
      keywords: res.keywords ?? [],
      items: res.items ?? [],
    };
  } catch (err) {
    if (seq !== recommendSeq) {
      return;
    }
    recommendResult.value = null;
    recommendError.value = getErrorMessage(err, '推荐候选人失败，请稍后重试');
    ElMessage.error(recommendError.value);
  } finally {
    if (seq === recommendSeq) {
      recommendLoading.value = false;
    }
  }
}

function goJobs(): void {
  void router.push('/jobs');
}

// 首次切换到「按职位推荐」时懒加载招聘中职位；失败后保留错误提示与重试按钮（不自动重复请求）
watch(activeTab, (tab) => {
  if (tab === 'recommend' && !jobsLoaded.value && !jobsLoading.value && !jobsError.value) {
    void loadPublishedJobs();
  }
});

// 首次进入即加载第一页公开简历（手动搜索默认 Tab，行为与原有保持一致）
onMounted(() => {
  void loadTalents();
});
</script>

<template>
  <div class="talent-page">
    <p class="page-hint">仅展示候选人主动开放公开的简历摘要</p>

    <el-tabs v-model="activeTab" class="talent-tabs">
      <!-- 手动搜索（原有功能保持不变） -->
      <el-tab-pane label="手动搜索" name="search">
        <div class="tab-body">
          <el-card shadow="never" class="search-card">
            <div class="search-bar">
              <el-input
                v-model="keyword"
                class="search-input keyword-input"
                placeholder="技能 / 经历 / 姓名"
                clearable
                @keyup.enter="onSearch"
              />
              <el-input
                v-model="city"
                class="search-input city-input"
                placeholder="期望城市"
                clearable
                @keyup.enter="onSearch"
              />
              <el-input
                v-model="category"
                class="search-input category-input"
                placeholder="职位类别"
                clearable
                @keyup.enter="onSearch"
              />
              <el-button type="primary" :loading="loading" @click="onSearch">搜索</el-button>
              <el-button :disabled="loading" @click="onReset">重置</el-button>
            </div>
          </el-card>

          <div v-loading="loading" class="result-area">
            <!-- 加载失败：展示错误与重试（同时已 toast ApiError.message） -->
            <div v-if="loadError && !loading" class="state-block">
              <el-empty :description="loadError" :image-size="80">
                <el-button type="primary" :loading="loading" @click="onRetry">重试</el-button>
              </el-empty>
            </div>

            <template v-else-if="items.length > 0">
              <div class="talent-list">
                <TalentCard v-for="item in items" :key="item.resumeId" :item="item" />
              </div>

              <div class="pagination-bar">
                <el-pagination
                  background
                  layout="total, prev, pager, next, jumper"
                  :total="total"
                  :current-page="page"
                  :page-size="PAGE_SIZE"
                  @current-change="onPageChange"
                />
              </div>
            </template>

            <div v-else-if="!loading" class="state-block">
              <el-empty :description="EMPTY_TEXT" :image-size="80" />
            </div>
          </div>
        </div>
      </el-tab-pane>

      <!-- 按在招职位推荐候选人（HR-CAND-07 规则版） -->
      <el-tab-pane label="按职位推荐" name="recommend">
        <div class="tab-body">
          <el-card shadow="never" class="search-card">
            <div class="search-bar">
              <span class="bar-label">在招职位</span>
              <el-select
                v-model="selectedJobId"
                class="job-select"
                placeholder="请选择招聘中的职位"
                :loading="jobsLoading"
                :disabled="jobsLoading || jobsError !== '' || publishedJobs.length === 0"
                no-data-text="暂无招聘中的职位"
              >
                <el-option
                  v-for="job in publishedJobs"
                  :key="job.id"
                  :label="jobOptionLabel(job)"
                  :value="job.id"
                />
              </el-select>
              <el-button
                type="primary"
                :loading="recommendLoading"
                :disabled="selectedJobId === undefined || publishedJobs.length === 0"
                @click="onRecommend"
              >
                推荐
              </el-button>
            </div>

            <div v-if="jobsError" class="jobs-tip jobs-error-tip">
              <span>{{ jobsError }}</span>
              <el-button link type="primary" :loading="jobsLoading" @click="loadPublishedJobs()">
                重新加载
              </el-button>
            </div>
            <div v-else-if="jobsLoaded && !jobsLoading && publishedJobs.length === 0" class="jobs-tip">
              <span>暂无招聘中的职位，请先到「职位管理」发布并上架职位。</span>
              <el-button link type="primary" @click="goJobs">去职位管理</el-button>
            </div>
          </el-card>

          <div v-loading="recommendLoading" class="result-area">
            <!-- 加载失败：错误 toast + 重试 -->
            <div v-if="recommendError && !recommendLoading" class="state-block">
              <el-empty :description="recommendError" :image-size="80">
                <el-button type="primary" :loading="recommendLoading" @click="onRecommend">
                  重试
                </el-button>
              </el-empty>
            </div>

            <template v-else-if="recommendResult">
              <div class="recommend-summary">
                <div class="summary-main">
                  <span class="summary-title">
                    「{{ recommendResult.jobTitle || '所选职位' }}」推荐结果
                  </span>
                  <span class="summary-count">共 {{ recommendItems.length }} 位候选人</span>
                </div>
                <div v-if="recommendKeywords.length > 0" class="summary-keywords">
                  <span class="field-label">岗位关键词</span>
                  <div class="keyword-tags">
                    <el-tag
                      v-for="(kw, index) in recommendKeywords"
                      :key="index"
                      type="primary"
                      effect="plain"
                      size="small"
                    >
                      {{ kw }}
                    </el-tag>
                  </div>
                </div>
              </div>

              <div v-if="recommendItems.length > 0" class="talent-list">
                <TalentCard
                  v-for="item in recommendItems"
                  :key="item.resumeId"
                  :item="item"
                  :match-count="item.matchCount"
                  :matched-skills="item.matchedSkills"
                />
              </div>

              <div v-else class="state-block">
                <el-empty :description="RECOMMEND_EMPTY_TEXT" :image-size="80" />
              </div>
            </template>

            <div v-else-if="!recommendLoading" class="state-block">
              <el-empty
                description="请选择招聘中的职位，点击「推荐」查看匹配的公开简历"
                :image-size="80"
              />
            </div>
          </div>
        </div>
      </el-tab-pane>
    </el-tabs>
  </div>
</template>

<style scoped>
.talent-page {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.page-hint {
  margin: 0;
  font-size: 12px;
  color: #909399;
}

.talent-tabs :deep(.el-tabs__header) {
  margin-bottom: 12px;
}

.tab-body {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.search-card :deep(.el-card__body) {
  padding: 16px 20px;
}

.search-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}

.search-input {
  width: 200px;
}

.keyword-input {
  flex: 1 1 240px;
  width: auto;
  max-width: 360px;
}

.bar-label {
  flex-shrink: 0;
  font-size: 13px;
  font-weight: 500;
  color: #606266;
}

.job-select {
  width: 340px;
  max-width: 100%;
}

.jobs-tip {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-top: 10px;
  font-size: 13px;
  color: #909399;
}

.jobs-error-tip {
  color: #f56c6c;
}

.result-area {
  min-height: 200px;
}

.state-block {
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 32px 0;
  background-color: #ffffff;
  border: 1px solid #e4e7ed;
  border-radius: 4px;
}

.talent-list {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.recommend-summary {
  display: flex;
  flex-direction: column;
  gap: 8px;
  margin-bottom: 12px;
  padding: 12px 16px;
  background-color: #ffffff;
  border: 1px solid #e4e7ed;
  border-radius: 4px;
}

.summary-main {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: 10px;
}

.summary-title {
  font-size: 14px;
  font-weight: 600;
  color: #1f2d3d;
}

.summary-count {
  font-size: 12px;
  color: #909399;
}

.summary-keywords {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.summary-keywords .field-label {
  flex-shrink: 0;
  font-size: 13px;
  color: #909399;
}

.keyword-tags {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}

.pagination-bar {
  display: flex;
  justify-content: flex-end;
  margin-top: 16px;
}
</style>
