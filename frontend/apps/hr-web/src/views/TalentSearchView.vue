<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue';
import { ElMessage } from 'element-plus';
import { searchTalent } from '../api';
import type { TalentLatestExperience, TalentSearchItem } from '../api';
import { workTypeLabel } from '../constants/labels';
import { formatDateTime, getErrorMessage } from '../utils/format';

/**
 * 人才搜索（HR-CAND-06，见 docs/M4_CONTRACTS.md §2、§5.2）：
 * - GET /api/resume/talent/search?keyword=&city=&category=&page=&pageSize=10（HR token 由 shared 自动携带）；
 * - 仅检索开启公开（visibility=OPEN_TO_RECOMMEND）的简历，只展示脱敏摘要；
 * - 搜索栏：关键词（技能 / 经历 / 姓名）、城市、职位类别 + 搜索 / 重置，Enter 触发搜索；
 * - 结果卡片：姓名（脱敏）、工作类型、期望城市 / 职位类别 / 薪资、技能标签（前 8 个 + 更多）、
 *   最近一段经历（company · title · startDate~endDate）、更新时间；空态 / 错误重试 / 分页。
 */
const PAGE_SIZE = 10;
const MAX_SKILL_TAGS = 8;
const EMPTY_TEXT = '暂无公开简历 —— 候选人在简历中开启『允许 HR 搜索』后会出现在这里';

/* ------------------------------ 搜索条件 ------------------------------ */

const keyword = ref('');
const city = ref('');
const category = ref('');

/** 已生效（点击搜索 / 重置后）的查询条件：翻页沿用已生效条件，避免输入未提交导致条件漂移 */
const applied = reactive({ keyword: '', city: '', category: '' });

/* ------------------------------ 结果状态 ------------------------------ */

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

/* ------------------------------ 展示辅助 ------------------------------ */

function trimmed(value?: string | null): string {
  return typeof value === 'string' ? value.trim() : '';
}

/** 期望城市 / 期望职位类别：缺失显示「未填写」 */
function displayField(value?: string | null): string {
  return trimmed(value) || '未填写';
}

/** 期望薪资：`15000-25000`（单边区间给出「起 / 以下」，均缺失显示「未填写」） */
function formatExpectedSalary(item: TalentSearchItem): string {
  const min = typeof item.expectedSalaryMin === 'number' ? item.expectedSalaryMin : null;
  const max = typeof item.expectedSalaryMax === 'number' ? item.expectedSalaryMax : null;
  if (min !== null && max !== null) {
    return `${min}-${max}`;
  }
  if (min !== null) {
    return `${min} 起`;
  }
  if (max !== null) {
    return `${max} 以下`;
  }
  return '未填写';
}

/** 规整技能列表（去空白项） */
function skillsOf(item: TalentSearchItem): string[] {
  if (!Array.isArray(item.skills)) {
    return [];
  }
  return item.skills
    .map((skill) => (typeof skill === 'string' ? skill.trim() : ''))
    .filter((skill) => skill !== '');
}

function visibleSkills(item: TalentSearchItem): string[] {
  return skillsOf(item).slice(0, MAX_SKILL_TAGS);
}

function hiddenSkillCount(item: TalentSearchItem): number {
  return Math.max(0, skillsOf(item).length - MAX_SKILL_TAGS);
}

/** 超出前 8 个的技能（折叠标签的悬浮提示） */
function hiddenSkillsTitle(item: TalentSearchItem): string {
  return skillsOf(item).slice(MAX_SKILL_TAGS).join('、');
}

/** 最近经历主文案：`company · title` */
function experienceMain(exp: TalentLatestExperience): string {
  const company = trimmed(exp.company) || '未填写公司';
  const title = trimmed(exp.title) || '未填写职位';
  return `${company} · ${title}`;
}

/** 最近经历起止：`startDate~endDate`（结束时间为空显示「至今」） */
function experiencePeriod(exp: TalentLatestExperience): string {
  const start = trimmed(exp.startDate) || '?';
  const end = trimmed(exp.endDate) || '至今';
  return `${start}~${end}`;
}

// 首次进入即加载第一页公开简历
onMounted(() => {
  void loadTalents();
});
</script>

<template>
  <div class="talent-page">
    <p class="page-hint">仅展示候选人主动开放公开的简历摘要</p>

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
          <el-card
            v-for="item in items"
            :key="item.resumeId"
            shadow="hover"
            class="talent-card"
          >
            <div class="talent-head">
              <div class="talent-head-left">
                <span class="talent-name">{{ item.name || '匿名候选人' }}</span>
                <el-tag
                  v-if="trimmed(item.workType)"
                  type="primary"
                  effect="light"
                  size="small"
                >
                  {{ workTypeLabel(item.workType) }}
                </el-tag>
              </div>
              <span class="talent-updated">更新于 {{ formatDateTime(item.updatedAt) }}</span>
            </div>

            <div class="talent-fields">
              <div class="talent-field">
                <span class="field-label">期望城市</span>
                <span class="field-value">{{ displayField(item.expectedCity) }}</span>
              </div>
              <div class="talent-field">
                <span class="field-label">期望职位</span>
                <span class="field-value">{{ displayField(item.expectedCategory) }}</span>
              </div>
              <div class="talent-field">
                <span class="field-label">期望薪资</span>
                <span class="field-value">{{ formatExpectedSalary(item) }}</span>
              </div>
            </div>

            <div class="talent-row">
              <span class="field-label">技能标签</span>
              <div v-if="skillsOf(item).length > 0" class="skill-tags">
                <el-tag
                  v-for="(skill, index) in visibleSkills(item)"
                  :key="index"
                  type="info"
                  effect="plain"
                  size="small"
                >
                  {{ skill }}
                </el-tag>
                <el-tooltip
                  v-if="hiddenSkillCount(item) > 0"
                  :content="hiddenSkillsTitle(item)"
                  placement="top"
                >
                  <el-tag type="info" effect="light" size="small" class="skill-more">
                    +{{ hiddenSkillCount(item) }}
                  </el-tag>
                </el-tooltip>
              </div>
              <span v-else class="field-empty">暂无技能标签</span>
            </div>

            <div class="talent-row">
              <span class="field-label">最近经历</span>
              <template v-if="item.latestExperience">
                <span class="exp-main">{{ experienceMain(item.latestExperience) }}</span>
                <span class="exp-period">{{ experiencePeriod(item.latestExperience) }}</span>
              </template>
              <span v-else class="field-empty">暂无经历</span>
            </div>
          </el-card>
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

.talent-card :deep(.el-card__body) {
  padding: 16px 20px;
}

.talent-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 12px;
}

.talent-head-left {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.talent-name {
  font-size: 16px;
  font-weight: 600;
  color: #1f2d3d;
}

.talent-updated {
  flex-shrink: 0;
  font-size: 12px;
  color: #909399;
}

.talent-fields {
  display: flex;
  flex-wrap: wrap;
  gap: 8px 32px;
  margin-bottom: 10px;
}

.talent-field {
  display: flex;
  align-items: baseline;
  gap: 8px;
  min-width: 150px;
}

.field-label {
  flex-shrink: 0;
  font-size: 13px;
  color: #909399;
}

.field-value {
  font-size: 14px;
  color: #303133;
}

.talent-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 10px;
}

.talent-row:last-child {
  margin-bottom: 0;
}

.skill-tags {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}

.skill-more {
  cursor: default;
}

.exp-main {
  font-size: 14px;
  color: #303133;
}

.exp-period {
  font-size: 12px;
  color: #909399;
}

.field-empty {
  font-size: 13px;
  color: #c0c4cc;
}

.pagination-bar {
  display: flex;
  justify-content: flex-end;
  margin-top: 16px;
}
</style>
