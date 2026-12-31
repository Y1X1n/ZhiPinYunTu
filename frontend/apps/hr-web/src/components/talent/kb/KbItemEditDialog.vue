<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue';
import { ElMessage } from 'element-plus';
import type { KbEntry } from '../../../api/talentKb';
import { createKbItem, updateKbItem } from '../../../api/talentKb';
import {
  ACTION_TYPE_OPTIONS,
  COACH_DIMENSION_OPTIONS,
  JOB_COMPETENCY_DIMENSION_SUGGESTIONS,
  JOB_FAMILY_SUGGESTIONS,
  KB_TYPE_OPTIONS,
  STAR_STAGE_OPTIONS,
  cleanStringList,
  errMessage,
  isKbTypeCode,
  parseStructured,
  toStrList,
  toText,
} from './kbMeta';
import type { KbTypeCode } from './kbMeta';
import StringListInput from './StringListInput.vue';

interface AnchorLevelForm {
  level: number;
  label: string;
  behaviorDesc: string;
}

const props = withDefaults(
  defineProps<{
    modelValue: boolean;
    packageId: number;
    item?: KbEntry | null;
    defaultKbType?: string;
    jobFamilyOptions?: string[];
  }>(),
  {
    item: null,
    defaultKbType: 'COMPETENCY',
    jobFamilyOptions: () => [],
  },
);

const emit = defineEmits<{
  'update:modelValue': [value: boolean];
  saved: [];
}>();

const drawerVisible = computed({
  get: () => props.modelValue,
  set: (val: boolean) => emit('update:modelValue', val),
});

const isEdit = computed(() => Boolean(props.item && props.item.id));

const dimensionSelectOptions = computed(() => [
  ...COACH_DIMENSION_OPTIONS.map((d) => ({ value: d.code, label: `${d.label}（${d.code}）` })),
  ...JOB_COMPETENCY_DIMENSION_SUGGESTIONS.map((d) => ({ value: d.code, label: `${d.label}（${d.code}）` })),
]);

const jobFamilySelectOptions = computed(() => {
  const merged = [...props.jobFamilyOptions, ...JOB_FAMILY_SUGGESTIONS];
  return Array.from(new Set(merged.filter((s) => Boolean(s && s.trim()))));
});

const form = reactive({
  itemCode: '',
  kbType: 'COMPETENCY' as KbTypeCode,
  title: '',
  jobFamily: '',
  jobLevel: '',
  dimensionCode: '',
  positionId: undefined as number | undefined,
  weight: undefined as number | undefined,
  enabled: true,
  content: '',
  // COMPETENCY
  dimensionName: '',
  requiredLevel: '',
  isRequiredCheckpoint: true,
  behaviorIndicators: [''] as string[],
  // STAR_METHOD
  stage: 'A',
  triggerKeywords: [] as string[],
  followUpTemplates: [''] as string[],
  goodQuestionExample: '',
  badQuestionExample: '',
  probeWhenSignals: '',
  // ANCHOR
  anchorLevels: [] as AnchorLevelForm[],
  evidenceRequirements: [''] as string[],
  // ATTRACTION
  sellingPoints: [''] as string[],
  sourceNote: '',
  candidateQuestions: [''] as string[],
  forbiddenPromises: [''] as string[],
  // DEV_MEASURE
  actionType: 'TRAINING',
  targetDimensions: [] as string[],
  applicableJobFamilies: [] as string[],
  targetRoleHint: '',
  suggestedDuration: '',
  reviewCadence: '',
  prerequisites: [''] as string[],
});

let originalStructured: Record<string, unknown> = {};
const saving = ref(false);
const saveError = ref('');

function nonEmptyOrBlankRow(list: string[]): string[] {
  return list.length ? [...list] : [''];
}

function defaultAnchorLevels(raw: unknown): AnchorLevelForm[] {
  const arr = Array.isArray(raw) ? raw : [];
  return [1, 2, 3, 4, 5].map((lv) => {
    const found = arr.find(
      (item): item is Record<string, unknown> =>
        typeof item === 'object' && item !== null && Number((item as Record<string, unknown>).level) === lv,
    );
    return {
      level: lv,
      label: toText(found?.label),
      behaviorDesc: toText(found?.behaviorDesc),
    };
  });
}

function initForm(): void {
  const it = props.item;
  const s = it ? parseStructured(it) : {};
  originalStructured = s;
  saveError.value = '';

  form.itemCode = it?.itemCode ?? '';
  form.kbType = it?.kbType && isKbTypeCode(it.kbType)
    ? it.kbType
    : isKbTypeCode(props.defaultKbType)
      ? props.defaultKbType
      : 'COMPETENCY';
  form.title = it?.title ?? '';
  form.jobFamily = it?.jobFamily ?? '';
  form.jobLevel = it?.jobLevel ?? '';
  form.dimensionCode = it?.dimensionCode ?? toText(s.dimensionCode);
  form.positionId = typeof it?.positionId === 'number' ? it.positionId : undefined;
  const w = it?.weight;
  form.weight = typeof w === 'number' ? w : w !== null && w !== undefined && w !== '' && Number.isFinite(Number(w)) ? Number(w) : undefined;
  form.enabled = it?.enabled ?? true;
  form.content = it?.content ?? '';

  form.dimensionName = toText(s.dimensionName);
  form.requiredLevel = toText(s.requiredLevel);
  form.isRequiredCheckpoint = s.isRequiredCheckpoint !== false;
  form.behaviorIndicators = nonEmptyOrBlankRow(toStrList(s.behaviorIndicators));

  form.stage = toText(s.stage, 'A');
  if (!['S', 'T', 'A', 'R', 'MIXED'].includes(form.stage)) form.stage = 'MIXED';
  form.triggerKeywords = toStrList(s.triggerKeywords);
  form.followUpTemplates = nonEmptyOrBlankRow(toStrList(s.followUpTemplates));
  form.goodQuestionExample = toText(s.goodQuestionExample);
  form.badQuestionExample = toText(s.badQuestionExample);
  form.probeWhenSignals = Array.isArray(s.probeWhenSignals)
    ? s.probeWhenSignals.map((v) => toText(v)).filter(Boolean).join('；')
    : toText(s.probeWhenSignals);

  form.anchorLevels = defaultAnchorLevels(s.levels);
  form.evidenceRequirements = nonEmptyOrBlankRow(toStrList(s.evidenceRequirements));

  form.sellingPoints = nonEmptyOrBlankRow(toStrList(s.sellingPoints));
  form.sourceNote = toText(s.sourceNote);
  form.candidateQuestions = nonEmptyOrBlankRow(toStrList(s.candidateQuestions));
  form.forbiddenPromises = nonEmptyOrBlankRow(toStrList(s.forbiddenPromises));

  form.actionType = toText(s.actionType, 'TRAINING');
  if (!ACTION_TYPE_OPTIONS.some((a) => a.value === form.actionType)) form.actionType = 'TRAINING';
  form.targetDimensions = toStrList(s.targetDimensions);
  form.applicableJobFamilies = toStrList(s.applicableJobFamilies);
  form.targetRoleHint = toText(s.targetRoleHint);
  form.suggestedDuration = toText(s.suggestedDuration);
  form.reviewCadence = toText(s.reviewCadence);
  form.prerequisites = nonEmptyOrBlankRow(toStrList(s.prerequisites));
}

watch(
  () => props.modelValue,
  (open) => {
    if (open) initForm();
  },
  { immediate: true },
);

function buildStructured(): Record<string, unknown> {
  const out: Record<string, unknown> = { ...originalStructured };
  delete out.needsStructuredFill;

  if (form.kbType === 'COMPETENCY') {
    out.dimensionCode = form.dimensionCode.trim();
    out.dimensionName = form.dimensionName.trim();
    out.requiredLevel = form.requiredLevel.trim();
    out.isRequiredCheckpoint = form.isRequiredCheckpoint;
    out.behaviorIndicators = cleanStringList(form.behaviorIndicators);
  } else if (form.kbType === 'STAR_METHOD') {
    out.stage = form.stage;
    out.triggerKeywords = form.triggerKeywords.map((s) => s.trim()).filter(Boolean);
    out.followUpTemplates = cleanStringList(form.followUpTemplates);
    out.goodQuestionExample = form.goodQuestionExample.trim();
    out.badQuestionExample = form.badQuestionExample.trim();
    out.probeWhenSignals = form.probeWhenSignals.trim();
  } else if (form.kbType === 'ANCHOR') {
    out.dimensionCode = form.dimensionCode.trim();
    out.levels = form.anchorLevels.map((lv) => ({
      level: lv.level,
      label: lv.label.trim(),
      behaviorDesc: lv.behaviorDesc.trim(),
    }));
    out.evidenceRequirements = cleanStringList(form.evidenceRequirements);
  } else if (form.kbType === 'ATTRACTION') {
    out.sellingPoints = cleanStringList(form.sellingPoints);
    out.sourceNote = form.sourceNote.trim();
    out.candidateQuestions = cleanStringList(form.candidateQuestions);
    out.forbiddenPromises = cleanStringList(form.forbiddenPromises);
  } else if (form.kbType === 'DEV_MEASURE') {
    out.actionType = form.actionType;
    out.targetDimensions = form.targetDimensions.map((s) => s.trim()).filter(Boolean);
    out.applicableJobFamilies = form.applicableJobFamilies.map((s) => s.trim()).filter(Boolean);
    out.targetRoleHint = form.targetRoleHint.trim();
    out.prerequisites = cleanStringList(form.prerequisites);
    out.suggestedDuration = form.suggestedDuration.trim();
    out.reviewCadence = form.reviewCadence.trim();
    out.measureId = form.itemCode.trim();
  }
  return out;
}

function validateForm(): string {
  const code = form.itemCode.trim();
  if (!code) return '请填写条目编码 itemCode';
  if (!/^\S{2,64}$/.test(code)) return '条目编码须为 2–64 位非空白字符（建议大写字母/数字/短横线）';
  if (!form.title.trim()) return '请填写条目标题';
  if (!form.content.trim()) return '请填写主文本说明 content（用于检索与展示的知识正文）';

  if (form.kbType === 'COMPETENCY') {
    if (!cleanStringList(form.behaviorIndicators).length) return '岗位胜任要求至少填写 1 条可观察行为指标';
  } else if (form.kbType === 'STAR_METHOD') {
    if (!form.triggerKeywords.filter((s) => s.trim()).length) return 'STAR 方法卡至少添加 1 个触发关键词（正则）';
  } else if (form.kbType === 'ANCHOR') {
    if (!form.dimensionCode.trim()) return '评价锚点必须填写所属评价维度编码 dimensionCode';
    for (const lv of form.anchorLevels) {
      if (!lv.label.trim() || !lv.behaviorDesc.trim()) {
        return `请完整填写第 ${lv.level} 级锚点的等级标签与行为描述`;
      }
    }
  } else if (form.kbType === 'ATTRACTION') {
    if (!cleanStringList(form.sellingPoints).length) return '人才吸引沟通至少填写 1 条可讲事实点';
  } else if (form.kbType === 'DEV_MEASURE') {
    if (!form.targetDimensions.length) return '发展措施至少选择或输入 1 个目标能力差距维度';
  }
  return '';
}

async function onSave(): Promise<void> {
  if (saving.value) return;
  const invalidMsg = validateForm();
  if (invalidMsg) {
    ElMessage.warning(invalidMsg);
    saveError.value = invalidMsg;
    return;
  }
  saving.value = true;
  saveError.value = '';
  try {
    const structured = buildStructured();
    const dimensionCode = form.dimensionCode.trim()
      || (form.kbType === 'COMPETENCY' || form.kbType === 'ANCHOR' ? form.dimensionCode.trim() : '');
    const common = {
      title: form.title.trim(),
      jobFamily: form.jobFamily.trim() || null,
      jobLevel: form.jobLevel.trim() || null,
      positionId: form.positionId ?? null,
      dimensionCode: dimensionCode || null,
      content: form.content.trim(),
      structured,
      weight: form.weight ?? null,
      enabled: form.enabled,
    };
    if (isEdit.value && props.item) {
      await updateKbItem(props.item.id, { ...common, version: props.item.version });
      ElMessage.success('知识条目已保存');
    } else {
      await createKbItem(props.packageId, {
        ...common,
        itemCode: form.itemCode.trim(),
        kbType: form.kbType,
      });
      ElMessage.success('知识条目已新增');
    }
    emit('saved');
    drawerVisible.value = false;
  } catch (err) {
    saveError.value = errMessage(err, '保存知识条目失败');
    ElMessage.error(saveError.value);
  } finally {
    saving.value = false;
  }
}
</script>

<template>
  <el-drawer
    v-model="drawerVisible"
    :title="isEdit ? `编辑知识条目 · ${item?.itemCode ?? ''}` : '新增知识条目'"
    size="min(720px, 100vw)"
    destroy-on-close
    class="kb-item-edit-drawer"
    data-testid="kb-item-edit-drawer"
  >
    <div class="drawer-body">
      <el-alert
        v-if="saveError"
        type="error"
        :title="saveError"
        show-icon
        closable
        class="drawer-alert"
        @close="saveError = ''"
      />

      <el-form label-position="top" class="item-form" @submit.prevent>
        <div class="section-caption zpy-eyebrow">基础信息</div>
        <div class="form-grid two-col">
          <el-form-item label="条目编码 itemCode" required>
            <el-input
              v-model="form.itemCode"
              :disabled="isEdit"
              placeholder="跨版本稳定编码，如 COMP-IB-01 / STAR-S-01"
              data-testid="kb-item-code-input"
            />
            <div class="field-tip">{{ isEdit ? '跨版本稳定编码创建后不可修改' : '同一知识包内唯一；跨版本复制时保留该编码用于版本对比' }}</div>
          </el-form-item>
          <el-form-item label="知识类型 kbType" required>
            <el-select v-model="form.kbType" :disabled="isEdit" class="full-width">
              <el-option v-for="opt in KB_TYPE_OPTIONS" :key="opt.value" :label="opt.label" :value="opt.value" />
            </el-select>
          </el-form-item>
        </div>

        <el-form-item label="条目标题 title" required>
          <el-input v-model="form.title" maxlength="120" show-word-limit placeholder="简洁说明本条知识的考察点或主题" />
        </el-form-item>

        <div class="form-grid two-col">
          <el-form-item label="适用岗位族 jobFamily（空为通用）">
            <el-select
              v-model="form.jobFamily"
              filterable
              allow-create
              clearable
              default-first-option
              placeholder="选择或输入岗位族，如 投行 / 研究"
              class="full-width"
            >
              <el-option v-for="jf in jobFamilySelectOptions" :key="jf" :label="jf === '*' ? '通用（*）' : jf" :value="jf" />
            </el-select>
          </el-form-item>
          <el-form-item label="适用职级 jobLevel（可留空）">
            <el-input v-model="form.jobLevel" placeholder="如 VP / SVP / 3，可留空" />
          </el-form-item>
        </div>

        <div class="form-grid two-col">
          <el-form-item label="权重 weight（选填）">
            <el-input-number
              v-model="form.weight"
              :min="0"
              :max="100"
              :precision="2"
              :step="1"
              controls-position="right"
              class="full-width"
              placeholder="选填"
            />
          </el-form-item>
          <el-form-item label="是否启用">
            <el-switch v-model="form.enabled" active-text="启用" inactive-text="停用" />
          </el-form-item>
        </div>

        <el-form-item label="主文本说明 content（知识检索与卡片正文）" required>
          <el-input
            v-model="form.content"
            type="textarea"
            :rows="3"
            placeholder="面向面试官/管理者的人类可读知识说明，将参与向量检索与片段召回"
            data-testid="kb-item-content-input"
          />
        </el-form-item>

        <el-divider content-position="left">
          <span class="zpy-eyebrow">结构化字段 structured（{{ form.kbType }}）</span>
        </el-divider>

        <!-- COMPETENCY -->
        <template v-if="form.kbType === 'COMPETENCY'">
          <div class="form-grid two-col">
            <el-form-item label="维度编码 dimensionCode">
              <el-select
                v-model="form.dimensionCode"
                filterable
                allow-create
                clearable
                placeholder="选择或输入维度编码"
                class="full-width"
              >
                <el-option v-for="d in dimensionSelectOptions" :key="d.value" :label="d.label" :value="d.value" />
              </el-select>
            </el-form-item>
            <el-form-item label="维度名称 dimensionName">
              <el-input v-model="form.dimensionName" placeholder="如 财务与合规核查专业力" />
            </el-form-item>
          </div>
          <div class="form-grid two-col">
            <el-form-item label="要求层级 requiredLevel">
              <el-input v-model="form.requiredLevel" placeholder="职级或岗位层级要求，如 VP / 熟练" />
            </el-form-item>
            <el-form-item label="是否必考考察点 isRequiredCheckpoint">
              <el-switch v-model="form.isRequiredCheckpoint" active-text="必考" inactive-text="非必考" />
            </el-form-item>
          </div>
          <el-form-item label="可观察行为指标 behaviorIndicators" required>
            <StringListInput
              v-model="form.behaviorIndicators"
              placeholder="描述一条可观察、可追问验证的行为表现"
              add-label="添加行为指标"
            />
          </el-form-item>
        </template>

        <!-- STAR_METHOD -->
        <template v-else-if="form.kbType === 'STAR_METHOD'">
          <el-form-item label="STAR 阶段 stage" required>
            <el-select v-model="form.stage" class="full-width">
              <el-option v-for="st in STAR_STAGE_OPTIONS" :key="st.value" :label="st.label" :value="st.value" />
            </el-select>
          </el-form-item>
          <el-form-item label="触发关键词 triggerKeywords（正则列表，回车添加）" required>
            <el-select
              v-model="form.triggerKeywords"
              multiple
              filterable
              allow-create
              default-first-option
              clearable
              placeholder="输入正则表达式后按回车添加，如 你具体 或 你本人|你做了"
              class="full-width keyword-select"
            />
            <div class="field-tip">用于对练隐藏事实解锁匹配，保存时按字符串数组传入；发布前会预编译校验正则合法性</div>
          </el-form-item>
          <el-form-item label="示范追问句式 followUpTemplates">
            <StringListInput
              v-model="form.followUpTemplates"
              placeholder="如 在交叉核验环节，哪一步是你独立设计并执行的？"
              add-label="添加示范句式"
            />
          </el-form-item>
          <el-form-item label="好问题示例 goodQuestionExample">
            <el-input v-model="form.goodQuestionExample" type="textarea" :rows="2" placeholder="具体、行为聚焦的好问题示例" />
          </el-form-item>
          <el-form-item label="差问题示例 badQuestionExample">
            <el-input v-model="form.badQuestionExample" type="textarea" :rows="2" placeholder="封闭诱导、无法区分个人贡献的差问题示例" />
          </el-form-item>
          <el-form-item label="何时追问 probeWhenSignals">
            <el-input v-model="form.probeWhenSignals" type="textarea" :rows="2" placeholder="候选人在回答中出现哪些信号时适合使用本追问方法" />
          </el-form-item>
        </template>

        <!-- ANCHOR -->
        <template v-else-if="form.kbType === 'ANCHOR'">
          <el-form-item label="评价维度编码 dimensionCode" required>
            <el-select
              v-model="form.dimensionCode"
              filterable
              allow-create
              placeholder="选择 5 个识人评分维度之一或输入自定义维度"
              class="full-width"
            >
              <el-option v-for="d in dimensionSelectOptions" :key="d.value" :label="d.label" :value="d.value" />
            </el-select>
          </el-form-item>
          <el-form-item label="1–5 级评价锚点 levels（每级标签与行为描述均必填）" required>
            <div class="anchor-form-list">
              <div v-for="lv in form.anchorLevels" :key="lv.level" class="anchor-form-row">
                <div class="anchor-form-level">
                  <span class="anchor-lv-pill zpy-num">L{{ lv.level }}</span>
                  <el-input v-model="lv.label" :placeholder="`第 ${lv.level} 级标签`" class="anchor-label-input" />
                </div>
                <el-input
                  v-model="lv.behaviorDesc"
                  type="textarea"
                  :rows="2"
                  :placeholder="`第 ${lv.level} 级可观察行为描述（判分对照依据）`"
                />
              </div>
            </div>
          </el-form-item>
          <el-form-item label="证据要求 evidenceRequirements">
            <StringListInput
              v-model="form.evidenceRequirements"
              placeholder="如 至少一次追出具体个人行动与量化结果"
              add-label="添加证据要求"
            />
          </el-form-item>
        </template>

        <!-- ATTRACTION -->
        <template v-else-if="form.kbType === 'ATTRACTION'">
          <el-form-item label="可讲吸引事实点 sellingPoints" required>
            <StringListInput
              v-model="form.sellingPoints"
              placeholder="基于已发布岗位事实、可对外说明的培养或团队机制"
              add-label="添加可讲事实点"
            />
          </el-form-item>
          <el-form-item label="依据说明 sourceNote">
            <el-input v-model="form.sourceNote" type="textarea" :rows="2" placeholder="事实依据来源说明（禁止编造福利数字）" />
          </el-form-item>
          <el-form-item label="候选人常见顾虑 candidateQuestions">
            <StringListInput
              v-model="form.candidateQuestions"
              placeholder="候选人常问或可能顾虑的问题示例"
              add-label="添加候选人顾虑"
            />
          </el-form-item>
          <el-form-item label="禁止承诺话术 forbiddenPromises（文本或正则）">
            <StringListInput
              v-model="form.forbiddenPromises"
              placeholder="如 保证.*晋升 或 保底年薪"
              add-label="添加禁止承诺话术"
            />
          </el-form-item>
        </template>

        <!-- DEV_MEASURE -->
        <template v-else-if="form.kbType === 'DEV_MEASURE'">
          <div class="form-grid two-col">
            <el-form-item label="措施类型 actionType" required>
              <el-select v-model="form.actionType" class="full-width">
                <el-option v-for="a in ACTION_TYPE_OPTIONS" :key="a.value" :label="a.label" :value="a.value" />
              </el-select>
            </el-form-item>
            <el-form-item label="建议周期 suggestedDuration">
              <el-input v-model="form.suggestedDuration" placeholder="如 2个月 / 3–6个月 / 4周" />
            </el-form-item>
          </div>
          <el-form-item label="目标能力差距维度 targetDimensions" required>
            <el-select
              v-model="form.targetDimensions"
              multiple
              filterable
              allow-create
              clearable
              placeholder="选择或输入要补齐的能力维度编码"
              class="full-width"
            >
              <el-option v-for="d in dimensionSelectOptions" :key="d.value" :label="d.label" :value="d.value" />
            </el-select>
          </el-form-item>
          <el-form-item label="适用岗位族 applicableJobFamilies">
            <el-select
              v-model="form.applicableJobFamilies"
              multiple
              filterable
              allow-create
              clearable
              placeholder="选择或输入适用岗位族（* 表示通用）"
              class="full-width"
            >
              <el-option v-for="jf in jobFamilySelectOptions" :key="jf" :label="jf === '*' ? '通用（*）' : jf" :value="jf" />
            </el-select>
          </el-form-item>
          <el-form-item label="轮岗目标 / 历练项目建议 targetRoleHint">
            <el-input v-model="form.targetRoleHint" placeholder="如 跨条线承做模块历练 / 接收部门带教安排" />
          </el-form-item>
          <el-form-item label="前置条件 prerequisites">
            <StringListInput
              v-model="form.prerequisites"
              placeholder="参与该发展措施前需满足的条件"
              add-label="添加前置条件"
            />
          </el-form-item>
          <el-form-item label="复盘节点 reviewCadence">
            <el-input v-model="form.reviewCadence" placeholder="如 每两周 1 次案例复盘 / 每月末导师面谈" />
          </el-form-item>
        </template>
      </el-form>
    </div>

    <template #footer>
      <div class="drawer-footer">
        <span class="footer-note">保存目标：知识包 ID <span class="zpy-num">{{ packageId }}</span>（structured 以 JSON 对象提交）</span>
        <div class="footer-actions">
          <el-button :disabled="saving" @click="drawerVisible = false">取消</el-button>
          <el-button type="primary" :loading="saving" data-testid="kb-item-save-btn" @click="onSave">
            {{ isEdit ? '保存修改' : '确认新增' }}
          </el-button>
        </div>
      </div>
    </template>
  </el-drawer>
</template>

<style scoped>
.drawer-body {
  padding-bottom: 8px;
}

.drawer-alert {
  margin-bottom: 16px;
}

.section-caption {
  margin-bottom: 10px;
}

.form-grid {
  display: grid;
  gap: 0 16px;
}

.form-grid.two-col {
  grid-template-columns: repeat(2, minmax(0, 1fr));
}

.full-width {
  width: 100%;
}

.field-tip {
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.5;
  color: var(--zpy-ink-3);
}

.anchor-form-list {
  width: 100%;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.anchor-form-row {
  padding: 10px 12px;
  background: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius-sm);
}

.anchor-form-level {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-bottom: 8px;
}

.anchor-lv-pill {
  flex: none;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 34px;
  height: 26px;
  border-radius: 6px;
  background: var(--zpy-accent-soft);
  color: var(--zpy-accent);
  font-weight: 600;
  font-size: 12px;
}

.anchor-label-input {
  flex: 1;
}

.drawer-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.footer-note {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.footer-actions {
  display: flex;
  gap: 8px;
}

.footer-actions .el-button + .el-button {
  margin-left: 0;
}

@media (max-width: 720px) {
  .form-grid.two-col {
    grid-template-columns: 1fr;
  }
}
</style>
