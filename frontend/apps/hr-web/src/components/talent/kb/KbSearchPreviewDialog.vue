<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { ElMessage } from 'element-plus';
import { previewKbSearch } from '../../../api/talentKb';
import {
  KB_TYPE_OPTIONS,
  errMessage,
  formatScore,
  isPlainObject,
  kbTypeLabel,
  retrievalModeLabel,
  retrievalSourceLabel,
  retrievalSourceTag,
  toText,
} from './kbMeta';

const props = defineProps<{
  modelValue: boolean;
  packageId: number | null;
}>();

const emit = defineEmits<{
  'update:modelValue': [value: boolean];
}>();

const dialogVisible = computed({
  get: () => props.modelValue,
  set: (val: boolean) => emit('update:modelValue', val),
});

const queryText = ref('');
const kbType = ref('');
const topK = ref(5);
const loading = ref(false);
const searched = ref(false);
const error = ref('');
const items = ref<Array<Record<string, unknown>>>([]);
const retrievalMode = ref('');

watch(
  () => props.packageId,
  () => {
    items.value = [];
    retrievalMode.value = '';
    searched.value = false;
    error.value = '';
  },
);

watch(
  () => props.modelValue,
  (open) => {
    if (open) error.value = '';
  },
);

async function runSearch(): Promise<void> {
  if (!props.packageId) {
    error.value = '请先选择要试检索的知识包版本';
    return;
  }
  const q = queryText.value.trim();
  if (!q) {
    ElMessage.warning('请输入要检索的提问或能力关键词');
    return;
  }
  loading.value = true;
  error.value = '';
  try {
    const body: Record<string, unknown> = { queryText: q, topK: topK.value };
    if (kbType.value) body.kbType = kbType.value;
    const res = await previewKbSearch(props.packageId, body);
    const rawItems = isPlainObject(res) && Array.isArray(res.items) ? res.items : [];
    items.value = rawItems.filter((it): it is Record<string, unknown> => isPlainObject(it));
    retrievalMode.value = isPlainObject(res) ? toText(res.retrievalMode) : '';
    searched.value = true;
  } catch (err) {
    items.value = [];
    retrievalMode.value = '';
    error.value = errMessage(err, '试检索失败');
  } finally {
    loading.value = false;
  }
}

</script>

<template>
  <el-dialog
    v-model="dialogVisible"
    title="知识包试检索（RAG 召回调试）"
    width="min(780px, 94vw)"
    class="kb-search-dialog"
    data-testid="kb-search-dialog"
  >
    <div class="search-dialog-body">
      <p class="search-intro">
        输入面试官可能的提问或能力关键词，实时调用 <span class="zpy-num">preview-search</span> 验证当前选中知识包的召回片段、相似度与检索来源。试检索不会写入正式对练索引。
      </p>

      <el-form label-position="top" @submit.prevent="runSearch">
        <el-form-item label="检索问题 / 关键词 queryText" required>
          <el-input
            v-model="queryText"
            type="textarea"
            :rows="3"
            placeholder="例如：如何追问候选人在 IPO 项目中的个人行动与量化结果？"
            data-testid="kb-search-query-input"
          />
        </el-form-item>
        <div class="search-options">
          <el-form-item label="限定知识类型（可选）" class="opt-type">
            <el-select v-model="kbType" clearable placeholder="全部知识类型" class="full-width">
              <el-option v-for="opt in KB_TYPE_OPTIONS" :key="opt.value" :label="opt.label" :value="opt.value" />
            </el-select>
          </el-form-item>
          <el-form-item label="召回条数 topK" class="opt-topk">
            <el-input-number v-model="topK" :min="1" :max="20" controls-position="right" class="full-width" />
          </el-form-item>
          <div class="opt-action">
            <el-button
              type="primary"
              :loading="loading"
              data-testid="kb-search-submit-btn"
              class="kb-search-submit"
              @click="runSearch"
            >
              开始试检索
            </el-button>
          </div>
        </div>
      </el-form>

      <el-alert
        v-if="error"
        type="error"
        :title="error"
        show-icon
        :closable="false"
        class="search-error"
      >
        <template #default>
          <div class="error-bar">
            <span>可调整检索词后重试，或确认当前账号对该包具备试检索权限</span>
            <el-button size="small" :loading="loading" data-testid="kb-search-retry-btn" @click="runSearch">重试</el-button>
          </div>
        </template>
      </el-alert>

      <div v-loading="loading" class="search-results">
        <template v-if="searched && !error">
          <div class="result-summary">
            <span>召回结果 <strong class="zpy-num">{{ items.length }}</strong> 条</span>
            <el-tag v-if="retrievalMode" size="small" type="primary" effect="plain" data-testid="kb-search-mode-tag">
              检索模式：{{ retrievalModeLabel(retrievalMode) }}
            </el-tag>
          </div>

          <div v-if="items.length" class="result-list">
            <div v-for="(it, idx) in items" :key="`${toText(it.itemId)}-${idx}`" class="result-card">
              <div class="result-head">
                <div class="result-title-wrap">
                  <span class="result-rank zpy-num">#{{ idx + 1 }}</span>
                  <span class="result-title">{{ toText(it.title, '未命名知识条目') }}</span>
                  <span v-if="it.itemCode" class="result-code zpy-num">{{ toText(it.itemCode) }}</span>
                </div>
                <div class="result-meta">
                  <el-tag size="small" :type="retrievalSourceTag(it.source)" effect="light">
                    {{ retrievalSourceLabel(it.source) }}
                  </el-tag>
                  <el-tag v-if="it.kbType" size="small" type="info" effect="plain">
                    {{ kbTypeLabel(toText(it.kbType)) }}
                  </el-tag>
                </div>
              </div>
              <p class="result-snippet">{{ toText(it.snippet, '（无片段摘要）') }}</p>
              <div class="result-foot">
                <span class="score-label">相似度分</span>
                <span class="score-value zpy-num">{{ formatScore(it.score) }}</span>
              </div>
            </div>
          </div>

          <el-empty
            v-else
            description="未检索到匹配的知识条目，请尝试更换关键词或检查该包内条目启用状态"
            :image-size="90"
          />
        </template>

        <div v-else-if="!loading && !error" class="search-placeholder">
          <el-empty description="输入检索问题后点击「开始试检索」查看真实召回结果" :image-size="90" />
        </div>
      </div>
    </div>

    <template #footer>
      <el-button @click="dialogVisible = false">关闭</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.search-intro {
  margin: 0 0 14px;
  font-size: 13px;
  line-height: 1.65;
  color: var(--zpy-ink-2);
}

.full-width {
  width: 100%;
}

.search-options {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 140px auto;
  gap: 14px;
  align-items: end;
}

.opt-action {
  padding-bottom: 18px;
}

.search-error {
  margin-bottom: 14px;
}

.error-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  width: 100%;
}

.search-results {
  min-height: 180px;
}

.result-summary {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 10px;
  font-size: 13px;
  color: var(--zpy-ink-2);
}

.result-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
  max-height: 420px;
  overflow-y: auto;
  padding-right: 4px;
}

.result-card {
  padding: 12px 14px;
  background: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.result-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.result-title-wrap {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  min-width: 0;
}

.result-rank {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.result-title {
  font-weight: 600;
  color: var(--zpy-ink);
  font-size: 14px;
}

.result-code {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.result-meta {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.result-snippet {
  margin: 8px 0;
  font-size: 13px;
  line-height: 1.65;
  color: var(--zpy-ink);
  white-space: pre-wrap;
  word-break: break-word;
}

.result-foot {
  display: flex;
  align-items: baseline;
  gap: 8px;
}

.score-label {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.score-value {
  font-size: 15px;
  font-weight: 600;
  color: var(--zpy-accent);
}
</style>
