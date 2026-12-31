<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue';
import { useUnsavedChanges } from '../useUnsavedChanges';
import { ElMessage } from 'element-plus';
import {
  createCoachCandidate,
  parseCoachResume,
  type CoachCandidateCard,
} from '../../../api/coach';
import {
  JOB_FAMILY_OPTIONS,
  STAR_STAGES,
  TRIGGER_TAG_OPTIONS,
  asArray,
  asRecord,
  errMessage,
  publicResumeEntries,
  sanitizePublicResume,
  toNum,
  toStr,
} from './coachShared';

interface HiddenLayerRow {
  factKey: string;
  triggerTags: string[];
  layerText: string;
  stageLabel: string;
}

const props = withDefaults(
  defineProps<{
    modelValue: boolean;
    sourceMode: 'UPLOAD' | 'MANUAL';
    defaultJobFamily?: string;
    jobFamilyOptions?: string[];
  }>(),
  {
    defaultJobFamily: '',
    jobFamilyOptions: () => [],
  },
);

const emit = defineEmits<{
  (e: 'update:modelValue', value: boolean): void;
  (e: 'created', candidate: CoachCandidateCard): void;
}>();

const dialogVisible = computed({
  get: () => props.modelValue,
  set: (value: boolean) => emit('update:modelValue', value),
});

const step = ref<'pick' | 'edit'>('edit');
const fileInputRef = ref<HTMLInputElement | null>(null);
const selectedFile = ref<File | null>(null);
const parseLoading = ref(false);
const parseError = ref('');
const saveLoading = ref(false);
const saveError = ref('');
const formError = ref('');
const parseWarnings = ref<string[]>([]);
const baseSnapshot = ref<Record<string, unknown>>({});
const positionId = ref<number | null>(null);

const form = reactive({
  code: '',
  label: '',
  jobFamily: '',
  targetPosition: '',
  education: '',
  workSummary: '',
  experiences: '',
  projects: '',
  skills: '',
  summary: '',
  concernsText: '',
});

const publicFacts = ref<Array<{ factKey: string; text: string }>>([]);
const hiddenLayers = ref<HiddenLayerRow[]>([]);

function draftSnapshot() {
  return JSON.stringify([form, publicFacts.value, hiddenLayers.value]);
}
const initialDraft = ref('');
const canDiscard = useUnsavedChanges(
  () => dialogVisible.value && step.value === 'edit' && draftSnapshot() !== initialDraft.value,
  () => saveLoading.value || parseLoading.value,
  '本次模板还有未保存的修改。继续操作将丢失这些内容。',
);
async function closeEditor() {
  if (await canDiscard()) dialogVisible.value = false;
}
async function pickAnotherFile() {
  if (await canDiscard()) step.value = 'pick';
}

const familyOptions = computed(() => {
  const set = new Set<string>([...props.jobFamilyOptions, ...JOB_FAMILY_OPTIONS]);
  if (form.jobFamily.trim()) set.add(form.jobFamily.trim());
  return Array.from(set).filter(Boolean);
});

function makeUniqueSuffix(): string {
  return `${Date.now().toString(36).toUpperCase()}${Math.floor(Math.random() * 36).toString(36).toUpperCase()}`;
}

function defaultHiddenRows(): HiddenLayerRow[] {
  const suffix = Math.random().toString(36).slice(2, 7).toUpperCase();
  return STAR_STAGES.map((stage) => ({
    factKey: `F_${suffix}_${stage.code}`,
    triggerTags: [stage.triggerTag],
    layerText: '',
    stageLabel: `${stage.code} · ${stage.name}（选填，留空不创建）`,
  }));
}

function resetForm(): void {
  const code = `CAND_${makeUniqueSuffix()}`;
  form.code = code;
  form.label = `候选人 ${code.slice(-4)}`;
  form.jobFamily = props.defaultJobFamily || '';
  form.targetPosition = '';
  form.education = '';
  form.workSummary = '';
  form.experiences = '';
  form.projects = '';
  form.skills = '';
  form.summary = '';
  form.concernsText = '';
  positionId.value = null;
  baseSnapshot.value = {};
  publicFacts.value = [{ factKey: 'PF_1', text: '' }];
  hiddenLayers.value = defaultHiddenRows();
  selectedFile.value = null;
  if (fileInputRef.value) fileInputRef.value.value = '';
  parseError.value = '';
  saveError.value = '';
  formError.value = '';
  parseWarnings.value = [];
  step.value = props.sourceMode === 'UPLOAD' ? 'pick' : 'edit';
}

watch(
  () => props.modelValue,
  (visible) => {
    if (visible) {
      resetForm();
      initialDraft.value = draftSnapshot();
    }
  },
);

function onFileChange(event: Event): void {
  const input = event.target as HTMLInputElement;
  selectedFile.value = input.files && input.files.length ? input.files[0] : null;
  parseError.value = '';
}

function clearSelectedFile(): void {
  selectedFile.value = null;
  if (fileInputRef.value) fileInputRef.value.value = '';
}

function snapshotText(snapshot: Record<string, unknown>, label: string): string {
  const found = publicResumeEntries(snapshot).find((entry) => entry.label === label);
  if (!found) return '';
  if (found.kind === 'tags') return found.items.join('、');
  return found.items.length ? found.items.join('\n') : found.text;
}

function applyParsedResult(res: Record<string, unknown>): void {
  const draft = asRecord(res.draftProfile) ?? res;
  const rawSnapshot = asRecord(draft.resumeSnapshot) ?? asRecord(draft.resume) ?? draft;
  const cleanSnapshot = sanitizePublicResume(rawSnapshot);
  baseSnapshot.value = cleanSnapshot;

  const parsedLabel = toStr(draft.label);
  if (parsedLabel) form.label = parsedLabel.slice(0, 60);
  const parsedFamily = toStr(draft.jobFamily) || toStr(cleanSnapshot.jobFamily);
  if (parsedFamily) form.jobFamily = parsedFamily;
  positionId.value = toNum(draft.positionId ?? cleanSnapshot.positionId);

  form.targetPosition =
    toStr(cleanSnapshot.targetPosition) ||
    toStr(cleanSnapshot.positionTitle) ||
    toStr(cleanSnapshot.positionName) ||
    snapshotText(cleanSnapshot, '目标岗位') ||
    form.targetPosition;
  form.education = snapshotText(cleanSnapshot, '教育背景');
  form.workSummary = snapshotText(cleanSnapshot, '工作概述');
  form.experiences = snapshotText(cleanSnapshot, '工作经历');
  form.projects = snapshotText(cleanSnapshot, '项目经历');
  form.skills = snapshotText(cleanSnapshot, '技能标签');
  form.summary = snapshotText(cleanSnapshot, '综合摘要');

  const facts = asArray(draft.publicFacts)
    .map((item, index) => {
      const obj = asRecord(item);
      return {
        factKey: obj ? toStr(obj.factKey, `PF_${index + 1}`) || `PF_${index + 1}` : `PF_${index + 1}`,
        text: obj ? toStr(obj.text) : toStr(item),
      };
    })
    .filter((row) => row.text.trim());
  publicFacts.value = facts.length ? facts : [{ factKey: 'PF_1', text: '' }];

  form.concernsText = asArray(draft.attractionConcerns)
    .map((item) => {
      const obj = asRecord(item);
      return obj ? toStr(obj.questionHint) || toStr(obj.text) : toStr(item);
    })
    .filter(Boolean)
    .join('\n');

  parseWarnings.value = asArray(res.warnings ?? draft.warnings).map((item) => toStr(item)).filter(Boolean);
  step.value = 'edit';
  initialDraft.value = draftSnapshot();
}

async function runParse(): Promise<void> {
  const file = selectedFile.value;
  parseError.value = '';
  if (!file) {
    parseError.value = '请先选择要上传的简历文件（PDF / DOC / DOCX）';
    return;
  }
  if (!/\.(pdf|doc|docx)$/i.test(file.name)) {
    parseError.value = '仅支持 PDF、DOC、DOCX 格式的简历附件';
    return;
  }
  if (file.size <= 0 || file.size > 10 * 1024 * 1024) {
    parseError.value = '简历文件大小须大于 0 且不超过 10MB';
    return;
  }
  parseLoading.value = true;
  try {
    const result = await parseCoachResume(file);
    applyParsedResult(result);
  } catch (err) {
    parseError.value = errMessage(err);
  } finally {
    parseLoading.value = false;
  }
}

function addPublicFact(): void {
  publicFacts.value.push({ factKey: `PF_${publicFacts.value.length + 1}`, text: '' });
}

function removePublicFact(index: number): void {
  publicFacts.value.splice(index, 1);
}

function addHiddenLayer(): void {
  hiddenLayers.value.push({
    factKey: `F_${Math.random().toString(36).slice(2, 7).toUpperCase()}_${hiddenLayers.value.length + 1}`,
    triggerTags: [],
    layerText: '',
    stageLabel: '自定义事实层（选填）',
  });
}

function removeHiddenLayer(index: number): void {
  hiddenLayers.value.splice(index, 1);
}

const ALIAS_GROUPS = [
  ['targetPosition', 'positionTitle', 'positionName'],
  ['education', 'educations', 'educationBackground', 'eduBackground'],
  ['workSummary', 'workOverview'],
  ['experiences', 'experience', 'workExperience', 'workExperiences'],
  ['projects', 'projectExperience', 'projectExperiences'],
  ['skills', 'skillTags', 'skillsText'],
  ['summary', 'selfSummary', 'selfEvaluation', 'profileSummary'],
];

function buildResumeSnapshot(): Record<string, unknown> {
  const snapshot: Record<string, unknown> = { ...baseSnapshot.value };
  for (const group of ALIAS_GROUPS) {
    for (const key of group) delete snapshot[key];
  }
  const putText = (key: string, value: string): void => {
    if (value.trim()) snapshot[key] = value.trim();
  };
  const putLines = (key: string, value: string): void => {
    const lines = value.split('\n').map((s) => s.trim()).filter(Boolean);
    if (lines.length) snapshot[key] = lines;
  };
  putText('targetPosition', form.targetPosition);
  putText('education', form.education);
  putText('workSummary', form.workSummary);
  putLines('experiences', form.experiences);
  putLines('projects', form.projects);
  const skills = form.skills.split(/[,，、\n|]/).map((s) => s.trim()).filter(Boolean);
  if (skills.length) snapshot.skills = Array.from(new Set(skills));
  putText('summary', form.summary);
  delete snapshot.jobFamily;
  delete snapshot.positionId;
  return snapshot;
}

function validateAndBuildBody(): Record<string, unknown> | null {
  formError.value = '';
  const code = form.code.trim();
  const label = form.label.trim();
  const jobFamily = form.jobFamily.trim();
  if (!/^[A-Za-z0-9_-]{2,40}$/.test(code)) {
    formError.value = '模板编码须为 2–40 位字母、数字、下划线或短横线';
    return null;
  }
  if (!label || label.length > 60) {
    formError.value = '请填写候选人显示代号（1–60 字），如「候选人 C-07」';
    return null;
  }
  if (!jobFamily) {
    formError.value = '请选择或输入所属岗位族';
    return null;
  }
  const resumeSnapshot = buildResumeSnapshot();
  if (!Object.keys(resumeSnapshot).length) {
    formError.value = '请至少填写一项公开简历内容（目标岗位、教育背景、经历或技能）';
    return null;
  }

  const factRows = publicFacts.value
    .map((row, index) => ({ factKey: row.factKey.trim() || `PF_${index + 1}`, text: row.text.trim() }))
    .filter((row) => row.text);
  const layerRows = hiddenLayers.value
    .map((row) => ({
      factKey: row.factKey.trim(),
      triggerTags: Array.from(new Set(row.triggerTags)),
      layerText: row.layerText.trim(),
    }))
    .filter((row) => row.layerText);

  for (const layer of layerRows) {
    if (!layer.factKey) {
      formError.value = '请给每条补充经历填写要点编号';
      return null;
    }
    if (!layer.triggerTags.length) {
      formError.value = `要点 ${layer.factKey} 未选择触发标签`;
      return null;
    }
  }

  const allKeys = [...factRows.map((r) => r.factKey), ...layerRows.map((r) => r.factKey)];
  if (new Set(allKeys).size !== allKeys.length) {
    formError.value = '要点编号重复，请检查公开事实和补充经历中的编号';
    return null;
  }

  const attractionConcerns = form.concernsText
    .split('\n')
    .map((line) => line.trim())
    .filter(Boolean)
    .map((line, index) => ({ concernCode: `AC_${index + 1}`, questionHint: line }));

  const body: Record<string, unknown> = {
    code,
    label,
    jobFamily,
    resumeSnapshot,
    publicFacts: factRows,
    hiddenLayers: layerRows,
    attractionConcerns,
  };
  if (positionId.value !== null) body.positionId = positionId.value;
  return body;
}

async function submitCandidate(): Promise<void> {
  saveError.value = '';
  const body = validateAndBuildBody();
  if (!body) return;
  saveLoading.value = true;
  try {
    const created = await createCoachCandidate(body);
    ElMessage.success('候选人模板已保存');
    emit('created', created);
    dialogVisible.value = false;
  } catch (err) {
    saveError.value = errMessage(err);
  } finally {
    saveLoading.value = false;
  }
}
</script>

<template>
  <el-dialog
    v-model="dialogVisible" append-to-body :before-close="closeEditor"
    :title="step === 'pick' ? '上传简历生成候选人模板' : sourceMode === 'UPLOAD' ? '确认解析结果并生成模板' : '手动录入候选人模板'"
    width="min(920px, 94vw)"
    top="5vh"
    :close-on-click-modal="false"
    class="candidate-form-dialog"
  >
    <div v-if="step === 'pick'" class="upload-step">
      <div class="upload-drop-panel">
        <p class="zpy-eyebrow">脱敏简历附件解析</p>
        <h3 class="zpy-display upload-heading">选择候选人简历文件</h3>
        <p class="upload-tip">
          支持 PDF / DOC / DOCX，不超过 10MB。系统会做脱敏处理，剔除联系方式、性别、年龄、婚育等敏感信息；
          解析结果不会直接入库，需您在下一步核对并确认后保存。
        </p>
        <input
          ref="fileInputRef"
          type="file"
          accept=".pdf,.doc,.docx"
          class="native-file-input"
          data-testid="resume-file-input"
          @change="onFileChange"
        />
        <p v-if="selectedFile" class="selected-file-line">
          已选择：<strong>{{ selectedFile.name }}</strong>
          <span class="zpy-num">（{{ (selectedFile.size / 1024).toFixed(1) }} KB）</span>
        </p>
        <div v-if="selectedFile" class="file-action-row">
          <el-button @click="clearSelectedFile">清除文件</el-button>
          <el-button
            type="primary"
            :loading="parseLoading"
            data-testid="parse-resume-btn"
            @click="runParse"
          >
            解析简历并核对字段
          </el-button>
        </div>
      </div>

      <el-alert
        v-if="parseError"
        type="error"
        :title="parseError"
        show-icon
        :closable="false"
        class="dialog-alert"
      >
        <template #default>
          <el-button size="small" :loading="parseLoading" @click="runParse">重试解析</el-button>
          <span class="alert-inline-hint">如简历解析暂不可用，可关闭弹窗改用「手动录入候选人模板」。</span>
        </template>
      </el-alert>
    </div>

    <div v-else class="edit-step">
      <el-alert
        type="info"
        :closable="false"
        show-icon
        title="候选人以代号展示；公开简历对面试官可见，补充经历仅在面试官问到对应话题后披露"
        class="dialog-alert"
      />
      <div v-if="parseWarnings.length" class="warning-list">
        <el-alert
          v-for="(warn, idx) in parseWarnings"
          :key="idx"
          type="warning"
          :title="warn"
          :closable="false"
          class="dialog-alert"
        />
      </div>
      <el-alert
        v-if="formError || saveError"
        type="error"
        :title="saveError || formError"
        show-icon
        :closable="false"
        class="dialog-alert"
        data-testid="candidate-save-error"
      />

      <div class="edit-scroll-area" :inert="saveLoading">
        <section class="form-section">
          <h4 class="section-heading">基础标识</h4>
          <el-form label-position="top">
            <div class="form-grid-3">
              <el-form-item label="模板编号（不可重复）" required>
                <el-input v-model="form.code" maxlength="40" data-testid="candidate-code-input" />
              </el-form-item>
              <el-form-item label="候选人显示代号" required>
                <el-input v-model="form.label" maxlength="60" placeholder="如：候选人 C-07" data-testid="candidate-label-input" />
              </el-form-item>
              <el-form-item label="岗位族" required>
                <el-select v-model="form.jobFamily" filterable allow-create default-first-option placeholder="选择或输入岗位族" data-testid="candidate-family-select">
                  <el-option v-for="item in familyOptions" :key="item" :label="item" :value="item" />
                </el-select>
              </el-form-item>
            </div>
          </el-form>
        </section>

        <section class="form-section">
          <h4 class="section-heading">公开简历（面试官对练时可见）</h4>
          <p class="section-desc">请勿在此填写真实姓名、手机号、身份证号、婚育或健康信息；系统只按公开白名单字段保存与展示。</p>
          <el-form label-position="top">
            <div class="form-grid-2">
              <el-form-item label="目标岗位">
                <el-input v-model="form.targetPosition" placeholder="如：投行承做岗" data-testid="resume-target-position" />
              </el-form-item>
              <el-form-item label="技能标签（逗号分隔）">
                <el-input v-model="form.skills" placeholder="如：财务核查、尽调底稿、估值建模" data-testid="resume-skills-input" />
              </el-form-item>
            </div>
            <el-form-item label="教育背景">
              <el-input v-model="form.education" type="textarea" :rows="2" placeholder="学校、专业、学历与时间（仅公开信息）" />
            </el-form-item>
            <el-form-item label="工作概述">
              <el-input v-model="form.workSummary" type="textarea" :rows="2" placeholder="工作经历总体概览或职业方向概述" />
            </el-form-item>
            <el-form-item label="工作经历要点（每行一条）">
              <el-input v-model="form.experiences" type="textarea" :rows="3" placeholder="每行填写一段工作经历或岗位职责概览" />
            </el-form-item>
            <el-form-item label="项目经历要点（每行一条）">
              <el-input v-model="form.projects" type="textarea" :rows="3" placeholder="每行填写一个公开项目概览；更深的个人行动与量化细节建议放在下方隐藏层" />
            </el-form-item>
            <el-form-item label="补充公开摘要">
              <el-input v-model="form.summary" type="textarea" :rows="2" />
            </el-form-item>
          </el-form>
        </section>

        <section class="form-section">
          <div class="section-title-row">
            <h4 class="section-heading">公开事实要点（可选）</h4>
            <el-button size="small" @click="addPublicFact">添加公开事实</el-button>
          </div>
          <p class="section-desc">公开事实用于候选人已知公开信息锚定；留空的行保存时自动忽略。</p>
          <div v-for="(row, index) in publicFacts" :key="index" class="inline-row-editor">
            <el-input v-model="row.factKey" class="fact-key-input" placeholder="要点编号，如 PF_1" />
            <el-input v-model="row.text" placeholder="公开事实描述（须与公开简历一致）" />
            <el-button link type="danger" :disabled="publicFacts.length <= 1" @click="removePublicFact(index)">删除</el-button>
          </div>
        </section>

        <section class="form-section hidden-layer-section">
          <div class="section-title-row">
            <div>
              <h4 class="section-heading">追问后才披露的经历（可选）</h4>
              <p class="section-desc">请按情境、任务、行动和结果填写具体经历。面试官问到对应话题时，候选人才会补充这些细节。</p>
            </div>
            <el-button size="small" @click="addHiddenLayer">添加经历</el-button>
          </div>

          <div v-for="(row, index) in hiddenLayers" :key="index" class="hidden-layer-card" :data-testid="`hidden-layer-card-${index}`">
            <div class="hidden-layer-head">
              <span class="hidden-layer-title">{{ row.stageLabel }}</span>
              <el-button link type="danger" size="small" @click="removeHiddenLayer(index)">移除该行</el-button>
            </div>
            <div class="hidden-layer-fields">
              <div class="hidden-fact-col">
                <span class="mini-field-label">要点编号</span>
                <el-input v-model="row.factKey" :data-testid="`hidden-fact-key-${index}`" />
              </div>
              <div class="hidden-tag-col">
                <span class="mini-field-label">触发标签（可多选）</span>
                <el-select v-model="row.triggerTags" multiple collapse-tags placeholder="选择提问命中标签" :data-testid="`hidden-triggers-${index}`">
                  <el-option v-for="opt in TRIGGER_TAG_OPTIONS" :key="opt.value" :label="opt.label" :value="opt.value" />
                </el-select>
              </div>
            </div>
            <el-input
              v-model="row.layerText"
              type="textarea"
              :rows="2"
              placeholder="仅在面试官提问命中触发标签后，候选人才可透露的具体细节（如个人分工、量化结果）"
              :data-testid="`hidden-layer-text-${index}`"
            />
          </div>
        </section>

        <section class="form-section">
          <h4 class="section-heading">候选人吸引顾虑（可选，每行一条）</h4>
          <el-input
            v-model="form.concernsText"
            type="textarea"
            :rows="2"
            placeholder="如：如果加入团队，前半年通常能独立负责哪类项目？"
          />
        </section>
      </div>
    </div>

    <template #footer>
      <div class="dialog-footer-bar">
        <el-button v-if="step === 'edit' && sourceMode === 'UPLOAD'" :disabled="saveLoading" @click="pickAnotherFile">
          重新选择文件
        </el-button>
        <span v-else />
        <div class="dialog-footer-actions">
          <el-button :disabled="saveLoading || parseLoading" @click="closeEditor">取消</el-button>
          <el-button v-if="step === 'pick'" @click="closeEditor">关闭</el-button>
          <el-button
            v-if="step === 'edit'"
            type="primary"
            :loading="saveLoading"
            data-testid="save-candidate-template"
            @click="submitCandidate"
          >
            确认并保存候选人模板
          </el-button>
        </div>
      </div>
    </template>
  </el-dialog>
</template>

<style scoped>
.upload-drop-panel {
  padding: 28px 30px;
  background: var(--zpy-surface-2);
  border: 1px dashed var(--zpy-line-strong);
  border-radius: var(--zpy-radius-lg);
}

.upload-heading {
  margin: 6px 0 10px;
  font-size: 20px;
  color: var(--zpy-ink);
}

.upload-tip {
  margin: 0 0 18px;
  font-size: 13px;
  line-height: 1.8;
  color: var(--zpy-ink-2);
  max-width: 760px;
}

.native-file-input {
  display: block;
  width: 100%;
  padding: 12px 14px;
  font-size: 13px;
  color: var(--zpy-ink);
  background: var(--zpy-surface);
  border: 1px solid var(--zpy-line-strong);
  border-radius: var(--zpy-radius);
}

.selected-file-line {
  margin: 14px 0 0;
  font-size: 13px;
  color: var(--zpy-ink-2);
}

.file-action-row {
  display: flex;
  gap: 10px;
  margin-top: 16px;
}

.file-action-row .el-button + .el-button {
  margin-left: 0;
}

.dialog-alert {
  margin-bottom: 12px;
}

.alert-inline-hint {
  margin-left: 10px;
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.edit-scroll-area {
  max-height: 64vh;
  overflow-y: auto;
  padding-right: 8px;
}

.form-section {
  margin-bottom: 22px;
  padding: 16px 18px;
  background: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.section-heading {
  margin: 0 0 10px;
  font-size: 14px;
  font-weight: 600;
  color: var(--zpy-ink);
}

.section-desc {
  margin: 0 0 12px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--zpy-ink-3);
}

.section-title-row {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
}

.form-grid-3 {
  display: grid;
  grid-template-columns: 1.1fr 1fr 1fr;
  gap: 14px;
}

.form-grid-2 {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 14px;
}

.inline-row-editor {
  display: grid;
  grid-template-columns: 170px minmax(0, 1fr) 56px;
  align-items: center;
  gap: 10px;
  margin-bottom: 8px;
}

.hidden-layer-section {
  background: #fbfaf5;
  border-color: rgba(181, 118, 27, 0.2);
}

.hidden-layer-card {
  padding: 12px 14px;
  margin-top: 10px;
  background: var(--zpy-surface);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius-sm);
}

.hidden-layer-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 8px;
}

.hidden-layer-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--zpy-ink);
}

.hidden-layer-fields {
  display: grid;
  grid-template-columns: 200px minmax(0, 1fr);
  gap: 12px;
  margin-bottom: 8px;
}

.mini-field-label {
  display: block;
  margin-bottom: 4px;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.hidden-layer-fields .el-select {
  width: 100%;
}

.dialog-footer-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  width: 100%;
}

.dialog-footer-actions {
  display: flex;
  gap: 8px;
}

.dialog-footer-actions .el-button + .el-button {
  margin-left: 0;
}
@media (max-width: 680px) {
  .form-grid-3, .form-grid-2, .inline-row-editor, .hidden-layer-fields {
    grid-template-columns: minmax(0, 1fr);
    gap: 8px;
  }
  .hidden-layer-head, .section-title-row, .dialog-footer-bar, .dialog-footer-actions { flex-wrap: wrap; }
  .form-section { padding: 12px; }
}
</style>
