<script setup lang="ts">
import { computed } from 'vue';
import type { KbEntry } from '../../../api/talentKb';
import {
  actionTypeLabel,
  actionTypeTag,
  dimensionLabel,
  isPlainObject,
  parseStructured,
  starStageLabel,
  toStrList,
  toText,
} from './kbMeta';

const props = defineProps<{
  item: KbEntry;
}>();

const s = computed(() => parseStructured(props.item));

const behaviorIndicators = computed(() => toStrList(s.value.behaviorIndicators));
const triggerKeywords = computed(() => toStrList(s.value.triggerKeywords));
const followUpTemplates = computed(() => toStrList(s.value.followUpTemplates));
const evidenceRequirements = computed(() => toStrList(s.value.evidenceRequirements));
const sellingPoints = computed(() => toStrList(s.value.sellingPoints));
const candidateQuestions = computed(() => toStrList(s.value.candidateQuestions));
const forbiddenPromises = computed(() => toStrList(s.value.forbiddenPromises));
const targetDimensions = computed(() => toStrList(s.value.targetDimensions));
const applicableJobFamilies = computed(() => toStrList(s.value.applicableJobFamilies));
const prerequisites = computed(() => toStrList(s.value.prerequisites));

const probeWhenText = computed(() => {
  const raw = s.value.probeWhenSignals;
  if (Array.isArray(raw)) return raw.map((v) => toText(v)).filter(Boolean).join('；');
  return toText(raw);
});

interface AnchorLevelView {
  level: number;
  label: string;
  behaviorDesc: string;
}

const anchorLevels = computed<AnchorLevelView[]>(() => {
  const raw = Array.isArray(s.value.levels) ? s.value.levels : [];
  const list = raw
    .filter((item): item is Record<string, unknown> => isPlainObject(item))
    .map((item, idx) => ({
      level: Number(item.level ?? idx + 1) || idx + 1,
      label: toText(item.label),
      behaviorDesc: toText(item.behaviorDesc),
    }))
    .sort((a, b) => a.level - b.level);
  return list;
});

const otherStructuredKeys = computed<string[]>(() => {
  if (props.item.kbType && ['COMPETENCY', 'STAR_METHOD', 'ANCHOR', 'ATTRACTION', 'DEV_MEASURE'].includes(props.item.kbType)) {
    return [];
  }
  return Object.keys(s.value);
});
</script>

<template>
  <div class="kb-item-preview" :class="`kb-type-${item.kbType}`">
    <!-- 岗位胜任要求 -->
    <template v-if="item.kbType === 'COMPETENCY'">
      <div class="pv-tags">
        <el-tag v-if="s.dimensionName || item.dimensionCode" size="small" type="primary" effect="plain">
          {{ s.dimensionName ? toText(s.dimensionName) : item.dimensionCode }}
        </el-tag>
        <el-tag v-if="item.dimensionCode && toText(s.dimensionName)" size="small" type="info" effect="plain" class="mono-tag">
          {{ item.dimensionCode }}
        </el-tag>
        <el-tag v-if="s.requiredLevel" size="small" type="info" effect="plain">
          要求层级：{{ toText(s.requiredLevel) }}
        </el-tag>
        <el-tag size="small" :type="s.isRequiredCheckpoint === false ? 'info' : 'warning'" effect="light">
          {{ s.isRequiredCheckpoint === false ? '非必考考察点' : '必考考察点' }}
        </el-tag>
      </div>
      <div class="pv-block">
        <div class="pv-label">可观察行为指标（{{ behaviorIndicators.length }}）</div>
        <ul v-if="behaviorIndicators.length" class="pv-list">
          <li v-for="(text, idx) in behaviorIndicators" :key="idx">{{ text }}</li>
        </ul>
        <p v-else class="pv-muted">暂未填写行为指标</p>
      </div>
    </template>

    <!-- STAR 追问方法卡 -->
    <template v-else-if="item.kbType === 'STAR_METHOD'">
      <div class="pv-tags">
        <el-tag size="small" type="primary" effect="dark">{{ starStageLabel(s.stage) }}</el-tag>
        <el-tag v-if="s.needsStructuredFill" size="small" type="warning">待补全结构化字段</el-tag>
      </div>
      <div class="pv-block">
        <div class="pv-label">触发关键词（正则，{{ triggerKeywords.length }}）</div>
        <div v-if="triggerKeywords.length" class="pv-chips">
          <el-tag v-for="kw in triggerKeywords" :key="kw" size="small" effect="plain" class="kw-chip">{{ kw }}</el-tag>
        </div>
        <p v-else class="pv-muted">暂未配置触发关键词</p>
      </div>
      <div v-if="followUpTemplates.length" class="pv-block">
        <div class="pv-label">示范追问模板</div>
        <ul class="pv-list">
          <li v-for="(tpl, idx) in followUpTemplates" :key="idx">{{ tpl }}</li>
        </ul>
      </div>
      <div class="pv-compare">
        <div class="pv-col is-good">
          <div class="pv-col-title">好问题示例</div>
          <p class="pv-para">{{ toText(s.goodQuestionExample, '暂未填写') }}</p>
        </div>
        <div class="pv-col is-bad">
          <div class="pv-col-title">差问题示例</div>
          <p class="pv-para">{{ toText(s.badQuestionExample, '暂未填写') }}</p>
        </div>
      </div>
      <p v-if="probeWhenText" class="pv-note">何时追问：{{ probeWhenText }}</p>
    </template>

    <!-- 分档评价锚点 -->
    <template v-else-if="item.kbType === 'ANCHOR'">
      <div class="pv-tags">
        <el-tag v-if="item.dimensionCode || s.dimensionCode" size="small" type="primary" effect="plain">
          维度：{{ dimensionLabel(toText(item.dimensionCode || s.dimensionCode)) }}
        </el-tag>
        <el-tag size="small" :type="anchorLevels.length === 5 ? 'success' : 'warning'" effect="light">
          已配置 {{ anchorLevels.length }} / 5 档
        </el-tag>
      </div>
      <div v-if="anchorLevels.length" class="anchor-levels">
        <div v-for="lv in anchorLevels" :key="lv.level" class="anchor-level-row">
          <span class="anchor-level-badge zpy-num" :class="`lv-${lv.level}`">L{{ lv.level }}</span>
          <div class="anchor-level-body">
            <div class="anchor-level-label">{{ lv.label || `第 ${lv.level} 级` }}</div>
            <p class="anchor-level-desc">{{ lv.behaviorDesc || '未填写行为描述' }}</p>
          </div>
        </div>
      </div>
      <p v-else class="pv-muted">暂未配置 1–5 级锚点行为描述</p>
      <div v-if="evidenceRequirements.length" class="pv-block">
        <div class="pv-label">证据要求</div>
        <ul class="pv-list">
          <li v-for="(req, idx) in evidenceRequirements" :key="idx">{{ req }}</li>
        </ul>
      </div>
    </template>

    <!-- 人才吸引沟通要点 -->
    <template v-else-if="item.kbType === 'ATTRACTION'">
      <div class="pv-compare">
        <div class="pv-col is-good">
          <div class="pv-col-title">可讲事实点（{{ sellingPoints.length }}）</div>
          <ul v-if="sellingPoints.length" class="pv-list compact">
            <li v-for="(pt, idx) in sellingPoints" :key="idx">{{ pt }}</li>
          </ul>
          <p v-else class="pv-muted">暂未填写可讲事实点</p>
          <p v-if="s.sourceNote" class="pv-source-note">依据：{{ toText(s.sourceNote) }}</p>
          <template v-if="candidateQuestions.length">
            <div class="pv-label inner">候选人常见顾虑（{{ candidateQuestions.length }}）</div>
            <ul class="pv-list compact">
              <li v-for="(q, idx) in candidateQuestions" :key="idx">{{ q }}</li>
            </ul>
          </template>
        </div>
        <div class="pv-col is-bad">
          <div class="pv-col-title">禁止承诺话术（{{ forbiddenPromises.length }}）</div>
          <ul v-if="forbiddenPromises.length" class="pv-list compact mono-list">
            <li v-for="(fp, idx) in forbiddenPromises" :key="idx">{{ fp }}</li>
          </ul>
          <p v-else class="pv-muted">暂未配置禁止承诺话术</p>
        </div>
      </div>
    </template>

    <!-- 发展措施库 -->
    <template v-else-if="item.kbType === 'DEV_MEASURE'">
      <div class="pv-tags">
        <el-tag size="small" :type="actionTypeTag(s.actionType)" effect="dark">{{ actionTypeLabel(s.actionType) }}</el-tag>
        <el-tag v-if="s.suggestedDuration" size="small" type="info" effect="plain">
          建议周期：{{ toText(s.suggestedDuration) }}
        </el-tag>
        <el-tag v-if="s.reviewCadence" size="small" type="info" effect="plain">
          复盘节点：{{ toText(s.reviewCadence) }}
        </el-tag>
      </div>
      <div class="pv-block">
        <div class="pv-label">目标能力差距维度（{{ targetDimensions.length }}）</div>
        <div v-if="targetDimensions.length" class="pv-chips">
          <el-tag v-for="dim in targetDimensions" :key="dim" size="small" type="primary" effect="plain" :title="dim">
            {{ dimensionLabel(dim) }}
          </el-tag>
        </div>
        <p v-else class="pv-muted">未指定目标维度</p>
      </div>
      <div class="pv-block">
        <div class="pv-label">适用岗位族</div>
        <div v-if="applicableJobFamilies.length" class="pv-chips">
          <el-tag v-for="jf in applicableJobFamilies" :key="jf" size="small" effect="plain">
            {{ jf === '*' ? '通用（全部岗位族）' : jf }}
          </el-tag>
        </div>
        <span v-else class="pv-muted">通用</span>
      </div>
      <p v-if="s.targetRoleHint" class="pv-note">轮岗/历练建议：{{ toText(s.targetRoleHint) }}</p>
      <div v-if="prerequisites.length" class="pv-block">
        <div class="pv-label">前置条件</div>
        <ul class="pv-list compact">
          <li v-for="(pre, idx) in prerequisites" :key="idx">{{ pre }}</li>
        </ul>
      </div>
    </template>

    <!-- 兜底通用展示 -->
    <template v-else>
      <div v-if="otherStructuredKeys.length" class="pv-block">
        <div class="pv-chips">
          <el-tag v-for="key in otherStructuredKeys" :key="key" size="small" type="info" effect="plain">
            {{ key }}
          </el-tag>
        </div>
      </div>
    </template>
  </div>
</template>

<style scoped>
.kb-item-preview {
  font-size: 13px;
  line-height: 1.6;
  color: var(--zpy-ink-2);
}

.pv-tags {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  margin-bottom: 10px;
}

.mono-tag {
  font-family: var(--zpy-font-mono);
}

.pv-block {
  margin-top: 10px;
}

.pv-label {
  margin-bottom: 5px;
  font-size: 12px;
  font-weight: 500;
  color: var(--zpy-ink-2);
}

.pv-label.inner {
  margin-top: 10px;
}

.pv-list {
  margin: 0;
  padding-left: 18px;
  color: var(--zpy-ink);
}

.pv-list li {
  margin-bottom: 3px;
}

.pv-list.compact li {
  margin-bottom: 2px;
}

.mono-list {
  font-family: var(--zpy-font-mono);
  font-size: 12px;
  word-break: break-all;
}

.pv-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.kw-chip {
  font-family: var(--zpy-font-mono);
  font-size: 11px;
}

.pv-muted {
  margin: 2px 0;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.pv-note {
  margin: 8px 0 0;
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.pv-compare {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px;
  margin-top: 10px;
}

.pv-col {
  padding: 10px 12px;
  border-radius: var(--zpy-radius-sm);
  border: 1px solid var(--zpy-line);
  min-width: 0;
}

.pv-col.is-good {
  background: var(--zpy-success-soft);
  border-color: rgba(46, 125, 91, 0.16);
}

.pv-col.is-bad {
  background: var(--zpy-danger-soft);
  border-color: rgba(180, 60, 54, 0.16);
}

.pv-col-title {
  margin-bottom: 6px;
  font-size: 12px;
  font-weight: 600;
  color: var(--zpy-ink);
}

.pv-para {
  margin: 0;
  color: var(--zpy-ink);
  font-size: 12.5px;
  word-break: break-word;
}

.pv-source-note {
  margin: 8px 0 0;
  font-size: 11.5px;
  color: var(--zpy-ink-2);
  line-height: 1.5;
}

.anchor-levels {
  display: flex;
  flex-direction: column;
  gap: 7px;
}

.anchor-level-row {
  display: flex;
  align-items: flex-start;
  gap: 10px;
  padding: 7px 10px;
  background: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius-sm);
}

.anchor-level-badge {
  flex: none;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 22px;
  margin-top: 1px;
  border-radius: 5px;
  font-size: 12px;
  font-weight: 600;
  background: var(--zpy-surface-3);
  color: var(--zpy-ink-2);
}

.anchor-level-badge.lv-1,
.anchor-level-badge.lv-2 {
  background: var(--zpy-danger-soft);
  color: var(--zpy-danger);
}

.anchor-level-badge.lv-3 {
  background: var(--zpy-warning-soft);
  color: var(--zpy-warning);
}

.anchor-level-badge.lv-4,
.anchor-level-badge.lv-5 {
  background: var(--zpy-accent-soft);
  color: var(--zpy-accent);
}

.anchor-level-body {
  flex: 1;
  min-width: 0;
}

.anchor-level-label {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--zpy-ink);
}

.anchor-level-desc {
  margin: 2px 0 0;
  font-size: 12px;
  line-height: 1.55;
  color: var(--zpy-ink-2);
}

@media (max-width: 640px) {
  .pv-compare {
    grid-template-columns: 1fr;
  }
}
</style>
