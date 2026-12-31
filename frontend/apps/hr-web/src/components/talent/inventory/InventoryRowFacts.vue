<script setup lang="ts">
import { computed } from 'vue';
import { inventoryFields } from './inventoryFields';

const props = defineProps<{ row: Record<string, unknown>; highlight?: string | null; directory?: Map<string, string> }>();
const fields = computed(() => inventoryFields(props.row, props.highlight, props.directory));
</script>

<template>
  <table v-if="fields.length" class="row-facts" aria-label="核对导入明细">
    <thead>
      <tr><th scope="col">项目</th><th scope="col">文件原值</th><th scope="col">系统识别结果</th></tr>
    </thead>
    <tbody>
      <tr v-for="(entry, index) in fields" :key="index" :class="{ highlighted: entry.highlighted }">
        <th scope="row">{{ entry.label }}<strong v-if="entry.highlighted">（待核对）</strong></th>
        <td>{{ entry.source }}</td>
        <td>{{ entry.result }}</td>
      </tr>
    </tbody>
  </table>
  <p v-else>这行没有可查看的导入内容。</p>
</template>

<style scoped>
.row-facts { width: 100%; border-collapse: collapse; table-layout: fixed; font-size: 14px; }
th, td { padding: 9px 8px; text-align: left; vertical-align: top; border-bottom: 1px solid var(--zpy-line);
  white-space: pre-wrap; overflow-wrap: anywhere; }
th { font-weight: 500; }
thead { background: var(--zpy-paper); }
.highlighted { background: var(--zpy-warning-soft); }
</style>
