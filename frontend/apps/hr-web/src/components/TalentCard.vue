<script setup lang="ts">
import { computed } from 'vue';
import type { TalentLatestExperience, TalentSearchItem } from '../api';
import { workTypeLabel } from '../constants/labels';
import { formatDateTime } from '../utils/format';

/**
 * 人才卡片（HR-CAND-06 手动搜索 / HR-CAND-07 按职位推荐共用）：
 * - 基础信息：姓名（脱敏）、工作类型、更新时间、期望城市 / 职位类别 / 薪资、技能标签（前 8 个 + 更多）、
 *   最近一段经历（company · title · startDate~endDate）；
 * - 按职位推荐模式（传入 matchCount / matchedSkills）：头部高亮「匹配 N 项」标签，
 *   并额外展示绿色「匹配技能」标签（与灰色技能标签区分）。
 */
const MAX_SKILL_TAGS = 8;
const MAX_MATCH_TAGS = 10;

const props = defineProps<{
  item: TalentSearchItem;
  /** 按职位推荐：命中关键词个数（为数字时展示「匹配 N 项」标签） */
  matchCount?: number | null;
  /** 按职位推荐：命中的技能 / 岗位关键词（高亮标签） */
  matchedSkills?: string[] | null;
}>();

/* ------------------------------ 匹配信息（推荐模式） ------------------------------ */

const showMatchCount = computed(
  () => typeof props.matchCount === 'number' && !Number.isNaN(props.matchCount),
);

const matchCountText = computed(() => `匹配 ${props.matchCount} 项`);

/** 命中技能 / 关键词：去空白、去重、最多 10 个 */
const matchedSkillList = computed<string[]>(() => {
  if (!Array.isArray(props.matchedSkills)) {
    return [];
  }
  const seen = new Set<string>();
  const result: string[] = [];
  for (const raw of props.matchedSkills) {
    const value = typeof raw === 'string' ? raw.trim() : '';
    if (value && !seen.has(value)) {
      seen.add(value);
      result.push(value);
      if (result.length >= MAX_MATCH_TAGS) {
        break;
      }
    }
  }
  return result;
});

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
</script>

<template>
  <el-card shadow="never" class="talent-card">
    <div class="talent-head">
      <div class="talent-head-left">
        <span class="talent-name">{{ item.name || '匿名候选人' }}</span>
        <el-tag v-if="trimmed(item.workType)" type="primary" effect="light" size="small">
          {{ workTypeLabel(item.workType) }}
        </el-tag>
        <el-tag
          v-if="showMatchCount"
          type="success"
          effect="light"
          size="small"
          class="match-count-tag"
        >
          {{ matchCountText }}
        </el-tag>
      </div>
      <span class="talent-updated zpy-num">更新于 {{ formatDateTime(item.updatedAt) }}</span>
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
        <span class="field-value zpy-num">{{ formatExpectedSalary(item) }}</span>
      </div>
    </div>

    <!-- 按职位推荐：命中技能 / 关键词高亮（绿色标签，与下方灰色技能标签区分） -->
    <div v-if="matchedSkillList.length > 0" class="talent-row match-row">
      <span class="field-label">匹配技能</span>
      <div class="skill-tags">
        <el-tag
          v-for="(skill, index) in matchedSkillList"
          :key="index"
          type="success"
          effect="light"
          size="small"
        >
          {{ skill }}
        </el-tag>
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
        <el-tooltip v-if="hiddenSkillCount(item) > 0" :content="hiddenSkillsTitle(item)" placement="top">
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
</template>

<style scoped>
.talent-card {
  transition: border-color var(--zpy-dur-fast) var(--zpy-ease);
}

.talent-card:hover {
  border-color: var(--zpy-line-strong);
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
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  min-width: 0;
}

.talent-name {
  font-size: 16px;
  font-weight: 600;
  color: var(--zpy-ink);
}

.talent-updated {
  flex-shrink: 0;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.talent-fields {
  display: flex;
  flex-wrap: wrap;
  gap: 8px 32px;
  margin-bottom: 12px;
}

.talent-field {
  display: flex;
  align-items: baseline;
  gap: 8px;
  min-width: 150px;
}

.field-label {
  flex-shrink: 0;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.field-value {
  font-size: 13px;
  color: var(--zpy-ink);
}

.talent-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
}

.talent-row:last-child {
  margin-bottom: 0;
}

.match-row {
  padding: 8px 12px;
  background-color: var(--zpy-success-soft);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.match-row .field-label {
  color: var(--zpy-success);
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
  font-size: 13px;
  color: var(--zpy-ink);
}

.exp-period {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.field-empty {
  font-size: 13px;
  color: var(--zpy-ink-3);
}
</style>
