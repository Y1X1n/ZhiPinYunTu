<script setup lang="ts">
import { ref, watch } from 'vue';

const props = withDefaults(
  defineProps<{
    modelValue: string[];
    placeholder?: string;
    addLabel?: string;
    disabled?: boolean;
  }>(),
  {
    placeholder: '请输入一条内容',
    addLabel: '添加一项',
    disabled: false,
  },
);

const emit = defineEmits<{
  'update:modelValue': [value: string[]];
}>();

const rows = ref<string[]>([]);

function sameList(a: string[], b: string[]): boolean {
  return a.length === b.length && a.every((item, idx) => item === b[idx]);
}

watch(
  () => props.modelValue,
  (val) => {
    const next = Array.isArray(val) ? val.map((v) => String(v ?? '')) : [];
    if (next.length === 0) {
      if (rows.value.some((r) => r.trim() !== '') || rows.value.length === 0) {
        rows.value = [''];
      }
      return;
    }
    if (!sameList(next, rows.value)) {
      rows.value = [...next];
    }
  },
  { immediate: true, deep: true },
);

function onInput(index: number, value: string): void {
  const next = [...rows.value];
  next[index] = value;
  rows.value = next;
  emit('update:modelValue', next);
}

function addRow(): void {
  const next = [...rows.value, ''];
  rows.value = next;
  emit('update:modelValue', next);
}

function removeRow(index: number): void {
  const next = rows.value.filter((_, idx) => idx !== index);
  rows.value = next.length ? next : [''];
  emit('update:modelValue', next.length ? next : ['']);
}
</script>

<template>
  <div class="str-list-input">
    <div v-for="(row, index) in rows" :key="index" class="str-list-row">
      <span class="str-list-index zpy-num">{{ index + 1 }}</span>
      <el-input
        :model-value="row"
        :placeholder="placeholder"
        :disabled="disabled"
        class="str-list-field"
        @update:model-value="onInput(index, $event)"
      />
      <el-button
        text
        type="danger"
        size="small"
        :disabled="disabled"
        class="str-list-remove"
        @click="removeRow(index)"
      >
        删除
      </el-button>
    </div>
    <div class="str-list-footer">
      <el-button size="small" plain :disabled="disabled" class="str-list-add" @click="addRow">
        + {{ addLabel }}
      </el-button>
      <span class="str-list-hint">保存时自动忽略空白行</span>
    </div>
  </div>
</template>

<style scoped>
.str-list-input {
  width: 100%;
}

.str-list-row {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 8px;
}

.str-list-index {
  flex: none;
  width: 22px;
  font-size: 12px;
  color: var(--zpy-ink-3);
  text-align: right;
}

.str-list-field {
  flex: 1;
  min-width: 0;
}

.str-list-remove {
  flex: none;
  margin-left: 0 !important;
}

.str-list-footer {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 4px;
}

.str-list-hint {
  font-size: 12px;
  color: var(--zpy-ink-3);
}
</style>
