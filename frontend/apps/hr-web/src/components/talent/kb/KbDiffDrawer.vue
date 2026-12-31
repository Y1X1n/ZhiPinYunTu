<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { ElMessage } from 'element-plus';
import type { KbPackageItem } from '../../../api/talentKb';
import { getKbPackageDiff } from '../../../api/talentKb';
import {
  errMessage,
  isPlainObject,
  kbTypeLabel,
  packageStatusLabel,
  toText,
} from './kbMeta';

const props = defineProps<{
  modelValue: boolean;
  basePackage: KbPackageItem | null;
  packages: KbPackageItem[];
}>();

const emit = defineEmits<{
  'update:modelValue': [value: boolean];
}>();

const drawerVisible = computed({
  get: () => props.modelValue,
  set: (val: boolean) => emit('update:modelValue', val),
});

const otherId = ref<number | null>(null);
const manualId = ref<number | undefined>(undefined);
const loading = ref(false);
const error = ref('');
const diffResult = ref<Record<string, unknown> | null>(null);

const candidates = computed(() =>
  props.packages.filter((pkg) => pkg.id !== props.basePackage?.id),
);

const targetId = computed<number | null>(() => {
  if (typeof manualId.value === 'number' && manualId.value > 0) return manualId.value;
  return otherId.value;
});

const addedItems = computed<unknown[]>(() => pickArray(['addedItems', 'added']));
const removedItems = computed<unknown[]>(() => pickArray(['removedItems', 'removed']));
const modifiedItems = computed<unknown[]>(() => pickArray(['modifiedItems', 'modified']));

const hasAnyDiff = computed(() => addedItems.value.length + removedItems.value.length + modifiedItems.value.length > 0);

function pickArray(keys: string[]): unknown[] {
  const res = diffResult.value;
  if (!res) return [];
  for (const key of keys) {
    if (Array.isArray(res[key])) return res[key] as unknown[];
  }
  return [];
}

function entryTitle(entry: unknown): string {
  if (isPlainObject(entry)) return toText(entry.title, '') || '(无标题)';
  return toText(entry, String(entry ?? '-'));
}

function entryCode(entry: unknown): string {
  if (isPlainObject(entry)) return toText(entry.itemCode, toText(entry.code, '-'));
  return String(entry ?? '-');
}

function entryKbType(entry: unknown): string {
  if (isPlainObject(entry) && entry.kbType) return kbTypeLabel(toText(entry.kbType));
  return '';
}

function entrySummary(entry: unknown): string {
  if (isPlainObject(entry)) {
    if (typeof entry.content === 'string' && entry.content.trim()) return entry.content;
    if (typeof entry.summary === 'string' && entry.summary.trim()) return entry.summary;
  }
  return '';
}

interface ModifiedFieldRow {
  key: string;
  changeText: string;
}

function formatVal(v: unknown): string {
  if (v === null || v === undefined) return '（空）';
  if (typeof v === 'string') return v;
  if (typeof v === 'number' || typeof v === 'boolean') return String(v);
  return JSON.stringify(v);
}

function isDiffPair(v: unknown): boolean {
  return isPlainObject(v) && ('from' in v || 'to' in v || 'oldValue' in v || 'newValue' in v || 'before' in v || 'after' in v);
}

function pairText(v: Record<string, unknown>): string {
  const from = 'from' in v ? v.from : 'before' in v ? v.before : v.oldValue;
  const to = 'to' in v ? v.to : 'after' in v ? v.after : v.newValue;
  return `${formatVal(from)}  →  ${formatVal(to)}`;
}

function modifiedSummary(entry: unknown): { tagMode: boolean; tags: string[]; rows: ModifiedFieldRow[] } {
  if (!isPlainObject(entry)) return { tagMode: false, tags: [], rows: [] };
  const fields = entry.fields ?? entry.changedFields ?? entry.changes;
  if (Array.isArray(fields)) {
    const tagItems = fields.every((f) => typeof f === 'string' || typeof f === 'number');
    if (tagItems) {
      return { tagMode: true, tags: fields.map((f) => String(f)), rows: [] };
    }
    const rows = fields.filter(isPlainObject).map((f, idx) => {
      const obj: Record<string, unknown> = f;
      const key = toText(obj.field, toText(obj.name, toText(obj.key, `变更项 ${idx + 1}`)));
      if (isDiffPair(obj)) return { key, changeText: pairText(obj) };
      if (obj.old !== undefined || obj.new !== undefined) {
        return { key, changeText: `${formatVal(obj.old)}  →  ${formatVal(obj.new)}` };
      }
      return { key, changeText: formatVal(obj) };
    });
    return { tagMode: false, tags: [], rows };
  }
  if (isPlainObject(fields)) {
    const rows = Object.entries(fields).map(([key, value]) => ({
      key,
      changeText: isPlainObject(value) && isDiffPair(value) ? pairText(value) : formatVal(value),
    }));
    return { tagMode: false, tags: [], rows };
  }
  return { tagMode: false, tags: [], rows: [] };
}

function prettyJson(value: unknown): string {
  try {
    return JSON.stringify(value, null, 2);
  } catch {
    return String(value);
  }
}

async function runDiff(): Promise<void> {
  const base = props.basePackage;
  if (!base) {
    error.value = '请先选择基准知识包版本';
    return;
  }
  const tid = targetId.value;
  if (!tid) {
    ElMessage.warning('请选择另一个知识包版本，或输入对比包 ID');
    return;
  }
  if (tid === base.id) {
    ElMessage.warning('对比包不能与当前基准包相同');
    return;
  }
  loading.value = true;
  error.value = '';
  try {
    const res = await getKbPackageDiff(base.id, tid);
    diffResult.value = isPlainObject(res) ? res : { raw: res };
  } catch (err) {
    diffResult.value = null;
    error.value = errMessage(err, '获取版本差异失败');
  } finally {
    loading.value = false;
  }
}

watch(
  () => props.modelValue,
  (open) => {
    if (!open) return;
    manualId.value = undefined;
    error.value = '';
    diffResult.value = null;
    const list = candidates.value;
    const preferred =
      list.find((p) => p.status === 'DRAFT') ??
      list.find((p) => p.isDefault) ??
      list[0] ??
      null;
    otherId.value = preferred ? preferred.id : null;
    if (preferred) void runDiff();
  },
);
</script>

<template>
  <el-drawer append-to-body
    v-model="drawerVisible"
    title="知识包版本对比"
    size="min(820px, 100vw)"
    class="kb-diff-drawer"
    data-testid="kb-diff-drawer"
  >
    <div class="diff-body">
      <div class="diff-selector-bar">
        <div class="base-info">
          <span class="zpy-eyebrow">基准版本</span>
          <strong v-if="basePackage">v{{ basePackage.versionNo }} · {{ basePackage.name }}（{{ packageStatusLabel(basePackage.status) }}）</strong>
        </div>
        <div class="target-controls">
          <el-select
            v-model="otherId"
            filterable
            placeholder="选择另一个知识包版本"
            class="target-select"
            data-testid="kb-diff-target-select"
            @change="manualId = undefined"
          >
            <el-option
              v-for="pkg in candidates"
              :key="pkg.id"
              :label="`v${pkg.versionNo} · ${pkg.name}（${packageStatusLabel(pkg.status)}，ID=${pkg.id}）`"
              :value="pkg.id"
            />
          </el-select>
          <el-input-number
            v-model="manualId"
            :min="1"
            controls-position="right"
            placeholder="或输入包 ID"
            class="manual-id-input"
          />
          <el-button type="primary" :loading="loading" data-testid="kb-diff-run-btn" @click="runDiff">
            对比版本
          </el-button>
        </div>
      </div>
      <p class="diff-tip">
        服务端按跨版本稳定的 <span class="zpy-num">item_code</span> 对齐条目；新增/删除/修改方向以接口 <span class="zpy-num">getKbPackageDiff(baseId, otherId)</span> 返回为准。
      </p>

      <el-alert v-if="error" type="error" :title="error" show-icon :closable="false" class="diff-error">
        <template #default>
          <div class="error-bar">
            <span>可重新选择对比版本后再次尝试</span>
            <el-button size="small" :loading="loading" data-testid="kb-diff-retry-btn" @click="runDiff">重试</el-button>
          </div>
        </template>
      </el-alert>

      <div v-loading="loading" class="diff-content">
        <template v-if="diffResult && !error">
          <div class="diff-stat-cards">
            <div class="stat-card is-added">
              <span class="stat-label">新增条目</span>
              <strong class="stat-num zpy-num">{{ addedItems.length }}</strong>
            </div>
            <div class="stat-card is-removed">
              <span class="stat-label">删除条目</span>
              <strong class="stat-num zpy-num">{{ removedItems.length }}</strong>
            </div>
            <div class="stat-card is-modified">
              <span class="stat-label">修改条目</span>
              <strong class="stat-num zpy-num">{{ modifiedItems.length }}</strong>
            </div>
          </div>

          <el-empty v-if="!hasAnyDiff" description="两个版本之间没有条目差异" :image-size="90" />

          <template v-if="addedItems.length">
            <h4 class="diff-group-title">
              <el-tag size="small" type="success" effect="dark">新增</el-tag>
              <span>新增条目（{{ addedItems.length }}）</span>
            </h4>
            <div class="diff-card-list">
              <div v-for="(entry, idx) in addedItems" :key="`add-${idx}`" class="diff-item-card is-added">
                <div class="item-head">
                  <span class="item-title">{{ entryTitle(entry) }}</span>
                  <span class="item-code zpy-num">{{ entryCode(entry) }}</span>
                  <el-tag v-if="entryKbType(entry)" size="small" type="info" effect="plain">{{ entryKbType(entry) }}</el-tag>
                </div>
                <p v-if="entrySummary(entry)" class="item-summary">{{ entrySummary(entry) }}</p>
                <details class="raw-detail">
                  <summary>查看条目完整字段</summary>
                  <pre class="raw-json">{{ prettyJson(entry) }}</pre>
                </details>
              </div>
            </div>
          </template>

          <template v-if="removedItems.length">
            <h4 class="diff-group-title">
              <el-tag size="small" type="danger" effect="dark">删除</el-tag>
              <span>删除条目（{{ removedItems.length }}）</span>
            </h4>
            <div class="diff-card-list">
              <div v-for="(entry, idx) in removedItems" :key="`rm-${idx}`" class="diff-item-card is-removed">
                <div class="item-head">
                  <span class="item-title">{{ entryTitle(entry) }}</span>
                  <span class="item-code zpy-num">{{ entryCode(entry) }}</span>
                  <el-tag v-if="entryKbType(entry)" size="small" type="info" effect="plain">{{ entryKbType(entry) }}</el-tag>
                </div>
                <p v-if="entrySummary(entry)" class="item-summary">{{ entrySummary(entry) }}</p>
                <details class="raw-detail">
                  <summary>查看条目完整字段</summary>
                  <pre class="raw-json">{{ prettyJson(entry) }}</pre>
                </details>
              </div>
            </div>
          </template>

          <template v-if="modifiedItems.length">
            <h4 class="diff-group-title">
              <el-tag size="small" type="warning" effect="dark">修改</el-tag>
              <span>修改条目（{{ modifiedItems.length }}）</span>
            </h4>
            <div class="diff-card-list">
              <div v-for="(entry, idx) in modifiedItems" :key="`mod-${idx}`" class="diff-item-card is-modified">
                <div class="item-head">
                  <span class="item-title">{{ entryTitle(entry) }}</span>
                  <span class="item-code zpy-num">{{ entryCode(entry) }}</span>
                </div>
                <template v-if="modifiedSummary(entry).tagMode">
                  <div class="field-tags">
                    <el-tag v-for="tag in modifiedSummary(entry).tags" :key="tag" size="small" type="warning" effect="plain">
                      变更字段：{{ tag }}
                    </el-tag>
                  </div>
                </template>
                <div v-else-if="modifiedSummary(entry).rows.length" class="field-change-table">
                  <div v-for="row in modifiedSummary(entry).rows" :key="row.key" class="field-change-row">
                    <span class="change-key zpy-num">{{ row.key }}</span>
                    <span class="change-val">{{ row.changeText }}</span>
                  </div>
                </div>
                <details class="raw-detail">
                  <summary>查看变更详情原始数据</summary>
                  <pre class="raw-json">{{ prettyJson(entry) }}</pre>
                </details>
              </div>
            </div>
          </template>

          <details class="raw-detail overall-raw">
            <summary>查看服务端原始 diff JSON</summary>
            <pre class="raw-json">{{ prettyJson(diffResult) }}</pre>
          </details>
        </template>

        <el-empty
          v-else-if="!loading && !error"
          description="选择另一个知识包版本后点击「对比版本」查看增删改明细"
          :image-size="90"
        />
      </div>
    </div>

    <template #footer>
      <el-button @click="drawerVisible = false">关闭</el-button>
    </template>
  </el-drawer>
</template>

<style scoped>
.diff-selector-bar {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.base-info {
  display: flex;
  flex-direction: column;
  gap: 2px;
  color: var(--zpy-ink);
}

.target-controls {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.target-select {
  flex: 1;
  min-width: 240px;
}

.manual-id-input {
  width: 150px;
}

.diff-tip {
  margin: 10px 0 14px;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.diff-error {
  margin-bottom: 14px;
}

.error-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
  gap: 12px;
}

.diff-content {
  min-height: 240px;
}

.diff-stat-cards {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 16px;
}

.stat-card {
  padding: 12px 14px;
  border-radius: var(--zpy-radius);
  border: 1px solid var(--zpy-line);
  background: var(--zpy-surface-2);
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.stat-card.is-added {
  background: var(--zpy-success-soft);
}

.stat-card.is-removed {
  background: var(--zpy-danger-soft);
}

.stat-card.is-modified {
  background: var(--zpy-warning-soft);
}

.stat-label {
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.stat-num {
  font-size: 24px;
  line-height: 1.2;
  color: var(--zpy-ink);
}

.diff-group-title {
  display: flex;
  align-items: center;
  gap: 8px;
  margin: 16px 0 10px;
  font-size: 14px;
  font-weight: 600;
  color: var(--zpy-ink);
}

.diff-card-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.diff-item-card {
  padding: 10px 12px;
  border: 1px solid var(--zpy-line);
  border-left-width: 3px;
  border-radius: var(--zpy-radius-sm);
  background: var(--zpy-surface);
}

.diff-item-card.is-added {
  border-left-color: var(--zpy-success);
}

.diff-item-card.is-removed {
  border-left-color: var(--zpy-danger);
}

.diff-item-card.is-modified {
  border-left-color: var(--zpy-warning);
}

.item-head {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.item-title {
  font-weight: 600;
  color: var(--zpy-ink);
}

.item-code {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.item-summary {
  margin: 6px 0 0;
  font-size: 12.5px;
  color: var(--zpy-ink-2);
  line-height: 1.55;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}

.field-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 8px;
}

.field-change-table {
  margin-top: 8px;
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius-sm);
  overflow: hidden;
}

.field-change-row {
  display: grid;
  grid-template-columns: 150px minmax(0, 1fr);
  gap: 10px;
  padding: 6px 10px;
  font-size: 12px;
  border-bottom: 1px solid var(--zpy-line);
}

.field-change-row:last-child {
  border-bottom: none;
}

.change-key {
  color: var(--zpy-ink-2);
  font-weight: 500;
  word-break: break-all;
}

.change-val {
  color: var(--zpy-ink);
  word-break: break-word;
  white-space: pre-wrap;
}

.raw-detail {
  margin-top: 8px;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.raw-detail summary {
  cursor: pointer;
  user-select: none;
}

.raw-json {
  margin: 6px 0 0;
  padding: 10px;
  max-height: 260px;
  overflow: auto;
  background: var(--zpy-surface-3);
  border-radius: var(--zpy-radius-sm);
  font-family: var(--zpy-font-mono);
  font-size: 11.5px;
  line-height: 1.5;
  color: var(--zpy-ink);
  white-space: pre-wrap;
  word-break: break-all;
}

.overall-raw {
  margin-top: 20px;
  padding-top: 12px;
  border-top: 1px solid var(--zpy-line);
}
@media (max-width: 680px) {
  .target-controls { flex-wrap: wrap; min-width: 0; }
  .target-select, .base-info { width: 100%; min-width: 0; }
}
</style>
