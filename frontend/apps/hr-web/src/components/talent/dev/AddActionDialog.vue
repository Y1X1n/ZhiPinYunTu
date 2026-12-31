<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue';
import { getKbPackage, listKbPackages, type KbPackageItem } from '../../../api/talentKb';
import {
  ACTION_TYPE_OPTIONS,
  actionTypeLabel,
  asArray,
  asNum,
  asRecord,
  asStr,
  errText,
  makeActionKey,
  STAGE_OPTIONS,
  type DevActionItem,
} from './devUtils';

interface MeasureTemplate {
  id: number;
  itemCode: string;
  title: string;
  actionType: string;
  content: string;
  structured: Record<string, unknown>;
}

const dialogVisible = defineModel<boolean>({ required: true });

const props = withDefaults(
  defineProps<{
    defaultStage?: string;
    evidenceLevel?: string;
  }>(),
  {
    defaultStage: 'SHORT_TERM',
    evidenceLevel: 'MEDIUM',
  },
);

const emit = defineEmits<{
  confirm: [payload: { stage: string; action: DevActionItem }];
}>();

const mode = ref<'template' | 'custom'>('template');
const targetStage = ref('SHORT_TERM');

const packagesLoading = ref(false);
const packagesError = ref('');
const packages = ref<KbPackageItem[]>([]);
const selectedPackageId = ref<number | null>(null);

const itemsLoading = ref(false);
const itemsError = ref('');
const measureTemplates = ref<MeasureTemplate[]>([]);
const selectedItemId = ref<number | null>(null);

const formError = ref('');
const form = reactive({
  actionType: 'TRAINING',
  title: '',
  actionDetail: '',
  rationale: '',
  expectedOutcome: '',
  durationHint: '',
  reviewMilestone: '',
  prerequisitesText: '',
});

const publishedPackages = computed(() =>
  packages.value
    .filter((p) => p.status === 'PUBLISHED')
    .slice()
    .sort((a, b) => {
      const aDef = a.isDefault ? 1 : 0;
      const bDef = b.isDefault ? 1 : 0;
      if (aDef !== bDef) return bDef - aDef;
      return (b.versionNo ?? 0) - (a.versionNo ?? 0);
    }),
);

const selectedTemplate = computed(
  () => measureTemplates.value.find((t) => t.id === selectedItemId.value) ?? null,
);

function inferActionType(itemCode: string, structured: Record<string, unknown>, raw: Record<string, unknown>): string {
  const direct = asStr(structured.actionType ?? raw.actionType ?? structured.action_type);
  if (ACTION_TYPE_OPTIONS.some((o) => o.value === direct)) return direct;
  const code = itemCode.toUpperCase();
  if (code.includes('ROT')) return 'ROTATION';
  if (code.includes('PRJ')) return 'PROJECT_STRETCH';
  if (code.includes('MEN')) return 'MENTORING';
  return 'TRAINING';
}

function prereqTextOf(v: unknown): string {
  if (Array.isArray(v)) return v.map((x) => asStr(x).trim()).filter(Boolean).join('\n');
  return asStr(v).trim();
}

async function loadPackageItems(packageId: number): Promise<void> {
  itemsLoading.value = true;
  itemsError.value = '';
  try {
    const raw = await getKbPackage(packageId);
    const rec = asRecord(raw) ?? {};
    const list: MeasureTemplate[] = [];
    for (const item of asArray(rec.items)) {
      const ir = asRecord(item);
      if (!ir || asStr(ir.kbType) !== 'DEV_MEASURE') continue;
      if (ir.enabled === false || asStr(ir.enabled) === 'false') continue;
      const itemCode = asStr(ir.itemCode ?? ir.measureId).trim();
      const title = asStr(ir.title).trim();
      if (!itemCode && !title) continue;
      const structured = asRecord(ir.structured) ?? {};
      const actionType = inferActionType(itemCode, structured, ir);
      const content = asStr(structured.actionDetail ?? structured.content ?? ir.content).trim();
      list.push({
        id: asNum(ir.id) ?? list.length + 1,
        itemCode: itemCode || asStr(ir.id),
        title: title || itemCode,
        actionType,
        content: content || asStr(ir.content),
        structured,
      });
    }
    measureTemplates.value = list;
    selectedItemId.value = null;
  } catch (err) {
    measureTemplates.value = [];
    selectedItemId.value = null;
    itemsError.value = errText(err, '知识包条目加载失败');
  } finally {
    itemsLoading.value = false;
  }
}

async function loadPackages(): Promise<void> {
  packagesLoading.value = true;
  packagesError.value = '';
  try {
    const res = await listKbPackages({ status: 'PUBLISHED', page: 1, pageSize: 50 });
    const all = (Array.isArray(res.items) ? res.items : []) as KbPackageItem[];
    packages.value = all.filter((p) => asStr(p.status) === 'PUBLISHED');
    const pub = publishedPackages.value;
    const keep = pub.find((p) => p.id === selectedPackageId.value);
    const nextPkg = keep ?? pub[0] ?? null;
    selectedPackageId.value = nextPkg ? nextPkg.id : null;
    measureTemplates.value = [];
    selectedItemId.value = null;
    if (nextPkg) await loadPackageItems(nextPkg.id);
  } catch (err) {
    packages.value = [];
    selectedPackageId.value = null;
    measureTemplates.value = [];
    packagesError.value = err instanceof Error && err.message ? err.message : '知识包列表加载失败';
  } finally {
    packagesLoading.value = false;
  }
}

function onPackageChange(val: unknown): void {
  const id = asNum(val);
  if (id !== null) void loadPackageItems(id);
}

function applyTemplate(id: unknown): void {
  const tid = asNum(id);
  selectedItemId.value = tid;
  const t = measureTemplates.value.find((m) => m.id === tid);
  formError.value = '';
  if (!t) return;
  form.title = t.title;
  form.actionType = t.actionType;
  form.actionDetail = t.content || t.title;
  form.durationHint = asStr(t.structured.suggestedDuration ?? t.structured.durationHint ?? t.structured.duration);
  form.reviewMilestone = asStr(t.structured.reviewCadence ?? t.structured.reviewMilestone);
  form.expectedOutcome = asStr(t.structured.expectedOutcome);
  form.prerequisitesText = prereqTextOf(t.structured.prerequisites);
}

watch(
  () => dialogVisible.value,
  (open) => {
    if (!open) return;
    formError.value = '';
    const ds = STAGE_OPTIONS.some((s) => s.value === props.defaultStage) ? props.defaultStage : 'SHORT_TERM';
    targetStage.value = ds;
    mode.value = 'template';
    form.actionType = 'TRAINING';
    form.title = '';
    form.actionDetail = '';
    form.rationale = '';
    form.expectedOutcome = '';
    form.durationHint = '';
    form.reviewMilestone = '';
    form.prerequisitesText = '';
    selectedItemId.value = null;
    void loadPackages();
  },
);

watch(mode, (next) => {
  formError.value = '';
  if (next === 'custom') {
    selectedItemId.value = null;
    form.title = '';
    form.actionDetail = '';
    form.rationale = '';
    form.durationHint = '';
    form.reviewMilestone = '';
    form.expectedOutcome = '';
    form.prerequisitesText = '';
  }
});

function confirmAdd(): void {
  formError.value = '';
  if (mode.value === 'template' && !selectedTemplate.value) {
    formError.value = '请先选择一条已发布措施库模板，或切换为「自定义临时措施」';
    return;
  }
  if (!form.title.trim()) {
    formError.value = '请填写措施标题';
    return;
  }
  if (!ACTION_TYPE_OPTIONS.some((o) => o.value === form.actionType)) {
    formError.value = '请选择合法的措施类型';
    return;
  }
  if (!form.actionDetail.trim()) {
    formError.value = '请填写具体做法说明';
    return;
  }
  if (mode.value === 'custom' && !form.rationale.trim()) {
    formError.value = '自定义措施请填写添加理由（与员工发展目标及沟通结论的关联）';
    return;
  }
  const tpl = selectedTemplate.value;
  const isCustom = mode.value === 'custom';
  const action: DevActionItem = {
    actionKey: makeActionKey('manual'),
    stage: targetStage.value,
    actionType: form.actionType,
    measureId: isCustom ? null : tpl?.itemCode ?? null,
    isCustom,
    title: form.title.trim(),
    rationale: form.rationale.trim(),
    evidenceRefs: [],
    actionDetail: form.actionDetail.trim(),
    expectedOutcome: form.expectedOutcome.trim(),
    prerequisites: form.prerequisitesText
      .split(/\r?\n/)
      .map((s) => s.trim())
      .filter(Boolean),
    durationHint: form.durationHint.trim(),
    reviewMilestone: form.reviewMilestone.trim(),
    evidenceLevel: props.evidenceLevel || 'MEDIUM',
    riskNote: '',
  };
  emit('confirm', { stage: targetStage.value, action });
  dialogVisible.value = false;
}

</script>

<template>
  <el-dialog
    v-model="dialogVisible"
    title="添加发展措施"
    width="min(700px, 94vw)"
    :close-on-click-modal="false"
    append-to-body
    class="add-action-dialog"
  >
    <div data-testid="add-action-dialog-body">
      <div class="mode-bar">
        <el-radio-group v-model="mode" data-testid="add-measure-mode">
          <el-radio-button value="template">从措施库模板添加</el-radio-button>
          <el-radio-button value="custom">自定义临时措施</el-radio-button>
        </el-radio-group>
        <div class="stage-select-wrap">
          <span class="stage-label">所属阶段</span>
          <el-select v-model="targetStage" style="width: 190px" data-testid="add-measure-stage">
            <el-option v-for="s in STAGE_OPTIONS" :key="s.value" :label="s.label" :value="s.value" />
          </el-select>
        </div>
      </div>

      <template v-if="mode === 'template'">
        <div class="kb-package-row">
          <span class="row-label">已发布知识包</span>
          <el-select
            v-model="selectedPackageId"
            v-loading="packagesLoading"
            filterable
            placeholder="选择已发布知识包（优先默认包）"
            class="package-select"
            @change="onPackageChange"
          >
            <el-option
              v-for="p in publishedPackages"
              :key="p.id"
              :label="`${p.name}（v${p.versionNo}）${p.isDefault ? ' · 默认' : ''}`"
              :value="p.id"
            />
          </el-select>
          <el-button size="small" :loading="packagesLoading" @click="loadPackages">刷新</el-button>
        </div>

        <el-alert
          v-if="packagesError"
          type="error"
          show-icon
          :closable="false"
          :title="packagesError"
          class="dialog-alert"
        >
          <template #default>
            <el-button size="small" @click="loadPackages">重试加载知识包</el-button>
          </template>
        </el-alert>

        <el-alert
          v-else-if="!packagesLoading && publishedPackages.length === 0"
          type="info"
          show-icon
          :closable="false"
          title="当前暂无已发布的知识包，可切换「自定义临时措施」手动填写"
          class="dialog-alert"
        />

        <div v-if="publishedPackages.length > 0 || itemsLoading || itemsError" class="template-select-block">
          <span class="row-label">措施库条目（DEV_MEASURE）</span>
          <el-select
            :model-value="selectedItemId"
            v-loading="itemsLoading"
            filterable
            clearable
            placeholder="选择措施模板（自动带出类型、做法、周期与前置条件）"
            class="full-width"
            data-testid="kb-measure-select"
            @update:model-value="applyTemplate"
          >
            <el-option
              v-for="t in measureTemplates"
              :key="t.id"
              :label="`${t.title}（${t.itemCode}）`"
              :value="t.id"
            />
          </el-select>

          <el-alert
            v-if="itemsError"
            type="error"
            show-icon
            :closable="false"
            :title="itemsError"
            class="dialog-alert"
          >
            <template #default>
              <el-button size="small" @click="selectedPackageId !== null && loadPackageItems(selectedPackageId)">
                重试条目
              </el-button>
            </template>
          </el-alert>

          <el-empty
            v-else-if="!itemsLoading && measureTemplates.length === 0"
            description="该已发布知识包暂无 DEV_MEASURE 条目，可切换知识包或改用自定义措施"
            :image-size="60"
          />

          <div v-if="selectedTemplate" class="template-preview soft-panel">
            <div class="preview-head">
              <el-tag size="small" effect="light">{{ actionTypeLabel(selectedTemplate.actionType) }}</el-tag>
              <span class="zpy-num measure-code">{{ selectedTemplate.itemCode }}</span>
            </div>
            <p class="preview-content">{{ selectedTemplate.content || '—' }}</p>
          </div>
        </div>
      </template>

      <el-form label-position="top" class="measure-form" @submit.prevent>
        <div class="form-2col">
          <el-form-item label="措施标题（必填）">
            <el-input v-model="form.title" maxlength="80" placeholder="措施标题" data-testid="new-action-title" />
          </el-form-item>
          <el-form-item label="措施类型（必填）">
            <el-select v-model="form.actionType" class="full-width" data-testid="new-action-type">
              <el-option v-for="opt in ACTION_TYPE_OPTIONS" :key="opt.value" :label="opt.label" :value="opt.value" />
            </el-select>
          </el-form-item>
        </div>
        <el-form-item label="具体做法（必填）">
          <el-input
            v-model="form.actionDetail"
            type="textarea"
            :rows="3"
            placeholder="说明学习/轮岗/项目/辅导的具体内容与交付物"
            data-testid="new-action-detail"
          />
        </el-form-item>
        <el-form-item :label="mode === 'custom' ? '自定义理由（必填）' : '推荐理由（可选，添加后可继续编辑）'">
          <el-input
            v-model="form.rationale"
            type="textarea"
            :rows="2"
            maxlength="500"
            :placeholder="mode === 'custom' ? '请说明该自定义措施与员工发展目标、沟通结论的关联' : '结合发展目标说明推荐理由'"
          />
        </el-form-item>
        <div class="form-2col">
          <el-form-item label="预期可观察产出">
            <el-input v-model="form.expectedOutcome" placeholder="可观察、可检验的成果" />
          </el-form-item>
          <el-form-item label="建议周期">
            <el-input v-model="form.durationHint" placeholder="如：4 周 / 1–3 个月" />
          </el-form-item>
        </div>
        <div class="form-2col">
          <el-form-item label="前置条件（每行一条）">
            <el-input v-model="form.prerequisitesText" type="textarea" :rows="2" placeholder="每行一项前置条件或资源" />
          </el-form-item>
          <el-form-item label="复盘节点">
            <el-input v-model="form.reviewMilestone" type="textarea" :rows="2" placeholder="如：第 4 周完成阶段汇报" />
          </el-form-item>
        </div>
      </el-form>

      <el-alert v-if="formError" type="warning" show-icon :closable="false" :title="formError" class="dialog-alert" />
    </div>

    <template #footer>
      <el-button @click="dialogVisible = false">取消</el-button>
      <el-button type="primary" class="confirm-add-action-btn" data-testid="confirm-add-action-btn" @click="confirmAdd">
        添加措施
      </el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.mode-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 16px;
}

.stage-select-wrap {
  display: flex;
  align-items: center;
  gap: 8px;
}

.stage-label,
.row-label {
  font-size: 13px;
  color: var(--zpy-ink-2);
}

.kb-package-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  margin-bottom: 12px;
}

.package-select {
  flex: 1;
  min-width: 240px;
}

.kb-package-row .el-button {
  flex: none;
}

.template-select-block {
  margin-bottom: 16px;
  padding: 12px;
  background: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.template-select-block .row-label {
  display: block;
  margin-bottom: 8px;
}

.full-width {
  width: 100%;
}

.dialog-alert {
  margin: 10px 0;
}

.template-preview {
  margin-top: 10px;
  padding: 10px 12px;
}

.preview-head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 6px;
}

.measure-code {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.preview-content {
  margin: 0;
  font-size: 12px;
  line-height: 1.65;
  color: var(--zpy-ink-2);
  white-space: pre-wrap;
}

.measure-form {
  margin-top: 4px;
}

.measure-form :deep(.el-form-item) {
  margin-bottom: 10px;
}

.form-2col {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px;
}

@media (max-width: 760px) {
  .form-2col {
    grid-template-columns: 1fr;
    gap: 0;
  }
}
</style>
