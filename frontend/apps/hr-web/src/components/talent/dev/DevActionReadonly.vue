<script setup lang="ts">
import { readableMeasure } from '../kb/kbMeta';
import { computed } from 'vue';
import {
  actionTypeLabel,
  actionTypeTag,
  type DevActionItem,
  type DevEvidenceRef,
} from './devUtils';

const props = withDefaults(
  defineProps<{
    action: DevActionItem;
    showRefs?: boolean;
    refsClickable?: boolean;
  }>(),
  {
    showRefs: true,
    refsClickable: true,
  },
);

const emit = defineEmits<{
  'inspect-refs': [action: DevActionItem, ref?: DevEvidenceRef];
}>();

const actionDescription = computed(() => {
  const action = props.action;
  return action.isCustom ? action.actionDetail : readableMeasure(action.actionDetail || '');
});

const prerequisiteText = computed(() => {
  const items = (props.action.prerequisites || []).map((p) => p.trim()).filter(Boolean);
  return items.length > 0 ? items.join('；') : '—';
});

const evidenceLevelText = computed(() => {
  const lv = props.action.evidenceLevel;
  if (lv === 'HIGH') return '高';
  if (lv === 'MEDIUM') return '中';
  if (lv === 'LOW') return '低';
  return lv || '';
});

function dash(v: string): string {
  return v && v.trim() ? v : '—';
}

function openRef(ref: DevEvidenceRef): void {
  if (!props.refsClickable) return;
  emit('inspect-refs', props.action, ref);
}
</script>

<template>
  <article class="dev-action-readonly" :data-action-key="action.actionKey" data-testid="dev-action-readonly">
    <header class="card-top">
      <div class="title-wrap">
        <el-tag size="small" :type="actionTypeTag(action.actionType)" effect="light" class="type-tag">
          {{ actionTypeLabel(action.actionType) }}
        </el-tag>
        <h4 class="action-title">{{ dash(action.title) }}</h4>
      </div>
      <div class="meta-tags">
        <el-tag v-if="action.isCustom" size="small" type="warning" effect="plain">自定义</el-tag>
        <el-tag v-if="evidenceLevelText" size="small" type="info" effect="plain">
          证据强度 {{ evidenceLevelText }}
        </el-tag>
      </div>
    </header>

    <dl class="action-fields">
      <div class="field-row full">
        <dt>推荐理由</dt>
        <dd>{{ dash(action.rationale) }}</dd>
      </div>
      <div class="field-row full">
        <dt>具体做法</dt>
        <dd>
          {{ dash(actionDescription) }}
          <details v-if="actionDescription !== action.actionDetail && action.actionDetail">
            <summary>核对原文</summary>
            {{ action.actionDetail }}
          </details>
        </dd>
      </div>
      <div class="field-row full">
        <dt>预期产出</dt>
        <dd>{{ dash(action.expectedOutcome) }}</dd>
      </div>
      <div class="field-grid-2">
        <div class="field-row">
          <dt>建议周期</dt>
          <dd>{{ dash(action.durationHint) }}</dd>
        </div>
        <div class="field-row">
          <dt>复盘节点</dt>
          <dd>{{ dash(action.reviewMilestone) }}</dd>
        </div>
      </div>
      <div class="field-row full">
        <dt>前置条件</dt>
        <dd>{{ prerequisiteText }}</dd>
      </div>
      <div class="field-row full risk-row">
        <dt>风险备注</dt>
        <dd>{{ dash(action.riskNote) }}</dd>
      </div>
    </dl>

    <footer v-if="showRefs" class="refs-footer">
      <span class="refs-label">证据依据</span>
      <div v-if="action.evidenceRefs.length > 0" class="refs-list">
        <template v-for="refItem in action.evidenceRefs" :key="`${refItem.type}:${refItem.id}`">
          <button
            v-if="refsClickable"
            type="button"
            class="ref-capsule"
            :data-ref-id="refItem.id"
            :title="`查看依据：${refItem.label}`"
            @click="openRef(refItem)"
          >
            {{ refItem.label || refItem.id }}
          </button>
          <span v-else class="ref-capsule is-static">{{ refItem.label || refItem.id }}</span>
        </template>
      </div>
      <span v-else-if="action.manualUncited" class="refs-empty">人工补充，未引证</span>
      <span v-else class="refs-empty">{{ action.evidenceCategories?.join('、') || '—' }}</span>
    </footer>
  </article>
</template>

<style scoped>
.dev-action-readonly {
  padding: 16px 18px;
  background: var(--zpy-surface);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
  box-shadow: var(--zpy-shadow-xs);
}

.card-top {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-start;
  justify-content: space-between;
  gap: 8px 12px;
  margin-bottom: 12px;
}

.title-wrap {
  display: flex;
  align-items: center;
  gap: 8px;
  min-width: 0;
  flex: 1;
}

.type-tag {
  flex: none;
}

.action-title {
  margin: 0;
  font-size: 14px;
  font-weight: 600;
  line-height: 1.5;
  color: var(--zpy-ink);
  word-break: break-word;
}

.meta-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
}

.action-fields {
  margin: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.field-grid-2 {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 10px 16px;
}

.field-row {
  min-width: 0;
  padding: 8px 10px;
  background: var(--zpy-surface-2);
  border-radius: var(--zpy-radius-sm);
}

.field-row dt {
  margin-bottom: 2px;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.field-row dd {
  margin: 0;
  font-size: 13px;
  line-height: 1.65;
  color: var(--zpy-ink-2);
  word-break: break-word;
  white-space: pre-wrap;
}

.risk-row dd {
  color: var(--zpy-ink-3);
}

.refs-footer {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-top: 12px;
  padding-top: 10px;
  border-top: 1px dashed var(--zpy-line-strong);
}

.refs-label {
  font-size: 12px;
  color: var(--zpy-ink-3);
  flex: none;
}

.refs-list {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.ref-capsule {
  display: inline-flex;
  align-items: center;
  max-width: 100%;
  padding: 2px 10px;
  font-family: var(--zpy-font);
  font-size: 12px;
  line-height: 20px;
  color: var(--zpy-accent);
  background: var(--zpy-accent-soft);
  border: 1px solid var(--zpy-accent-line);
  border-radius: 999px;
  cursor: pointer;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  transition: background-color var(--zpy-dur-fast) var(--zpy-ease), border-color var(--zpy-dur-fast) var(--zpy-ease);
}

.ref-capsule:hover {
  background: #dde3fa;
  border-color: var(--zpy-accent);
}

.ref-capsule.is-static {
  cursor: default;
  color: var(--zpy-ink-2);
  background: var(--zpy-surface-3);
  border-color: var(--zpy-line);
}

.ref-capsule.is-static:hover {
  background: var(--zpy-surface-3);
  border-color: var(--zpy-line);
}

.refs-empty {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

@media (max-width: 900px) {
  .field-grid-2 {
    grid-template-columns: 1fr;
  }
}
summary { color: var(--zpy-accent); cursor: pointer; font-size: 13px; }
</style>
