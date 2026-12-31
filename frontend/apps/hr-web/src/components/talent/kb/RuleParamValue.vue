<script setup lang="ts">
import { computed, ref, watch } from 'vue';

const props = withDefaults(
  defineProps<{
    value: unknown;
    disabled?: boolean;
  }>(),
  {
    disabled: false,
  },
);

const emit = defineEmits<{
  'update:value': [value: unknown];
  invalid: [value: boolean];
}>();

const kind = computed<'number' | 'boolean' | 'string' | 'json'>(() => {
  const v = props.value;
  if (typeof v === 'number') return 'number';
  if (typeof v === 'boolean') return 'boolean';
  if (typeof v === 'string') return 'string';
  return 'json';
});

const kindLabel = computed(() => {
  switch (kind.value) {
    case 'number':
      return '数值';
    case 'boolean':
      return '开关';
    case 'string':
      return '文本';
    default:
      return 'JSON';
  }
});

function compactJson(v: unknown): string {
  try {
    return JSON.stringify(v) ?? '';
  } catch {
    return '';
  }
}

const jsonText = ref(compactJson(props.value));
const jsonInvalid = ref(false);
watch(jsonInvalid, invalid => emit('invalid', invalid), { flush: 'sync' });
let lastEmittedJson = compactJson(props.value);

watch(
  () => props.value,
  (val) => {
    const serialized = compactJson(val);
    if (serialized !== lastEmittedJson) {
      lastEmittedJson = serialized;
      jsonText.value = serialized;
      jsonInvalid.value = false;
    }
  },
);

function onNumberChange(val: number | undefined): void {
  emit('update:value', typeof val === 'number' && Number.isFinite(val) ? val : 0);
}

function onJsonInput(text: string): void {
  jsonText.value = text;
  const trimmed = text.trim();
  try {
    const parsed: unknown = JSON.parse(trimmed);
    if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed) !== Array.isArray(props.value)) {
      jsonInvalid.value = true;
      return;
    }
    jsonInvalid.value = false;
    lastEmittedJson = compactJson(parsed);
    emit('update:value', parsed);
    return;
  } catch {
    // 字符串数组额外兼容逗号分隔输入，降低手工编写 JSON 出错概率
  }
  if (Array.isArray(props.value) && props.value.every(item => typeof item === 'string')
      && trimmed && !/[\[\]{}"]/.test(trimmed)) {
    const parts = trimmed
      .split(/[,，]/)
      .map((s) => s.trim())
      .filter(Boolean);
    if (parts.length) {
      jsonInvalid.value = false;
      lastEmittedJson = compactJson(parts);
      emit('update:value', parts);
      return;
    }
  }
  jsonInvalid.value = true;
}
</script>

<template>
  <div class="rule-param-value">
    <el-input-number
      v-if="kind === 'number'"
      :model-value="Number(value)"
      :disabled="disabled"
      :step="Number.isInteger(Number(value)) ? 1 : 0.05"
      controls-position="right"
      class="param-number-input"
      @update:model-value="onNumberChange"
    />
    <el-switch
      v-else-if="kind === 'boolean'"
      :model-value="Boolean(value)"
      :disabled="disabled"
      active-text="是"
      inactive-text="否"
      @change="emit('update:value', Boolean($event))"
    />
    <el-input
      v-else-if="kind === 'string'"
      :model-value="String(value)"
      :disabled="disabled"
      placeholder="输入文本参数"
      @update:model-value="emit('update:value', $event)"
    />
    <div v-else class="param-json-wrap">
      <el-input
        :model-value="jsonText"
        :aria-invalid="jsonInvalid"
        type="textarea"
        :rows="2"
        :disabled="disabled"
        placeholder='JSON 数组/对象，字符串数组也支持逗号分隔，如 ["a","b"]'
        class="param-json-input"
        @update:model-value="onJsonInput"
      />
      <div v-if="jsonInvalid" role="alert" class="json-error-tip">
        格式不正确，请输入有效的{{ Array.isArray(value) ? '数组' : '对象' }}。
      </div>
    </div>
    <span class="param-type-badge zpy-num">{{ kindLabel }}</span>
  </div>
</template>

<style scoped>
.rule-param-value {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
}

.param-number-input {
  flex: 1;
  min-width: 0;
}

.param-json-wrap {
  flex: 1;
  min-width: 0;
}

.json-error-tip {
  margin-top: 3px;
  font-size: 11.5px;
  color: var(--zpy-danger);
}

.param-type-badge {
  flex: none;
  font-size: 11px;
  color: var(--zpy-ink-3);
  background: var(--zpy-surface-3);
  border-radius: 4px;
  padding: 1px 6px;
}
</style>
