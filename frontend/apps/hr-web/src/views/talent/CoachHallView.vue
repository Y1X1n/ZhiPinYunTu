<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import { useRouter, useRoute, onBeforeRouteLeave } from 'vue-router';
import { ElMessage } from 'element-plus';
import {
  createCoachSession,
  listCoachCandidates,
  listCoachScenarios,
  listCoachSessions,
  type CoachCandidateCard,
  type CoachScenario,
  type CoachSessionSummary,
} from '../../api/coach';
import { useTalentStore } from '../../stores/talent';
import CandidateFormDialog from '../../components/talent/coach/CandidateFormDialog.vue';
import ResumeSnapshotView from '../../components/talent/coach/ResumeSnapshotView.vue';
import {
  JOB_FAMILY_OPTIONS,
  SESSION_STATUS_META,
  asArray,
  asRecord,
  candidateStyleLabel,
  createUuid,
  errMessage,
  formatDateTime,
  formatScore,
  modeLabel,
  reportStatusLabel,
  reportStatusTag,
  scenarioTypeLabel,
  sessionStatusLabel,
  sessionStatusTag,
  toStr,
} from '../../components/talent/coach/coachShared';

const router = useRouter();
const talentStore = useTalentStore();

const route = useRoute();
const restored = talentStore.takeListFilters(route.path);
const initialStatus = String(restored.status ?? route.query.status ?? '');
const jobFamily = ref('');
const mode = ref<'FREE' | 'GUIDED'>('FREE');
const knownFamilies = ref<string[]>([...JOB_FAMILY_OPTIONS]);

const scenarios = ref<CoachScenario[]>([]);
const candidates = ref<CoachCandidateCard[]>([]);
const selectedScenarioId = ref<number | null>(null);
const selectedCandidateId = ref<number | null>(null);

const catalogLoading = ref(false);
const scenarioError = ref('');
const candidateError = ref('');
const creatingSession = ref(false);
const createSessionError = ref('');

const candidateDialogVisible = ref(false);
const candidateDialogSource = ref<'UPLOAD' | 'MANUAL'>('UPLOAD');

const historyScope = ref<'mine' | 'all'>(restored.scope === 'all' ? 'all' : 'mine');
const historyStatus = ref(Object.hasOwn(SESSION_STATUS_META, initialStatus) ? initialStatus : '');
const historyPage = ref(Number(restored.page) || 1);
const historyPageSize = ref(8);
const showingHistory = ref(!!historyStatus.value || route.query.view === 'history' || !!restored.page);
function syncHistoryLink() {
  const visible = showingHistory.value;
  void router.replace({ query: {
    ...route.query, view: visible ? 'history' : undefined,
    status: visible ? historyStatus.value || undefined : undefined,
  } });
}
function toggleHistory() {
  showingHistory.value = !showingHistory.value;
  syncHistoryLink();
  if (showingHistory.value) void loadHistory();
}
const historyTotal = ref(0);
const historyItems = ref<CoachSessionSummary[]>([]);
const historyLoading = ref(false);
const historyError = ref('');

const hasPracticePerm = computed(() => talentStore.hasPerm('coach:practice'));
const canViewTeam = computed(() => talentStore.hasPerm('coach:review_org') || talentStore.hasPerm('coach:review_all'));
const canViewHistory = computed(() => talentStore.hasPerm('coach:view_self') || canViewTeam.value);

const familyOptions = computed(() => {
  const set = new Set<string>(knownFamilies.value);
  for (const s of scenarios.value) if (s.jobFamily) set.add(s.jobFamily);
  for (const c of candidates.value) if (c.jobFamily) set.add(c.jobFamily);
  return Array.from(set);
});

const selectedScenario = computed(() =>
  scenarios.value.find((item) => item.id === selectedScenarioId.value) ?? null,
);
const selectedCandidate = computed(() =>
  candidates.value.find((item) => item.id === selectedCandidateId.value) ?? null,
);

function rememberFamilies(list: Array<{ jobFamily?: string }>): void {
  const set = new Set(knownFamilies.value);
  for (const item of list) {
    if (item.jobFamily) set.add(item.jobFamily);
  }
  knownFamilies.value = Array.from(set);
}

function scenarioCheckpoints(scenario: CoachScenario): Array<Record<string, unknown>> {
  return asArray(scenario.expectedCheckpoints)
    .map((item) => asRecord(item))
    .filter((item): item is Record<string, unknown> => item !== null);
}

function scenarioCheckpointCount(scenario: CoachScenario): number {
  const list = scenarioCheckpoints(scenario);
  const required = list.filter((item) => item.isRequired !== false).length;
  return required || list.length;
}

function scenarioHasAttraction(scenario: CoachScenario): boolean {
  if (scenario.scenarioType === 'ATTRACTION_MIXED' || scenario.scenarioType === 'MIXED_FULL') return true;
  return scenarioCheckpoints(scenario).some((item) => {
    const dim = toStr(item.dimensionCode);
    const label = toStr(item.label);
    return dim === 'ATTRACTION_COMPLIANCE' || label.includes('吸引') || label.includes('合规');
  });
}

function scenarioDurationHint(scenario: CoachScenario): string {
  const low = Math.max(6, scenario.maxTurns);
  const high = Math.max(12, scenario.maxTurns * 2);
  return `约 ${low}–${high} 分钟（按每轮 1–2 分钟估算）`;
}

function selectScenario(scenario: CoachScenario): void {
  selectedScenarioId.value = scenario.id;
  if (scenario.defaultMode === 'GUIDED' || scenario.defaultMode === 'FREE') {
    mode.value = scenario.defaultMode;
  }
}

function selectCandidate(candidate: CoachCandidateCard): void {
  selectedCandidateId.value = candidate.id;
}

let catalogRequest = 0;
async function loadCatalog(): Promise<void> {
  const request = ++catalogRequest;
  if (!hasPracticePerm.value) return;
  catalogLoading.value = true;
  scenarioError.value = '';
  candidateError.value = '';
  const family = jobFamily.value.trim() || undefined;

  const [scenarioResult, candidateResult] = await Promise.allSettled([
    listCoachScenarios(family),
    listCoachCandidates(family),
  ]);

  if (request !== catalogRequest) return;
  if (scenarioResult.status === 'fulfilled') {
    const list = Array.isArray(scenarioResult.value) ? scenarioResult.value : [];
    scenarios.value = list;
    rememberFamilies(list);
    if (!list.some((item) => item.id === selectedScenarioId.value)) {
      const preferred = list.find((item) => item.scenarioType === 'MIXED_FULL') ?? list[0] ?? null;
      selectedScenarioId.value = preferred ? preferred.id : null;
      if (preferred && (preferred.defaultMode === 'FREE' || preferred.defaultMode === 'GUIDED')) {
        mode.value = preferred.defaultMode;
      }
    }
  } else {
    scenarios.value = [];
    selectedScenarioId.value = null;
    scenarioError.value = errMessage(scenarioResult.reason);
  }

  if (candidateResult.status === 'fulfilled') {
    const list = Array.isArray(candidateResult.value) ? candidateResult.value : [];
    candidates.value = list;
    rememberFamilies(list);
    if (!list.some((item) => item.id === selectedCandidateId.value)) {
      selectedCandidateId.value = list[0]?.id ?? null;
    }
  } else {
    candidates.value = [];
    selectedCandidateId.value = null;
    candidateError.value = errMessage(candidateResult.reason);
  }

  catalogLoading.value = false;
}

function onJobFamilyChange(): void {
  selectedScenarioId.value = null;
  selectedCandidateId.value = null;
  void loadCatalog();
}

function resetFamilyFilter(): void {
  jobFamily.value = '';
  onJobFamilyChange();
}

async function startSession(): Promise<void> {
  if (catalogLoading.value || !selectedScenarioId.value || !selectedCandidateId.value || creatingSession.value) return;
  creatingSession.value = true;
  createSessionError.value = '';
  const idempotencyKey = createUuid();
  try {
    const created = await createCoachSession({
      scenarioId: selectedScenarioId.value,
      candidateProfileId: selectedCandidateId.value,
      mode: mode.value,
      idempotencyKey,
      'Idempotency-Key': idempotencyKey,
    });
    if (!created || typeof created.id !== 'number') {
      throw new Error('创建会话成功但未返回会话 ID，请刷新历史记录查看');
    }
    ElMessage.success('对练会话已创建，正在进入对练室');
    router.push(`/talent/coach/${created.id}/session`);
  } catch (err) {
    createSessionError.value = errMessage(err);
  } finally {
    creatingSession.value = false;
  }
}

function openCandidateDialog(source: 'UPLOAD' | 'MANUAL'): void {
  candidateDialogSource.value = source;
  candidateDialogVisible.value = true;
}

async function onCandidateCreated(created: CoachCandidateCard): Promise<void> {
  if (created?.jobFamily && jobFamily.value && created.jobFamily !== jobFamily.value) {
    jobFamily.value = '';
  }
  selectedCandidateId.value = null;
  await loadCatalog();
  if (created && typeof created.id === 'number') {
    selectedCandidateId.value = created.id;
  }
}

let historyRequest = 0;
async function loadHistory(): Promise<void> {
  const request = ++historyRequest;
  if (!canViewHistory.value) return;
  if (historyScope.value === 'all' && !canViewTeam.value) {
    historyScope.value = 'mine';
  }
  historyLoading.value = true;
  historyError.value = '';
  try {
    const res = await listCoachSessions({
      scope: historyScope.value,
      status: historyStatus.value || undefined,
      page: historyPage.value,
      pageSize: historyPageSize.value,
    });
    if (request !== historyRequest) return;
    historyItems.value = Array.isArray(res.items) ? res.items : [];
    historyTotal.value = typeof res.total === 'number' ? res.total : 0;
  } catch (err) {
    if (request !== historyRequest) return;
    historyItems.value = [];
    historyTotal.value = 0;
    historyError.value = errMessage(err);
  } finally {
    if (request === historyRequest) historyLoading.value = false;
  }
}

watch(historyScope, () => {
  historyPage.value = 1;
  void loadHistory();
});

function onHistoryStatusChange(): void {
  syncHistoryLink();
  historyPage.value = 1;
  void loadHistory();
}

function onHistoryPageChange(page: number): void {
  historyPage.value = page;
  void loadHistory();
}

function canContinue(row: CoachSessionSummary): boolean {
  if (row.status !== 'READY' && row.status !== 'IN_PROGRESS') return false;
  if (historyScope.value === 'mine') return true;
  const currentUid = talentStore.context?.userId;
  return typeof row.interviewerUserId === 'number' && row.interviewerUserId === currentUid;
}

function canOpenReport(row: CoachSessionSummary): boolean {
  return (
    row.status === 'COMPLETED' ||
    row.status === 'REPORT_FAILED' ||
    row.status === 'GENERATING_REPORT' ||
    row.reportStatus === 'DONE' ||
    row.reportStatus === 'FAILED' ||
    row.reportStatus === 'PENDING' ||
    row.reportStatus === 'RUNNING'
  );
}

function goSession(row: CoachSessionSummary): void {
  router.push(`/talent/coach/${row.id}/session`);
}

function goReport(row: CoachSessionSummary): void {
  router.push(`/talent/coach/${row.id}/report`);
}

onBeforeRouteLeave(to => {
  if (to.path.startsWith('/talent/coach/')) {
    talentStore.listReturn = { path: route.path, filters: {
      status: historyStatus.value, page: historyPage.value, scope: historyScope.value,
    } };
  }
});
onMounted(async () => {
  if (!canViewHistory.value) showingHistory.value = false;
  await Promise.all([loadCatalog(), showingHistory.value ? loadHistory() : undefined]);
});
</script>

<template>
  <section class="coach-hall-page talent-view-root" data-testid="coach-hall">
    <header class="page-head">
      <div class="page-head-main">
        <p class="zpy-eyebrow">识人环节 · 反向模拟面试对练</p>
        <h1 class="page-head-title zpy-display">识人对练大厅</h1>
        <p v-if="showingHistory" class="page-head-desc">按状态查找历史对练，继续未完成的会话或查看报告。</p>
        <p v-else class="page-head-desc">AI 扮演候选人，您担任面试官。候选人依据简历和已核实的经历回答，训练结束后可查看反馈报告。</p>
      </div>
      <div class="page-head-side">
        <el-tag type="primary" effect="light" size="large" round class="role-mode-pill" data-testid="role-mode-label">AI 扮演候选人 · 您扮演面试官</el-tag>
        <el-button v-if="canViewHistory" data-testid="jump-history" @click="toggleHistory">{{ showingHistory ? '开始新对练' : '对练记录' }}</el-button>
        <el-button :loading="catalogLoading || historyLoading" @click="loadCatalog(); loadHistory()">刷新大厅数据</el-button>
      </div>
    </header>

    <el-alert
      v-if="!hasPracticePerm"
      type="error"
      title="当前账号未开通「创建与参与对练」权限，无法进入识人对练大厅"
      show-icon
      :closable="false"
      class="hall-alert"
      data-testid="hall-no-permission"
    />
    <el-empty v-if="!hasPracticePerm" description="请联系人才业务管理员分配面试官或业务管理角色后再试" :image-size="80">
      <el-button @click="router.push('/talent/dashboard')">返回人才工作台</el-button>
    </el-empty>

    <template v-else>
      <div v-show="!showingHistory" class="filter-bar zpy-card">
        <div class="filter-left">
          <span class="filter-label">岗位族筛选</span>
          <el-select
            v-model="jobFamily"
            clearable
            placeholder="全部岗位族"
            class="job-family-select"
            data-testid="job-family-filter"
            @change="onJobFamilyChange"
          >
            <el-option v-for="family in familyOptions" :key="family" :label="family" :value="family" />
          </el-select>
          <el-tag v-if="jobFamily" size="small" effect="plain" closable @close="resetFamilyFilter">当前：{{ jobFamily }}</el-tag>
        </div>
        <div class="filter-right">
          <span class="filter-meta">可选择本企业已启用的场景与候选人</span>
          <el-button size="small" type="primary" plain data-testid="open-upload-candidate" @click="openCandidateDialog('UPLOAD')">
            上传简历生成模板
          </el-button>
          <el-button size="small" plain data-testid="open-manual-candidate" @click="openCandidateDialog('MANUAL')">
            手动录入候选人模板
          </el-button>
        </div>
      </div>

      <div v-show="!showingHistory" class="hall-main-grid">
        <aside class="hall-sidebar">
          <section class="zpy-card mode-card">
            <p class="zpy-eyebrow">对练模式</p>
            <h2 class="side-card-title zpy-display">选择训练引导强度</h2>
            <el-radio-group v-model="mode" class="mode-radio-group" data-testid="coach-mode-group">
              <el-radio-button value="FREE">自由对练</el-radio-button>
              <el-radio-button value="GUIDED">规则引导</el-radio-button>
            </el-radio-group>

            <div class="mode-explain" :class="{ 'is-active': mode === 'FREE' }">
              <div class="mode-explain-title">
                <strong>自由对练</strong>
                <el-tag size="small" type="info" effect="plain">默认自主节奏</el-tag>
              </div>
              <p>不限定固定题目顺序，面试官自主决定先问什么、何时换话题或追问。右侧只展示客观轮次与 STAR 命中进度，不显示引导方向。</p>
            </div>
            <div class="mode-explain" :class="{ 'is-active': mode === 'GUIDED' }">
              <div class="mode-explain-title">
                <strong>规则引导</strong>
                <el-tag size="small" type="primary" effect="plain">实时方向提示</el-tag>
              </div>
              <p>事实解锁与评分规则与自由对练一致；右侧额外显示「建议关注方向」（如个人分工或量化结果尚未确认），绝不透露隐藏事实数值。</p>
            </div>
          </section>

          <section class="zpy-card launch-card">
            <p class="zpy-eyebrow">本场配置确认</p>
            <h2 class="side-card-title zpy-display">准备开始</h2>
            <dl class="launch-summary">
              <div>
                <dt>情境</dt>
                <dd>{{ selectedScenario ? selectedScenario.name : '尚未选择情境' }}</dd>
              </div>
              <div>
                <dt>候选人</dt>
                <dd>{{ selectedCandidate ? selectedCandidate.label : '尚未选择候选人模板' }}</dd>
              </div>
              <div>
                <dt>模式</dt>
                <dd>{{ modeLabel(mode) }}</dd>
              </div>
              <div>
                <dt>上限轮次</dt>
                <dd class="zpy-num">{{ selectedScenario ? `${selectedScenario.maxTurns} 轮` : '—' }}</dd>
              </div>
            </dl>
            <p class="launch-notice">最少完成 2 轮有效问答后可生成完整评分报告；对练进行中页面不展示隐藏事实层。</p>
            <el-button
              type="primary"
              size="large"
              class="start-session-btn"
              :disabled="catalogLoading || !selectedScenarioId || !selectedCandidateId"
              :loading="creatingSession"
              data-testid="start-coach-session"
              @click="startSession"
            >
              开始对练
            </el-button>
            <p v-if="!selectedScenarioId || !selectedCandidateId" class="launch-disabled-hint">请先在右侧各选择一个场景与候选人模板</p>
          </section>
        </aside>

        <div class="hall-content">
          <el-alert
            v-if="createSessionError"
            type="error"
            :title="createSessionError"
            show-icon
            :closable="false"
            class="hall-alert"
            data-testid="create-session-error"
          >
            <template #default>
              <el-button size="small" type="primary" plain :loading="creatingSession" @click="startSession">重试开始对练</el-button>
            </template>
          </el-alert>

          <section class="catalog-section">
            <div class="section-head-line">
              <div>
                <h2 class="section-title zpy-display">对练情境</h2>
                <p class="section-desc">四大类情境：行为 STAR 深挖、岗位专业案例、专业+人才吸引、综合完整面试</p>
              </div>
              <span class="section-meta zpy-num">{{ scenarios.length }} 个场景</span>
            </div>

            <el-alert
              v-if="scenarioError"
              type="error"
              :title="scenarioError"
              show-icon
              :closable="false"
              class="hall-alert"
              data-testid="scenario-load-error"
            >
              <template #default>
                <el-button size="small" :loading="catalogLoading" @click="loadCatalog">重试加载场景</el-button>
              </template>
            </el-alert>

            <div v-if="catalogLoading && !scenarios.length" class="catalog-skeleton">
              <el-skeleton :rows="5" animated />
            </div>

            <el-empty
              v-else-if="!scenarios.length && !scenarioError"
              description="当前岗位族筛选下暂无启用的对练场景"
              :image-size="72"
            >
              <el-button v-if="jobFamily" @click="resetFamilyFilter">切换为全部岗位族</el-button>
            </el-empty>

            <div v-else class="scenario-grid">
              <article
                v-for="scenario in scenarios"
                :key="scenario.id"
                class="zpy-card scenario-card"
                :class="{ 'is-selected': selectedScenarioId === scenario.id }"
                :data-testid="`scenario-card-${scenario.id}`"
                @click="selectScenario(scenario)"
              >
                <div class="card-top-line">
                  <el-tag size="small" effect="plain" type="primary">{{ scenario.jobFamily }}</el-tag>
                  <span class="select-indicator" :class="{ 'is-active': selectedScenarioId === scenario.id }" aria-hidden="true" />
                </div>
                <h3 class="scenario-name zpy-display">{{ scenario.name }}</h3>
                <p class="scenario-code">{{ scenarioTypeLabel(scenario.scenarioType) }}</p>

                <div class="scenario-tags">
                  <el-tag v-if="scenarioHasAttraction(scenario)" size="small" type="warning" effect="light">考察人才吸引沟通</el-tag>
                  <el-tag v-else size="small" type="info" effect="plain">侧重专业与 STAR 深挖</el-tag>
                  <el-tag size="small" effect="plain">必考考察点 {{ scenarioCheckpointCount(scenario) }} 项</el-tag>
                </div>

                <ul v-if="scenarioCheckpoints(scenario).length" class="checkpoint-preview">
                  <li v-for="(cp, idx) in scenarioCheckpoints(scenario).slice(0, 3)" :key="idx">
                    {{ toStr(cp.label) || toStr(cp.checkpointCode) }}
                  </li>
                </ul>

                <div class="scenario-meta-list">
                  <div><span>候选人表达风格</span><strong>{{ candidateStyleLabel(scenario.candidateStyle) }}</strong></div>
                  <div><span>建议时长</span><strong class="zpy-num">{{ scenarioDurationHint(scenario) }}</strong></div>
                  <div><span>轮次上限</span><strong class="zpy-num">{{ scenario.maxTurns }} 轮</strong></div>
                  <div>
                    <span>知识版本</span>
                    <strong>{{ scenario.kbVersionLabel || `锁定知识包 #${scenario.kbPackageId}` }}</strong>
                  </div>
                </div>

                <div class="scenario-card-footer" @click.stop>
                  <el-button
                    size="small"
                    :type="selectedScenarioId === scenario.id ? 'primary' : 'default'"
                    :plain="selectedScenarioId !== scenario.id"
                    :data-testid="`select-scenario-${scenario.id}`"
                    @click="selectScenario(scenario)"
                  >
                    {{ selectedScenarioId === scenario.id ? '已选为当前情境' : '选择此情境' }}
                  </el-button>
                </div>
              </article>
            </div>
          </section>

          <section class="catalog-section candidate-section">
            <div class="section-head-line">
              <div>
                <h2 class="section-title zpy-display">候选人公开简历模板</h2>
                <p class="section-desc">先阅读公开简历，再通过提问了解候选人的经历、行动和结果。</p>
              </div>
              <span class="section-meta zpy-num">{{ candidates.length }} 位候选人</span>
            </div>

            <el-alert
              v-if="candidateError"
              type="error"
              :title="candidateError"
              show-icon
              :closable="false"
              class="hall-alert"
              data-testid="candidate-load-error"
            >
              <template #default>
                <el-button size="small" :loading="catalogLoading" @click="loadCatalog">重试加载候选人</el-button>
              </template>
            </el-alert>

            <el-empty
              v-if="!candidates.length && !candidateError && !catalogLoading"
              description="当前岗位族下暂无候选人模板，可上传简历解析或手动录入公开简历"
              :image-size="72"
            >
              <el-button size="small" type="primary" plain @click="openCandidateDialog('UPLOAD')">上传简历生成模板</el-button>
              <el-button size="small" @click="openCandidateDialog('MANUAL')">手动录入候选人模板</el-button>
            </el-empty>

            <div class="candidate-grid" v-loading="catalogLoading">
              <article
                v-for="candidate in candidates"
                :key="candidate.id"
                class="zpy-card candidate-card"
                :class="{ 'is-selected': selectedCandidateId === candidate.id }"
                :data-testid="`candidate-card-${candidate.id}`"
                @click="selectCandidate(candidate)"
              >
                <div class="candidate-head">
                  <div>
                    <h3 class="candidate-name zpy-display">{{ candidate.label }}</h3>
                  </div>
                  <el-tag size="small" type="primary" effect="plain">{{ candidate.jobFamily }}</el-tag>
                </div>

                <div class="public-only-badge">
                  <span class="public-dot" />公开简历
                </div>
                <ResumeSnapshotView :resume="candidate.resumeSnapshot" compact :max-collapsed="4" />

                <div class="candidate-footer" @click.stop>
                  <span class="candidate-selected-hint">{{ selectedCandidateId === candidate.id ? '已选为本场候选人' : '点击选择' }}</span>
                  <el-button
                    size="small"
                    :type="selectedCandidateId === candidate.id ? 'primary' : 'default'"
                    :data-testid="`select-candidate-${candidate.id}`"
                    @click="selectCandidate(candidate)"
                  >
                    {{ selectedCandidateId === candidate.id ? '已选择' : '选用此候选人' }}
                  </el-button>
                </div>
              </article>
            </div>
          </section>
        </div>
      </div>

      <section v-if="canViewHistory && showingHistory" class="zpy-card history-section" data-testid="coach-history-section">
        <div class="history-header">
          <div>
            <p class="zpy-eyebrow">历史训练档案</p>
            <h2 class="section-title zpy-display">历史对练记录</h2>
          </div>
          <div class="history-controls">
            <el-radio-group v-model="historyScope" size="small" data-testid="history-scope-radio">
              <el-radio-button value="mine" data-testid="history-tab-mine">本人对练</el-radio-button>
              <el-radio-button v-if="canViewTeam" value="all" data-testid="history-tab-team">团队对练</el-radio-button>
            </el-radio-group>
            <el-select
              v-model="historyStatus"
              clearable
              size="small"
              placeholder="全部状态"
              class="history-status-select"
              data-testid="history-status-filter"
              @change="onHistoryStatusChange"
            >
              <el-option v-for="(meta, key) in SESSION_STATUS_META" :key="key" :label="meta.label" :value="key" />
            </el-select>
            <el-button size="small" :loading="historyLoading" @click="loadHistory">刷新记录</el-button>
          </div>
        </div>

        <p v-if="!canViewTeam" class="history-perm-note">
          当前仅展示本人发起的对练；有团队复核权限的管理者可切换「团队对练」。
        </p>

        <el-alert
          v-if="historyError"
          type="error"
          :title="historyError"
          show-icon
          :closable="false"
          class="hall-alert"
          data-testid="history-load-error"
        >
          <template #default>
            <el-button size="small" :loading="historyLoading" @click="loadHistory">重试加载历史记录</el-button>
          </template>
        </el-alert>

        <el-empty v-if="!canViewHistory" description="当前账号未开通对练记录查看权限" :image-size="68" />
        <template v-else>
          <el-table :data="historyItems" v-loading="historyLoading" stripe class="history-table">
            <el-table-column label="对练场景" min-width="190">
              <template #default="{ row }">
                <div class="history-primary">{{ row.scenarioName || `场景 #${row.scenarioId}` }}</div>
                <div class="history-sub">会话 #{{ row.id }}</div>
              </template>
            </el-table-column>
            <el-table-column label="候选人" min-width="140">
              <template #default="{ row }">{{ row.candidateLabel || '—' }}</template>
            </el-table-column>
            <el-table-column label="模式" width="120">
              <template #default="{ row }">
                <el-tag size="small" effect="plain" :type="row.mode === 'GUIDED' ? 'primary' : 'info'">{{ modeLabel(row.mode) }}</el-tag>
              </template>
            </el-table-column>
            <el-table-column label="状态" min-width="150">
              <template #default="{ row }">
                <el-tag size="small" :type="sessionStatusTag(row.status)">{{ sessionStatusLabel(row.status) }}</el-tag>
                <div v-if="row.reportStatus && row.reportStatus !== 'NONE'" class="history-report-sub">
                  <el-tag size="small" effect="plain" :type="reportStatusTag(row.reportStatus)">
                    {{ reportStatusLabel(row.reportStatus) }}
                  </el-tag>
                </div>
              </template>
            </el-table-column>
            <el-table-column label="轮次" width="80" align="center">
              <template #default="{ row }"><span class="zpy-num">{{ row.turnCount }}</span></template>
            </el-table-column>
            <el-table-column label="总分" width="90" align="center">
              <template #default="{ row }">
                <span class="zpy-num">{{ row.overallScore !== null && row.overallScore !== undefined ? formatScore(row.overallScore) : '—' }}</span>
              </template>
            </el-table-column>
            <el-table-column label="创建时间" min-width="155">
              <template #default="{ row }"><span class="zpy-num history-time">{{ formatDateTime(row.createdAt) }}</span></template>
            </el-table-column>
            <el-table-column label="操作" width="210" fixed="right">
              <template #default="{ row }">
                <el-button
                  v-if="canContinue(row as CoachSessionSummary)"
                  size="small"
                  type="primary"
                  plain
                  :data-testid="`history-continue-${row.id}`"
                  @click="goSession(row as CoachSessionSummary)"
                >
                  继续对练
                </el-button>
                <el-button
                  v-if="canOpenReport(row as CoachSessionSummary)"
                  size="small"
                  :type="row.status === 'COMPLETED' ? 'success' : 'default'"
                  link
                  :data-testid="`history-report-${row.id}`"
                  @click="goReport(row as CoachSessionSummary)"
                >
                  查看报告
                </el-button>
                <span v-if="row.status === 'ABORTED'" class="history-muted-action">已放弃 · 不评分</span>
                <span v-else-if="!canContinue(row as CoachSessionSummary) && !canOpenReport(row as CoachSessionSummary)" class="history-muted-action">他人进行中会话</span>
              </template>
            </el-table-column>
            <template #empty>
              <el-empty
                :description="historyStatus ? '当前状态下没有对练记录，可清除状态筛选后查看全部记录' : historyScope === 'mine' ? '还没有对练记录，点击上方“开始新对练”选择场景与候选人' : '团队授权范围内暂无符合条件的对练记录'"
                :image-size="72"
              />
            </template>
          </el-table>

          <div v-if="historyTotal > 0" class="pagination-bar">
            <el-pagination
              layout="total, prev, pager, next"
              :total="historyTotal"
              :page-size="historyPageSize"
              :current-page="historyPage"
              background
              @current-change="onHistoryPageChange"
            />
          </div>
        </template>
      </section>

      <CandidateFormDialog
        v-model="candidateDialogVisible"
        :source-mode="candidateDialogSource"
        :default-job-family="jobFamily"
        :job-family-options="familyOptions"
        @created="onCandidateCreated"
      />
    </template>
  </section>
</template>

<style scoped>
.role-mode-pill {
  font-weight: 600;
  letter-spacing: 0.02em;
}

.hall-alert {
  margin-bottom: 14px;
}

.filter-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 14px;
  padding: 14px 18px;
  margin-bottom: 20px;
}

.filter-left,
.filter-right {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}

.filter-label {
  font-size: 13px;
  font-weight: 500;
  color: var(--zpy-ink-2);
}

.job-family-select {
  width: 200px;
}

.filter-meta {
  font-size: 12px;
  color: var(--zpy-ink-3);
  margin-right: 6px;
}

.hall-main-grid {
  display: grid;
  grid-template-columns: 288px minmax(0, 1fr);
  gap: 20px;
  align-items: start;
  margin-bottom: 24px;
}

.hall-sidebar {
  position: sticky;
  top: 12px;
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.mode-card,
.launch-card {
  padding: 20px;
}

.side-card-title {
  margin: 4px 0 14px;
  font-size: 17px;
  color: var(--zpy-ink);
}

.mode-radio-group {
  display: flex;
  width: 100%;
  margin-bottom: 14px;
}

.mode-radio-group :deep(.el-radio-button) {
  flex: 1;
}

.mode-radio-group :deep(.el-radio-button__inner) {
  width: 100%;
  padding: 8px 6px;
  font-size: 12px;
}

.mode-explain {
  padding: 12px;
  margin-bottom: 10px;
  background: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.mode-explain.is-active {
  background: var(--zpy-accent-soft);
  border-color: var(--zpy-accent-line);
}

.mode-explain:last-child {
  margin-bottom: 0;
}

.mode-explain-title {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 6px;
  font-size: 13px;
  color: var(--zpy-ink);
}

.mode-explain p {
  margin: 0;
  font-size: 12px;
  line-height: 1.7;
  color: var(--zpy-ink-2);
}

.launch-summary {
  margin: 0 0 12px;
}

.launch-summary > div {
  display: flex;
  justify-content: space-between;
  gap: 12px;
  padding: 7px 0;
  border-bottom: 1px dashed var(--zpy-line);
  font-size: 12px;
}

.launch-summary dt {
  color: var(--zpy-ink-3);
  flex: none;
}

.launch-summary dd {
  margin: 0;
  text-align: right;
  color: var(--zpy-ink);
  word-break: break-word;
}

.launch-notice {
  margin: 0 0 14px;
  font-size: 12px;
  line-height: 1.65;
  color: var(--zpy-ink-3);
}

.start-session-btn {
  width: 100%;
}

.launch-disabled-hint {
  margin: 8px 0 0;
  font-size: 11px;
  text-align: center;
  color: var(--zpy-ink-3);
}

.catalog-section {
  margin-bottom: 26px;
}

.section-head-line {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 14px;
}

.section-title {
  margin: 0;
  font-size: 19px;
  color: var(--zpy-ink);
}

.section-desc {
  margin: 4px 0 0;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.section-meta {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.catalog-skeleton {
  padding: 20px;
  background: var(--zpy-surface);
  border-radius: var(--zpy-radius-lg);
}

.scenario-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 16px;
}

.scenario-card {
  padding: 18px 20px;
  cursor: pointer;
  transition: border-color var(--zpy-dur) var(--zpy-ease), box-shadow var(--zpy-dur) var(--zpy-ease);
}

.scenario-card:hover {
  border-color: var(--zpy-accent-line);
}

.scenario-card.is-selected {
  border-color: var(--zpy-accent);
  box-shadow: 0 0 0 1px var(--zpy-accent-line), var(--zpy-shadow-sm);
  background: linear-gradient(180deg, rgba(234, 237, 250, 0.42) 0%, var(--zpy-surface) 34%);
}

.card-top-line {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
}

.select-indicator {
  width: 16px;
  height: 16px;
  border: 1.5px solid var(--zpy-line-strong);
  border-radius: 50%;
  background: var(--zpy-surface);
}

.select-indicator.is-active {
  border: 4.5px solid var(--zpy-accent);
}

.scenario-name {
  margin: 0 0 4px;
  font-size: 17px;
  color: var(--zpy-ink);
}

.scenario-code {
  margin: 0 0 12px;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.scenario-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  margin-bottom: 10px;
}

.checkpoint-preview {
  margin: 0 0 12px;
  padding-left: 16px;
  font-size: 12px;
  line-height: 1.65;
  color: var(--zpy-ink-2);
}

.scenario-meta-list {
  display: flex;
  flex-direction: column;
  gap: 5px;
  padding-top: 10px;
  border-top: 1px dashed var(--zpy-line);
  font-size: 12px;
}

.scenario-meta-list > div {
  display: flex;
  justify-content: space-between;
  gap: 12px;
}

.scenario-meta-list span {
  color: var(--zpy-ink-3);
  flex: none;
}

.scenario-meta-list strong {
  font-weight: 500;
  color: var(--zpy-ink-2);
  text-align: right;
}

.scenario-card-footer {
  display: flex;
  justify-content: flex-end;
  margin-top: 14px;
}

.candidate-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 16px;
  min-height: 120px;
}

.candidate-card {
  padding: 18px 20px;
  cursor: pointer;
  transition: border-color var(--zpy-dur) var(--zpy-ease);
}

.candidate-card:hover {
  border-color: var(--zpy-accent-line);
}

.candidate-card.is-selected {
  border-color: var(--zpy-accent);
  box-shadow: 0 0 0 1px var(--zpy-accent-line);
}

.candidate-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
  margin-bottom: 10px;
}

.candidate-name {
  margin: 0 0 2px;
  font-size: 16px;
  color: var(--zpy-ink);
}

.candidate-code {
  margin: 0;
  font-size: 11px;
  color: var(--zpy-ink-3);
}

.public-only-badge {
  display: flex;
  align-items: center;
  gap: 6px;
  margin-bottom: 12px;
  padding: 4px 10px;
  font-size: 11px;
  color: var(--zpy-success);
  background: var(--zpy-success-soft);
  border-radius: 4px;
}

.public-dot {
  width: 6px;
  height: 6px;
  background: var(--zpy-success);
  border-radius: 50%;
}

.candidate-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: 14px;
  padding-top: 12px;
  border-top: 1px solid var(--zpy-line);
}

.candidate-selected-hint {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.history-section {
  padding: 22px 24px;
}

.history-header {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 12px;
}

.history-controls {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}

.history-status-select {
  width: 160px;
}

.history-perm-note {
  margin: 0 0 12px;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.history-primary {
  font-weight: 500;
  color: var(--zpy-ink);
}

.history-sub {
  font-size: 11px;
  color: var(--zpy-ink-3);
}

.history-report-sub {
  margin-top: 4px;
}

.history-time {
  font-size: 12px;
}

.history-muted-action {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.history-table :deep(.el-button + .el-button) {
  margin-left: 6px;
}

@media (max-width: 1320px) {
  .hall-main-grid {
    grid-template-columns: 260px minmax(0, 1fr);
  }

  .scenario-grid,
  .candidate-grid {
    grid-template-columns: 1fr;
  }
}
.scenario-card,.candidate-card,.hall-main-grid > * { min-width: 0; overflow-wrap: anywhere; }
@media(max-width: 980px) {
  .hall-main-grid { grid-template-columns: minmax(0, 1fr); }
  .hall-sidebar { position: static; }
  .role-mode-pill { display: none; }
  .scenario-grid,.candidate-grid { grid-template-columns: minmax(0, 1fr); }
}
</style>
