<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import type { KbEntry, KbPackageItem } from '../../api/talentKb';
import {
  archiveKbPackage,
  createKbPackage,
  deleteKbItem,
  getKbPackage,
  listKbPackages,
  publishKbPackage,
  rebuildKbVectors,
} from '../../api/talentKb';
import { getTalentPositions } from '../../api/talentMember';
import { useTalentStore } from '../../stores/talent';
import {
  KB_TYPE_OPTIONS,
  errMessage,
  isPlainObject,
  kbTypeLabel,
  packageStatusLabel,
  packageStatusTag,
  parseStructured,
  toStrList,
  toText,
} from '../../components/talent/kb/kbMeta';
import type { KbTypeCode } from '../../components/talent/kb/kbMeta';
import KbItemPreview from '../../components/talent/kb/KbItemPreview.vue';
import KbItemEditDialog from '../../components/talent/kb/KbItemEditDialog.vue';
import KbSearchPreviewDialog from '../../components/talent/kb/KbSearchPreviewDialog.vue';
import KbDiffDrawer from '../../components/talent/kb/KbDiffDrawer.vue';

const router = useRouter();
const talentStore = useTalentStore();

const canManage = computed(() => talentStore.hasPerm('kb:manage'));
const canPublish = computed(() => talentStore.hasPerm('kb:publish'));

/* ------------------------------ 知识包版本列表 ------------------------------ */

const packages = ref<KbPackageItem[]>([]);
const pkgListLoading = ref(true);
const pkgListError = ref('');
const selectedPackageId = ref<number | undefined>(undefined);

const detailPackage = ref<KbPackageItem | null>(null);
const items = ref<KbEntry[]>([]);
const validationErrors = ref<string[]>([]);
const detailLoading = ref(false);
const detailError = ref('');

const currentPackage = computed<KbPackageItem | null>(() => detailPackage.value ?? selectedPackage.value);
const selectedPackage = computed<KbPackageItem | null>(
  () => packages.value.find((p) => p.id === selectedPackageId.value) ?? null,
);
const isDraft = computed(() => currentPackage.value?.status === 'DRAFT');
const canEditItems = computed(() => canManage.value && isDraft.value);
const canArchive = computed(
  () => canPublish.value && currentPackage.value?.status === 'PUBLISHED' && !currentPackage.value?.isDefault,
);

function normalizePackageItem(raw: Record<string, unknown>, fallback?: KbPackageItem | null): KbPackageItem {
  return {
    ...raw,
    id: Number(raw.id ?? fallback?.id ?? 0),
    versionNo: Number(raw.versionNo ?? fallback?.versionNo ?? 0),
    name: toText(raw.name, fallback?.name ?? ''),
    status: toText(raw.status, fallback?.status ?? 'DRAFT'),
    isDefault: Boolean(raw.isDefault ?? fallback?.isDefault ?? false),
    itemCount: raw.itemCount !== undefined && raw.itemCount !== null ? Number(raw.itemCount) : fallback?.itemCount,
    publishedAt: (raw.publishedAt as string | null | undefined) ?? fallback?.publishedAt ?? null,
    remark: (raw.remark as string | null | undefined) ?? fallback?.remark ?? null,
    version: Number(raw.version ?? fallback?.version ?? 0),
  };
}

function formatTime(value?: string | null): string {
  if (!value) return '';
  const d = new Date(value);
  if (Number.isNaN(d.getTime())) return String(value);
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(d.getHours())}:${pad(d.getMinutes())}`;
}

async function loadPackages(preferId?: number, silent = false): Promise<void> {
  if (!silent) pkgListLoading.value = true;
  pkgListError.value = '';
  try {
    const params: Record<string, string | number | undefined> = { page: 1, pageSize: 200 };
    if (!canManage.value) params.status = 'PUBLISHED';
    const res = await listKbPackages(params);
    const list = Array.isArray(res?.items) ? res.items : [];
    packages.value = list;

    let nextId: number | undefined;
    if (preferId !== undefined && list.some((p) => p.id === preferId)) {
      nextId = preferId;
    } else if (selectedPackageId.value !== undefined && list.some((p) => p.id === selectedPackageId.value)) {
      nextId = selectedPackageId.value;
    } else {
      const fallback =
        list.find((p) => p.isDefault && p.status === 'PUBLISHED') ??
        list.find((p) => p.status === 'PUBLISHED') ??
        list[0];
      nextId = fallback?.id;
    }

    selectedPackageId.value = nextId;
    if (nextId !== undefined) {
      await loadPackageDetail();
    } else {
      detailPackage.value = null;
      items.value = [];
      validationErrors.value = [];
      detailError.value = '';
    }
  } catch (err) {
    packages.value = [];
    detailPackage.value = null;
    items.value = [];
    pkgListError.value = errMessage(err, '知识包版本列表加载失败');
  } finally {
    pkgListLoading.value = false;
  }
}

async function loadPackageDetail(): Promise<void> {
  const id = selectedPackageId.value;
  if (!id) {
    detailPackage.value = null;
    items.value = [];
    validationErrors.value = [];
    return;
  }
  detailLoading.value = true;
  detailError.value = '';
  try {
    const res = await getKbPackage(id);
    const rawPkg = isPlainObject(res?.package) ? res.package : {};
    detailPackage.value = normalizePackageItem(rawPkg, selectedPackage.value);
    const rawItems = isPlainObject(res) && Array.isArray(res.items) ? res.items : [];
    items.value = rawItems.filter((it): it is KbEntry => isPlainObject(it) && typeof it.id === 'number');
    const rawErrors = isPlainObject(res) && Array.isArray(res.validationErrors) ? res.validationErrors : [];
    validationErrors.value = rawErrors.map((e) => toText(e)).filter(Boolean);

    const idx = packages.value.findIndex((p) => p.id === id);
    if (idx >= 0) {
      packages.value[idx] = {
        ...packages.value[idx],
        status: detailPackage.value.status,
        isDefault: detailPackage.value.isDefault,
        version: detailPackage.value.version,
        itemCount: items.value.length,
      };
    }
  } catch (err) {
    detailPackage.value = null;
    items.value = [];
    validationErrors.value = [];
    detailError.value = errMessage(err, '知识包详情加载失败');
  } finally {
    detailLoading.value = false;
  }
}

function onPackageSelectChange(id: number | undefined): void {
  selectedPackageId.value = id;
  void loadPackageDetail();
}

/* ------------------------------ 岗位族选项 ------------------------------ */

const positionJobFamilies = ref<string[]>([]);

async function loadPositionJobFamilies(): Promise<void> {
  try {
    const positions = await getTalentPositions();
    positionJobFamilies.value = Array.from(
      new Set(positions.map((p) => p.jobFamily).filter((f): f is string => Boolean(f))),
    );
  } catch {
    // 岗位接口不可用时仍可使用知识条目内岗位族筛选，不阻塞知识页
    positionJobFamilies.value = [];
  }
}

const jobFamilyOptions = computed<string[]>(() => {
  const set = new Set<string>();
  for (const jf of positionJobFamilies.value) if (jf) set.add(jf);
  for (const item of items.value) {
    if (item.jobFamily && item.jobFamily !== '*') set.add(item.jobFamily);
  }
  return Array.from(set).sort((a, b) => a.localeCompare(b, 'zh-CN'));
});

/* ------------------------------ Tab 与筛选 ------------------------------ */

const activeKbType = ref<KbTypeCode>('COMPETENCY');
const jobFamilyFilter = ref('');
const keywordFilter = ref('');

const typeCounts = computed<Record<string, number>>(() => {
  const map: Record<string, number> = {};
  for (const opt of KB_TYPE_OPTIONS) map[opt.value] = 0;
  for (const item of items.value) {
    map[item.kbType] = (map[item.kbType] ?? 0) + 1;
  }
  return map;
});

const filteredItems = computed<KbEntry[]>(() => {
  const kw = keywordFilter.value.trim().toLowerCase();
  return items.value.filter((item) => {
    if (item.kbType !== activeKbType.value) return false;
    if (jobFamilyFilter.value === '__GENERAL__') {
      if (item.jobFamily && item.jobFamily !== '*') return false;
    } else if (jobFamilyFilter.value && item.jobFamily !== jobFamilyFilter.value) {
      return false;
    }
    if (kw) {
      const hay = `${item.title ?? ''} ${item.itemCode ?? ''} ${item.content ?? ''} ${item.dimensionCode ?? ''}`.toLowerCase();
      if (!hay.includes(kw)) return false;
    }
    return true;
  });
});

function vectorStatusText(status?: string): string {
  const map: Record<string, string> = {
    SYNCED: '向量已同步',
    PENDING: '向量待同步',
    FAILED: '向量同步失败',
    SKIPPED: '向量已跳过',
  };
  return status ? map[status] ?? status : '';
}

function vectorTagType(status?: string): 'success' | 'warning' | 'danger' | 'info' {
  if (status === 'SYNCED') return 'success';
  if (status === 'FAILED') return 'danger';
  if (status === 'SKIPPED') return 'warning';
  return 'info';
}

/* ------------------------------ 新建 / 复制草稿包 ------------------------------ */

const pkgDialogVisible = ref(false);
const pkgDialogMode = ref<'blank' | 'copy'>('blank');
const pkgFormName = ref('');
const pkgFormRemark = ref('');
const pkgSaving = ref(false);
const pkgDialogError = ref('');

function openPackageDialog(mode: 'blank' | 'copy'): void {
  pkgDialogMode.value = mode;
  pkgFormName.value = mode === 'copy' && currentPackage.value ? `${currentPackage.value.name} 草稿副本` : '';
  pkgFormRemark.value = '';
  pkgDialogError.value = '';
  pkgDialogVisible.value = true;
}

async function submitPackageDialog(): Promise<void> {
  const name = pkgFormName.value.trim();
  if (!name) {
    ElMessage.warning('请填写知识包名称');
    return;
  }
  pkgSaving.value = true;
  pkgDialogError.value = '';
  try {
    const body: Record<string, unknown> = {
      name,
      remark: pkgFormRemark.value.trim() || undefined,
    };
    if (pkgDialogMode.value === 'copy' && currentPackage.value) {
      body.fromPackageId = currentPackage.value.id;
    }
    const created = await createKbPackage(body);
    ElMessage.success(pkgDialogMode.value === 'copy' ? '已复制为新草稿包' : '已新建空白草稿知识包');
    pkgDialogVisible.value = false;
    await loadPackages(created.id);
  } catch (err) {
    pkgDialogError.value = errMessage(err, '创建知识包失败');
    ElMessage.error(pkgDialogError.value);
  } finally {
    pkgSaving.value = false;
  }
}

/* ------------------------------ 条目新增 / 编辑 / 删除 ------------------------------ */

const itemDrawerVisible = ref(false);
const editingItem = ref<KbEntry | null>(null);

function openAddItem(): void {
  editingItem.value = null;
  itemDrawerVisible.value = true;
}

function openEditItem(item: KbEntry): void {
  editingItem.value = item;
  itemDrawerVisible.value = true;
}

async function onItemSaved(): Promise<void> {
  await loadPackageDetail();
}

const deletingItemId = ref<number | null>(null);

async function onDeleteItem(item: KbEntry): Promise<void> {
  try {
    await ElMessageBox.confirm(
      `确定从当前草稿包删除条目「${item.title}」（${item.itemCode}）吗？该操作仅影响本草稿版本。`,
      '删除知识条目',
      { type: 'warning', confirmButtonText: '确认删除', cancelButtonText: '取消', closeOnClickModal: false },
    );
  } catch {
    return;
  }
  deletingItemId.value = item.id;
  try {
    await deleteKbItem(item.id, item.version);
    ElMessage.success('知识条目已删除');
    await loadPackageDetail();
  } catch (err) {
    actionAlertError.value = errMessage(err, '删除条目失败');
    ElMessage.error(actionAlertError.value);
    await loadPackageDetail();
  } finally {
    deletingItemId.value = null;
  }
}

/* ------------------------------ 试检索与版本对比 ------------------------------ */

const searchDialogVisible = ref(false);
const diffDrawerVisible = ref(false);

/* ------------------------------ 发布、归档与重建向量 ------------------------------ */

const publishDialogVisible = ref(false);
const publishAsDefault = ref(false);
const publishLoading = ref(false);
const publishError = ref('');

interface PrecheckItem {
  label: string;
  ok: boolean;
  detail: string;
}

const localPrechecks = computed<PrecheckItem[]>(() => {
  const enabledItems = items.value.filter((i) => i.enabled !== false);
  const compCount = enabledItems.filter((i) => i.kbType === 'COMPETENCY').length;
  const anchorItems = enabledItems.filter((i) => i.kbType === 'ANCHOR');
  const anchorFull = anchorItems.length > 0 && anchorItems.every((it) => {
    const lv = parseStructured(it).levels;
    if (!Array.isArray(lv) || lv.length !== 5) return false;
    return [1, 2, 3, 4, 5].every((n) => lv.some((entry) => isPlainObject(entry) && Number(entry.level) === n));
  });
  const starItems = enabledItems.filter((i) => i.kbType === 'STAR_METHOD');
  let starRegexOk = true;
  for (const st of starItems) {
    const kws = toStrList(parseStructured(st).triggerKeywords);
    if (!kws.length) {
      starRegexOk = false;
      break;
    }
    for (const kw of kws) {
      try {
        new RegExp(kw);
      } catch {
        starRegexOk = false;
      }
    }
  }
  return [
    {
      label: '岗位胜任要求与评价锚点条目齐全',
      ok: compCount > 0 && anchorItems.length > 0,
      detail: `启用 COMPETENCY ${compCount} 条，启用 ANCHOR ${anchorItems.length} 条`,
    },
    {
      label: '每条 ANCHOR 均覆盖 1–5 级锚点',
      ok: anchorFull,
      detail: anchorItems.length ? `${anchorFull ? anchorItems.length : '部分'} 条锚点满足 5 档结构` : '暂无启用锚点条目',
    },
    {
      label: 'STAR 触发关键词非空且通过浏览器正则预检',
      ok: starItems.length === 0 || starRegexOk,
      detail: starItems.length ? `共 ${starItems.length} 条 STAR 方法卡` : '本包暂无 STAR 方法卡',
    },
    {
      label: '服务端发布预检 validationErrors 无错误项',
      ok: validationErrors.value.length === 0,
      detail: validationErrors.value.length ? `服务端提示 ${validationErrors.value.length} 项待处理` : '详情接口未返回预检错误项',
    },
  ];
});

function openPublishDialog(): void {
  publishAsDefault.value = Boolean(currentPackage.value?.isDefault);
  publishError.value = '';
  publishDialogVisible.value = true;
}

async function confirmPublish(): Promise<void> {
  const id = currentPackage.value?.id;
  if (!id || publishLoading.value) return;
  publishLoading.value = true;
  publishError.value = '';
  try {
    await publishKbPackage(id, publishAsDefault.value);
    ElMessage.success('知识包发布成功，已锁定为新版本');
    publishDialogVisible.value = false;
    await loadPackages(id);
  } catch (err) {
    // 如 43011：展示 err.message，并刷新详情里的 validationErrors
    publishError.value = errMessage(err, '知识包发布失败');
    ElMessage.error(publishError.value);
    await loadPackageDetail();
  } finally {
    publishLoading.value = false;
  }
}

async function onArchivePackage(): Promise<void> {
  const pkg = currentPackage.value;
  if (!pkg) return;
  try {
    await ElMessageBox.confirm(
      `确定归档知识包「v${pkg.versionNo} · ${pkg.name}」吗？归档后不可直接恢复为已发布状态（可复制为新草稿）。`,
      '归档知识包',
      { type: 'warning', confirmButtonText: '确认归档', cancelButtonText: '取消', closeOnClickModal: false },
    );
  } catch {
    return;
  }
  actionLoading.value = 'archive';
  actionAlertError.value = '';
  try {
    await archiveKbPackage(pkg.id, pkg.version);
    ElMessage.success('知识包已归档');
    await loadPackages(pkg.id);
  } catch (err) {
    actionAlertError.value = errMessage(err, '归档知识包失败');
    ElMessage.error(actionAlertError.value);
  } finally {
    actionLoading.value = '';
  }
}

const actionLoading = ref('');
const actionAlertError = ref('');
const rebuildResultText = ref('');

async function onRebuildVectors(): Promise<void> {
  const pkg = currentPackage.value;
  if (!pkg) return;
  actionLoading.value = 'rebuild';
  actionAlertError.value = '';
  rebuildResultText.value = '';
  try {
    const res = await rebuildKbVectors(pkg.id);
    const countText = isPlainObject(res) && res.itemCount !== undefined ? `，覆盖条目 ${toText(res.itemCount)} 条` : '';
    const requestedText = isPlainObject(res) && res.requested !== undefined ? `（requested=${toText(res.requested)}）` : '';
    rebuildResultText.value = `向量索引重建请求已提交${countText}${requestedText}。`;
    ElMessage.success('向量索引重建请求已提交');
  } catch (err) {
    actionAlertError.value = errMessage(err, '重建向量索引失败');
    ElMessage.error(actionAlertError.value);
  } finally {
    actionLoading.value = '';
  }
}

function goRules(): void {
  void router.push('/talent/rules');
}

onMounted(async () => {
  if (!talentStore.loaded) {
    await talentStore.load();
  }
  await Promise.all([loadPackages(), loadPositionJobFamilies()]);
});
</script>

<template>
  <section class="talent-kb-view talent-view-root page-stage">
    <div class="page-head">
      <div class="page-head-main">
        <div class="zpy-eyebrow kb-eyebrow">统一知识与规则底座 · GJ-KB</div>
        <h1 class="page-head-title zpy-display">知识与胜任锚点库</h1>
        <p class="page-head-desc">
          管理五类知识条目的版本包、结构化字段与发布快照；草稿可编辑与试检索，发布后锁定供对练、盘点与发展环节引用。
        </p>
      </div>
      <div class="page-head-side">
        <el-button class="go-rules-btn" @click="goRules">前往规则参数配置</el-button>
      </div>
    </div>

    <el-card shadow="never" class="pkg-panel section-card">
      <div class="pkg-bar">
        <div class="pkg-select-wrap">
          <span class="pkg-select-label zpy-eyebrow">知识包版本</span>
          <el-select
            :model-value="selectedPackageId"
            placeholder="请选择知识包版本"
            class="pkg-version-select"
            :loading="pkgListLoading"
            data-testid="kb-package-select"
            @update:model-value="onPackageSelectChange($event as number | undefined)"
          >
            <el-option
              v-for="pkg in packages"
              :key="pkg.id"
              :label="`v${pkg.versionNo} · ${pkg.name}（${packageStatusLabel(pkg.status)}${pkg.isDefault ? '，默认' : ''}）`"
              :value="pkg.id"
            >
              <div class="pkg-option">
                <span class="pkg-option-version zpy-num">v{{ pkg.versionNo }}</span>
                <span class="pkg-option-name">{{ pkg.name }}</span>
                <el-tag size="small" :type="packageStatusTag(pkg.status)" effect="light">
                  {{ packageStatusLabel(pkg.status) }}
                </el-tag>
                <el-tag v-if="pkg.isDefault" size="small" type="primary" effect="plain">默认</el-tag>
              </div>
            </el-option>
          </el-select>
        </div>

        <div class="pkg-actions" v-if="currentPackage || canManage">
          <el-button
            v-if="canManage"
            data-testid="kb-new-draft-btn"
            class="kb-new-draft-btn"
            @click="openPackageDialog('blank')"
          >
            新建草稿包
          </el-button>
          <el-button
            v-if="canManage && currentPackage"
            type="primary"
            plain
            data-testid="kb-copy-draft-btn"
            class="kb-copy-draft-btn"
            @click="openPackageDialog('copy')"
          >
            复制新草稿
          </el-button>
          <el-button
            v-if="currentPackage"
            data-testid="kb-diff-open-btn"
            class="kb-diff-open-btn"
            @click="diffDrawerVisible = true"
          >
            版本对比
          </el-button>
          <el-button
            v-if="currentPackage"
            data-testid="kb-search-open-btn"
            class="kb-search-open-btn"
            @click="searchDialogVisible = true"
          >
            试检索
          </el-button>
          <el-button
            v-if="(canManage || canPublish) && currentPackage"
            :loading="actionLoading === 'rebuild'"
            data-testid="kb-rebuild-vectors-btn"
            class="kb-rebuild-vectors-btn"
            @click="onRebuildVectors"
          >
            重建向量索引
          </el-button>
          <el-button
            v-if="canArchive"
            :loading="actionLoading === 'archive'"
            data-testid="kb-archive-btn"
            class="kb-archive-btn"
            @click="onArchivePackage"
          >
            归档版本
          </el-button>
          <el-button
            v-if="canPublish && isDraft"
            type="primary"
            data-testid="kb-publish-open-btn"
            class="kb-publish-open-btn"
            @click="openPublishDialog"
          >
            发布知识包
          </el-button>
        </div>
      </div>

      <div v-if="currentPackage && !pkgListError" class="pkg-meta-row">
        <div class="pkg-meta-tags">
          <span class="pkg-version-badge zpy-num">v{{ currentPackage.versionNo }}</span>
          <el-tag size="small" :type="packageStatusTag(currentPackage.status)">{{ packageStatusLabel(currentPackage.status) }}</el-tag>
          <el-tag v-if="currentPackage.isDefault" size="small" type="primary" effect="plain">默认知识包</el-tag>
          <span class="pkg-meta-text">条目数 <strong class="zpy-num">{{ items.length }}</strong></span>
          <span v-if="currentPackage.publishedAt" class="pkg-meta-text">发布时间 {{ formatTime(currentPackage.publishedAt) }}</span>
          <span class="pkg-meta-text pkg-lock-version">乐观锁版本 <span class="zpy-num">{{ currentPackage.version }}</span></span>
        </div>
        <p v-if="currentPackage.remark" class="pkg-remark">{{ currentPackage.remark }}</p>
      </div>

      <el-alert
        v-if="currentPackage && currentPackage.status !== 'DRAFT'"
        type="info"
        :closable="false"
        show-icon
        title="已发布版本已锁定，可复制新草稿修改"
        :description="currentPackage.status === 'ARCHIVED' ? '当前版本已归档，仅供查阅与版本对比；如需调整请点击「复制新草稿」。' : '已发布快照在进行中的对练与盘点中口径保持不变；后续修改请点击「复制新草稿」生成新版本。'"
        class="pkg-state-alert locked-package-alert"
        data-testid="kb-locked-alert"
      />

      <el-alert
        v-if="validationErrors.length && !detailError"
        type="warning"
        show-icon
        :closable="false"
        :title="`发布校验预检提示（${validationErrors.length} 项）`"
        class="pkg-state-alert validation-alert"
      >
        <template #default>
          <ul class="validation-list">
            <li v-for="(err, idx) in validationErrors" :key="idx">{{ err }}</li>
          </ul>
        </template>
      </el-alert>

      <el-alert
        v-if="actionAlertError"
        type="error"
        show-icon
        closable
        :title="actionAlertError"
        class="pkg-state-alert"
        @close="actionAlertError = ''"
      />
      <el-alert
        v-if="rebuildResultText"
        type="success"
        show-icon
        closable
        :title="rebuildResultText"
        class="pkg-state-alert rebuild-result-alert"
        data-testid="kb-rebuild-result"
        @close="rebuildResultText = ''"
      />

      <div v-if="pkgListError" class="pkg-error-block">
        <el-alert type="error" :title="pkgListError" show-icon :closable="false" data-testid="kb-package-list-error">
          <template #default>
            <div class="alert-retry-bar">
              <span>请确认当前账号已分配人才域角色且拥有知识查看权限</span>
              <el-button size="small" :loading="pkgListLoading" data-testid="kb-package-retry-btn" @click="loadPackages()">
                重试
              </el-button>
            </div>
          </template>
        </el-alert>
      </div>

      <el-empty
        v-else-if="!pkgListLoading && !packages.length"
        description="暂无可查看的知识包版本"
        :image-size="100"
        class="pkg-empty"
      >
        <el-button v-if="canManage" type="primary" data-testid="kb-empty-create-btn" @click="openPackageDialog('blank')">
          新建第一个草稿包
        </el-button>
      </el-empty>
    </el-card>

    <template v-if="selectedPackageId && !pkgListError">
      <div class="kb-toolbar-bar">
        <div class="kb-filters">
          <el-select v-model="jobFamilyFilter" clearable placeholder="按岗位族筛选（默认全部）" class="job-family-filter">
            <el-option label="全部岗位族（含通用）" value="" />
            <el-option label="仅通用条目（未指定岗位族）" value="__GENERAL__" />
            <el-option v-for="jf in jobFamilyOptions" :key="jf" :label="jf" :value="jf" />
          </el-select>
          <el-input
            v-model="keywordFilter"
            clearable
            placeholder="搜索标题 / 编码 / 正文 / 维度编码"
            class="kb-keyword-filter"
          />
          <span class="filter-count-text">
            当前分类 <strong class="zpy-num">{{ filteredItems.length }}</strong> / 共 <span class="zpy-num">{{ items.length }}</span> 条
          </span>
        </div>
        <div class="kb-toolbar-actions">
          <el-button
            v-if="canEditItems"
            type="primary"
            data-testid="kb-add-item-btn"
            class="kb-add-item-btn"
            @click="openAddItem"
          >
            + 新增{{ kbTypeLabel(activeKbType) }}条目
          </el-button>
        </div>
      </div>

      <el-tabs v-model="activeKbType" class="kb-type-tabs" data-testid="kb-type-tabs">
        <el-tab-pane
          v-for="opt in KB_TYPE_OPTIONS"
          :key="opt.value"
          :label="`${opt.label} (${typeCounts[opt.value] ?? 0})`"
          :name="opt.value"
        />
      </el-tabs>

      <div v-loading="detailLoading" class="kb-items-stage" element-loading-text="正在加载知识包条目…">
        <div v-if="detailError" class="kb-detail-error">
          <el-alert type="error" :title="detailError" show-icon :closable="false" data-testid="kb-detail-error">
            <template #default>
              <div class="alert-retry-bar">
                <span>可重新拉取知识包详情与条目列表</span>
                <el-button size="small" :loading="detailLoading" data-testid="kb-detail-retry-btn" @click="loadPackageDetail">
                  重试
                </el-button>
              </div>
            </template>
          </el-alert>
        </div>

        <template v-else>
          <div v-if="filteredItems.length" class="kb-card-grid">
            <article v-for="item in filteredItems" :key="item.id" class="kb-entry-card zpy-card" :data-item-code="item.itemCode">
              <header class="entry-card-head">
                <div class="entry-title-row">
                  <h3 class="entry-title zpy-display">{{ item.title }}</h3>
                  <div class="entry-badges">
                    <el-tag v-if="!item.enabled" size="small" type="info">已停用</el-tag>
                    <el-tag v-if="item.vectorStatus" size="small" :type="vectorTagType(item.vectorStatus)" effect="plain">
                      {{ vectorStatusText(item.vectorStatus) }}
                    </el-tag>
                  </div>
                </div>
                <div class="entry-meta-line">
                  <span v-if="item.jobFamily" class="meta-pill">岗位族：{{ item.jobFamily === '*' ? '通用' : item.jobFamily }}</span>
                  <span v-else class="meta-pill is-muted">通用岗位族</span>
                  <span v-if="item.jobLevel" class="meta-pill">职级：{{ item.jobLevel }}</span>
                  <span v-if="item.weight !== null && item.weight !== undefined" class="meta-pill zpy-num">权重 {{ item.weight }}</span>
                </div>
              </header>

              <p v-if="item.content" class="entry-content">{{ item.content }}</p>

              <KbItemPreview :item="item" />

              <details class="kb-identifiers">
                <summary>核对条目编号</summary>
                {{ item.itemCode }}<span v-if="item.dimensionCode"> · 能力维度编码 {{ item.dimensionCode }}</span>
              </details>
              <footer v-if="canEditItems" class="entry-card-foot">
                <span class="entry-id-hint zpy-num">ID {{ item.id }}</span>
                <div class="entry-actions">
                  <el-button
                    size="small"
                    class="kb-edit-item-btn"
                    :data-testid="`kb-edit-item-${item.itemCode}`"
                    data-item-action="edit"
                    @click="openEditItem(item)"
                  >
                    编辑
                  </el-button>
                  <el-button
                    size="small"
                    type="danger"
                    plain
                    class="kb-delete-item-btn"
                    :loading="deletingItemId === item.id"
                    :data-testid="`kb-delete-item-${item.itemCode}`"
                    data-item-action="delete"
                    @click="onDeleteItem(item)"
                  >
                    删除
                  </el-button>
                </div>
              </footer>
            </article>
          </div>

          <el-empty
            v-else
            :description="jobFamilyFilter || keywordFilter ? '没有符合当前岗位族或关键词筛选条件的条目' : `当前知识包暂无「${kbTypeLabel(activeKbType)}」条目`"
            :image-size="100"
            class="kb-items-empty"
          >
            <el-button v-if="canEditItems" type="primary" plain @click="openAddItem">
              新增{{ kbTypeLabel(activeKbType) }}条目
            </el-button>
          </el-empty>
        </template>
      </div>
    </template>

    <!-- 新建 / 复制草稿包弹窗 -->
    <el-dialog
      v-model="pkgDialogVisible"
      :title="pkgDialogMode === 'copy' ? '复制新草稿包' : '新建空白草稿包'"
      width="520px"
      class="kb-package-dialog"
    >
      <el-form label-position="top" @submit.prevent="submitPackageDialog">
        <el-alert
          v-if="pkgDialogMode === 'copy' && currentPackage"
          type="info"
          :closable="false"
          :title="`将从当前包 v${currentPackage.versionNo}（ID ${currentPackage.id}）深拷贝全部条目，保留稳定 item_code`"
          class="dialog-tip-alert"
        />
        <el-form-item label="知识包名称 name" required>
          <el-input v-model="pkgFormName" maxlength="100" placeholder="如 2026 校招识人知识包 v4 草稿" data-testid="kb-package-name-input" />
        </el-form-item>
        <el-form-item label="备注说明 remark（可选）">
          <el-input v-model="pkgFormRemark" type="textarea" :rows="3" placeholder="说明本次草稿修订范围或依据" />
        </el-form-item>
        <el-alert v-if="pkgDialogError" type="error" :title="pkgDialogError" show-icon :closable="false" />
      </el-form>
      <template #footer>
        <el-button :disabled="pkgSaving" @click="pkgDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="pkgSaving" data-testid="kb-package-create-submit" @click="submitPackageDialog">
          创建草稿包
        </el-button>
      </template>
    </el-dialog>

    <!-- 发布弹窗 -->
    <el-dialog
      v-model="publishDialogVisible"
      title="发布知识包版本"
      width="600px"
      class="kb-publish-dialog"
      data-testid="kb-publish-dialog"
    >
      <div v-if="currentPackage" class="publish-body">
        <div class="publish-target">
          即将发布 <strong>v{{ currentPackage.versionNo }} · {{ currentPackage.name }}</strong>
          （ID <span class="zpy-num">{{ currentPackage.id }}</span>，共 <span class="zpy-num">{{ items.length }}</span> 条条目）
        </div>

        <div class="precheck-panel">
          <div class="precheck-title">发布预检参考（前端本地检查 + 服务端预检结果）</div>
          <ul class="precheck-list">
            <li v-for="(chk, idx) in localPrechecks" :key="idx" class="precheck-item" :class="chk.ok ? 'is-ok' : 'is-fail'">
              <span class="precheck-dot">{{ chk.ok ? '通过' : '待处理' }}</span>
              <div class="precheck-text">
                <div class="precheck-label">{{ chk.label }}</div>
                <div class="precheck-detail">{{ chk.detail }}</div>
              </div>
            </li>
          </ul>
          <p class="precheck-note">
            最终发布校验以后端事务为准（还包含规则评分权重合计 = 100%、正则预编译等强校验）。若未通过将返回 43011 并展示具体原因。
          </p>
        </div>

        <el-alert
          v-if="validationErrors.length"
          type="warning"
          :closable="false"
          show-icon
          :title="`服务端 validationErrors（${validationErrors.length}）`"
          class="publish-errors-alert"
        >
          <template #default>
            <ul class="validation-list">
              <li v-for="(err, idx) in validationErrors" :key="idx">{{ err }}</li>
            </ul>
          </template>
        </el-alert>

        <el-form label-position="top">
          <el-form-item label="是否设为默认知识包 isDefault">
            <el-checkbox v-model="publishAsDefault" label="发布后立即设为默认知识包（对练与盘点新建默认引用）" />
          </el-form-item>
        </el-form>

        <p class="publish-lock-note">发布后本版本条目将锁定，后续修改请新建版本；进行中的对练与盘点不受影响。</p>

        <el-alert
          v-if="publishError"
          type="error"
          :title="publishError"
          show-icon
          :closable="false"
          class="publish-fail-alert"
          data-testid="kb-publish-error"
        />
      </div>
      <template #footer>
        <el-button :disabled="publishLoading" @click="publishDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="publishLoading" data-testid="kb-publish-confirm-btn" @click="confirmPublish">
          确认发布新版本
        </el-button>
      </template>
    </el-dialog>

    <!-- 子组件抽屉与弹窗 -->
    <KbItemEditDialog
      v-model="itemDrawerVisible"
      :package-id="selectedPackageId ?? 0"
      :item="editingItem"
      :default-kb-type="activeKbType"
      :job-family-options="jobFamilyOptions"
      @saved="onItemSaved"
    />
    <KbSearchPreviewDialog v-model="searchDialogVisible" :package-id="selectedPackageId ?? null" />
    <KbDiffDrawer v-model="diffDrawerVisible" :base-package="currentPackage" :packages="packages" />
  </section>
</template>

<style scoped>
.kb-eyebrow {
  margin-bottom: 4px;
}

.kb-package-select {
  width: 340px;
  max-width: 100%;
}

.pkg-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: flex-end;
  justify-content: space-between;
  gap: 14px;
}

.pkg-select-wrap {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.pkg-option {
  display: flex;
  align-items: center;
  gap: 8px;
}

.pkg-option-version {
  color: var(--zpy-accent);
  font-weight: 600;
}

.pkg-option-name {
  flex: 1;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.pkg-actions {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.pkg-actions .el-button + .el-button {
  margin-left: 0;
}

.pkg-meta-row {
  margin-top: 14px;
  padding-top: 12px;
  border-top: 1px solid var(--zpy-line);
}

.pkg-meta-tags {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px 12px;
}

.pkg-version-badge {
  font-size: 15px;
  font-weight: 600;
  color: var(--zpy-accent);
}

.pkg-meta-text {
  font-size: 12.5px;
  color: var(--zpy-ink-2);
}

.pkg-lock-version {
  color: var(--zpy-ink-3);
}

.pkg-remark {
  margin: 6px 0 0;
  font-size: 12.5px;
  color: var(--zpy-ink-3);
}

.pkg-state-alert {
  margin-top: 12px;
}

.locked-package-alert {
  margin-bottom: 4px;
}

.validation-list {
  margin: 4px 0 0;
  padding-left: 18px;
  line-height: 1.6;
}

.pkg-error-block {
  margin-top: 16px;
}

.alert-retry-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  width: 100%;
}

.pkg-empty {
  padding: 20px 0 10px;
}

.kb-toolbar-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  margin-top: 4px;
}

.kb-filters {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}

.job-family-filter {
  width: 230px;
}

.kb-keyword-filter {
  width: 270px;
}

.filter-count-text {
  font-size: 12.5px;
  color: var(--zpy-ink-3);
}

.kb-type-tabs {
  margin-top: 6px;
}

.kb-items-stage {
  min-height: 220px;
}

.kb-card-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(min(100%, 470px), 1fr));
  gap: 16px;
  margin-top: 4px;
}

.kb-entry-card {
  display: flex;
  flex-direction: column;
  padding: 18px 20px;
  transition: border-color var(--zpy-dur) var(--zpy-ease), box-shadow var(--zpy-dur) var(--zpy-ease);
}

.kb-entry-card:hover {
  border-color: var(--zpy-line-strong);
  box-shadow: var(--zpy-shadow-sm);
}

.entry-card-head {
  margin-bottom: 10px;
}

.entry-title-row {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 10px;
}

.entry-title {
  margin: 0;
  font-size: 16px;
  line-height: 1.4;
  color: var(--zpy-ink);
  word-break: break-word;
}

.entry-badges {
  flex: none;
  display: flex;
  gap: 4px;
  flex-wrap: wrap;
  justify-content: flex-end;
}

.entry-meta-line {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px 10px;
  margin-top: 8px;
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.entry-code {
  font-size: 12px;
  color: var(--zpy-accent);
  background: var(--zpy-accent-soft);
  padding: 1px 7px;
  border-radius: 4px;
}

.meta-pill {
  font-size: 12px;
  color: var(--zpy-ink-2);
}

.meta-pill.is-muted {
  color: var(--zpy-ink-3);
}

.entry-content {
  margin: 0 0 8px;
  padding: 10px 12px;
  background: var(--zpy-surface-2);
  border-radius: var(--zpy-radius-sm);
  font-size: 13px;
  line-height: 1.65;
  color: var(--zpy-ink);
  white-space: pre-wrap;
  word-break: break-word;
}

:deep(.kb-item-preview) {
  flex: 1;
}

.entry-card-foot {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: auto;
  padding-top: 14px;
  border-top: 1px dashed var(--zpy-line-strong);
}

.entry-id-hint {
  font-size: 11.5px;
  color: var(--zpy-ink-3);
}

.entry-actions {
  display: flex;
  gap: 8px;
}

.entry-actions .el-button + .el-button {
  margin-left: 0;
}

.kb-items-empty {
  padding: 30px 0;
}

.dialog-tip-alert {
  margin-bottom: 16px;
}

.publish-target {
  font-size: 13.5px;
  color: var(--zpy-ink-2);
  margin-bottom: 14px;
}

.precheck-panel {
  padding: 14px 16px;
  background: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
  margin-bottom: 14px;
}

.precheck-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--zpy-ink);
  margin-bottom: 10px;
}

.precheck-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.precheck-item {
  display: flex;
  align-items: flex-start;
  gap: 10px;
}

.precheck-dot {
  flex: none;
  font-size: 11px;
  font-weight: 600;
  padding: 1px 7px;
  border-radius: 4px;
  margin-top: 1px;
}

.precheck-item.is-ok .precheck-dot {
  background: var(--zpy-success-soft);
  color: var(--zpy-success);
}

.precheck-item.is-fail .precheck-dot {
  background: var(--zpy-danger-soft);
  color: var(--zpy-danger);
}

.precheck-label {
  font-size: 13px;
  color: var(--zpy-ink);
}

.precheck-detail {
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.precheck-note {
  margin: 10px 0 0;
  font-size: 12px;
  color: var(--zpy-ink-3);
  line-height: 1.6;
}

.publish-errors-alert {
  margin-bottom: 12px;
}

.publish-lock-note {
  margin: 4px 0 0;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.publish-fail-alert {
  margin-top: 12px;
}
.kb-identifiers { margin-top: 8px; font-size: 13px; color: var(--zpy-ink-2); }
.kb-identifiers summary { cursor: pointer; color: var(--zpy-accent); }
</style>
