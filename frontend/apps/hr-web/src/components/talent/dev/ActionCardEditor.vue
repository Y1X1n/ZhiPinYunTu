<script setup lang="ts">
import { computed, ref } from 'vue';
import {
  ACTION_TYPE_OPTIONS,
  asStr,
  type DevActionItem,
  type DevEvidenceRef,
} from './devUtils';

const props = withDefaults(
  defineProps<{
    action: DevActionItem;
    index: number;
    canMoveUp?: boolean;
    canMoveDown?: boolean;
    availableRefs?: DevEvidenceRef[];
  }>(),
  {
    canMoveUp: true,
    canMoveDown: true,
    availableRefs: () => [],
  },
);

const emit = defineEmits<{
  patch: [patch: Partial<DevActionItem>];
  remove: [];
  'move-up': [];
  'move-down': [];
  'inspect-refs': [action: DevActionItem, ref?: DevEvidenceRef];
}>();

const titleM = computed({
  get: () => props.action.title,
  set: (v: string) => emit('patch', { title: v }),
});
const actionTypeM = computed({
  get: () => props.action.actionType,
  set: (v: string | number | undefined) => emit('patch', { actionType: asStr(v) }),
});
const actionDetailM = computed({
  get: () => props.action.actionDetail,
  set: (v: string) => emit('patch', { actionDetail: v }),
});
const rationaleM = computed({
  get: () => props.action.rationale,
  set: (v: string) => emit('patch', { rationale: v }),
});
const expectedOutcomeM = computed({
  get: () => props.action.expectedOutcome,
  set: (v: string) => emit('patch', { expectedOutcome: v }),
});
const durationHintM = computed({
  get: () => props.action.durationHint,
  set: (v: string) => emit('patch', { durationHint: v }),
});
const reviewMilestoneM = computed({
  get: () => props.action.reviewMilestone,
  set: (v: string) => emit('patch', { reviewMilestone: v }),
});
const prerequisitesM = computed({
  get: () => props.action.prerequisites.join('\n'),
  set: (v: string) => emit('patch', { prerequisites: v.split(/\r?\n/) }),
});
const riskNoteM = computed({
  get: () => props.action.riskNote,
  set: (v: string) => emit('patch', { riskNote: v }),
});

const refToAdd = ref('');

const remainingRefOptions = computed(() =>
  props.availableRefs.filter(
    (candidate) => !props.action.evidenceRefs.some((existing) => existing.id === candidate.id),
  ),
);

function removeRef(target: DevEvidenceRef): void {
  emit('patch', {
    evidenceRefs: props.action.evidenceRefs.filter(
      (item) => !(item.id === target.id && item.type === target.type),
    ),
  });
}

function onAddRef(val: unknown): void {
  const id = asStr(val);
  refToAdd.value = '';
  if (!id) return;
  const found = props.availableRefs.find((r) => r.id === id);
  if (!found) return;
  if (props.action.evidenceRefs.some((r) => r.id === found.id)) return;
  emit('patch', { evidenceRefs: [...props.action.evidenceRefs, { ...found }] });
}

function inspect(refItem?: DevEvidenceRef): void {
  emit('inspect-refs', props.action, refItem);
}
</script>

<template>
  <article class="action-card-editor" :data-action-key="action.actionKey" data-testid="action-card-editor">
    <header class="editor-head">
      <div class="head-left">
        <span class="index-tag zpy-num">#{{ index + 1 }}</span>
        <el-select
          :model-value="action.actionType"
          size="small"
          class="type-select"
          aria-label="措施类型"
          @update:model-value="actionTypeM = asStr($event)"
        >
          <el-option
            v-for="opt in ACTION_TYPE_OPTIONS"
            :key="opt.value"
            :label="opt.label"
            :value="opt.value"
          />
        </el-select>
        <el-tag v-if="action.isCustom" size="small" type="warning" effect="plain">自定义</el-tag>
        <el-tag v-else-if="action.measureId" size="small" type="info" effect="plain" class="measure-code">
          {{ action.measureId }}
        </el-tag>
      </div>
      <div class="head-actions">
        <el-button link size="small" :disabled="!canMoveUp" class="move-up-btn" @click="emit('move-up')">
          上移
        </el-button>
        <el-button link size="small" :disabled="!canMoveDown" class="move-down-btn" @click="emit('move-down')">
          下移
        </el-button>
        <el-button link size="small" type="danger" class="remove-action-btn" @click="emit('remove')">
          删除
        </el-button>
      </div>
    </header>

    <el-form label-position="top" size="small" class="editor-form" @submit.prevent>
      <el-form-item label="措施标题">
        <el-input v-model="titleM" maxlength="80" placeholder="请输入措施标题（80 字以内）" clearable />
      </el-form-item>

      <div class="form-grid-2">
        <el-form-item label="建议周期">
          <el-input v-model="durationHintM" placeholder="如：4 周 / 0–3 个月" />
        </el-form-item>
        <el-form-item label="复盘节点与衡量方式">
          <el-input v-model="reviewMilestoneM" placeholder="如：第 4 周完成阶段汇报并由导师反馈" />
        </el-form-item>
      </div>

      <el-form-item label="具体做法">
        <el-input
          v-model="actionDetailM"
          type="textarea"
          :rows="3"
          placeholder="说明培训主题与学习产出、轮岗目标岗位与交接安排，或历练角色与交付物"
        />
      </el-form-item>

      <el-form-item label="推荐理由">
        <el-input
          v-model="rationaleM"
          type="textarea"
          :rows="3"
          maxlength="500"
          placeholder="结合具体证据周期与发展目标说明理由（避免绝对化标签表述）"
        />
      </el-form-item>

      <el-form-item label="预期可观察产出">
        <el-input v-model="expectedOutcomeM" type="textarea" :rows="2" placeholder="说明完成后可观察、可检验的成果" />
      </el-form-item>

      <div class="form-grid-2">
        <el-form-item label="前置条件（每行一条）">
          <el-input v-model="prerequisitesM" type="textarea" :rows="2" placeholder="每行填写一项需协调的资源或前置条件" />
        </el-form-item>
        <el-form-item label="风险与注意事项（可选）">
          <el-input v-model="riskNoteM" type="textarea" :rows="2" placeholder="需关注的风险、适用边界或替代安排" />
        </el-form-item>
      </div>
    </el-form>

    <div class="editor-refs">
      <div class="refs-head">
        <span class="refs-label">证据引用</span>
        <el-select
          v-model="refToAdd"
          size="small"
          filterable
          clearable
          class="add-ref-select"
          placeholder="+ 关联证据"
          @update:model-value="onAddRef"
        >
          <el-option
            v-for="opt in remainingRefOptions"
            :key="`${opt.type}:${opt.id}`"
            :label="opt.label"
            :value="opt.id"
          />
        </el-select>
      </div>
      <div v-if="action.evidenceRefs.length > 0" class="refs-tags">
        <el-tag
          v-for="refItem in action.evidenceRefs"
          :key="`${refItem.type}:${refItem.id}`"
          size="small"
          closable
          effect="plain"
          class="ref-tag"
          :data-ref-id="refItem.id"
          @close="removeRef(refItem)"
          @click="inspect(refItem)"
        >
          {{ refItem.label || refItem.id }}
        </el-tag>
        <el-button link size="small" type="primary" class="inspect-all-btn" @click="inspect()">
          查看依据原文
        </el-button>
      </div>
      <span v-else class="no-refs">暂未关联证据引用</span>
    </div>
  </article>
</template>

<style scoped>
.action-card-editor {
  padding: 14px 16px;
  background: var(--zpy-surface);
  border: 1px solid var(--zpy-accent-line);
  border-radius: var(--zpy-radius);
  box-shadow: var(--zpy-shadow-xs);
}

.editor-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 10px;
  padding-bottom: 10px;
  border-bottom: 1px solid var(--zpy-line);
}

.head-left,
.head-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}

.head-actions .el-button + .el-button {
  margin-left: 0;
}

.index-tag {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.type-select {
  width: 124px;
}

.measure-code {
  max-width: 160px;
  overflow: hidden;
  text-overflow: ellipsis;
}

.editor-form :deep(.el-form-item) {
  margin-bottom: 10px;
}

.editor-form :deep(.el-form-item__label) {
  margin-bottom: 4px !important;
  font-size: 12px;
  line-height: 1.4;
}

.form-grid-2 {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

.editor-refs {
  margin-top: 4px;
  padding-top: 10px;
  border-top: 1px dashed var(--zpy-line-strong);
}

.refs-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 6px;
}

.refs-label {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.add-ref-select {
  width: 180px;
}

.refs-tags {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
}

.ref-tag {
  cursor: pointer;
}

.no-refs {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

@media (max-width: 900px) {
  .form-grid-2 {
    grid-template-columns: 1fr;
    gap: 0;
  }
}
</style>
