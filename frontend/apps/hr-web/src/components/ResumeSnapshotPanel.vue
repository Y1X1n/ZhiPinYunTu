<script setup lang="ts">
import { computed } from 'vue';
import type { ResumeSnapshot } from '../api';
import ZpyEmpty from './ZpyEmpty.vue';
import { workTypeLabel } from '../constants/labels';

/**
 * 简历快照展示（投递时固化，结构见 M1_CONTRACTS §5）：
 * basic / intent / educations / experiences / projects / skills / selfEvaluation。
 * 各分区空态友好展示。
 */
const props = defineProps<{
  snapshot: ResumeSnapshot | null;
}>();

const basic = computed(() => props.snapshot?.basic ?? null);
const intent = computed(() => props.snapshot?.intent ?? null);
const educations = computed(() => props.snapshot?.educations ?? []);
const experiences = computed(() => props.snapshot?.experiences ?? []);
const projects = computed(() => props.snapshot?.projects ?? []);
const skills = computed(() => props.snapshot?.skills ?? []);
const selfEvaluation = computed(() => props.snapshot?.selfEvaluation ?? '');
const hasSnapshot = computed(() => Boolean(props.snapshot));

function display(value: string | null | undefined): string {
  return typeof value === 'string' && value.trim() ? value : '-';
}

function formatPeriod(start?: string | null, end?: string | null): string {
  const startText = typeof start === 'string' && start.trim() ? start : '?';
  const endText = typeof end === 'string' && end.trim() ? end : '至今';
  return `${startText} - ${endText}`;
}

function formatGender(value?: string | null): string {
  if (!value) {
    return '-';
  }
  const map: Record<string, string> = { MALE: '男', FEMALE: '女', UNKNOWN: '-' };
  return map[value.toUpperCase()] ?? value;
}

function formatExpectSalary(min?: number | null, max?: number | null): string {
  const minValue = typeof min === 'number' ? min : null;
  const maxValue = typeof max === 'number' ? max : null;
  if (minValue !== null && maxValue !== null) {
    return `${minValue}-${maxValue} 元/月`;
  }
  if (minValue !== null) {
    return `${minValue} 元/月起`;
  }
  if (maxValue !== null) {
    return `${maxValue} 元/月以下`;
  }
  return '-';
}
</script>

<template>
  <div class="resume-snapshot">
    <ZpyEmpty v-if="!hasSnapshot" compact description="暂无简历快照" :size="40" />

    <template v-else>
      <section class="snapshot-section">
        <h4 class="snapshot-heading">基本信息</h4>
        <el-descriptions :column="3" border size="small">
          <el-descriptions-item label="姓名">{{ display(basic?.name) }}</el-descriptions-item>
          <el-descriptions-item label="手机号">{{ display(basic?.phone) }}</el-descriptions-item>
          <el-descriptions-item label="邮箱">{{ display(basic?.email) }}</el-descriptions-item>
          <el-descriptions-item label="性别">{{ formatGender(basic?.gender) }}</el-descriptions-item>
          <el-descriptions-item label="出生日期">{{ display(basic?.birthday) }}</el-descriptions-item>
        </el-descriptions>
      </section>

      <section class="snapshot-section">
        <h4 class="snapshot-heading">求职意向</h4>
        <el-descriptions :column="3" border size="small">
          <el-descriptions-item label="期望城市">
            {{ display(intent?.expectedCity) }}
          </el-descriptions-item>
          <el-descriptions-item label="期望职位">
            {{ display(intent?.expectedCategory) }}
          </el-descriptions-item>
          <el-descriptions-item label="工作类型">
            {{ workTypeLabel(intent?.workType) }}
          </el-descriptions-item>
          <el-descriptions-item label="期望薪资">
            {{ formatExpectSalary(intent?.expectedSalaryMin, intent?.expectedSalaryMax) }}
          </el-descriptions-item>
        </el-descriptions>
      </section>

      <section class="snapshot-section">
        <h4 class="snapshot-heading">教育经历</h4>
        <template v-if="educations.length > 0">
          <div v-for="(edu, index) in educations" :key="index" class="record-item">
            <div class="record-head">
              <span class="record-main">{{ display(edu.school) }}</span>
              <span class="record-time zpy-num">{{ formatPeriod(edu.startDate, edu.endDate) }}</span>
            </div>
            <div class="record-sub">{{ display(edu.major) }} · {{ display(edu.degree) }}</div>
          </div>
        </template>
        <p v-else class="empty-text">暂无教育经历</p>
      </section>

      <section class="snapshot-section">
        <h4 class="snapshot-heading">工作经历</h4>
        <template v-if="experiences.length > 0">
          <div v-for="(exp, index) in experiences" :key="index" class="record-item">
            <div class="record-head">
              <span class="record-main">{{ display(exp.company) }}</span>
              <span class="record-time zpy-num">{{ formatPeriod(exp.startDate, exp.endDate) }}</span>
            </div>
            <div class="record-sub">{{ display(exp.title) }}</div>
            <p v-if="exp.description" class="record-desc">{{ exp.description }}</p>
          </div>
        </template>
        <p v-else class="empty-text">暂无工作经历</p>
      </section>

      <section class="snapshot-section">
        <h4 class="snapshot-heading">项目经历</h4>
        <template v-if="projects.length > 0">
          <div v-for="(proj, index) in projects" :key="index" class="record-item">
            <div class="record-head">
              <span class="record-main">{{ display(proj.name) }}</span>
              <span class="record-time zpy-num">{{ formatPeriod(proj.startDate, proj.endDate) }}</span>
            </div>
            <div class="record-sub">{{ display(proj.role) }}</div>
            <p v-if="proj.description" class="record-desc">{{ proj.description }}</p>
          </div>
        </template>
        <p v-else class="empty-text">暂无项目经历</p>
      </section>

      <section class="snapshot-section">
        <h4 class="snapshot-heading">技能标签</h4>
        <div v-if="skills.length > 0" class="skill-tags">
          <el-tag v-for="(skill, index) in skills" :key="index" type="info" effect="plain">
            {{ skill }}
          </el-tag>
        </div>
        <p v-else class="empty-text">暂无技能标签</p>
      </section>

      <section class="snapshot-section">
        <h4 class="snapshot-heading">自我评价</h4>
        <p v-if="selfEvaluation" class="self-eval">{{ selfEvaluation }}</p>
        <p v-else class="empty-text">暂无自我评价</p>
      </section>
    </template>
  </div>
</template>

<style scoped>
.snapshot-section {
  margin-bottom: 24px;
}

.snapshot-section:last-child {
  margin-bottom: 0;
}

.snapshot-heading {
  display: flex;
  align-items: center;
  gap: 12px;
  margin: 0 0 12px;
  font-size: 13px;
  font-weight: 500;
  line-height: 1.4;
  color: var(--zpy-ink);
}

.snapshot-heading::after {
  flex: 1;
  height: 1px;
  content: '';
  background-color: var(--zpy-line);
}

.record-item {
  padding: 12px 16px;
  margin-bottom: 8px;
  background-color: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.record-item:last-child {
  margin-bottom: 0;
}

.record-head {
  display: flex;
  align-items: baseline;
  justify-content: space-between;
  gap: 12px;
}

.record-main {
  font-size: 14px;
  font-weight: 500;
  color: var(--zpy-ink);
}

.record-time {
  flex-shrink: 0;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.record-sub {
  margin-top: 4px;
  font-size: 13px;
  color: var(--zpy-ink-2);
}

.record-desc {
  margin: 8px 0 0;
  font-size: 13px;
  line-height: 1.7;
  color: var(--zpy-ink-2);
  white-space: pre-wrap;
}

.skill-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.self-eval {
  padding: 12px 16px;
  margin: 0;
  font-size: 13px;
  line-height: 1.8;
  color: var(--zpy-ink-2);
  white-space: pre-wrap;
  background-color: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.empty-text {
  margin: 0;
  font-size: 13px;
  color: var(--zpy-ink-3);
}
</style>
