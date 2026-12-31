<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { getOrgTree, type OrgTreeNode } from '../../api/talentMember';
import type { TalentContextInfo } from '../../api/talentShared';
import { listInventoryBatches } from '../../api/inventory';
import { listDevEmployees } from '../../api/development';
import { listCoachSessions } from '../../api/coach';
import { demoBuild } from '../../components/talent/delivery';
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
}

interface TodoItem {
  key: string;
  title: string;
  path: string;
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
    subtitle: '由 AI 扮演候选人，练习提问、追问项目细节和介绍岗位。',
    path: '/talent/coach',
    perm: 'coach:practice',
    permLabel: '识人对练',
    ruleDuty: '按提问内容呈现候选人经历，记录对话轮数和合规问题，按评分标准计算总分。',
    aiDuty: '在公开简历与已解锁事实边界内扮演候选人应答与反问，识别考察点覆盖深度并给出示范追问参考。',
    humanDuty: '面试官核对语音转写后再发送，自行决定追问顺序。复核人可补充意见，训练反馈不用于人事评价。',
  },
  {
    step: '02',
    title: '盘点 · 数据校验与梯队校准',
    subtitle: '导入材料，核对异常，查看人员分布和关键岗位的后备缺口。',
    path: '/talent/inventory',
    perm: 'inv:view',
    permLabel: '查看盘点',
    ruleDuty: '解析模板与字段校验、12 类确定性规则算缺失/人数/比例/缺口，精确计算分子分母与九宫格分布。',
    aiDuty: '根据统计结果提供可能的解释和待核实问题。比例由系统计算，审批由人决定。',
    humanDuty: '管理者补充依据、填写校准理由并确认提示项；审批人批准或驳回（禁止自审），正式评价生效后不可直接修改。',
  },
  {
    step: '03',
    title: '发展 · 证据驱动发展建议',
    subtitle: '汇总本人意愿和项目证据，拟定短中长期发展建议',
    path: '/talent/development',
    perm: 'dev:view',
    permLabel: '查看发展档案',
    ruleDuty: '核对正式评价、项目经历与本人意愿，再按岗位序列和员工偏好筛选发展措施。',
    aiDuty: '说明还缺哪些材料，整理短中长期建议和面谈问题。证据不足时暂缓生成计划。',
    humanDuty: '员工本人填写意愿与反馈；管理者修改草稿、定稿并决定是否共享给员工。系统不会自动调动员工。',
  },
];

const dataScopeLabel = computed(() => {
  const ctx = context.value;
  if (!ctx) return '—';
  if (ctx.dataScope === 'ALL_COMPANY') return '全公司';
  if (ctx.dataScope === 'SELF') return '仅本人';
  const names = (ctx.orgIds ?? []).map((id) => orgNameMap.value[id]).filter(Boolean);
  if (ctx.dataScope === 'ORG_TREE' || ctx.dataScope === 'DEPT_TREE') {
    return names.length ? `${names.join('、')}（含下级）` : '授权部门（含下级）';
  }
  return names.length ? `${names.join('、')}（按角色授权）` : '按角色授权';
});

const employeeNoText = computed(() => {
  const ctx = context.value as (TalentContextInfo & { employeeNo?: string | null }) | null;
  return ctx?.employeeNo ?? '';
});

const canSelfWish = computed(() => talentStore.hasPerm('dev:wish_self'));
const availableTodos = computed(() => todos.value.filter(item => item.allowed));
const heading = computed(() => {
  if (talentStore.hasPerm('inv:approve') && !talentStore.hasPerm('inv:import')) return '复核盘点评价';
  if (talentStore.hasPerm('inv:import')) return '盘点与发展跟进';
  if (talentStore.hasPerm('dev:view')) return '团队发展跟进';
  return '面试训练与个人发展';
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
  const canViewCoachSelf = talentStore.hasPerm('coach:view_self') && talentStore.hasPerm('coach:practice');
  const canViewInventory = talentStore.hasPerm('inv:view');
  const canApproveInventory = canViewInventory && talentStore.hasPerm('inv:approve');
  const canViewDev = talentStore.hasPerm('dev:view');

  return [
    {
      key: 'coach-active',
      title: '进行中的对练',
      path: '/talent/coach',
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
      title: '生成中的报告',
      path: '/talent/coach',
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
      title: '范围内待审批',
      path: '/talent/inventory',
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
      title: '全部盘点批次',
      path: '/talent/inventory',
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
      title: '员工发展档案',
      path: '/talent/development',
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
  if (pageLoading.value) return;
  pageLoading.value = true;
  contextError.value = '';
  context.value = null;
  todos.value = [];
  try {
    const ctx = await talentStore.load(true);
    if (!ctx) throw new Error('暂时无法获取工作台权限，请重试或联系管理员。');
    context.value = ctx;
    await Promise.all([loadOrgNames(ctx), loadTodos()]);
  } catch (err) {
    contextError.value = errMessage(err);
  } finally {
    pageLoading.value = false;
  }
}

function canEnter(card: GuideCard): boolean {
  return talentStore.hasPerm(card.perm);
}

function openTodo(item: TodoItem): void {
  if (!item.allowed || item.loading) return;
  if (item.error) {
    void runTodoItem(item);
    return;
  }
  const status = {
    'coach-active': 'IN_PROGRESS', 'coach-generating': 'GENERATING_REPORT', 'inv-approve': 'PENDING_APPROVAL',
  }[item.key];
  void router.push({ path: item.path, query: status ? { status } : {} });
}

onMounted(() => {
  void loadDashboard();
});
</script>

<template>
  <section class="workspace" data-testid="talent-dashboard">
    <header class="bar">
      <div>
        <div class="eyebrow">{{ demoBuild ? '国金演示 · 模拟数据' : '人才管理' }}</div>
        <h1 class="zpy-display">{{ heading }}</h1>
      </div>
      <el-button :loading="pageLoading || todosLoading" @click="loadDashboard">刷新工作台</el-button>
    </header>

    <el-alert v-if="contextError" :title="contextError" type="error" show-icon :closable="false" data-testid="dashboard-error">
      <el-button link type="primary" @click="loadDashboard">重试</el-button>
    </el-alert>
    <el-skeleton v-else-if="!context" :rows="6" animated />
    <template v-else>
      <section class="overview zpy-card" data-testid="identity-card">
        <div class="identity">
          <div class="roles">
            <span v-for="role in context.roles" :key="role" :title="ROLE_SCOPE_HINTS[role]">{{ roleLabel(role) }}</span>
          </div>
          <span>可查看 {{ dataScopeLabel }}</span>
          <span v-if="employeeNoText">工号 {{ employeeNoText }}</span>
          <router-link v-if="canSelfWish" to="/talent/my-development">我的发展意愿 →</router-link>
        </div>
        <el-alert v-if="orgError" type="warning" title="部门名称暂时不可用，数据仍按授权范围显示。" :closable="false" />
        <div v-if="availableTodos.length" class="todos" data-testid="dashboard-todos" aria-label="工作概览">
          <button v-for="item in availableTodos" :key="item.key" type="button" :data-testid="`todo-${item.key}`"
            :disabled="item.loading" :class="{ attention: item.key === 'inv-approve' && !!item.count }"
            :aria-label="item.title + (item.error ? '，获取失败，点击重试' : '，' + (item.count ?? '加载中'))" @click="openTodo(item)">
            <span>{{ item.title }}</span>
            <strong class="zpy-num">{{ item.loading ? '…' : item.count ?? '—' }}</strong>
            <span class="jump">{{ item.error ? '加载失败，点击重试' : '查看列表 →' }}</span>
          </button>
        </div>
        <p v-else>当前没有可查看的工作列表。如需开通业务权限，请联系管理员。</p>
      </section>

      <div class="bar"><h2>开始工作</h2><span class="muted">按当前角色开放</span></div>
      <div class="guide">
        <article v-for="card in guideCards" :key="card.step" class="zpy-card" :data-testid="`guide-card-${card.step}`" :class="{ locked: !canEnter(card) }">
          <div class="bar"><span class="step zpy-num">{{ card.step }}</span><span v-if="!canEnter(card)" class="muted">未开通</span></div>
          <h3>{{ card.title }}</h3>
          <p>{{ card.subtitle }}</p>
          <router-link v-if="canEnter(card)" :to="card.path">{{ card.step === '01' ? '进入对练大厅' : card.step === '02' ? '查看盘点批次' : '查看员工发展' }} →</router-link>
          <span v-else class="muted">需要“{{ card.permLabel }}”权限</span>
          <details>
            <summary>{{ canEnter(card) ? '工作步骤与分工' : '如何开通' }}</summary>
            <template v-if="canEnter(card)">
              <p><b>系统检查</b>{{ card.ruleDuty }}</p>
              <p><b>AI 辅助</b>{{ card.aiDuty }}</p>
              <p><b>由您确认</b>{{ card.humanDuty }}</p>
            </template>
            <p v-else>如需开展这项工作，请联系本企业的权限管理员开通“{{ card.permLabel }}”权限。</p>
          </details>
        </article>
      </div>
      <aside class="policy zpy-card">
        <h2>使用说明</h2>
        <p data-testid="human-decision-bar">{{ AI_HR_DECISION_NOTICE }}</p>
        <p>{{ BOUNDARY_NOTICE }}</p>
        <details><summary>了解数据使用范围与版本</summary>
          <p>录音用于语音转写。确认后的提问参与评分，原始转写与修订文本同时保留。</p>
          <p>请仅使用脱敏简历。对练中，候选人经历随提问逐步披露，知识和评分规则沿用本次开始时的版本。</p>
        </details>
      </aside>
    </template>
  </section>
</template>

<style scoped>
.workspace { color: var(--zpy-ink); line-height: 1.65; font-size: 14px; overflow-wrap: anywhere; }
h1,h2,h3,p { margin: 0; }
h1 { font-size: 26px; }
h2 { font-size: 18px; }
h3 { font-size: 17px; margin: 12px 0 4px; }
.bar,.identity,.roles { display: flex; flex-wrap: wrap; align-items: center; gap: 10px; }
.bar { justify-content: space-between; }
.eyebrow,.muted,.identity,summary,.jump { font-size: 13px; color: var(--zpy-ink-2); }
.identity { gap: 12px 22px; }
.identity a { margin-left: auto; }
.roles span { color: var(--zpy-accent); background: var(--zpy-accent-soft); padding: 3px 10px; border-radius: 6px; }
.overview,.policy,article { padding: 22px 24px; min-width: 0; }
.overview { margin: 16px 0 26px; }
.todos,.guide { display: grid; gap: 14px; }
.todos { grid-template-columns: repeat(auto-fit,minmax(min(145px,100%),1fr)); border-top: 1px solid var(--zpy-line); padding-top: 14px; margin: 16px -8px -6px; }
.todos button { text-align: left; border: 0; background: transparent; font: inherit; padding: 8px 10px; border-radius: 8px; color: inherit; cursor: pointer; }
.todos button:hover,.todos button:focus-visible { background: var(--zpy-paper); }
.todos button:disabled { cursor: wait; }
.todos strong { display: block; font-size: 29px; line-height: 1.4; margin: 4px 0; }
.attention strong { color: var(--zpy-warning); }
a,.jump { color: var(--zpy-accent); text-decoration: none; }
a:hover { text-decoration: underline; }
.guide { grid-template-columns: repeat(3,minmax(0,1fr)); margin: 12px 0 18px; align-items: start; }
.step { font-size: 18px; color: var(--zpy-accent); border-bottom: 2px solid currentColor; }
.locked .step { color: var(--zpy-ink-2); }
p { color: var(--zpy-ink-2); line-height: 1.75; margin: 6px 0 12px; }
article > p { min-height: 4.9em; }
details { margin-top: 14px; padding-top: 10px; border-top: 1px solid var(--zpy-line); }
summary { cursor: pointer; }
details b { display: block; color: var(--zpy-ink); }
.policy p { font-size: 13px; }
@media(max-width:1100px) {
  .overview,.policy,article { padding: 16px; }
  .todos { gap: 4px; grid-template-columns: repeat(auto-fit,minmax(114px,1fr)); }
}
@media(max-width:920px) {
  .guide { grid-template-columns: 1fr; }
  article > p { min-height: 0; }
  .identity a { margin-left: 0; }
  h1 { font-size: 21px; }
}
</style>
