<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { getTalentContext, getOrgTree, type OrgTreeNode } from '../../api/talentMember';
import type { TalentContextInfo } from '../../api/talentShared';
import { listInventoryBatches } from '../../api/inventory';
import { listDevEmployees } from '../../api/development';
import { listCoachSessions } from '../../api/coach';
import { useTalentStore } from '../../stores/talent';
import {
  AI_HR_DECISION_NOTICE,
  BOUNDARY_NOTICE,
  ROLE_SCOPE_HINTS,
  errMessage,
  roleLabel,
} from '../../components/talent/coach/coachShared';

interface GuideCard {
  step: string;
  title: string;
  subtitle: string;
  path: string;
  perm: string;
  permLabel: string;
  ruleDuty: string;
  aiDuty: string;
  humanDuty: string;
  lockedHint: string;
}

interface TodoItem {
  key: string;
  title: string;
  moduleLabel: string;
  path: string;
  permHint: string;
  allowed: boolean;
  count: number | null;
  loading: boolean;
  error: string;
  fetchTotal: () => Promise<number>;
}

const router = useRouter();
const talentStore = useTalentStore();

const pageLoading = ref(false);
const contextError = ref('');
const context = ref<TalentContextInfo | null>(null);
const orgNameMap = ref<Record<number, string>>({});
const orgError = ref('');
const todos = ref<TodoItem[]>([]);
const todosLoading = ref(false);

const guideCards: GuideCard[] = [
  {
    step: '01',
    title: '识人 · 模拟面试对练',
    subtitle: '反向角色对练：AI 扮演候选人，训练面试官提问、STAR 深挖与吸引沟通',
    path: '/talent/coach',
    perm: 'coach:practice',
    permLabel: 'coach:practice',
    ruleDuty: '触发词标签计算事实层解锁、统计轮数与敏感禁问词、按锁定权重与锚点映射分确定性算总分。',
    aiDuty: '在公开简历与已解锁事实边界内扮演候选人应答与反问，识别考察点覆盖深度并给出示范追问参考。',
    humanDuty: '面试官核对 ASR 转写后再发送提问、自由决定追问顺序；复核人可追加人工复核意见，训练反馈非人事评价。',
    lockedHint: '需具备「识人对练」权限（coach:practice）方可进入对练大厅。四个预置业务角色默认均具备该权限，请联系成员管理员确认角色配置。',
  },
  {
    step: '02',
    title: '盘点 · 数据校验与梯队校准',
    subtitle: '材料归集、12 类规则体检、分布九宫格与梯队后备缺口校准',
    path: '/talent/inventory',
    perm: 'inv:view',
    permLabel: 'inv:view',
    ruleDuty: '解析模板与字段校验、12 类确定性规则算缺失/人数/比例/缺口，精确计算分子分母与九宫格分布。',
    aiDuty: '仅在冻结的统计快照上做事实串联与解释，提出「分析线索」与「待核实问题」，不算比例、不判通过驳回。',
    humanDuty: '管理者补充依据、填写校准理由并确认提示项；审批人批准或驳回（禁止自审），正式评价只插不改。',
    lockedHint: '当前角色未开通盘点查看权限（inv:view），仅人力资源管理人员、业务管理者与盘点复核审批人可查看。卡片已锁定，不会发起越权请求。',
  },
  {
    step: '03',
    title: '发展 · 证据驱动发展建议',
    subtitle: '本人意愿、证据完备度门禁与短中长期发展沟通建议',
    path: '/talent/development',
    perm: 'dev:view',
    permLabel: 'dev:view',
    ruleDuty: '校验正式评价、已核实项目与有效意愿的证据门禁，按序列与方式偏好过滤措施库并校验引用存在性。',
    aiDuty: '基于证据快照解释补项理由，从措施库组织短中长期建议草稿与讨论问题，证据不足时不硬造计划。',
    humanDuty: '员工本人填写意愿与反馈；管理者修改草稿、确认定稿并决定是否共享给员工，系统不触发任何人事调动。',
    lockedHint: '当前角色未开通员工发展管理权限（dev:view）。普通面试官可前往下方「我的发展意愿」（若有 dev:wish_self 且绑定员工档案）处理本人事项。',
  },
];

const dataScopeLabel = computed(() => {
  const ctx = context.value;
  if (!ctx) return '—';
  if (ctx.dataScope === 'ALL_COMPANY') return '全公司';
  if (ctx.dataScope === 'SELF') return '仅本人';
  const names = (ctx.orgIds ?? []).map((id) => orgNameMap.value[id]).filter(Boolean);
  if (ctx.dataScope === 'ORG_TREE' || ctx.dataScope === 'DEPT_TREE') {
    return names.length ? `${names.join('、')}（含下级）` : `授权部门 ID ${(ctx.orgIds ?? []).join('、')}（含下级）`;
  }
  return names.length ? `${names.join('、')}（按角色授权）` : ctx.dataScope || '按角色授权';
});

const dataScopeTagType = computed(() => {
  if (context.value?.dataScope === 'ALL_COMPANY') return 'primary';
  if (context.value?.dataScope === 'SELF') return 'info';
  return 'warning';
});

const employeeNoText = computed(() => {
  const ctx = context.value as (TalentContextInfo & { employeeNo?: string | null }) | null;
  return ctx?.employeeNo ?? '';
});

const hasAnyModulePerm = computed(() =>
  Boolean(
    context.value &&
      (talentStore.hasPerm('coach:view_self') ||
        talentStore.hasPerm('inv:view') ||
        talentStore.hasPerm('dev:view')),
  ),
);

// 与路由守卫同口径：只有具备 dev:wish_self（后端 hasWishSelfEntry）才显示「我的发展意愿」入口，避免可见却点进被重定向
const canSelfWish = computed(() =>
  Boolean(context.value && (typeof context.value.hasWishSelfEntry === 'boolean'
    ? context.value.hasWishSelfEntry
    : talentStore.hasPerm('dev:wish_self'))),
);

const todoErrorSummary = computed(() => {
  const failed = todos.value.filter((item) => item.error);
  if (!failed.length) return '';
  return failed.map((item) => `${item.title}：${item.error}`).join('；');
});

function flattenOrgNames(nodes: OrgTreeNode[], out: Record<number, string>): void {
  for (const node of nodes) {
    out[node.id] = node.orgName;
    if (Array.isArray(node.children) && node.children.length) flattenOrgNames(node.children, out);
  }
}

async function loadOrgNames(ctx: TalentContextInfo): Promise<void> {
  orgError.value = '';
  orgNameMap.value = {};
  if (ctx.dataScope === 'ALL_COMPANY' || ctx.dataScope === 'SELF') return;
  try {
    const tree = await getOrgTree();
    const map: Record<number, string> = {};
    flattenOrgNames(Array.isArray(tree) ? tree : [], map);
    orgNameMap.value = map;
  } catch (err) {
    orgError.value = errMessage(err);
  }
}

function buildTodoItems(): TodoItem[] {
  const canViewCoachSelf = talentStore.hasPerm('coach:view_self');
  const canViewInventory = talentStore.hasPerm('inv:view');
  const canApproveInventory = canViewInventory && talentStore.hasPerm('inv:approve');
  const canViewDev = talentStore.hasPerm('dev:view');

  return [
    {
      key: 'coach-active',
      title: '进行中的本人对练',
      moduleLabel: '识人对练',
      path: '/talent/coach',
      permHint: 'coach:view_self',
      allowed: canViewCoachSelf,
      count: null,
      loading: false,
      error: '',
      fetchTotal: async () => {
        const res = await listCoachSessions({ scope: 'mine', status: 'IN_PROGRESS', page: 1, pageSize: 1 });
        return res.total ?? 0;
      },
    },
    {
      key: 'coach-generating',
      title: '报告生成中的对练',
      moduleLabel: '识人对练',
      path: '/talent/coach',
      permHint: 'coach:view_self',
      allowed: canViewCoachSelf,
      count: null,
      loading: false,
      error: '',
      fetchTotal: async () => {
        const res = await listCoachSessions({ scope: 'mine', status: 'GENERATING_REPORT', page: 1, pageSize: 1 });
        return res.total ?? 0;
      },
    },
    {
      key: 'inv-approve',
      title: '待我审批的盘点批次',
      moduleLabel: '盘点审批',
      path: '/talent/inventory',
      permHint: 'inv:view + inv:approve',
      allowed: canApproveInventory,
      count: null,
      loading: false,
      error: '',
      fetchTotal: async () => {
        const res = await listInventoryBatches({ status: 'PENDING_APPROVAL', page: 1, pageSize: 1 });
        return res.total ?? 0;
      },
    },
    {
      key: 'inv-all',
      title: '授权范围内盘点批次',
      moduleLabel: '人才盘点',
      path: '/talent/inventory',
      permHint: 'inv:view',
      allowed: canViewInventory,
      count: null,
      loading: false,
      error: '',
      fetchTotal: async () => {
        const res = await listInventoryBatches({ page: 1, pageSize: 1 });
        return res.total ?? 0;
      },
    },
    {
      key: 'dev-employees',
      title: '授权范围员工发展档案',
      moduleLabel: '员工发展',
      path: '/talent/development',
      permHint: 'dev:view',
      allowed: canViewDev,
      count: null,
      loading: false,
      error: '',
      fetchTotal: async () => {
        const res = await listDevEmployees({ page: 1, pageSize: 1 });
        return res.total ?? 0;
      },
    },
  ];
}

async function runTodoItem(item: TodoItem): Promise<void> {
  if (!item.allowed) return;
  item.loading = true;
  item.error = '';
  try {
    item.count = await item.fetchTotal();
  } catch (err) {
    item.count = null;
    item.error = errMessage(err);
  } finally {
    item.loading = false;
  }
}

async function loadTodos(): Promise<void> {
  todosLoading.value = true;
  todos.value = buildTodoItems();
  try {
    await Promise.all(todos.value.filter((item) => item.allowed).map((item) => runTodoItem(item)));
  } finally {
    todosLoading.value = false;
  }
}

async function loadDashboard(): Promise<void> {
  pageLoading.value = true;
  contextError.value = '';
  context.value = null;
  todos.value = [];
  try {
    const ctx = await getTalentContext();
    context.value = ctx;
    talentStore.context = ctx;
    talentStore.loaded = true;
    await loadOrgNames(ctx);
    await loadTodos();
  } catch (err) {
    contextError.value = errMessage(err);
  } finally {
    pageLoading.value = false;
  }
}

function canEnter(card: GuideCard): boolean {
  return talentStore.hasPerm(card.perm);
}

function openGuide(card: GuideCard): void {
  if (!canEnter(card)) return;
  router.push(card.path);
}

function openTodo(item: TodoItem): void {
  if (!item.allowed || item.error) return;
  router.push(item.path);
}

onMounted(() => {
  void loadDashboard();
});
</script>

<template>
  <section class="talent-dashboard-page talent-view-root" data-testid="talent-dashboard">
    <header class="page-head">
      <div class="page-head-main">
        <p class="zpy-eyebrow">人才发展（国金演示） · 人机协同工作台</p>
        <h1 class="page-head-title zpy-display">人才管理工作台</h1>
        <p class="page-head-desc">围绕识人对练、人才盘点、员工发展三环节协同工作；菜单与操作均按您的业务角色权限实时判定。</p>
      </div>
      <div class="page-head-side">
        <el-tag type="info" effect="plain" round>模拟数据 · AI 辅助参考</el-tag>
        <el-button size="small" :loading="pageLoading || todosLoading" @click="loadDashboard">刷新工作台</el-button>
      </div>
    </header>

    <el-alert
      v-if="contextError"
      type="error"
      :title="contextError"
      show-icon
      :closable="false"
      class="dashboard-alert"
      data-testid="dashboard-error"
    >
      <template #default>
        <el-button size="small" type="primary" plain :loading="pageLoading" @click="loadDashboard">重试加载身份与待办</el-button>
      </template>
    </el-alert>

    <div v-if="pageLoading && !context" class="dashboard-loading" v-loading="true" element-loading-text="正在加载人才身份与权限上下文…">
      <el-skeleton :rows="6" animated />
    </div>

    <template v-else-if="context">
      <section class="zpy-card identity-card" data-testid="identity-card">
        <div class="identity-main">
          <div class="identity-topline">
            <span class="zpy-eyebrow">当前业务身份与数据范围</span>
            <el-tag size="small" effect="dark" type="primary">人才域角色生效</el-tag>
          </div>
          <h2 class="zpy-display identity-title">当前业务角色与授权边界</h2>
          <div class="role-tags">
            <el-tag v-for="role in context.roles" :key="role" size="default" effect="plain" type="primary" class="role-tag">
              {{ roleLabel(role) }}
            </el-tag>
          </div>
          <ul class="role-hint-list">
            <li v-for="role in context.roles" :key="`${role}-hint`">
              <strong>{{ roleLabel(role) }}：</strong>{{ ROLE_SCOPE_HINTS[role] || '按管理员分配的业务权限开展工作' }}
            </li>
          </ul>
        </div>

        <div class="identity-scope-grid">
          <div class="scope-cell">
            <span class="scope-label">数据范围（dataScope）</span>
            <div class="scope-value-row">
              <el-tag :type="dataScopeTagType" effect="light">{{ dataScopeLabel }}</el-tag>
              <code class="scope-code">{{ context.dataScope }}</code>
            </div>
          </div>
          <div class="scope-cell">
            <span class="scope-label">可见部门 ID 集合（orgIds）</span>
            <span class="scope-value zpy-num">
              {{ context.dataScope === 'ALL_COMPANY' ? '全部部门（不限 org_id）' : context.orgIds.length ? context.orgIds.join(', ') : '无部门级范围' }}
            </span>
          </div>
          <div class="scope-cell">
            <span class="scope-label">绑定员工档案（employeeId）</span>
            <span class="scope-value">
              <template v-if="context.employeeId !== null">
                <span class="zpy-num">#{{ context.employeeId }}</span>
                <span v-if="employeeNoText" class="employee-no">（工号 {{ employeeNoText }}）</span>
              </template>
              <span v-else class="muted-value">未绑定员工档案</span>
            </span>
          </div>
          <div class="scope-cell">
            <span class="scope-label">平台用户 / 企业编号</span>
            <span class="scope-value zpy-num">UID {{ context.userId }} · 企业 {{ context.companyId }}</span>
          </div>
        </div>

        <div v-if="orgError" class="identity-org-error">
          <el-alert type="warning" :closable="false" :title="`部门名称加载失败（不影响权限判定）：${orgError}`" show-icon />
        </div>
      </section>

      <section class="guide-section">
        <div class="section-heading-row">
          <div>
            <p class="zpy-eyebrow">端到端主流程</p>
            <h2 class="section-title zpy-display">三环节连贯导览</h2>
          </div>
          <span class="section-note">点击有权限的卡片直达对应列表页；无权限卡片显示锁定原因，不误导跳转</span>
        </div>

        <div class="guide-grid">
          <article
            v-for="card in guideCards"
            :key="card.step"
            class="zpy-card guide-card"
            :class="{ 'is-locked': !canEnter(card), 'is-clickable': canEnter(card) }"
            :data-testid="`guide-card-${card.step}`"
            @click="openGuide(card)"
          >
            <div class="guide-card-top">
              <span class="guide-step zpy-num">{{ card.step }}</span>
              <div class="guide-top-badges">
                <el-tag v-if="canEnter(card)" size="small" type="success" effect="plain">可进入</el-tag>
                <el-tag v-else size="small" type="info" effect="plain" class="lock-tag">
                  <svg class="lock-icon" viewBox="0 0 24 24" aria-hidden="true">
                    <rect x="5" y="11" width="14" height="9" rx="2" />
                    <path d="M8 11V7a4 4 0 0 1 8 0v4" />
                  </svg>
                  已锁定
                </el-tag>
              </div>
            </div>
            <h3 class="guide-title zpy-display">{{ card.title }}</h3>
            <p class="guide-subtitle">{{ card.subtitle }}</p>

            <div class="duty-list">
              <div class="duty-item">
                <span class="duty-badge duty-rule">确定性规则</span>
                <p>{{ card.ruleDuty }}</p>
              </div>
              <div class="duty-item">
                <span class="duty-badge duty-ai">AI 语义</span>
                <p>{{ card.aiDuty }}</p>
              </div>
              <div class="duty-item">
                <span class="duty-badge duty-human">人工确认</span>
                <p>{{ card.humanDuty }}</p>
              </div>
            </div>

            <template v-if="canEnter(card)">
              <div class="guide-card-footer">
                <el-button type="primary" link @click.stop="openGuide(card)">进入{{ card.title.split(' · ')[0] }}环节 →</el-button>
              </div>
            </template>
            <div v-else class="locked-box" @click.stop>
              <p class="locked-reason">{{ card.lockedHint }}</p>
              <el-button size="small" disabled>需要权限：{{ card.permLabel }}</el-button>
            </div>
          </article>
        </div>

        <div v-if="!canEnter(guideCards[2]) && canSelfWish" class="self-dev-entry">
          <el-button link type="primary" @click="router.push('/talent/my-development')">
            您绑定了员工档案或拥有本人发展意愿权限，点击前往「我的发展意愿与已共享建议」 →
          </el-button>
        </div>
      </section>

      <section class="todo-section" data-testid="dashboard-todos">
        <div class="section-heading-row">
          <div>
            <p class="zpy-eyebrow">权限内汇总 · 列表接口 pageSize=1 读取 total</p>
            <h2 class="section-title zpy-display">我的待办与模块概况</h2>
          </div>
          <span class="section-note">无权限模块自动跳过请求并显示「—」，避免越权报错</span>
        </div>

        <el-alert
          v-if="todoErrorSummary"
          type="warning"
          :title="todoErrorSummary"
          show-icon
          :closable="false"
          class="dashboard-alert"
        >
          <template #default>
            <el-button size="small" :loading="todosLoading" @click="loadTodos">重试全部待办查询</el-button>
          </template>
        </el-alert>

        <el-empty
          v-if="!hasAnyModulePerm && !todosLoading"
          description="当前角色暂无待办列表模块权限，上方已授权入口仍可使用"
          :image-size="72"
        />

        <div v-else class="todo-grid" v-loading="todosLoading">
          <article
            v-for="item in todos"
            :key="item.key"
            class="zpy-card todo-card"
            :class="{ 'is-locked': !item.allowed, 'is-clickable': item.allowed && !item.error }"
            :data-testid="`todo-${item.key}`"
            @click="openTodo(item)"
          >
            <div class="todo-head">
              <el-tag size="small" effect="plain" :type="item.allowed ? 'primary' : 'info'">{{ item.moduleLabel }}</el-tag>
              <span v-if="!item.allowed" class="todo-perm-lock">无权限</span>
            </div>
            <div class="todo-count-row">
              <span v-if="item.loading" class="todo-count-placeholder">…</span>
              <span v-else class="todo-count zpy-num">{{ item.allowed ? item.count ?? '—' : '—' }}</span>
            </div>
            <h3 class="todo-title">{{ item.title }}</h3>
            <p class="todo-foot-note">
              {{ item.allowed ? (item.error ? '加载失败，可点击下方重试' : '点击查看对应列表') : `需权限：${item.permHint}` }}
            </p>
            <el-button v-if="item.error" size="small" link type="primary" @click.stop="runTodoItem(item)">单独重试</el-button>
          </article>
        </div>
      </section>

      <section class="zpy-card boundary-section">
        <div class="section-heading-row">
          <h2 class="section-title zpy-display">能力边界与数据安全常驻说明</h2>
          <el-tag type="warning" effect="plain" size="small">固定合规口径</el-tag>
        </div>
        <p class="boundary-full">{{ BOUNDARY_NOTICE }}</p>
        <div class="boundary-points">
          <div><strong>语音最小化：</strong>录音仅用于 ASR 转写为文字，确认后文本才参与评分与证据校验；原始转写与修订文本同时留痕。</div>
          <div><strong>隐私脱敏：</strong>简历仅保留教育、经历、项目、技能等公开白名单字段，不持久化身份证、真实手机号、婚育与健康信息。</div>
          <div><strong>防剧透与锁版本：</strong>隐藏事实层只在提问命中规则后解锁；对练锁定知识包与规则版本，事后发布新版本不篡改历史口径。</div>
        </div>
      </section>

      <div class="decision-sticky-bar" role="note" data-testid="human-decision-bar">
        <span class="decision-dot" />
        <strong>AI 参考 · 决策归人：</strong>
        <span>{{ AI_HR_DECISION_NOTICE }}</span>
      </div>
    </template>

    <el-empty
      v-else-if="!pageLoading && !contextError"
      description="未获取到有效人才业务上下文，请确认已分配人才业务角色"
    >
      <el-button type="primary" @click="loadDashboard">重新获取</el-button>
    </el-empty>
  </section>
</template>

<style scoped>
.talent-dashboard-page {
  padding-bottom: 8px;
}

.dashboard-alert {
  margin-bottom: 16px;
}

.dashboard-loading {
  min-height: 240px;
  padding: 24px;
  background: var(--zpy-surface);
  border-radius: var(--zpy-radius-lg);
}

.identity-card {
  display: grid;
  grid-template-columns: minmax(300px, 0.95fr) minmax(0, 1.35fr);
  gap: 28px;
  padding: 24px 28px;
  margin-bottom: 26px;
}

.identity-topline {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 8px;
}

.identity-title {
  margin: 0 0 12px;
  font-size: 24px;
  color: var(--zpy-ink);
}

.role-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-bottom: 12px;
}

.role-hint-list {
  margin: 0;
  padding-left: 16px;
  font-size: 12px;
  line-height: 1.7;
  color: var(--zpy-ink-2);
}

.identity-scope-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 18px 24px;
  align-content: center;
  padding: 18px 20px;
  background: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.scope-cell {
  min-width: 0;
}

.scope-label {
  display: block;
  margin-bottom: 6px;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.scope-value-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.scope-code {
  font-family: var(--zpy-font-mono);
  font-size: 11px;
  color: var(--zpy-ink-3);
}

.scope-value {
  font-size: 13px;
  color: var(--zpy-ink);
  word-break: break-word;
}

.employee-no {
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.muted-value {
  color: var(--zpy-ink-3);
}

.identity-org-error {
  grid-column: 1 / -1;
}

.section-heading-row {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  justify-content: space-between;
  gap: 12px;
  margin-bottom: 14px;
}

.section-title {
  margin: 4px 0 0;
  font-size: 19px;
  color: var(--zpy-ink);
}

.section-note {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.guide-section {
  margin-bottom: 26px;
}

.guide-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 18px;
}

.guide-card {
  display: flex;
  flex-direction: column;
  padding: 22px 22px 18px;
  transition: border-color var(--zpy-dur) var(--zpy-ease), box-shadow var(--zpy-dur) var(--zpy-ease), transform var(--zpy-dur) var(--zpy-ease);
}

.guide-card.is-clickable {
  cursor: pointer;
}

.guide-card.is-clickable:hover {
  border-color: var(--zpy-accent-line);
  box-shadow: var(--zpy-shadow-sm);
  transform: translateY(-2px);
}

.guide-card.is-locked {
  background: var(--zpy-surface-2);
  border-style: dashed;
}

.guide-card-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 10px;
}

.guide-step {
  font-size: 22px;
  font-weight: 600;
  color: var(--zpy-accent);
}

.lock-tag {
  display: inline-flex;
  align-items: center;
  gap: 4px;
}

.lock-icon {
  width: 12px;
  height: 12px;
  fill: none;
  stroke: currentColor;
  stroke-width: 1.8;
  stroke-linecap: round;
  stroke-linejoin: round;
}

.guide-title {
  margin: 0 0 8px;
  font-size: 18px;
  color: var(--zpy-ink);
}

.guide-subtitle {
  margin: 0 0 16px;
  font-size: 12px;
  line-height: 1.65;
  color: var(--zpy-ink-3);
  min-height: 40px;
}

.duty-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
  flex: 1;
}

.duty-item p {
  margin: 5px 0 0;
  font-size: 12px;
  line-height: 1.7;
  color: var(--zpy-ink-2);
}

.duty-badge {
  display: inline-block;
  padding: 1px 8px;
  font-size: 11px;
  line-height: 1.6;
  border-radius: 4px;
}

.duty-rule {
  color: var(--zpy-ink);
  background: var(--zpy-surface-3);
}

.duty-ai {
  color: var(--zpy-accent);
  background: var(--zpy-accent-soft);
}

.duty-human {
  color: var(--zpy-success);
  background: var(--zpy-success-soft);
}

.guide-card-footer {
  margin-top: 14px;
  padding-top: 10px;
  border-top: 1px solid var(--zpy-line);
}

.locked-box {
  margin-top: 14px;
  padding-top: 12px;
  border-top: 1px dashed var(--zpy-line-strong);
}

.locked-reason {
  margin: 0 0 10px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--zpy-ink-3);
}

.self-dev-entry {
  margin-top: 10px;
}

.todo-section {
  margin-bottom: 24px;
}

.todo-grid {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 14px;
  min-height: 140px;
}

.todo-card {
  padding: 16px 18px;
}

.todo-card.is-locked {
  background: var(--zpy-surface-2);
  border-style: dashed;
}

.todo-card.is-clickable {
  cursor: pointer;
  transition: border-color var(--zpy-dur) var(--zpy-ease);
}

.todo-card.is-clickable:hover {
  border-color: var(--zpy-accent-line);
}

.todo-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}

.todo-perm-lock {
  font-size: 11px;
  color: var(--zpy-ink-3);
}

.todo-count-row {
  margin: 12px 0 4px;
  min-height: 44px;
}

.todo-count {
  font-size: 36px;
  font-weight: 600;
  line-height: 1.1;
  color: var(--zpy-ink);
}

.is-locked .todo-count {
  color: var(--zpy-ink-3);
}

.todo-count-placeholder {
  font-size: 32px;
  color: var(--zpy-ink-3);
}

.todo-title {
  margin: 4px 0;
  font-size: 13px;
  font-weight: 500;
  color: var(--zpy-ink);
}

.todo-foot-note {
  margin: 0;
  font-size: 11px;
  line-height: 1.5;
  color: var(--zpy-ink-3);
}

.boundary-section {
  padding: 22px 26px;
  margin-bottom: 16px;
}

.boundary-full {
  margin: 0 0 14px;
  padding: 12px 16px;
  font-size: 13px;
  line-height: 1.85;
  color: var(--zpy-ink);
  background: var(--zpy-warning-soft);
  border-left: 3px solid var(--zpy-warning);
  border-radius: 0 var(--zpy-radius-sm) var(--zpy-radius-sm) 0;
}

.boundary-points {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 16px;
  font-size: 12px;
  line-height: 1.7;
  color: var(--zpy-ink-2);
}

.decision-sticky-bar {
  position: sticky;
  bottom: 0;
  z-index: 8;
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  padding: 12px 18px;
  font-size: 13px;
  color: var(--zpy-ink);
  background: rgba(255, 255, 255, 0.96);
  backdrop-filter: blur(8px);
  border: 1px solid var(--zpy-accent-line);
  border-radius: var(--zpy-radius);
  box-shadow: var(--zpy-shadow-sm);
}

.decision-dot {
  width: 8px;
  height: 8px;
  margin-right: 4px;
  background: var(--zpy-accent);
  border-radius: 50%;
}

@media (max-width: 1280px) {
  .todo-grid {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }

  .boundary-points {
    grid-template-columns: 1fr;
  }
}
</style>
