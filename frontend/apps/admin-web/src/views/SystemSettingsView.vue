<script setup lang="ts">
import { computed, nextTick, onMounted, reactive, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import type { FormInstance, FormRules } from 'element-plus';
import {
  ApiError,
  batchAddSensitiveWords,
  createAnnouncement,
  createChannel,
  createDictItem,
  createSensitiveWord,
  deleteAnnouncement,
  deleteChannel,
  deleteDictItem,
  deleteSensitiveWord,
  fetchAnnouncements,
  fetchChannelEvents,
  fetchChannels,
  fetchDicts,
  fetchRiskConfig,
  fetchSensitiveWords,
  testChannel,
  updateAnnouncement,
  updateChannel,
  updateDictItem,
  updateRiskConfig,
  updateSensitiveWord,
} from '../api';
import type {
  AnnouncementItem,
  AnnouncementType,
  AnnouncementUpsertPayload,
  ChannelEvent,
  ChannelItem,
  ChannelStats,
  ChannelUpdatePayload,
  DictItem,
  DictType,
  RiskConfig,
  SensitiveWordItem,
  SensitiveWordLevel,
} from '../api';
import ZpyEmpty from '../components/ZpyEmpty.vue';
import { riskLevelMeta } from '../utils/dict';
import type { TagMeta } from '../utils/dict';
import { displayText, formatDateTime, formatNumber } from '../utils/format';

/**
 * 系统配置（PRD 8.3 / ADM-SYS-01 / ADM-SYS-02 / ADM-SYS-04，M7_CONTRACTS §2、§5.3；M8_CONTRACTS §5.2、§12.1）：
 * - Tab「数据字典」：左侧 5 类类型（带启用数）+ 右侧当前类型字典项表格（名称、排序、状态开关、编辑 / 删除）
 *   → GET/POST/PUT/DELETE /api/user/admin/system/dicts...；
 * - Tab「公告管理」：筛选（类型 / 状态 / 关键词）+ 新建公告；表格含 编辑 / 发布|下线 / 删除
 *   → GET/POST/PUT/DELETE /api/user/admin/system/announcements...（PUT 全量替换；时间转 ISO-8601 带时区）；
 * - Tab「风控规则」：规则配置（两个 switch + 保存规则）→ GET/PUT /risk-config；
 *   敏感词库（筛选 + 批量添加 / 添加敏感词 + 状态开关）→ GET/POST/PUT/DELETE /sensitive-words...；
 * - Tab「渠道分发」：渠道表格（名称、Webhook 地址、启用开关、分发成功 / 失败数、回传数、测试推送 / 事件 / 编辑 / 删除）
 *   + 新建 / 编辑对话框（名称、Webhook URL、签名密钥、启用；编辑密钥留空不改）
 *   + 事件抽屉（分发 / 回传合并分页）→ /api/job/admin/channels...；
 * - 四个 Tab 各自维护加载态与请求序号（防竞态），首次切入 Tab 时按需加载。
 */

type SettingsTab = 'dicts' | 'announcements' | 'risk' | 'channels';

const PAGE_SIZE = 10;

const ANNOUNCEMENT_TYPE_OPTIONS: Array<{ value: string; label: string }> = [
  { value: '', label: '全部类型' },
  { value: 'NOTICE', label: '公告' },
  { value: 'BANNER', label: '横幅' },
];

const ANN_ENABLED_FILTER_OPTIONS: Array<{ value: string; label: string }> = [
  { value: '', label: '全部状态' },
  { value: 'true', label: '已发布' },
  { value: 'false', label: '草稿' },
];

const WORD_ENABLED_FILTER_OPTIONS: Array<{ value: string; label: string }> = [
  { value: '', label: '全部状态' },
  { value: 'true', label: '启用' },
  { value: 'false', label: '停用' },
];

const WORD_LEVEL_FILTER_OPTIONS: Array<{ value: string; label: string }> = [
  { value: '', label: '全部等级' },
  { value: 'HIGH', label: '高风险' },
  { value: 'MEDIUM', label: '中风险' },
  { value: 'LOW', label: '低风险' },
];

const SENSITIVE_CATEGORY_OPTIONS = [
  '违禁词',
  '虚假高薪',
  '歧视性表述',
  '传销刷单',
  '违规收费',
  '夸大承诺',
  '其他',
];

const SENSITIVE_LEVEL_OPTIONS: Array<{ value: SensitiveWordLevel; label: string }> = [
  { value: 'HIGH', label: '高风险' },
  { value: 'MEDIUM', label: '中风险' },
  { value: 'LOW', label: '低风险' },
];

function errorMessage(err: unknown, fallback: string): string {
  return err instanceof ApiError ? err.message : fallback;
}

function parseEnabledFilter(value: string): boolean | undefined {
  if (value === 'true') {
    return true;
  }
  if (value === 'false') {
    return false;
  }
  return undefined;
}

function announcementTypeMeta(type: string | null | undefined): TagMeta {
  if (type === 'BANNER') {
    return { label: '横幅', type: 'warning' };
  }
  if (type === 'NOTICE') {
    return { label: '公告', type: 'primary' };
  }
  return { label: type ? type : '未知', type: 'info' };
}

function announcementStatusMeta(enabled: boolean): TagMeta {
  return enabled ? { label: '已发布', type: 'success' } : { label: '草稿', type: 'info' };
}

function pad2(input: number): string {
  return String(input).padStart(2, '0');
}

/** ISO-8601 → el-date-picker 可识别的本地时间字符串 `YYYY-MM-DD HH:mm:ss` */
function isoToPickerValue(value: string | null | undefined): string {
  if (!value) {
    return '';
  }
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) {
    return '';
  }
  return `${date.getFullYear()}-${pad2(date.getMonth() + 1)}-${pad2(date.getDate())} ${pad2(
    date.getHours(),
  )}:${pad2(date.getMinutes())}:${pad2(date.getSeconds())}`;
}

/** el-date-picker 值（本地时间）→ Date 时间戳；空值/非法值返回 NaN */
function pickerValueToTime(value: string | null | undefined): number {
  if (typeof value !== 'string' || value.trim() === '') {
    return Number.NaN;
  }
  return new Date(value.replace(' ', 'T')).getTime();
}

/** el-date-picker 值 → ISO-8601 带时区字符串；空值/非法值返回 null */
function toIsoOrNull(value: string | null | undefined): string | null {
  const time = pickerValueToTime(value);
  if (Number.isNaN(time)) {
    return null;
  }
  return new Date(time).toISOString();
}

const activeTab = ref<SettingsTab>('dicts');

/* ========================================================================== */
/* Tab 1：数据字典（§2.2）                                                      */
/* ========================================================================== */

const dictTypes = ref<DictType[]>([]);
const dictItems = ref<DictItem[]>([]);
const dictLoading = ref(false);
const dictLoaded = ref(false);
const activeDictType = ref('');
const dictTogglingId = ref<number | null>(null);
const dictDeletingId = ref<number | null>(null);
let dictSeq = 0;

const dictEmptyText = computed(() => (dictLoading.value ? '加载中…' : '该类型下暂无字典项'));

const currentDictItems = computed(() =>
  dictItems.value.filter((item) => item.type === activeDictType.value),
);

const currentDictTypeName = computed(() => {
  const matched = dictTypes.value.find((item) => item.type === activeDictType.value);
  return matched ? matched.name : activeDictType.value;
});

function dictCount(type: string): number {
  return dictItems.value.filter((item) => item.type === type).length;
}

function dictEnabledCount(type: string): number {
  return dictItems.value.filter((item) => item.type === type && item.enabled).length;
}

async function loadDicts(): Promise<void> {
  const seq = ++dictSeq;
  dictLoaded.value = true;
  dictLoading.value = true;
  try {
    const result = await fetchDicts();
    if (seq !== dictSeq) {
      return;
    }
    dictTypes.value = result && Array.isArray(result.types) ? result.types : [];
    dictItems.value = result && Array.isArray(result.items) ? result.items : [];
    if (
      !activeDictType.value ||
      !dictTypes.value.some((item) => item.type === activeDictType.value)
    ) {
      activeDictType.value = dictTypes.value.length > 0 ? dictTypes.value[0].type : '';
    }
  } catch (err) {
    if (seq !== dictSeq) {
      return;
    }
    dictTypes.value = [];
    dictItems.value = [];
    ElMessage.error(errorMessage(err, '加载数据字典失败，请稍后重试'));
  } finally {
    if (seq === dictSeq) {
      dictLoading.value = false;
    }
  }
}

function selectDictType(type: string): void {
  activeDictType.value = type;
}

async function onToggleDict(item: DictItem, value: string | number | boolean): Promise<void> {
  if (dictTogglingId.value !== null) {
    return;
  }
  const enabled = Boolean(value);
  dictTogglingId.value = item.id;
  item.enabled = enabled;
  try {
    await updateDictItem(item.id, { enabled });
    ElMessage.success(enabled ? '已启用该字典项' : '已停用该字典项');
  } catch (err) {
    item.enabled = !enabled;
    ElMessage.error(errorMessage(err, '更新字典项状态失败，请稍后重试'));
    void loadDicts();
  } finally {
    dictTogglingId.value = null;
  }
}

/* ------------------------------ 字典项对话框 ------------------------------ */

const dictDialogVisible = ref(false);
const dictDialogMode = ref<'create' | 'edit'>('create');
const editingDictId = ref<number | null>(null);
const dictFormRef = ref<FormInstance>();
const dictSubmitting = ref(false);
const dictForm = reactive<{ label: string; sortOrder: number }>({
  label: '',
  sortOrder: 0,
});

const dictDialogTitle = computed(() =>
  dictDialogMode.value === 'create' ? '添加字典项' : '编辑字典项',
);

const dictRules: FormRules = {
  label: [
    {
      required: true,
      trigger: 'blur',
      validator: (_rule, value, callback) => {
        const text = typeof value === 'string' ? value.trim() : '';
        if (!text) {
          callback(new Error('请输入字典项名称'));
          return;
        }
        if (text.length > 50) {
          callback(new Error('名称不能超过 50 个字符'));
          return;
        }
        callback();
      },
    },
  ],
  sortOrder: [{ required: true, type: 'number', message: '请输入排序值', trigger: 'change' }],
};

function openCreateDictDialog(): void {
  if (!activeDictType.value) {
    ElMessage.error('请先选择字典类型');
    return;
  }
  dictDialogMode.value = 'create';
  editingDictId.value = null;
  const maxSort = currentDictItems.value.reduce(
    (max, item) => Math.max(max, typeof item.sortOrder === 'number' ? item.sortOrder : 0),
    0,
  );
  dictForm.label = '';
  dictForm.sortOrder = maxSort + 1;
  dictDialogVisible.value = true;
  void nextTick(() => dictFormRef.value?.clearValidate());
}

function openEditDictDialog(item: DictItem): void {
  dictDialogMode.value = 'edit';
  editingDictId.value = item.id;
  dictForm.label = item.label ?? '';
  dictForm.sortOrder = typeof item.sortOrder === 'number' ? item.sortOrder : 0;
  dictDialogVisible.value = true;
  void nextTick(() => dictFormRef.value?.clearValidate());
}

async function submitDict(): Promise<void> {
  if (dictSubmitting.value) {
    return;
  }
  const formEl = dictFormRef.value;
  if (!formEl) {
    return;
  }
  try {
    await formEl.validate();
  } catch {
    return;
  }
  const label = dictForm.label.trim();
  const sortOrder =
    typeof dictForm.sortOrder === 'number' && Number.isFinite(dictForm.sortOrder)
      ? Math.trunc(dictForm.sortOrder)
      : 0;
  dictSubmitting.value = true;
  try {
    if (dictDialogMode.value === 'create') {
      if (!activeDictType.value) {
        dictDialogVisible.value = false;
        return;
      }
      await createDictItem({ type: activeDictType.value, label, sortOrder });
      dictDialogVisible.value = false;
      ElMessage.success('字典项已添加');
    } else {
      const id = editingDictId.value;
      if (id === null) {
        dictDialogVisible.value = false;
        return;
      }
      await updateDictItem(id, { label, sortOrder });
      dictDialogVisible.value = false;
      ElMessage.success('字典项已更新');
    }
    void loadDicts();
  } catch (err) {
    ElMessage.error(errorMessage(err, '保存字典项失败，请稍后重试'));
  } finally {
    dictSubmitting.value = false;
  }
}

async function onDeleteDict(item: DictItem): Promise<void> {
  if (dictDeletingId.value !== null) {
    return;
  }
  try {
    await ElMessageBox.confirm(
      `确认删除字典项「${item.label}」吗？删除后各端表单将不再展示此项。`,
      '删除字典项',
      { type: 'warning', confirmButtonText: '确认删除', cancelButtonText: '取消' },
    );
  } catch {
    return;
  }
  dictDeletingId.value = item.id;
  try {
    await deleteDictItem(item.id);
    ElMessage.success('字典项已删除');
    void loadDicts();
  } catch (err) {
    ElMessage.error(errorMessage(err, '删除字典项失败，请稍后重试'));
    void loadDicts();
  } finally {
    dictDeletingId.value = null;
  }
}

/* ========================================================================== */
/* Tab 2：公告管理（§2.3）                                                      */
/* ========================================================================== */

const annType = ref('');
const annEnabled = ref('');
const annKeyword = ref('');
const annPage = ref(1);
const annTotal = ref(0);
const annLoading = ref(false);
const annLoaded = ref(false);
const annItems = ref<AnnouncementItem[]>([]);
const annActingId = ref<number | null>(null);
const annDeletingId = ref<number | null>(null);
let annSeq = 0;

const annEmptyText = computed(() => (annLoading.value ? '加载中…' : '暂无公告数据'));

async function loadAnnouncements(): Promise<void> {
  const seq = ++annSeq;
  annLoaded.value = true;
  annLoading.value = true;
  try {
    const result = await fetchAnnouncements({
      type: annType.value,
      enabled: parseEnabledFilter(annEnabled.value),
      keyword: annKeyword.value,
      page: annPage.value,
      pageSize: PAGE_SIZE,
    });
    if (seq !== annSeq) {
      return;
    }
    annItems.value = result && Array.isArray(result.items) ? result.items : [];
    annTotal.value = result && typeof result.total === 'number' ? result.total : 0;
    // 当前页已无数据但总数非 0（如筛选后列表缩短）：回退到最后一个有效页
    if (annItems.value.length === 0 && annTotal.value > 0 && annPage.value > 1) {
      const lastPage = Math.max(1, Math.ceil(annTotal.value / PAGE_SIZE));
      if (lastPage < annPage.value) {
        annPage.value = lastPage;
        void loadAnnouncements();
        return;
      }
    }
  } catch (err) {
    if (seq !== annSeq) {
      return;
    }
    annItems.value = [];
    annTotal.value = 0;
    ElMessage.error(errorMessage(err, '加载公告列表失败，请稍后重试'));
  } finally {
    if (seq === annSeq) {
      annLoading.value = false;
    }
  }
}

function onAnnFilterChange(): void {
  annPage.value = 1;
  void loadAnnouncements();
}

function onAnnSearch(): void {
  annPage.value = 1;
  void loadAnnouncements();
}

function onAnnReset(): void {
  annType.value = '';
  annEnabled.value = '';
  annKeyword.value = '';
  annPage.value = 1;
  void loadAnnouncements();
}

function onAnnPageChange(): void {
  void loadAnnouncements();
}

/** 由列表行构造全量更新请求体（PUT 为全量替换；linkUrl/startAt/endAt 空值传 null 表示清空） */
function announcementPayloadFromRow(
  row: AnnouncementItem,
  enabled: boolean,
): AnnouncementUpsertPayload {
  const link = row.linkUrl?.trim() ?? '';
  return {
    title: row.title,
    content: row.content,
    type: row.type === 'BANNER' ? 'BANNER' : 'NOTICE',
    linkUrl: link ? link : null,
    enabled,
    sortOrder: typeof row.sortOrder === 'number' ? row.sortOrder : 0,
    startAt: row.startAt ? row.startAt : null,
    endAt: row.endAt ? row.endAt : null,
  };
}

async function onToggleAnnouncement(row: AnnouncementItem): Promise<void> {
  if (annActingId.value !== null) {
    return;
  }
  const nextEnabled = !row.enabled;
  annActingId.value = row.id;
  try {
    await updateAnnouncement(row.id, announcementPayloadFromRow(row, nextEnabled));
    ElMessage.success(nextEnabled ? '公告已发布' : '公告已下线');
    void loadAnnouncements();
  } catch (err) {
    ElMessage.error(errorMessage(err, '操作失败，请稍后重试'));
    void loadAnnouncements();
  } finally {
    annActingId.value = null;
  }
}

async function onDeleteAnnouncement(row: AnnouncementItem): Promise<void> {
  if (annDeletingId.value !== null) {
    return;
  }
  try {
    await ElMessageBox.confirm(
      `确认删除公告「${row.title}」吗？删除后不可恢复。`,
      '删除公告',
      { type: 'warning', confirmButtonText: '确认删除', cancelButtonText: '取消' },
    );
  } catch {
    return;
  }
  annDeletingId.value = row.id;
  try {
    await deleteAnnouncement(row.id);
    ElMessage.success('公告已删除');
    void loadAnnouncements();
  } catch (err) {
    ElMessage.error(errorMessage(err, '删除公告失败，请稍后重试'));
    void loadAnnouncements();
  } finally {
    annDeletingId.value = null;
  }
}

/* ------------------------------ 公告对话框 ------------------------------ */

const annDialogVisible = ref(false);
const annDialogMode = ref<'create' | 'edit'>('create');
const editingAnnId = ref<number | null>(null);
const editingAnnEnabled = ref(false);
const annFormRef = ref<FormInstance>();
const annSubmitting = ref(false);

interface AnnFormModel {
  title: string;
  type: AnnouncementType;
  content: string;
  linkUrl: string;
  sortOrder: number;
  /** el-date-picker 值（本地时间 `YYYY-MM-DD HH:mm:ss`），提交时转 ISO */
  startAt: string;
  endAt: string;
}

const annForm = reactive<AnnFormModel>({
  title: '',
  type: 'NOTICE',
  content: '',
  linkUrl: '',
  sortOrder: 0,
  startAt: '',
  endAt: '',
});

const annDialogTitle = computed(() => (annDialogMode.value === 'create' ? '新建公告' : '编辑公告'));

const annRules: FormRules = {
  title: [
    {
      required: true,
      trigger: 'blur',
      validator: (_rule, value, callback) => {
        const text = typeof value === 'string' ? value.trim() : '';
        if (!text) {
          callback(new Error('请输入公告标题'));
          return;
        }
        if (text.length > 100) {
          callback(new Error('标题不能超过 100 个字符'));
          return;
        }
        callback();
      },
    },
  ],
  type: [{ required: true, message: '请选择公告类型', trigger: 'change' }],
  content: [
    {
      required: true,
      trigger: 'blur',
      validator: (_rule, value, callback) => {
        const text = typeof value === 'string' ? value.trim() : '';
        if (!text) {
          callback(new Error('请输入公告内容'));
          return;
        }
        if (text.length > 2000) {
          callback(new Error('内容不能超过 2000 个字符'));
          return;
        }
        callback();
      },
    },
  ],
  linkUrl: [
    {
      trigger: 'blur',
      validator: (_rule, value, callback) => {
        const text = typeof value === 'string' ? value.trim() : '';
        if (!text) {
          callback();
          return;
        }
        if (text.length > 300) {
          callback(new Error('链接不能超过 300 个字符'));
          return;
        }
        if (!/^(https?:\/\/|\/)/.test(text)) {
          callback(new Error('链接需以 http://、https:// 或 / 开头'));
          return;
        }
        callback();
      },
    },
  ],
  sortOrder: [{ required: true, type: 'number', message: '请输入排序值', trigger: 'change' }],
  endAt: [
    {
      trigger: 'change',
      validator: (_rule, value, callback) => {
        if (typeof value !== 'string' || value.trim() === '') {
          callback();
          return;
        }
        const startTime = pickerValueToTime(annForm.startAt);
        const endTime = pickerValueToTime(value);
        if (Number.isNaN(endTime)) {
          callback(new Error('结束时间格式不正确'));
          return;
        }
        if (!Number.isNaN(startTime) && !(endTime > startTime)) {
          callback(new Error('结束时间必须晚于开始时间'));
          return;
        }
        callback();
      },
    },
  ],
};

function onAnnStartAtChange(): void {
  if (annForm.endAt && annFormRef.value) {
    annFormRef.value.validateField('endAt').catch(() => undefined);
  }
}

function resetAnnForm(): void {
  annForm.title = '';
  annForm.type = 'NOTICE';
  annForm.content = '';
  annForm.linkUrl = '';
  annForm.sortOrder = 0;
  annForm.startAt = '';
  annForm.endAt = '';
}

function openCreateAnnDialog(): void {
  annDialogMode.value = 'create';
  editingAnnId.value = null;
  editingAnnEnabled.value = false;
  resetAnnForm();
  annDialogVisible.value = true;
  void nextTick(() => annFormRef.value?.clearValidate());
}

function openEditAnnDialog(row: AnnouncementItem): void {
  annDialogMode.value = 'edit';
  editingAnnId.value = row.id;
  editingAnnEnabled.value = Boolean(row.enabled);
  annForm.title = row.title ?? '';
  annForm.type = row.type === 'BANNER' ? 'BANNER' : 'NOTICE';
  annForm.content = row.content ?? '';
  annForm.linkUrl = row.linkUrl ?? '';
  annForm.sortOrder = typeof row.sortOrder === 'number' ? row.sortOrder : 0;
  annForm.startAt = isoToPickerValue(row.startAt);
  annForm.endAt = isoToPickerValue(row.endAt);
  annDialogVisible.value = true;
  void nextTick(() => annFormRef.value?.clearValidate());
}

async function submitAnnouncement(): Promise<void> {
  if (annSubmitting.value) {
    return;
  }
  const formEl = annFormRef.value;
  if (!formEl) {
    return;
  }
  try {
    await formEl.validate();
  } catch {
    return;
  }
  const link = annForm.linkUrl.trim();
  const payload: AnnouncementUpsertPayload = {
    title: annForm.title.trim(),
    content: annForm.content.trim(),
    type: annForm.type,
    linkUrl: link ? link : null,
    enabled: annDialogMode.value === 'create' ? false : editingAnnEnabled.value,
    sortOrder:
      typeof annForm.sortOrder === 'number' && Number.isFinite(annForm.sortOrder)
        ? Math.trunc(annForm.sortOrder)
        : 0,
    startAt: toIsoOrNull(annForm.startAt),
    endAt: toIsoOrNull(annForm.endAt),
  };
  annSubmitting.value = true;
  try {
    if (annDialogMode.value === 'create') {
      await createAnnouncement(payload);
      annDialogVisible.value = false;
      ElMessage.success('公告已创建（草稿）');
      annPage.value = 1;
      void loadAnnouncements();
    } else {
      const id = editingAnnId.value;
      if (id === null) {
        annDialogVisible.value = false;
        return;
      }
      await updateAnnouncement(id, payload);
      annDialogVisible.value = false;
      ElMessage.success('公告已更新');
      void loadAnnouncements();
    }
  } catch (err) {
    ElMessage.error(errorMessage(err, '保存公告失败，请稍后重试'));
  } finally {
    annSubmitting.value = false;
  }
}

/* ========================================================================== */
/* Tab 3：风控规则（§2.4）                                                      */
/* ========================================================================== */

const riskInited = ref(false);
const riskLoading = ref(false);
const riskSaving = ref(false);
const riskSynced = ref(false);
const riskError = ref('');
const riskConfig = reactive<RiskConfig>({
  sensitiveEnabled: false,
  blockOnHigh: false,
  updatedAt: null,
});
let riskSeq = 0;

async function loadRiskConfig(): Promise<void> {
  const seq = ++riskSeq;
  riskLoading.value = true;
  riskError.value = '';
  try {
    const data = await fetchRiskConfig();
    if (seq !== riskSeq) {
      return;
    }
    riskConfig.sensitiveEnabled = Boolean(data.sensitiveEnabled);
    riskConfig.blockOnHigh = Boolean(data.blockOnHigh);
    riskConfig.updatedAt = data.updatedAt ?? null;
    riskSynced.value = true;
  } catch (err) {
    if (seq !== riskSeq) {
      return;
    }
    riskSynced.value = false;
    riskError.value = errorMessage(err, '加载风控规则失败，请稍后重试');
    ElMessage.error(riskError.value);
  } finally {
    if (seq === riskSeq) {
      riskLoading.value = false;
    }
  }
}

async function onSaveRiskConfig(): Promise<void> {
  if (riskSaving.value || !riskSynced.value) {
    return;
  }
  riskSaving.value = true;
  try {
    const data = await updateRiskConfig({
      sensitiveEnabled: Boolean(riskConfig.sensitiveEnabled),
      blockOnHigh: Boolean(riskConfig.blockOnHigh),
    });
    riskConfig.sensitiveEnabled = Boolean(data.sensitiveEnabled);
    riskConfig.blockOnHigh = Boolean(data.blockOnHigh);
    riskConfig.updatedAt = data.updatedAt ?? null;
    riskSynced.value = true;
    ElMessage.success('风控规则已保存');
  } catch (err) {
    ElMessage.error(errorMessage(err, '保存风控规则失败，请稍后重试'));
  } finally {
    riskSaving.value = false;
  }
}

/* ------------------------------ 敏感词库 ------------------------------ */

const wordKeyword = ref('');
const wordLevel = ref('');
const wordEnabled = ref('');
const wordPage = ref(1);
const wordTotal = ref(0);
const wordLoading = ref(false);
const words = ref<SensitiveWordItem[]>([]);
const wordTogglingId = ref<number | null>(null);
const wordDeletingId = ref<number | null>(null);
let wordSeq = 0;

const wordEmptyText = computed(() => (wordLoading.value ? '加载中…' : '暂无敏感词'));

async function loadWords(): Promise<void> {
  const seq = ++wordSeq;
  wordLoading.value = true;
  try {
    const result = await fetchSensitiveWords({
      keyword: wordKeyword.value,
      level: wordLevel.value,
      enabled: parseEnabledFilter(wordEnabled.value),
      page: wordPage.value,
      pageSize: PAGE_SIZE,
    });
    if (seq !== wordSeq) {
      return;
    }
    words.value = result && Array.isArray(result.items) ? result.items : [];
    wordTotal.value = result && typeof result.total === 'number' ? result.total : 0;
    // 当前页已无数据但总数非 0（如筛选后列表缩短）：回退到最后一个有效页
    if (words.value.length === 0 && wordTotal.value > 0 && wordPage.value > 1) {
      const lastPage = Math.max(1, Math.ceil(wordTotal.value / PAGE_SIZE));
      if (lastPage < wordPage.value) {
        wordPage.value = lastPage;
        void loadWords();
        return;
      }
    }
  } catch (err) {
    if (seq !== wordSeq) {
      return;
    }
    words.value = [];
    wordTotal.value = 0;
    ElMessage.error(errorMessage(err, '加载敏感词库失败，请稍后重试'));
  } finally {
    if (seq === wordSeq) {
      wordLoading.value = false;
    }
  }
}

function onWordFilterChange(): void {
  wordPage.value = 1;
  void loadWords();
}

function onWordSearch(): void {
  wordPage.value = 1;
  void loadWords();
}

function onWordReset(): void {
  wordKeyword.value = '';
  wordLevel.value = '';
  wordEnabled.value = '';
  wordPage.value = 1;
  void loadWords();
}

function onWordPageChange(): void {
  void loadWords();
}

async function onToggleWord(
  item: SensitiveWordItem,
  value: string | number | boolean,
): Promise<void> {
  if (wordTogglingId.value !== null) {
    return;
  }
  const enabled = Boolean(value);
  wordTogglingId.value = item.id;
  item.enabled = enabled;
  try {
    await updateSensitiveWord(item.id, { enabled });
    ElMessage.success(enabled ? '已启用该敏感词' : '已停用该敏感词');
  } catch (err) {
    item.enabled = !enabled;
    ElMessage.error(errorMessage(err, '更新敏感词状态失败，请稍后重试'));
    void loadWords();
  } finally {
    wordTogglingId.value = null;
  }
}

async function onDeleteWord(item: SensitiveWordItem): Promise<void> {
  if (wordDeletingId.value !== null) {
    return;
  }
  try {
    await ElMessageBox.confirm(
      `确认删除敏感词「${item.word}」吗？删除后本地敏感词检测将不再命中该词。`,
      '删除敏感词',
      { type: 'warning', confirmButtonText: '确认删除', cancelButtonText: '取消' },
    );
  } catch {
    return;
  }
  wordDeletingId.value = item.id;
  try {
    await deleteSensitiveWord(item.id);
    ElMessage.success('敏感词已删除');
    void loadWords();
  } catch (err) {
    ElMessage.error(errorMessage(err, '删除敏感词失败，请稍后重试'));
    void loadWords();
  } finally {
    wordDeletingId.value = null;
  }
}

/* ------------------------------ 敏感词对话框 ------------------------------ */

const wordDialogVisible = ref(false);
const wordDialogMode = ref<'create' | 'edit'>('create');
const editingWordId = ref<number | null>(null);
const wordFormRef = ref<FormInstance>();
const wordSubmitting = ref(false);
const wordForm = reactive<{ word: string; category: string; level: SensitiveWordLevel }>({
  word: '',
  category: '违禁词',
  level: 'MEDIUM',
});

const wordDialogTitle = computed(() =>
  wordDialogMode.value === 'create' ? '添加敏感词' : '编辑敏感词',
);

const wordRules: FormRules = {
  word: [
    {
      required: true,
      trigger: 'blur',
      validator: (_rule, value, callback) => {
        const text = typeof value === 'string' ? value.trim() : '';
        if (!text) {
          callback(new Error('请输入敏感词'));
          return;
        }
        if (text.length > 50) {
          callback(new Error('敏感词不能超过 50 个字符'));
          return;
        }
        callback();
      },
    },
  ],
  category: [{ required: true, message: '请选择分类', trigger: 'change' }],
  level: [{ required: true, message: '请选择风险等级', trigger: 'change' }],
};

function openCreateWordDialog(): void {
  wordDialogMode.value = 'create';
  editingWordId.value = null;
  wordForm.word = '';
  wordForm.category = '违禁词';
  wordForm.level = 'MEDIUM';
  wordDialogVisible.value = true;
  void nextTick(() => wordFormRef.value?.clearValidate());
}

function openEditWordDialog(item: SensitiveWordItem): void {
  wordDialogMode.value = 'edit';
  editingWordId.value = item.id;
  wordForm.word = item.word ?? '';
  wordForm.category = item.category || '违禁词';
  wordForm.level = item.level === 'HIGH' || item.level === 'LOW' ? item.level : 'MEDIUM';
  wordDialogVisible.value = true;
  void nextTick(() => wordFormRef.value?.clearValidate());
}

async function submitWord(): Promise<void> {
  if (wordSubmitting.value) {
    return;
  }
  const formEl = wordFormRef.value;
  if (!formEl) {
    return;
  }
  try {
    await formEl.validate();
  } catch {
    return;
  }
  const word = wordForm.word.trim();
  wordSubmitting.value = true;
  try {
    if (wordDialogMode.value === 'create') {
      await createSensitiveWord({ word, category: wordForm.category, level: wordForm.level });
      wordDialogVisible.value = false;
      ElMessage.success('敏感词已添加');
      wordPage.value = 1;
      void loadWords();
    } else {
      const id = editingWordId.value;
      if (id === null) {
        wordDialogVisible.value = false;
        return;
      }
      await updateSensitiveWord(id, {
        word,
        category: wordForm.category,
        level: wordForm.level,
      });
      wordDialogVisible.value = false;
      ElMessage.success('敏感词已更新');
      void loadWords();
    }
  } catch (err) {
    ElMessage.error(errorMessage(err, '保存敏感词失败，请稍后重试'));
  } finally {
    wordSubmitting.value = false;
  }
}

/* ------------------------------ 批量添加敏感词 ------------------------------ */

const batchDialogVisible = ref(false);
const batchSubmitting = ref(false);
const batchForm = reactive<{ text: string; category: string; level: SensitiveWordLevel }>({
  text: '',
  category: '违禁词',
  level: 'MEDIUM',
});

function openBatchDialog(): void {
  batchForm.text = '';
  batchForm.category = '违禁词';
  batchForm.level = 'MEDIUM';
  batchDialogVisible.value = true;
}

function parseBatchWords(text: string): { words: string[]; error: string } {
  const words: string[] = [];
  for (const line of text.split(/\r?\n/)) {
    const word = line.trim();
    if (!word) {
      continue;
    }
    if (word.length > 50) {
      return { words: [], error: `敏感词「${word.slice(0, 12)}…」超过 50 个字符` };
    }
    words.push(word);
  }
  if (words.length === 0) {
    return { words: [], error: '请至少输入一个敏感词（每行一个）' };
  }
  if (words.length > 200) {
    return { words: [], error: `单次最多添加 200 个敏感词（当前 ${words.length} 个）` };
  }
  return { words, error: '' };
}

async function submitBatchWords(): Promise<void> {
  if (batchSubmitting.value) {
    return;
  }
  const parsed = parseBatchWords(batchForm.text);
  if (parsed.error) {
    ElMessage.error(parsed.error);
    return;
  }
  batchSubmitting.value = true;
  try {
    const result = await batchAddSensitiveWords({
      words: parsed.words,
      category: batchForm.category,
      level: batchForm.level,
    });
    const created = result && typeof result.created === 'number' ? result.created : 0;
    const skipped = result && typeof result.skipped === 'number' ? result.skipped : 0;
    batchDialogVisible.value = false;
    ElMessage.success(`新增 ${created} 个，跳过 ${skipped} 个`);
    wordPage.value = 1;
    void loadWords();
  } catch (err) {
    ElMessage.error(errorMessage(err, '批量添加敏感词失败，请稍后重试'));
  } finally {
    batchSubmitting.value = false;
  }
}

/* ========================================================================== */
/* Tab 4：渠道分发（M8_CONTRACTS §5.2、§12.1）                                     */
/* ========================================================================== */

const CHANNEL_EVENT_LABELS: Record<string, string> = {
  PUBLISH: '发布推送',
  OFFLINE: '下线推送',
  PING: '连通测试',
  VIEW: '浏览回传',
  APPLICATION: '投递回传',
  CLICK: '点击回传',
};

function channelEventKindMeta(kind: string | null | undefined): TagMeta {
  if (kind === 'DELIVERY') {
    return { label: '分发', type: 'primary' };
  }
  if (kind === 'CALLBACK') {
    return { label: '回传', type: 'success' };
  }
  return { label: kind ? kind : '未知', type: 'info' };
}

function channelEventLabel(event: string | null | undefined): string {
  if (event && Object.prototype.hasOwnProperty.call(CHANNEL_EVENT_LABELS, event)) {
    return CHANNEL_EVENT_LABELS[event];
  }
  return event ? event : '-';
}

function channelEventStatusMeta(status: string | null | undefined): TagMeta {
  if (status === 'SUCCESS') {
    return { label: '成功', type: 'success' };
  }
  if (status === 'FAILED') {
    return { label: '失败', type: 'danger' };
  }
  return { label: status ? status : '-', type: 'info' };
}

/** 事件表格行 key：分发 / 回传两张表的 id 可能重复，拼接类型保证唯一 */
function eventRowKey(row: ChannelEvent): string {
  return `${row.kind}-${row.id}`;
}

/** 职位 ID 展示：PING 测试推送 jobId=0 显示 `-` */
function eventJobIdText(jobId: number | string | null | undefined): string {
  if (jobId === null || jobId === undefined) {
    return '-';
  }
  const numeric = Number(jobId);
  if (Number.isFinite(numeric) && numeric <= 0) {
    return '-';
  }
  return String(jobId);
}

const channels = ref<ChannelItem[]>([]);
const channelLoading = ref(false);
const channelLoaded = ref(false);
const channelTogglingId = ref<number | null>(null);
const channelTestingId = ref<number | null>(null);
const channelDeletingId = ref<number | null>(null);
/** 最近一次测试推送结果提示（含 httpStatus，可手动关闭） */
const channelTestResult = ref<{
  name: string;
  success: boolean;
  httpStatus: string;
  error: string;
} | null>(null);
let channelSeq = 0;

const channelEmptyText = computed(() => (channelLoading.value ? '加载中…' : '暂无分发渠道'));

/** 读取渠道统计数值（缺省 0） */
function channelStat(item: ChannelItem, key: keyof ChannelStats): number {
  const stats = item.stats;
  if (!stats || typeof stats !== 'object') {
    return 0;
  }
  const value = stats[key];
  return typeof value === 'number' && Number.isFinite(value) ? value : 0;
}

async function loadChannels(): Promise<void> {
  const seq = ++channelSeq;
  channelLoaded.value = true;
  channelLoading.value = true;
  try {
    const result = await fetchChannels();
    if (seq !== channelSeq) {
      return;
    }
    channels.value = Array.isArray(result) ? result : [];
  } catch (err) {
    if (seq !== channelSeq) {
      return;
    }
    channels.value = [];
    ElMessage.error(errorMessage(err, '加载分发渠道失败，请稍后重试'));
  } finally {
    if (seq === channelSeq) {
      channelLoading.value = false;
    }
  }
}

async function onToggleChannel(item: ChannelItem, value: string | number | boolean): Promise<void> {
  if (channelTogglingId.value !== null) {
    return;
  }
  const enabled = Boolean(value);
  channelTogglingId.value = item.id;
  item.enabled = enabled;
  try {
    await updateChannel(item.id, { enabled });
    ElMessage.success(enabled ? '已启用该渠道' : '已停用该渠道');
    void loadChannels();
  } catch (err) {
    item.enabled = !enabled;
    ElMessage.error(errorMessage(err, '更新渠道状态失败，请稍后重试'));
    void loadChannels();
  } finally {
    channelTogglingId.value = null;
  }
}

async function onTestChannel(item: ChannelItem): Promise<void> {
  if (channelTestingId.value !== null) {
    return;
  }
  channelTestingId.value = item.id;
  channelTestResult.value = null;
  try {
    const result = await testChannel(item.id);
    const httpStatus =
      result && typeof result.httpStatus === 'number' && Number.isFinite(result.httpStatus)
        ? String(result.httpStatus)
        : '-';
    const success =
      Boolean(result) && typeof result.status === 'string' && result.status.toUpperCase() === 'SUCCESS';
    const errorText =
      result && typeof result.error === 'string' && result.error.trim()
        ? result.error.trim()
        : '';
    channelTestResult.value = { name: item.name, success, httpStatus, error: errorText };
    if (success) {
      ElMessage.success(`测试推送成功（HTTP ${httpStatus}）`);
    } else {
      ElMessage.error(`测试推送失败（HTTP ${httpStatus}）${errorText ? `：${errorText}` : ''}`);
    }
  } catch (err) {
    ElMessage.error(errorMessage(err, '测试推送失败，请稍后重试'));
  } finally {
    channelTestingId.value = null;
    // 测试推送会写入一条 PING 分发记录：刷新统计
    void loadChannels();
  }
}

async function onDeleteChannel(item: ChannelItem): Promise<void> {
  if (channelDeletingId.value !== null) {
    return;
  }
  try {
    await ElMessageBox.confirm(
      `确认删除渠道「${item.name}」吗？删除后其分发与回传记录将一并删除，且不再接收职位推送。`,
      '删除渠道',
      { type: 'warning', confirmButtonText: '确认删除', cancelButtonText: '取消' },
    );
  } catch {
    return;
  }
  channelDeletingId.value = item.id;
  try {
    await deleteChannel(item.id);
    ElMessage.success('渠道已删除');
    channelTestResult.value = null;
    if (channelEventsChannel.value && channelEventsChannel.value.id === item.id) {
      channelEventsVisible.value = false;
    }
    void loadChannels();
  } catch (err) {
    ElMessage.error(errorMessage(err, '删除渠道失败，请稍后重试'));
    void loadChannels();
  } finally {
    channelDeletingId.value = null;
  }
}

/* ------------------------------ 渠道对话框 ------------------------------ */

const CHANNEL_NAME_MAX = 50;
const CHANNEL_URL_MAX = 300;
const CHANNEL_SECRET_MIN = 8;
const CHANNEL_SECRET_MAX = 64;

const channelDialogVisible = ref(false);
const channelDialogMode = ref<'create' | 'edit'>('create');
const editingChannelId = ref<number | null>(null);
const channelFormRef = ref<FormInstance>();
const channelSubmitting = ref(false);
const channelForm = reactive<{
  name: string;
  webhookUrl: string;
  secret: string;
  enabled: boolean;
}>({
  name: '',
  webhookUrl: '',
  secret: '',
  enabled: true,
});

const channelDialogTitle = computed(() =>
  channelDialogMode.value === 'create' ? '新建渠道' : '编辑渠道',
);

const channelRules: FormRules = {
  name: [
    {
      required: true,
      trigger: 'blur',
      validator: (_rule, value, callback) => {
        const text = typeof value === 'string' ? value.trim() : '';
        if (!text) {
          callback(new Error('请输入渠道名称'));
          return;
        }
        if (text.length > CHANNEL_NAME_MAX) {
          callback(new Error(`渠道名称不能超过 ${CHANNEL_NAME_MAX} 个字符`));
          return;
        }
        callback();
      },
    },
  ],
  webhookUrl: [
    {
      required: true,
      trigger: 'blur',
      validator: (_rule, value, callback) => {
        const text = typeof value === 'string' ? value.trim() : '';
        if (!text) {
          callback(new Error('请输入 Webhook 地址'));
          return;
        }
        if (text.length > CHANNEL_URL_MAX) {
          callback(new Error(`Webhook 地址不能超过 ${CHANNEL_URL_MAX} 个字符`));
          return;
        }
        if (!/^https?:\/\/\S+$/i.test(text)) {
          callback(new Error('Webhook 地址需以 http:// 或 https:// 开头'));
          return;
        }
        callback();
      },
    },
  ],
  secret: [
    {
      validator: (_rule, value, callback) => {
        const text = typeof value === 'string' ? value.trim() : '';
        // 编辑时留空表示不修改签名密钥
        if (!text && channelDialogMode.value === 'edit') {
          callback();
          return;
        }
        if (!text) {
          callback(new Error('请输入签名密钥'));
          return;
        }
        if (text.length < CHANNEL_SECRET_MIN || text.length > CHANNEL_SECRET_MAX) {
          callback(new Error(`签名密钥长度需为 ${CHANNEL_SECRET_MIN}-${CHANNEL_SECRET_MAX} 位`));
          return;
        }
        callback();
      },
    },
  ],
};

function openCreateChannelDialog(): void {
  channelDialogMode.value = 'create';
  editingChannelId.value = null;
  channelForm.name = '';
  channelForm.webhookUrl = '';
  channelForm.secret = '';
  channelForm.enabled = true;
  channelDialogVisible.value = true;
  void nextTick(() => channelFormRef.value?.clearValidate());
}

function openEditChannelDialog(item: ChannelItem): void {
  channelDialogMode.value = 'edit';
  editingChannelId.value = item.id;
  channelForm.name = item.name ?? '';
  channelForm.webhookUrl = item.webhookUrl ?? '';
  channelForm.secret = '';
  channelForm.enabled = Boolean(item.enabled);
  channelDialogVisible.value = true;
  void nextTick(() => channelFormRef.value?.clearValidate());
}

async function submitChannel(): Promise<void> {
  if (channelSubmitting.value) {
    return;
  }
  const formEl = channelFormRef.value;
  if (!formEl) {
    return;
  }
  try {
    await formEl.validate();
  } catch {
    return;
  }
  const name = channelForm.name.trim();
  const webhookUrl = channelForm.webhookUrl.trim();
  const secret = channelForm.secret.trim();
  const enabled = Boolean(channelForm.enabled);
  channelSubmitting.value = true;
  try {
    if (channelDialogMode.value === 'create') {
      await createChannel({ name, webhookUrl, secret, enabled });
      channelDialogVisible.value = false;
      ElMessage.success('渠道已创建');
    } else {
      const id = editingChannelId.value;
      if (id === null) {
        channelDialogVisible.value = false;
        return;
      }
      const payload: ChannelUpdatePayload = { name, webhookUrl, enabled };
      if (secret) {
        payload.secret = secret;
      }
      await updateChannel(id, payload);
      channelDialogVisible.value = false;
      ElMessage.success('渠道已更新');
    }
    void loadChannels();
  } catch (err) {
    ElMessage.error(errorMessage(err, '保存渠道失败，请稍后重试'));
  } finally {
    channelSubmitting.value = false;
  }
}

/* ------------------------------ 渠道事件抽屉 ------------------------------ */

const channelEventsVisible = ref(false);
const channelEventsChannel = ref<ChannelItem | null>(null);
const eventItems = ref<ChannelEvent[]>([]);
const eventTotal = ref(0);
const eventPage = ref(1);
const eventLoading = ref(false);
let eventSeq = 0;

const eventEmptyText = computed(() => (eventLoading.value ? '加载中…' : '暂无分发事件'));
const channelEventsTitle = computed(() =>
  channelEventsChannel.value ? `分发事件 · ${channelEventsChannel.value.name}` : '分发事件',
);

async function loadChannelEvents(): Promise<void> {
  const channel = channelEventsChannel.value;
  if (!channel) {
    eventItems.value = [];
    eventTotal.value = 0;
    return;
  }
  const seq = ++eventSeq;
  eventLoading.value = true;
  try {
    const result = await fetchChannelEvents(channel.id, {
      page: eventPage.value,
      pageSize: PAGE_SIZE,
    });
    if (seq !== eventSeq) {
      return;
    }
    eventItems.value = result && Array.isArray(result.items) ? result.items : [];
    eventTotal.value = result && typeof result.total === 'number' ? result.total : 0;
    // 当前页已无数据但总数非 0：回退到最后一个有效页
    if (eventItems.value.length === 0 && eventTotal.value > 0 && eventPage.value > 1) {
      const lastPage = Math.max(1, Math.ceil(eventTotal.value / PAGE_SIZE));
      if (lastPage < eventPage.value) {
        eventPage.value = lastPage;
        void loadChannelEvents();
        return;
      }
    }
  } catch (err) {
    if (seq !== eventSeq) {
      return;
    }
    eventItems.value = [];
    eventTotal.value = 0;
    ElMessage.error(errorMessage(err, '加载渠道事件失败，请稍后重试'));
  } finally {
    if (seq === eventSeq) {
      eventLoading.value = false;
    }
  }
}

function openChannelEvents(item: ChannelItem): void {
  channelEventsChannel.value = item;
  eventItems.value = [];
  eventTotal.value = 0;
  eventPage.value = 1;
  channelEventsVisible.value = true;
  void loadChannelEvents();
}

function onEventPageChange(): void {
  void loadChannelEvents();
}

function onEventRefresh(): void {
  void loadChannelEvents();
}

/** 抽屉关闭后清理事件状态并使未完成请求失效 */
function onEventsClosed(): void {
  eventSeq += 1;
  eventLoading.value = false;
  channelEventsChannel.value = null;
  eventItems.value = [];
  eventTotal.value = 0;
  eventPage.value = 1;
}

/* ========================================================================== */
/* Tab 切换与页面级刷新                                                         */
/* ========================================================================== */

function loadRiskTab(): void {
  riskInited.value = true;
  void loadRiskConfig();
  void loadWords();
}

function onTabChange(name: string | number): void {
  if (name === 'dicts' && !dictLoaded.value) {
    void loadDicts();
  } else if (name === 'announcements' && !annLoaded.value) {
    void loadAnnouncements();
  } else if (name === 'risk' && !riskInited.value) {
    loadRiskTab();
  } else if (name === 'channels' && !channelLoaded.value) {
    void loadChannels();
  }
}

const refreshing = computed(() => {
  if (activeTab.value === 'announcements') {
    return annLoading.value;
  }
  if (activeTab.value === 'risk') {
    return riskLoading.value || wordLoading.value;
  }
  if (activeTab.value === 'channels') {
    return channelLoading.value;
  }
  return dictLoading.value;
});

function onRefreshActive(): void {
  if (activeTab.value === 'announcements') {
    void loadAnnouncements();
  } else if (activeTab.value === 'risk') {
    loadRiskTab();
  } else if (activeTab.value === 'channels') {
    void loadChannels();
  } else {
    void loadDicts();
  }
}

onMounted(() => {
  void loadDicts();
});
</script>

<template>
  <div class="admin-page settings-page">
    <header class="page-head">
      <div class="page-head-main">
        <h1 class="page-head-title zpy-display">系统配置</h1>
        <p class="page-head-desc">维护数据字典、平台公告、内容风控规则与渠道分发</p>
      </div>
      <div class="page-head-actions">
        <el-button :loading="refreshing" @click="onRefreshActive">刷新</el-button>
      </div>
    </header>

    <section class="zpy-card admin-panel">
      <el-tabs v-model="activeTab" class="panel-tabs" @tab-change="onTabChange">
        <!-- Tab 1：数据字典 -->
        <el-tab-pane label="数据字典" name="dicts">
          <div class="dict-layout">
            <aside class="dict-types" aria-label="字典类型">
              <button
                v-for="item in dictTypes"
                :key="item.type"
                type="button"
                class="dict-type-item"
                :class="{ 'is-active': activeDictType === item.type }"
                @click="selectDictType(item.type)"
              >
                <span class="dict-type-name">{{ item.name }}</span>
                <span class="dict-type-meta zpy-num">
                  启用 {{ dictEnabledCount(item.type) }} / {{ dictCount(item.type) }}
                </span>
              </button>
              <div v-if="dictTypes.length === 0 && !dictLoading" class="dict-types-empty muted-text">
                暂无字典类型
              </div>
            </aside>

            <div class="dict-content">
              <div class="filter-bar dict-toolbar">
                <span class="dict-current-title">
                  当前类型：<span class="cell-primary">{{ currentDictTypeName || '-' }}</span>
                </span>
                <el-button type="primary" :disabled="!activeDictType" @click="openCreateDictDialog">
                  添加字典项
                </el-button>
              </div>

              <el-table
                v-loading="dictLoading"
                :data="currentDictItems"
                row-key="id"
                class="data-table"
              >
                <el-table-column prop="label" label="名称" min-width="160">
                  <template #default="{ row }">
                    <span class="cell-primary">{{ displayText(row.label) }}</span>
                  </template>
                </el-table-column>
                <el-table-column prop="sortOrder" label="排序" width="80" align="center">
                  <template #default="{ row }">
                    <span class="zpy-num">{{ displayText(row.sortOrder) }}</span>
                  </template>
                </el-table-column>
                <el-table-column label="启用" width="90" align="center">
                  <template #default="{ row }">
                    <el-switch
                      :model-value="row.enabled"
                      :loading="dictTogglingId === row.id"
                      :disabled="dictTogglingId !== null && dictTogglingId !== row.id"
                      @change="(val: string | number | boolean) => onToggleDict(row, val)"
                    />
                  </template>
                </el-table-column>
                <el-table-column label="操作" width="130" align="center" fixed="right">
                  <template #default="{ row }">
                    <div class="action-cell">
                      <el-button link type="primary" @click="openEditDictDialog(row)">编辑</el-button>
                      <el-button
                        link
                        type="danger"
                        :loading="dictDeletingId === row.id"
                        :disabled="dictDeletingId !== null && dictDeletingId !== row.id"
                        @click="onDeleteDict(row)"
                      >
                        删除
                      </el-button>
                    </div>
                  </template>
                </el-table-column>
                <template #empty>
                  <ZpyEmpty :description="dictEmptyText" compact />
                </template>
              </el-table>
            </div>
          </div>
        </el-tab-pane>

        <!-- Tab 2：公告管理 -->
        <el-tab-pane label="公告管理" name="announcements">
          <div class="filter-bar">
            <el-select
              v-model="annType"
              class="filter-select"
              placeholder="全部类型"
              @change="onAnnFilterChange"
            >
              <el-option
                v-for="opt in ANNOUNCEMENT_TYPE_OPTIONS"
                :key="`ann-type-${opt.value}`"
                :label="opt.label"
                :value="opt.value"
              />
            </el-select>
            <el-select
              v-model="annEnabled"
              class="filter-select"
              placeholder="全部状态"
              @change="onAnnFilterChange"
            >
              <el-option
                v-for="opt in ANN_ENABLED_FILTER_OPTIONS"
                :key="`ann-enabled-${opt.value}`"
                :label="opt.label"
                :value="opt.value"
              />
            </el-select>
            <el-input
              v-model="annKeyword"
              class="filter-input"
              placeholder="搜索公告标题"
              clearable
              @keyup.enter="onAnnSearch"
              @clear="onAnnSearch"
            />
            <el-button type="primary" @click="onAnnSearch">搜索</el-button>
            <el-button @click="onAnnReset">重置</el-button>
            <el-button type="primary" plain class="filter-create-btn" @click="openCreateAnnDialog">
              新建公告
            </el-button>
          </div>

          <el-table v-loading="annLoading" :data="annItems" row-key="id" class="data-table">
            <el-table-column prop="title" label="标题" min-width="190" show-overflow-tooltip>
              <template #default="{ row }">
                <span class="cell-primary">{{ displayText(row.title) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="类型" width="80" align="center">
              <template #default="{ row }">
                <el-tag :type="announcementTypeMeta(row.type).type" effect="light">
                  {{ announcementTypeMeta(row.type).label }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column label="状态" width="90" align="center">
              <template #default="{ row }">
                <el-tag :type="announcementStatusMeta(row.enabled).type" effect="light">
                  {{ announcementStatusMeta(row.enabled).label }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="sortOrder" label="排序" width="72" align="center">
              <template #default="{ row }">
                <span class="zpy-num">{{ displayText(row.sortOrder) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="有效期" min-width="160">
              <template #default="{ row }">
                <template v-if="row.startAt || row.endAt">
                  <div class="cell-time zpy-num">
                    {{ row.startAt ? formatDateTime(row.startAt) : '立即生效' }}
                  </div>
                  <div class="cell-sub zpy-num">
                    至 {{ row.endAt ? formatDateTime(row.endAt) : '长期' }}
                  </div>
                </template>
                <span v-else class="muted-text">长期有效</span>
              </template>
            </el-table-column>
            <el-table-column prop="updatedAt" label="更新时间" min-width="148">
              <template #default="{ row }">
                <span class="cell-time zpy-num">{{ formatDateTime(row.updatedAt) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="190" align="center" fixed="right">
              <template #default="{ row }">
                <div class="action-cell">
                  <el-button link type="primary" @click="openEditAnnDialog(row)">编辑</el-button>
                  <el-button
                    link
                    :type="row.enabled ? 'warning' : 'success'"
                    :loading="annActingId === row.id"
                    :disabled="annActingId !== null && annActingId !== row.id"
                    @click="onToggleAnnouncement(row)"
                  >
                    {{ row.enabled ? '下线' : '发布' }}
                  </el-button>
                  <el-button
                    link
                    type="danger"
                    :loading="annDeletingId === row.id"
                    :disabled="annDeletingId !== null && annDeletingId !== row.id"
                    @click="onDeleteAnnouncement(row)"
                  >
                    删除
                  </el-button>
                </div>
              </template>
            </el-table-column>
            <template #empty>
              <ZpyEmpty :description="annEmptyText" compact />
            </template>
          </el-table>

          <div class="pagination-wrap">
            <el-pagination
              v-model:current-page="annPage"
              :page-size="PAGE_SIZE"
              :total="annTotal"
              layout="total, prev, pager, next, jumper"
              @current-change="onAnnPageChange"
            />
          </div>
        </el-tab-pane>

        <!-- Tab 3：风控规则 -->
        <el-tab-pane label="风控规则" name="risk">
          <div class="risk-layout">
            <section class="risk-card">
              <div class="panel-head">
                <div>
                  <h3 class="panel-title">规则配置</h3>
                  <p class="panel-sub">
                    控制本地敏感词检测是否生效，以及命中高风险词时是否拦截职位提交
                  </p>
                </div>
                <el-button
                  type="primary"
                  :loading="riskSaving"
                  :disabled="!riskSynced || riskSaving"
                  @click="onSaveRiskConfig"
                >
                  保存规则
                </el-button>
              </div>
              <div v-loading="riskLoading" class="risk-config-body">
                <ZpyEmpty
                  v-if="riskError && !riskSynced"
                  title="规则配置加载失败"
                  :description="riskError"
                  compact
                >
                  <el-button type="primary" @click="loadRiskConfig">重试</el-button>
                </ZpyEmpty>
                <template v-else>
                  <div class="risk-switch-row">
                    <div class="risk-switch-text">
                      <div class="risk-switch-label">启用本地敏感词检测</div>
                      <div class="risk-switch-desc">
                        职位提交发布时，对标题与描述执行本地敏感词库匹配
                      </div>
                    </div>
                    <el-switch
                      v-model="riskConfig.sensitiveEnabled"
                      :disabled="!riskSynced || riskSaving"
                    />
                  </div>
                  <div class="risk-switch-row">
                    <div class="risk-switch-text">
                      <div class="risk-switch-label">命中高风险敏感词禁止提交</div>
                      <div class="risk-switch-desc">
                        命中任一高风险敏感词时直接拦截提交（40015），不进入 AI 审核
                      </div>
                    </div>
                    <el-switch
                      v-model="riskConfig.blockOnHigh"
                      :disabled="!riskSynced || riskSaving"
                    />
                  </div>
                  <div v-if="riskConfig.updatedAt" class="risk-updated muted-text zpy-num">
                    最近更新：{{ formatDateTime(riskConfig.updatedAt) }}
                  </div>
                </template>
              </div>
            </section>

            <section class="sensitive-section">
              <div class="panel-head">
                <div>
                  <h3 class="panel-title">敏感词库</h3>
                  <p class="panel-sub">维护平台本地敏感词，支持单条添加、批量添加与启停</p>
                </div>
              </div>

              <div class="filter-bar">
                <el-select
                  v-model="wordLevel"
                  class="filter-select"
                  placeholder="全部等级"
                  @change="onWordFilterChange"
                >
                  <el-option
                    v-for="opt in WORD_LEVEL_FILTER_OPTIONS"
                    :key="`word-level-${opt.value}`"
                    :label="opt.label"
                    :value="opt.value"
                  />
                </el-select>
                <el-select
                  v-model="wordEnabled"
                  class="filter-select"
                  placeholder="全部状态"
                  @change="onWordFilterChange"
                >
                  <el-option
                    v-for="opt in WORD_ENABLED_FILTER_OPTIONS"
                    :key="`word-enabled-${opt.value}`"
                    :label="opt.label"
                    :value="opt.value"
                  />
                </el-select>
                <el-input
                  v-model="wordKeyword"
                  class="filter-input"
                  placeholder="搜索敏感词"
                  clearable
                  @keyup.enter="onWordSearch"
                  @clear="onWordSearch"
                />
                <el-button type="primary" @click="onWordSearch">搜索</el-button>
                <el-button @click="onWordReset">重置</el-button>
                <el-button plain @click="openBatchDialog">批量添加</el-button>
                <el-button type="primary" @click="openCreateWordDialog">添加敏感词</el-button>
              </div>

              <el-table v-loading="wordLoading" :data="words" row-key="id" class="data-table">
                <el-table-column prop="word" label="敏感词" min-width="150">
                  <template #default="{ row }">
                    <span class="cell-primary">{{ displayText(row.word) }}</span>
                  </template>
                </el-table-column>
                <el-table-column prop="category" label="分类" min-width="110">
                  <template #default="{ row }">
                    {{ displayText(row.category) }}
                  </template>
                </el-table-column>
                <el-table-column label="风险等级" width="96" align="center">
                  <template #default="{ row }">
                    <el-tag :type="riskLevelMeta(row.level).type" effect="light">
                      {{ riskLevelMeta(row.level).label }}
                    </el-tag>
                  </template>
                </el-table-column>
                <el-table-column label="启用" width="90" align="center">
                  <template #default="{ row }">
                    <el-switch
                      :model-value="row.enabled"
                      :loading="wordTogglingId === row.id"
                      :disabled="wordTogglingId !== null && wordTogglingId !== row.id"
                      @change="(val: string | number | boolean) => onToggleWord(row, val)"
                    />
                  </template>
                </el-table-column>
                <el-table-column prop="createdAt" label="创建时间" min-width="148">
                  <template #default="{ row }">
                    <span class="cell-time zpy-num">{{ formatDateTime(row.createdAt) }}</span>
                  </template>
                </el-table-column>
                <el-table-column label="操作" width="130" align="center" fixed="right">
                  <template #default="{ row }">
                    <div class="action-cell">
                      <el-button link type="primary" @click="openEditWordDialog(row)">
                        编辑
                      </el-button>
                      <el-button
                        link
                        type="danger"
                        :loading="wordDeletingId === row.id"
                        :disabled="wordDeletingId !== null && wordDeletingId !== row.id"
                        @click="onDeleteWord(row)"
                      >
                        删除
                      </el-button>
                    </div>
                  </template>
                </el-table-column>
                <template #empty>
                  <ZpyEmpty :description="wordEmptyText" compact />
                </template>
              </el-table>

              <div class="pagination-wrap">
                <el-pagination
                  v-model:current-page="wordPage"
                  :page-size="PAGE_SIZE"
                  :total="wordTotal"
                  layout="total, prev, pager, next, jumper"
                  @current-change="onWordPageChange"
                />
              </div>
            </section>
          </div>
        </el-tab-pane>

        <!-- Tab 4：渠道分发（M8 §5.2） -->
        <el-tab-pane label="渠道分发" name="channels">
          <div class="filter-bar">
            <span class="channel-tip muted-text">
              职位发布 / 下线时自动向已启用渠道的 Webhook 推送事件（HMAC-SHA256 签名），并记录分发与回传数据
            </span>
            <el-button type="primary" class="filter-create-btn" @click="openCreateChannelDialog">
              新建渠道
            </el-button>
          </div>

          <el-alert
            v-if="channelTestResult"
            class="channel-test-alert"
            :type="channelTestResult.success ? 'success' : 'error'"
            :title="
              channelTestResult.success
                ? `渠道「${channelTestResult.name}」测试推送成功（HTTP ${channelTestResult.httpStatus}）`
                : `渠道「${channelTestResult.name}」测试推送失败（HTTP ${channelTestResult.httpStatus}）${
                    channelTestResult.error ? `：${channelTestResult.error}` : ''
                  }`
            "
            show-icon
            @close="channelTestResult = null"
          />

          <el-table v-loading="channelLoading" :data="channels" row-key="id" class="data-table">
            <el-table-column prop="name" label="名称" min-width="140" show-overflow-tooltip>
              <template #default="{ row }">
                <span class="cell-primary">{{ displayText(row.name) }}</span>
              </template>
            </el-table-column>
            <el-table-column
              prop="webhookUrl"
              label="Webhook 地址"
              min-width="220"
              show-overflow-tooltip
            >
              <template #default="{ row }">
                <span class="cell-code">{{ displayText(row.webhookUrl) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="启用" width="84" align="center">
              <template #default="{ row }">
                <el-switch
                  :model-value="row.enabled"
                  :loading="channelTogglingId === row.id"
                  :disabled="channelTogglingId !== null && channelTogglingId !== row.id"
                  @change="(val: string | number | boolean) => onToggleChannel(row, val)"
                />
              </template>
            </el-table-column>
            <el-table-column label="分发成功" width="88" align="center">
              <template #default="{ row }">
                <span
                  class="zpy-num channel-stat"
                  :class="{ 'channel-stat--success': channelStat(row, 'success') > 0 }"
                >
                  {{ formatNumber(channelStat(row, 'success')) }}
                </span>
              </template>
            </el-table-column>
            <el-table-column label="分发失败" width="88" align="center">
              <template #default="{ row }">
                <span
                  class="zpy-num channel-stat"
                  :class="{ 'channel-stat--failed': channelStat(row, 'failed') > 0 }"
                >
                  {{ formatNumber(channelStat(row, 'failed')) }}
                </span>
              </template>
            </el-table-column>
            <el-table-column label="回传数" width="80" align="center">
              <template #default="{ row }">
                <span class="zpy-num">{{ formatNumber(channelStat(row, 'callbacks')) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="250" align="center" fixed="right">
              <template #default="{ row }">
                <div class="action-cell">
                  <el-button
                    link
                    type="primary"
                    :loading="channelTestingId === row.id"
                    :disabled="channelTestingId !== null && channelTestingId !== row.id"
                    @click="onTestChannel(row)"
                  >
                    测试推送
                  </el-button>
                  <el-button link type="primary" @click="openChannelEvents(row)">事件</el-button>
                  <el-button link type="primary" @click="openEditChannelDialog(row)">编辑</el-button>
                  <el-button
                    link
                    type="danger"
                    :loading="channelDeletingId === row.id"
                    :disabled="channelDeletingId !== null && channelDeletingId !== row.id"
                    @click="onDeleteChannel(row)"
                  >
                    删除
                  </el-button>
                </div>
              </template>
            </el-table-column>
            <template #empty>
              <ZpyEmpty :description="channelEmptyText" compact />
            </template>
          </el-table>
        </el-tab-pane>
      </el-tabs>
    </section>

    <!-- 字典项对话框 -->
    <el-dialog
      v-model="dictDialogVisible"
      :title="dictDialogTitle"
      width="460px"
      append-to-body
      :close-on-click-modal="false"
      :close-on-press-escape="!dictSubmitting"
      :show-close="!dictSubmitting"
    >
      <div class="dialog-target">类型：{{ currentDictTypeName || '-' }}</div>
      <el-form
        ref="dictFormRef"
        :model="dictForm"
        :rules="dictRules"
        label-width="72px"
        @submit.prevent
      >
        <el-form-item label="名称" prop="label">
          <el-input
            v-model="dictForm.label"
            maxlength="50"
            show-word-limit
            placeholder="请输入字典项名称"
          />
        </el-form-item>
        <el-form-item label="排序" prop="sortOrder">
          <el-input-number
            v-model="dictForm.sortOrder"
            class="form-control"
            :min="0"
            :max="99999"
            :precision="0"
            controls-position="right"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="dictSubmitting" @click="dictDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="dictSubmitting" @click="submitDict">
          {{ dictDialogMode === 'create' ? '添加' : '保存' }}
        </el-button>
      </template>
    </el-dialog>

    <!-- 新建 / 编辑公告对话框 -->
    <el-dialog
      v-model="annDialogVisible"
      :title="annDialogTitle"
      width="600px"
      append-to-body
      :close-on-click-modal="false"
      :close-on-press-escape="!annSubmitting"
      :show-close="!annSubmitting"
    >
      <el-form
        ref="annFormRef"
        :model="annForm"
        :rules="annRules"
        label-width="96px"
        @submit.prevent
      >
        <el-form-item label="标题" prop="title">
          <el-input
            v-model="annForm.title"
            maxlength="100"
            show-word-limit
            placeholder="请输入公告标题"
          />
        </el-form-item>
        <el-form-item label="类型" prop="type">
          <el-radio-group v-model="annForm.type">
            <el-radio value="NOTICE">公告</el-radio>
            <el-radio value="BANNER">横幅</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="内容" prop="content">
          <el-input
            v-model="annForm.content"
            type="textarea"
            :rows="4"
            maxlength="2000"
            show-word-limit
            placeholder="请输入公告正文内容"
          />
        </el-form-item>
        <el-form-item label="链接" prop="linkUrl">
          <el-input
            v-model="annForm.linkUrl"
            maxlength="300"
            placeholder="选填，需以 http://、https:// 或 / 开头"
          />
        </el-form-item>
        <el-form-item label="排序" prop="sortOrder">
          <el-input-number
            v-model="annForm.sortOrder"
            class="form-control"
            :min="0"
            :max="99999"
            :precision="0"
            controls-position="right"
          />
        </el-form-item>
        <el-form-item label="生效开始" prop="startAt">
          <el-date-picker
            v-model="annForm.startAt"
            class="form-control"
            type="datetime"
            value-format="YYYY-MM-DD HH:mm:ss"
            placeholder="选填，不填表示立即生效"
            :clearable="!annSubmitting"
            @change="onAnnStartAtChange"
          />
        </el-form-item>
        <el-form-item label="生效结束" prop="endAt">
          <el-date-picker
            v-model="annForm.endAt"
            class="form-control"
            type="datetime"
            value-format="YYYY-MM-DD HH:mm:ss"
            placeholder="选填，不填表示长期有效"
            :clearable="!annSubmitting"
          />
        </el-form-item>
        <p v-if="annDialogMode === 'create'" class="form-hint">
          新建公告默认为草稿（不对外展示），保存后可在列表中点击「发布」上线。
        </p>
      </el-form>
      <template #footer>
        <el-button :disabled="annSubmitting" @click="annDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="annSubmitting" @click="submitAnnouncement">
          {{ annDialogMode === 'create' ? '创建' : '保存' }}
        </el-button>
      </template>
    </el-dialog>

    <!-- 添加 / 编辑敏感词对话框 -->
    <el-dialog
      v-model="wordDialogVisible"
      :title="wordDialogTitle"
      width="480px"
      append-to-body
      :close-on-click-modal="false"
      :close-on-press-escape="!wordSubmitting"
      :show-close="!wordSubmitting"
    >
      <el-form
        ref="wordFormRef"
        :model="wordForm"
        :rules="wordRules"
        label-width="88px"
        @submit.prevent
      >
        <el-form-item label="敏感词" prop="word">
          <el-input
            v-model="wordForm.word"
            maxlength="50"
            show-word-limit
            placeholder="请输入敏感词（不区分大小写匹配）"
          />
        </el-form-item>
        <el-form-item label="分类" prop="category">
          <el-select v-model="wordForm.category" class="form-control" placeholder="请选择分类">
            <el-option
              v-for="category in SENSITIVE_CATEGORY_OPTIONS"
              :key="`category-${category}`"
              :label="category"
              :value="category"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="风险等级" prop="level">
          <el-select v-model="wordForm.level" class="form-control" placeholder="请选择风险等级">
            <el-option
              v-for="opt in SENSITIVE_LEVEL_OPTIONS"
              :key="`level-${opt.value}`"
              :label="opt.label"
              :value="opt.value"
            />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="wordSubmitting" @click="wordDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="wordSubmitting" @click="submitWord">
          {{ wordDialogMode === 'create' ? '添加' : '保存' }}
        </el-button>
      </template>
    </el-dialog>

    <!-- 批量添加敏感词对话框 -->
    <el-dialog
      v-model="batchDialogVisible"
      title="批量添加敏感词"
      width="520px"
      append-to-body
      :close-on-click-modal="false"
      :close-on-press-escape="!batchSubmitting"
      :show-close="!batchSubmitting"
    >
      <el-form label-width="88px" @submit.prevent>
        <el-form-item label="敏感词列表">
          <el-input
            v-model="batchForm.text"
            type="textarea"
            :rows="6"
            placeholder="每行一个敏感词，单次最多 200 个；空白行自动忽略，已存在的词将被跳过"
          />
        </el-form-item>
        <el-form-item label="分类">
          <el-select v-model="batchForm.category" class="form-control" placeholder="请选择分类">
            <el-option
              v-for="category in SENSITIVE_CATEGORY_OPTIONS"
              :key="`batch-category-${category}`"
              :label="category"
              :value="category"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="风险等级">
          <el-select v-model="batchForm.level" class="form-control" placeholder="请选择风险等级">
            <el-option
              v-for="opt in SENSITIVE_LEVEL_OPTIONS"
              :key="`batch-level-${opt.value}`"
              :label="opt.label"
              :value="opt.value"
            />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="batchSubmitting" @click="batchDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="batchSubmitting" @click="submitBatchWords">
          批量添加
        </el-button>
      </template>
    </el-dialog>

    <!-- 新建 / 编辑渠道对话框（M8 §12.1） -->
    <el-dialog
      v-model="channelDialogVisible"
      :title="channelDialogTitle"
      width="540px"
      append-to-body
      :close-on-click-modal="false"
      :close-on-press-escape="!channelSubmitting"
      :show-close="!channelSubmitting"
    >
      <el-form
        ref="channelFormRef"
        :model="channelForm"
        :rules="channelRules"
        label-width="104px"
        @submit.prevent
      >
        <el-form-item label="渠道名称" prop="name">
          <el-input
            v-model="channelForm.name"
            :maxlength="CHANNEL_NAME_MAX"
            show-word-limit
            placeholder="请输入渠道名称（1-50 字）"
          />
        </el-form-item>
        <el-form-item label="Webhook 地址" prop="webhookUrl">
          <el-input
            v-model="channelForm.webhookUrl"
            :maxlength="CHANNEL_URL_MAX"
            placeholder="https://example.com/webhook（需以 http:// 或 https:// 开头）"
          />
        </el-form-item>
        <el-form-item label="签名密钥" prop="secret">
          <el-input
            v-model="channelForm.secret"
            type="password"
            show-password
            :maxlength="CHANNEL_SECRET_MAX"
            autocomplete="new-password"
            :placeholder="
              channelDialogMode === 'edit'
                ? '留空表示不修改签名密钥'
                : '请输入 8-64 位签名密钥（用于 HMAC-SHA256 签名）'
            "
          />
        </el-form-item>
        <el-form-item label="启用">
          <el-switch v-model="channelForm.enabled" />
        </el-form-item>
        <p v-if="channelDialogMode === 'edit'" class="form-hint">
          编辑时签名密钥留空表示不修改；如需更换请输入 8-64 位新密钥。
        </p>
      </el-form>
      <template #footer>
        <el-button :disabled="channelSubmitting" @click="channelDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="channelSubmitting" @click="submitChannel">
          {{ channelDialogMode === 'create' ? '创建' : '保存' }}
        </el-button>
      </template>
    </el-dialog>

    <!-- 渠道事件抽屉（分发 + 回传合并分页） -->
    <el-drawer
      v-model="channelEventsVisible"
      :title="channelEventsTitle"
      size="820px"
      @closed="onEventsClosed"
    >
      <div class="filter-bar">
        <span class="channel-tip muted-text">
          分发（发布 / 下线 / 连通测试）与回传（浏览 / 投递 / 点击）记录，按时间倒序
        </span>
        <el-button class="filter-create-btn" :loading="eventLoading" @click="onEventRefresh">
          刷新
        </el-button>
      </div>

      <el-table
        v-loading="eventLoading"
        :data="eventItems"
        :row-key="eventRowKey"
        class="data-table"
      >
        <el-table-column label="类型" width="80" align="center">
          <template #default="{ row }">
            <el-tag :type="channelEventKindMeta(row.kind).type" effect="light">
              {{ channelEventKindMeta(row.kind).label }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="事件" width="108">
          <template #default="{ row }">
            <span class="cell-primary">{{ channelEventLabel(row.event) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="职位 ID" width="86" align="center">
          <template #default="{ row }">
            <span class="zpy-num">{{ eventJobIdText(row.jobId) }}</span>
          </template>
        </el-table-column>
        <el-table-column label="状态 / HTTP" min-width="132">
          <template #default="{ row }">
            <template v-if="row.status">
              <el-tag :type="channelEventStatusMeta(row.status).type" effect="light">
                {{ channelEventStatusMeta(row.status).label }}
              </el-tag>
              <span
                v-if="row.httpStatus !== null && row.httpStatus !== undefined"
                class="event-http zpy-num"
              >
                HTTP {{ row.httpStatus }}
              </span>
            </template>
            <span v-else class="muted-text">-</span>
          </template>
        </el-table-column>
        <el-table-column prop="createdAt" label="时间" width="148">
          <template #default="{ row }">
            <span class="cell-time zpy-num">{{ formatDateTime(row.createdAt) }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="detail" label="详情" min-width="150" show-overflow-tooltip>
          <template #default="{ row }">
            {{ displayText(row.detail) }}
          </template>
        </el-table-column>
        <template #empty>
          <ZpyEmpty :description="eventEmptyText" compact />
        </template>
      </el-table>

      <div class="pagination-wrap">
        <el-pagination
          v-model:current-page="eventPage"
          :page-size="PAGE_SIZE"
          :total="eventTotal"
          layout="total, prev, pager, next, jumper"
          @current-change="onEventPageChange"
        />
      </div>
    </el-drawer>
  </div>
</template>

<style scoped>
.filter-select {
  width: 140px;
}

.filter-input {
  width: 200px;
}

.filter-create-btn {
  margin-left: auto;
}

.data-table {
  width: 100%;
}

.action-cell {
  display: inline-flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: center;
  gap: 10px;
}

.action-cell .el-button + .el-button {
  margin-left: 0;
}

/* 数据字典 */
.dict-layout {
  display: grid;
  grid-template-columns: 216px minmax(0, 1fr);
  gap: 16px;
  align-items: start;
}

.dict-types {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding: 8px;
  background-color: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.dict-type-item {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 2px;
  width: 100%;
  padding: 10px 12px;
  font-family: inherit;
  font-size: 13px;
  color: var(--zpy-ink-2);
  text-align: left;
  cursor: pointer;
  background: transparent;
  border: none;
  border-radius: 8px;
  transition: background-color var(--zpy-dur-fast) var(--zpy-ease),
    color var(--zpy-dur-fast) var(--zpy-ease);
}

.dict-type-item:hover {
  color: var(--zpy-ink);
  background-color: var(--zpy-surface);
}

.dict-type-item.is-active {
  color: var(--zpy-accent);
  background-color: var(--zpy-accent-soft);
}

.dict-type-name {
  font-weight: 500;
}

.dict-type-meta {
  font-size: 11px;
  color: var(--zpy-ink-3);
}

.dict-type-item.is-active .dict-type-meta {
  color: var(--zpy-accent);
  opacity: 0.85;
}

.dict-types-empty {
  padding: 12px;
}

.dict-content {
  min-width: 0;
}

.dict-toolbar {
  justify-content: space-between;
}

.dict-current-title {
  font-size: 13px;
  color: var(--zpy-ink-2);
}

/* 风控规则 */
.risk-layout {
  display: flex;
  flex-direction: column;
  gap: 20px;
}

.risk-card {
  padding: 16px 20px;
  background-color: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.risk-card .panel-head {
  margin-bottom: 12px;
}

.risk-config-body {
  display: flex;
  flex-direction: column;
  gap: 12px;
  min-height: 80px;
}

.risk-switch-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 12px 14px;
  background-color: var(--zpy-surface);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
}

.risk-switch-text {
  min-width: 0;
}

.risk-switch-label {
  font-size: 13px;
  font-weight: 500;
  color: var(--zpy-ink);
}

.risk-switch-desc {
  margin-top: 2px;
  font-size: 12px;
  line-height: 1.5;
  color: var(--zpy-ink-3);
}

.risk-updated {
  font-size: 12px;
}

.sensitive-section {
  min-width: 0;
}

.sensitive-section .panel-head {
  margin-bottom: 12px;
}

/* 对话框 */
.dialog-target {
  margin-bottom: 16px;
  font-size: 13px;
  line-height: 1.6;
  color: var(--zpy-ink-2);
  word-break: break-word;
}

.form-control {
  width: 100%;
}

.form-hint {
  margin: 4px 0 0;
  font-size: 12px;
  line-height: 1.5;
  color: var(--zpy-ink-3);
}

/* 渠道分发 */
.channel-tip {
  flex: 1;
  min-width: 200px;
  line-height: 1.5;
}

.channel-stat--success {
  color: var(--zpy-success);
}

.channel-stat--failed {
  color: var(--zpy-danger);
}

.channel-test-alert {
  margin-bottom: 16px;
}

.event-http {
  margin-left: 6px;
  font-size: 12px;
  color: var(--zpy-ink-2);
}

@media (max-width: 960px) {
  .dict-layout {
    grid-template-columns: 1fr;
  }
}
</style>
