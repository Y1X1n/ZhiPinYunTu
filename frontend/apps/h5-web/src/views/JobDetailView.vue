<script setup lang="ts">
import { computed, nextTick, onMounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { showToast } from 'vant';
import { ApiError, getToken } from '@zpy/shared';
import {
  applyForJob,
  favoriteJob,
  getJobDetail,
  getMyFavorites,
  getMyResumes,
  reportJob,
  unfavoriteJob,
} from '../api';
import type { JobDetail, Resume } from '../api';
import ZpyEmpty from '../components/ZpyEmpty.vue';
import { JOB_REPORT_REASONS } from '../utils/constants';
import { formatDateTime, formatSalary, formatWorkType, formatWeight, getErrorMessage, toText } from '../utils/format';
import { goBackOr } from '../utils/navigation';
import { getResumeId, pickDefaultResume } from '../utils/resume';

/**
 * 职位详情（`/h5/jobs/:id`）：
 * - GET /api/job/jobs/{id}：标题、薪资、标签、公司卡片、招聘人数、职位描述（保留换行）、岗位画像；
 * - 底部固定「投递简历」：弹出 ActionSheet 选择本人简历（GET /api/resume/resumes/mine，默认选中默认简历；
 *   无简历 → 提示并跳 `/h5/resume`）→ 确认 → POST /api/application/applications {jobId, resumeId}
 *   → 成功 toast + replace `/h5/applications`；失败展示 ApiError.message（40001 已投递过、40002 已下线等）；
 * - 职位不存在（40010）/ 已下线（40002）展示空态；
 * - 收藏职位（M4_CONTRACTS §1、§5.1）：进入详情后用 GET /api/job/favorites/mine?page=1&pageSize=100
 *   判断当前职位是否已收藏（失败忽略，按未收藏展示）；点击「收藏 / 已收藏」→ POST / DELETE
 *   /api/job/jobs/{id}/favorite → 成功切换态并 toast「已收藏 / 已取消收藏」，失败 toast ApiError.message；
 * - 举报职位（M3_CONTRACTS §3、§6.1）：职位详情加载成功且有登录 token 时展示「举报该职位」按钮 →
 *   底部弹层选择举报原因（默认第一项）+ 补充说明（选填，≤200 字）→ POST /api/job/jobs/{id}/report
 *   {reason, detail} → 成功 toast「举报已提交，平台将尽快核实」并关闭弹层；失败 toast 后端 message；
 * - 分享职位（CHN-03，M8_CONTRACTS §12.3）：「分享」入口 → 底部弹层：
 *   分享链接 `${location.origin}/h5/jobs/${id}` + 「复制链接」（clipboard 失败降级 execCommand / 提示手动复制）；
 *   「生成分享海报」→ 750×1000 canvas 绘制（暖纸底 #f5f2eb、墨蓝 #2946c4 点缀、品牌「智聘云图」、
 *   自动换行的职位标题、薪资、公司名、城市 · 经验 · 学历、前 5 个标签、底部链接文案与完整 URL）→
 *   toDataURL 展示预览 `<img>` + 「保存海报」下载 `zhipin-job-{id}.png`；关闭弹层释放海报状态。
 */
const JOB_GONE_CODES = [40002, 40010];
const DEFAULT_REPORT_REASON = JOB_REPORT_REASONS[0] ?? '';
/** 进入详情时用于判断「是否已收藏」的拉取条数（契约建议 pageSize=100） */
const FAVORITE_CHECK_PAGE_SIZE = 100;

const route = useRoute();
const router = useRouter();

const loading = ref(true);
const loadError = ref('');
const gone = ref(false);
const job = ref<JobDetail | null>(null);

const resumesLoading = ref(false);
const resumeSheetVisible = ref(false);
const resumes = ref<Resume[]>([]);
const selectedResumeId = ref('');
const applying = ref(false);

const reportVisible = ref(false);
const reportReason = ref(DEFAULT_REPORT_REASON);
const reportDetail = ref('');
const reportSubmitting = ref(false);

/** 收藏态：进入详情时查询一次（失败按未收藏展示），点击收藏/取消收藏后更新 */
const favorited = ref(false);
const favoriteToggling = ref(false);
/** 用户本次进入详情后是否已操作过收藏（避免迟到的初始查询覆盖用户操作） */
let favoriteTouched = false;

const jobIdParam = computed(() => String(route.params.id ?? ''));

/** 当前职位 id（优先详情数据，其次路由参数） */
const currentJobId = computed(() => {
  const id = job.value?.id;
  return id === null || id === undefined ? jobIdParam.value : String(id);
});

/** 举报入口：仅在职位数据存在且本地有登录 token 时展示（页面本身已由路由守卫要求登录） */
const canReport = computed(() => Boolean(job.value) && !gone.value && Boolean(getToken()));

/** 收藏入口：与举报入口同条件（职位存在且已登录） */
const canFavorite = computed(() => Boolean(job.value) && !gone.value && Boolean(getToken()));

/** 分享入口：职位数据存在且未下线即可分享 */
const canShare = computed(() => Boolean(job.value) && !gone.value);

const salaryText = computed(() =>
  job.value
    ? formatSalary(job.value.salaryMin, job.value.salaryMax, job.value.salaryNegotiable)
    : '',
);

const metaTags = computed(() => {
  const current = job.value;
  if (!current) {
    return [];
  }
  return [
    toText(current.city),
    toText(current.experience),
    toText(current.education),
    formatWorkType(current.workType),
  ].filter((tag) => tag.length > 0);
});

const profile = computed(() => job.value?.profile ?? null);

const profileSkills = computed(() =>
  (profile.value?.skills ?? []).map((skill) => toText(skill)).filter((skill) => skill.length > 0),
);

const profileDimensions = computed(() =>
  (profile.value?.dimensions ?? []).filter(
    (dimension) => dimension && toText(dimension.name).length > 0,
  ),
);

const profileSummary = computed(() => toText(profile.value?.summary));

const hasProfile = computed(
  () =>
    profileSkills.value.length > 0 ||
    profileDimensions.value.length > 0 ||
    profileSummary.value.length > 0,
);

const companyId = computed(() => {
  const id = job.value?.companyId;
  if (id === null || id === undefined) {
    return '';
  }
  return String(id);
});

async function loadJob(): Promise<void> {
  loading.value = true;
  loadError.value = '';
  gone.value = false;
  favorited.value = false;
  favoriteTouched = false;
  try {
    job.value = await getJobDetail(jobIdParam.value);
    void loadFavoriteState(currentJobId.value);
  } catch (err) {
    job.value = null;
    if (err instanceof ApiError && JOB_GONE_CODES.includes(err.code)) {
      gone.value = true;
    } else {
      loadError.value = getErrorMessage(err, '职位加载失败，请稍后重试');
      showToast(loadError.value);
    }
  } finally {
    loading.value = false;
  }
}

/**
 * 查询当前职位是否已收藏：GET /api/job/favorites/mine?page=1&pageSize=100。
 * 接口失败忽略（按未收藏展示）；若用户已在本页操作过收藏则不再回写，避免覆盖用户操作。
 */
async function loadFavoriteState(jobId: string): Promise<void> {
  if (!jobId) {
    return;
  }
  try {
    const result = await getMyFavorites({ page: 1, pageSize: FAVORITE_CHECK_PAGE_SIZE });
    if (favoriteTouched) {
      return;
    }
    const list = Array.isArray(result?.items) ? result.items : [];
    favorited.value = list.some((item) => String(item.id) === jobId);
  } catch {
    // 收藏状态查询失败：忽略，按未收藏展示
    if (!favoriteTouched) {
      favorited.value = false;
    }
  }
}

async function toggleFavorite(): Promise<void> {
  const current = job.value;
  if (!current || favoriteToggling.value) {
    return;
  }
  const targetId = currentJobId.value;
  if (!targetId) {
    return;
  }
  favoriteToggling.value = true;
  try {
    if (favorited.value) {
      await unfavoriteJob(targetId);
      favorited.value = false;
      favoriteTouched = true;
      showToast('已取消收藏');
    } else {
      await favoriteJob(targetId);
      favorited.value = true;
      favoriteTouched = true;
      showToast('已收藏');
    }
  } catch (err) {
    // 40002 职位已下线 / 40010 职位不存在 等：统一展示后端 message
    showToast(getErrorMessage(err, '操作失败，请稍后重试'));
  } finally {
    favoriteToggling.value = false;
  }
}

function resumeIdOf(resume: Resume): string {
  return getResumeId(resume);
}

function resumeTitle(resume: Resume): string {
  const name = toText(resume.basic?.name) || '未命名简历';
  return resume.isDefault ? `${name}（默认）` : name;
}

function resumeSubtitle(resume: Resume): string {
  const parts: string[] = [];
  const intent = resume.intent;
  const city = toText(intent?.expectedCity);
  const category = toText(intent?.expectedCategory);
  if (city) {
    parts.push(city);
  }
  if (category) {
    parts.push(category);
  }
  if (resume.updatedAt) {
    parts.push(`更新于 ${formatDateTime(resume.updatedAt)}`);
  }
  return parts.join(' · ') || '点击选择此简历';
}

function selectResume(resume: Resume): void {
  const id = resumeIdOf(resume);
  if (id) {
    selectedResumeId.value = id;
  }
}

async function onApplyClick(): Promise<void> {
  if (resumesLoading.value || applying.value) {
    return;
  }
  resumesLoading.value = true;
  try {
    const list = await getMyResumes();
    const valid = (Array.isArray(list) ? list : []).filter((item) => getResumeId(item));
    resumes.value = valid;
    if (valid.length === 0) {
      showToast('请先创建在线简历后再投递');
      await router.push('/h5/resume');
      return;
    }
    const preferred = pickDefaultResume(valid) ?? valid[0];
    selectedResumeId.value = preferred ? resumeIdOf(preferred) : '';
    resumeSheetVisible.value = true;
  } catch (err) {
    showToast(getErrorMessage(err, '获取简历失败，请稍后重试'));
  } finally {
    resumesLoading.value = false;
  }
}

async function confirmApply(): Promise<void> {
  const current = job.value;
  if (!current || applying.value) {
    return;
  }
  const resumeId = selectedResumeId.value;
  if (!resumeId) {
    showToast('请选择一份简历');
    return;
  }
  applying.value = true;
  try {
    await applyForJob({ jobId: current.id ?? jobIdParam.value, resumeId });
    resumeSheetVisible.value = false;
    showToast('投递成功');
    await router.replace('/h5/applications');
  } catch (err) {
    // 40001 已投递过 / 40002 已下线 等：统一展示后端 message
    showToast(getErrorMessage(err, '投递失败，请稍后重试'));
  } finally {
    applying.value = false;
  }
}

function openReport(): void {
  if (!canReport.value) {
    return;
  }
  reportReason.value = DEFAULT_REPORT_REASON;
  reportDetail.value = '';
  reportVisible.value = true;
}

function selectReportReason(reason: string): void {
  reportReason.value = reason;
}

async function submitReport(): Promise<void> {
  const current = job.value;
  if (!current || reportSubmitting.value) {
    return;
  }
  const reason = reportReason.value.trim();
  if (!reason) {
    showToast('请选择举报原因');
    return;
  }
  reportSubmitting.value = true;
  try {
    await reportJob(current.id ?? jobIdParam.value, {
      reason,
      detail: reportDetail.value.trim() || undefined,
    });
    reportVisible.value = false;
    showToast('举报已提交，平台将尽快核实');
  } catch (err) {
    // 40010 职位不存在等：展示后端 message
    showToast(getErrorMessage(err, '举报失败，请稍后重试'));
  } finally {
    reportSubmitting.value = false;
  }
}

function goCompany(): void {
  if (companyId.value) {
    void router.push(`/h5/companies/${companyId.value}`);
  }
}

function goJobs(): void {
  void router.replace('/h5/jobs');
}

function goBack(): void {
  goBackOr(router, '/h5/jobs');
}

/* ============================== 分享职位（CHN-03） ============================== */

const shareVisible = ref(false);
const posterUrl = ref('');
const posterGenerating = ref(false);
const posterCanvasRef = ref<HTMLCanvasElement | null>(null);

/** 分享链接：`${location.origin}/h5/jobs/${id}` */
const shareLink = computed(() => {
  const id = currentJobId.value;
  if (!id || typeof window === 'undefined' || !window.location) {
    return '';
  }
  return `${window.location.origin}/h5/jobs/${id}`;
});

/** 海报标签：优先职位画像 skills，否则回退到职位标签数据；最多 5 个 */
const posterTags = computed(() => {
  if (profileSkills.value.length > 0) {
    return profileSkills.value.slice(0, 5);
  }
  return metaTags.value.slice(0, 5);
});

/** 海报元信息：`城市 · 经验 · 学历` */
const posterMetaText = computed(() => {
  const current = job.value;
  if (!current) {
    return '';
  }
  return [toText(current.city), toText(current.experience), toText(current.education)]
    .filter((item) => item.length > 0)
    .join(' · ');
});

const POSTER_WIDTH = 750;
const POSTER_HEIGHT = 1000;
/** 海报字体：仅使用系统无衬线，不依赖外部字体 */
const POSTER_FONT =
  "'PingFang SC', 'HarmonyOS Sans SC', 'Microsoft YaHei', 'Segoe UI', system-ui, -apple-system, sans-serif";
const POSTER_COLORS = {
  paper: '#f5f2eb',
  surface: '#ffffff',
  accent: '#2946c4',
  accentFaint: 'rgba(41, 70, 196, 0.16)',
  ink: '#1d2129',
  ink2: '#5a6068',
  line: 'rgba(29, 33, 41, 0.10)',
  lineStrong: 'rgba(29, 33, 41, 0.16)',
};

function openShare(): void {
  if (!canShare.value) {
    return;
  }
  posterUrl.value = '';
  posterGenerating.value = false;
  shareVisible.value = true;
}

/** 关闭弹层时释放海报状态（dataURL 预览与生成态） */
function resetShareState(): void {
  posterUrl.value = '';
  posterGenerating.value = false;
}

watch(shareVisible, (visible) => {
  if (!visible) {
    resetShareState();
  }
});

/** 复制失败时的降级方案：隐藏 textarea + document.execCommand('copy') */
function fallbackCopyText(text: string): boolean {
  try {
    const textarea = document.createElement('textarea');
    textarea.value = text;
    textarea.setAttribute('readonly', '');
    textarea.style.position = 'fixed';
    textarea.style.top = '-9999px';
    textarea.style.left = '-9999px';
    textarea.style.opacity = '0';
    document.body.appendChild(textarea);
    textarea.focus();
    textarea.select();
    textarea.setSelectionRange(0, textarea.value.length);
    const ok = document.execCommand('copy');
    document.body.removeChild(textarea);
    return ok;
  } catch {
    return false;
  }
}

async function copyShareLink(): Promise<void> {
  const link = shareLink.value;
  if (!link) {
    return;
  }
  try {
    if (typeof navigator !== 'undefined' && navigator.clipboard?.writeText) {
      await navigator.clipboard.writeText(link);
      showToast('链接已复制');
      return;
    }
    throw new Error('clipboard-unavailable');
  } catch {
    const ok = fallbackCopyText(link);
    showToast(ok ? '链接已复制' : '复制失败，请长按或手动复制链接');
  }
}

function posterFont(weight: number, size: number): string {
  return `${weight} ${size}px ${POSTER_FONT}`;
}

function roundRectPath(
  ctx: CanvasRenderingContext2D,
  x: number,
  y: number,
  width: number,
  height: number,
  radius: number,
): void {
  const r = Math.min(radius, width / 2, height / 2);
  ctx.beginPath();
  ctx.moveTo(x + r, y);
  ctx.lineTo(x + width - r, y);
  ctx.arcTo(x + width, y, x + width, y + r, r);
  ctx.lineTo(x + width, y + height - r);
  ctx.arcTo(x + width, y + height, x + width - r, y + height, r);
  ctx.lineTo(x + r, y + height);
  ctx.arcTo(x, y + height, x, y + height - r, r);
  ctx.lineTo(x, y + r);
  ctx.arcTo(x, y, x + r, y, r);
  ctx.closePath();
}

/** 按测量宽度逐字断行（超出最大行数时末行加省略号） */
function wrapPosterText(
  ctx: CanvasRenderingContext2D,
  text: string,
  maxWidth: number,
  maxLines: number,
): string[] {
  const raw = text.replace(/\s+/g, ' ').trim();
  if (!raw || maxLines <= 0) {
    return [];
  }
  const lines: string[] = [];
  let current = '';
  for (const char of Array.from(raw)) {
    const candidate = current + char;
    if (current && ctx.measureText(candidate).width > maxWidth) {
      lines.push(current);
      current = char;
    } else {
      current = candidate;
    }
  }
  if (current) {
    lines.push(current);
  }
  if (lines.length <= maxLines) {
    return lines;
  }
  const kept = lines.slice(0, maxLines);
  let last = kept[maxLines - 1] ?? '';
  while (last.length > 0 && ctx.measureText(`${last}…`).width > maxWidth) {
    last = last.slice(0, -1);
  }
  kept[maxLines - 1] = `${last}…`;
  return kept;
}

/** 单行截断（超出宽度时末尾加省略号） */
function truncatePosterLine(ctx: CanvasRenderingContext2D, text: string, maxWidth: number): string {
  const raw = text.replace(/\s+/g, ' ').trim();
  if (!raw || ctx.measureText(raw).width <= maxWidth) {
    return raw;
  }
  let result = raw;
  while (result.length > 0 && ctx.measureText(`${result}…`).width > maxWidth) {
    result = result.slice(0, -1);
  }
  return `${result}…`;
}

/** 在 750×1000 canvas 上绘制职位分享海报，返回 PNG dataURL */
function drawPoster(canvas: HTMLCanvasElement): string | null {
  const ctx = canvas.getContext('2d');
  const current = job.value;
  if (!ctx || !current) {
    return null;
  }
  const W = POSTER_WIDTH;
  const H = POSTER_HEIGHT;
  canvas.width = W;
  canvas.height = H;

  // 1. 暖纸底
  ctx.fillStyle = POSTER_COLORS.paper;
  ctx.fillRect(0, 0, W, H);

  // 2. 右上角云图坐标环（淡墨蓝点缀）
  ctx.save();
  ctx.strokeStyle = 'rgba(41, 70, 196, 0.12)';
  ctx.lineWidth = 3;
  ctx.beginPath();
  ctx.arc(W - 78, 92, 76, 0, Math.PI * 2);
  ctx.stroke();
  ctx.strokeStyle = 'rgba(41, 70, 196, 0.22)';
  ctx.lineWidth = 2.5;
  ctx.beginPath();
  ctx.arc(W - 78, 92, 44, 0, Math.PI * 2);
  ctx.stroke();
  ctx.beginPath();
  ctx.moveTo(W - 78 - 92, 92);
  ctx.lineTo(W - 78 + 92, 92);
  ctx.moveTo(W - 78, 0);
  ctx.lineTo(W - 78, 184);
  ctx.stroke();
  ctx.restore();

  // 3. 品牌区：坐标环标记 + 「智聘云图」+ 定位小字
  ctx.save();
  ctx.textBaseline = 'alphabetic';
  ctx.textAlign = 'left';
  ctx.strokeStyle = POSTER_COLORS.accent;
  ctx.lineWidth = 3.5;
  ctx.beginPath();
  ctx.arc(86, 92, 24, 0, Math.PI * 2);
  ctx.stroke();
  ctx.lineWidth = 2.5;
  ctx.beginPath();
  ctx.arc(86, 92, 13, 0, Math.PI * 2);
  ctx.stroke();
  ctx.beginPath();
  ctx.moveTo(86, 62);
  ctx.lineTo(86, 122);
  ctx.moveTo(56, 92);
  ctx.lineTo(116, 92);
  ctx.stroke();
  ctx.fillStyle = POSTER_COLORS.accent;
  ctx.beginPath();
  ctx.arc(86, 92, 4, 0, Math.PI * 2);
  ctx.fill();

  ctx.fillStyle = POSTER_COLORS.ink;
  ctx.font = posterFont(700, 40);
  ctx.fillText('智聘云图', 128, 106);
  ctx.fillStyle = POSTER_COLORS.ink2;
  ctx.font = posterFont(400, 22);
  ctx.fillText('AI 驱动的智能招聘平台', 130, 146);
  ctx.restore();

  // 4. 白色职位卡片
  const cardX = 56;
  const cardY = 196;
  const cardW = W - cardX * 2;
  const cardH = 610;
  ctx.save();
  roundRectPath(ctx, cardX, cardY, cardW, cardH, 28);
  ctx.fillStyle = POSTER_COLORS.surface;
  ctx.fill();
  ctx.strokeStyle = POSTER_COLORS.line;
  ctx.lineWidth = 2;
  ctx.stroke();
  ctx.restore();

  // 卡片左上墨蓝刻度短线
  ctx.save();
  ctx.strokeStyle = POSTER_COLORS.accent;
  ctx.lineWidth = 5;
  ctx.lineCap = 'round';
  ctx.beginPath();
  ctx.moveTo(cardX + 44, cardY + 40);
  ctx.lineTo(cardX + 90, cardY + 40);
  ctx.stroke();
  ctx.restore();

  const innerX = cardX + 44;
  const innerWidth = cardW - 88;
  const rightEdge = innerX + innerWidth;

  ctx.save();
  ctx.textAlign = 'left';
  ctx.textBaseline = 'alphabetic';

  // 5. 职位标题（自动换行，最多 2 行）
  const titleText = toText(current.title) || '职位详情';
  ctx.fillStyle = POSTER_COLORS.ink;
  ctx.font = posterFont(700, 44);
  const titleLines = wrapPosterText(ctx, titleText, innerWidth, 2);
  const titleLineHeight = 58;
  let titleBaseline = cardY + 118;
  for (const line of titleLines) {
    ctx.fillText(line, innerX, titleBaseline);
    titleBaseline += titleLineHeight;
  }
  const lastTitleBaseline = titleBaseline - titleLineHeight;

  // 6. 薪资（面议 / min-maxK 等，沿用现有格式化工具）
  const salaryBaseline = lastTitleBaseline + 76;
  ctx.fillStyle = POSTER_COLORS.accent;
  ctx.font = posterFont(700, 40);
  ctx.fillText(truncatePosterLine(ctx, salaryText.value || '面议', innerWidth), innerX, salaryBaseline);

  // 7. 公司名
  const companyBaseline = salaryBaseline + 62;
  ctx.fillStyle = POSTER_COLORS.ink;
  ctx.font = posterFont(600, 30);
  ctx.fillText(
    truncatePosterLine(ctx, toText(current.companyName) || '企业名称待完善', innerWidth),
    innerX,
    companyBaseline,
  );

  // 8. 城市 · 经验 · 学历
  const metaBaseline = companyBaseline + 44;
  ctx.fillStyle = POSTER_COLORS.ink2;
  ctx.font = posterFont(400, 26);
  ctx.fillText(
    truncatePosterLine(ctx, posterMetaText.value || '职位信息待完善', innerWidth),
    innerX,
    metaBaseline,
  );
  ctx.restore();

  // 9. 前 5 个标签（描边药丸，最多 3 行）
  const tags = posterTags.value.slice(0, 5);
  if (tags.length > 0) {
    const pillHeight = 52;
    const pillGap = 14;
    const pillPaddingX = 22;
    const maxTagBottom = cardY + cardH - 28;
    ctx.save();
    ctx.font = posterFont(500, 24);
    ctx.textBaseline = 'middle';
    ctx.textAlign = 'left';
    let tagX = innerX;
    let tagY = metaBaseline + 34;
    for (const tag of tags) {
      ctx.font = posterFont(500, 24);
      const label = truncatePosterLine(ctx, tag, innerWidth - pillPaddingX * 2);
      if (!label) {
        continue;
      }
      const pillW = Math.min(innerWidth, Math.ceil(ctx.measureText(label).width) + pillPaddingX * 2);
      if (tagX > innerX && tagX + pillW > rightEdge) {
        tagX = innerX;
        tagY += pillHeight + pillGap;
      }
      if (tagY + pillHeight > maxTagBottom) {
        break;
      }
      roundRectPath(ctx, tagX, tagY, pillW, pillHeight, 12);
      ctx.fillStyle = POSTER_COLORS.paper;
      ctx.fill();
      ctx.strokeStyle = POSTER_COLORS.lineStrong;
      ctx.lineWidth = 2;
      ctx.stroke();
      ctx.fillStyle = POSTER_COLORS.ink2;
      ctx.fillText(label, tagX + pillPaddingX, tagY + pillHeight / 2 + 1);
      tagX += pillW + 14;
    }
    ctx.restore();
  }

  // 卡片右下角淡墨蓝坐标环小点缀
  ctx.save();
  ctx.strokeStyle = POSTER_COLORS.accentFaint;
  ctx.lineWidth = 2.5;
  ctx.beginPath();
  ctx.arc(cardX + cardW - 52, cardY + cardH - 52, 26, 0, Math.PI * 2);
  ctx.stroke();
  ctx.beginPath();
  ctx.arc(cardX + cardW - 52, cardY + cardH - 52, 12, 0, Math.PI * 2);
  ctx.stroke();
  ctx.restore();

  // 10. 底部链接引导 + 完整 URL
  ctx.save();
  ctx.textAlign = 'center';
  ctx.textBaseline = 'alphabetic';
  ctx.fillStyle = POSTER_COLORS.ink;
  ctx.font = posterFont(500, 26);
  ctx.fillText('长按/访问链接查看详情', W / 2, 872);
  ctx.fillStyle = POSTER_COLORS.accent;
  ctx.font = posterFont(400, 21);
  const linkLines = wrapPosterText(ctx, shareLink.value, W - 120, 2);
  let linkBaseline = 916;
  for (const line of linkLines) {
    ctx.fillText(line, W / 2, linkBaseline);
    linkBaseline += 34;
  }
  ctx.restore();

  try {
    return canvas.toDataURL('image/png');
  } catch {
    return null;
  }
}

async function generatePoster(): Promise<void> {
  if (posterGenerating.value) {
    return;
  }
  const canvas = posterCanvasRef.value;
  if (!canvas || !job.value) {
    showToast('海报生成失败，请稍后重试');
    return;
  }
  posterGenerating.value = true;
  try {
    // 等待按钮 loading 态完成一次渲染后再执行同步的 canvas 绘制，避免阻塞 UI
    await nextTick();
    const dataUrl = drawPoster(canvas);
    if (!dataUrl) {
      posterUrl.value = '';
      showToast('海报生成失败，请稍后重试');
      return;
    }
    posterUrl.value = dataUrl;
  } catch {
    posterUrl.value = '';
    showToast('海报生成失败，请稍后重试');
  } finally {
    posterGenerating.value = false;
  }
}

/** 保存海报：创建 `<a download="zhipin-job-{id}.png">` 触发下载 */
function savePoster(): void {
  if (!posterUrl.value) {
    return;
  }
  try {
    const link = document.createElement('a');
    link.href = posterUrl.value;
    link.download = `zhipin-job-${currentJobId.value || 'poster'}.png`;
    link.style.display = 'none';
    document.body.appendChild(link);
    link.click();
    document.body.removeChild(link);
    showToast('海报已生成，如未自动保存请长按图片保存');
  } catch {
    showToast('海报保存失败，请长按图片保存');
  }
}

onMounted(() => {
  void loadJob();
});
</script>

<template>
  <div class="page-shell has-action-bar job-detail-page">
    <van-nav-bar title="职位详情" left-arrow safe-area-inset-top @click-left="goBack" />

    <div v-if="loading" class="state-block">
      <van-loading size="24px" vertical>职位加载中…</van-loading>
    </div>

    <ZpyEmpty
      v-else-if="gone"
      description="职位不存在或已下线"
      tip="看看其他在招职位"
      action-text="看看其他职位"
      @action="goJobs"
    />

    <div v-else-if="loadError" class="state-block">
      <p class="error-text">{{ loadError }}</p>
      <van-button class="quiet-btn" size="small" plain type="primary" @click="loadJob">
        重试
      </van-button>
    </div>

    <template v-else-if="job">
      <section class="card job-hero">
        <div class="job-hero-head">
          <h1 class="job-title">{{ job.title }}</h1>
          <span class="job-salary zpy-num">{{ salaryText }}</span>
        </div>
        <div v-if="metaTags.length > 0" class="job-tags">
          <span v-for="tag in metaTags" :key="tag" class="outline-tag">{{ tag }}</span>
        </div>
        <p v-if="job.headcount && job.headcount > 0" class="job-headcount">
          招聘 {{ job.headcount }} 人
        </p>
      </section>

      <section
        class="card company-card"
        :class="{ clickable: Boolean(companyId) }"
        role="button"
        tabindex="0"
        @click="goCompany"
        @keyup.enter="goCompany"
      >
        <div class="company-card-main">
          <p class="company-card-name">{{ toText(job.companyName) || '企业名称待完善' }}</p>
          <p class="company-card-meta">
            {{
              [toText(job.city), companyId ? '查看企业主页' : ''].filter(Boolean).join(' · ') ||
              '企业信息'
            }}
          </p>
        </div>
        <van-icon v-if="companyId" name="arrow" class="company-card-arrow" />
      </section>

      <section class="card job-section">
        <h2 class="section-title">职位描述</h2>
        <p v-if="toText(job.description)" class="job-description">{{ job.description }}</p>
        <p v-else class="muted-text">暂无职位描述</p>
      </section>

      <section v-if="hasProfile" class="card job-section">
        <h2 class="section-title">岗位画像</h2>

        <div v-if="profileSkills.length > 0" class="profile-block">
          <h3 class="profile-label">技能要求</h3>
          <div class="profile-tags">
            <span v-for="skill in profileSkills" :key="skill" class="outline-tag">{{ skill }}</span>
          </div>
        </div>

        <div v-if="profileDimensions.length > 0" class="profile-block">
          <h3 class="profile-label">能力维度</h3>
          <ul class="dimension-list">
            <li
              v-for="(dimension, index) in profileDimensions"
              :key="`${dimension.name}-${index}`"
              class="dimension-item"
            >
              <div class="dimension-head">
                <span class="dimension-name">{{ dimension.name }}</span>
                <span v-if="formatWeight(dimension.weight)" class="dimension-weight">
                  权重 {{ formatWeight(dimension.weight) }}
                </span>
              </div>
              <p v-if="toText(dimension.requirement)" class="dimension-req">
                {{ dimension.requirement }}
              </p>
            </li>
          </ul>
        </div>

        <div v-if="profileSummary" class="profile-block">
          <h3 class="profile-label">画像总结</h3>
          <p class="profile-summary">{{ profileSummary }}</p>
        </div>
      </section>

      <div v-if="canShare" class="job-actions-row">
        <van-button
          size="small"
          plain
          icon="share-o"
          class="job-action-btn job-share-btn"
          @click="openShare"
        >
          分享
        </van-button>
        <van-button
          v-if="canFavorite"
          size="small"
          plain
          class="job-action-btn job-favorite-btn"
          :class="{ 'is-active': favorited }"
          :icon="favorited ? 'star' : 'star-o'"
          :loading="favoriteToggling"
          :disabled="favoriteToggling"
          @click="toggleFavorite"
        >
          {{ favorited ? '已收藏' : '收藏' }}
        </van-button>
        <van-button
          v-if="canReport"
          size="small"
          plain
          class="job-action-btn job-report-btn"
          @click="openReport"
        >
          举报该职位
        </van-button>
      </div>
    </template>

    <div v-if="job && !gone" class="action-bar">
      <van-button
        block
        type="primary"
        :loading="resumesLoading"
        loading-text="加载简历..."
        :disabled="applying"
        @click="onApplyClick"
      >
        投递简历
      </van-button>
    </div>

    <van-action-sheet
      v-model:show="resumeSheetVisible"
      title="选择投递简历"
      cancel-text="取消"
      round
      safe-area-inset-bottom
      :close-on-click-overlay="!applying"
    >
      <div class="resume-sheet">
        <p class="resume-sheet-tip">请选择用于本次投递的简历</p>
        <van-radio-group v-model="selectedResumeId">
          <van-cell-group :border="false">
            <van-cell
              v-for="resume in resumes"
              :key="resumeIdOf(resume)"
              :title="resumeTitle(resume)"
              :label="resumeSubtitle(resume)"
              clickable
              center
              @click="selectResume(resume)"
            >
              <template #right-icon>
                <van-radio :name="resumeIdOf(resume)" icon-size="18px" />
              </template>
            </van-cell>
          </van-cell-group>
        </van-radio-group>
        <div class="resume-sheet-actions">
          <van-button
            block
            type="primary"
            :loading="applying"
            loading-text="投递中..."
            @click="confirmApply"
          >
            确认投递
          </van-button>
        </div>
      </div>
    </van-action-sheet>

    <van-action-sheet
      v-model:show="reportVisible"
      title="举报该职位"
      cancel-text="取消"
      round
      safe-area-inset-bottom
      :close-on-click-overlay="!reportSubmitting"
    >
      <div class="report-sheet">
        <p class="report-sheet-tip">请选择举报原因</p>
        <van-radio-group v-model="reportReason">
          <van-cell-group :border="false">
            <van-cell
              v-for="reason in JOB_REPORT_REASONS"
              :key="reason"
              :title="reason"
              clickable
              center
              @click="selectReportReason(reason)"
            >
              <template #right-icon>
                <van-radio :name="reason" icon-size="18px" />
              </template>
            </van-cell>
          </van-cell-group>
        </van-radio-group>
        <div class="report-detail">
          <van-field
            v-model="reportDetail"
            type="textarea"
            maxlength="200"
            show-word-limit
            :autosize="{ minHeight: 72, maxHeight: 140 }"
            placeholder="可补充具体问题（选填）"
            class="report-detail-field"
          />
        </div>
        <div class="report-sheet-actions">
          <van-button
            block
            type="primary"
            :loading="reportSubmitting"
            loading-text="提交中..."
            :disabled="reportSubmitting"
            @click="submitReport"
          >
            提交举报
          </van-button>
        </div>
      </div>
    </van-action-sheet>

    <van-action-sheet
      v-model:show="shareVisible"
      title="分享职位"
      cancel-text="关闭"
      round
      safe-area-inset-bottom
    >
      <div class="share-sheet">
        <div class="share-link-box">
          <p class="share-link-label">职位链接</p>
          <p class="share-link-url">{{ shareLink }}</p>
          <van-button
            class="share-copy-btn"
            size="small"
            plain
            type="primary"
            icon="link-o"
            @click="copyShareLink"
          >
            复制链接
          </van-button>
        </div>

        <div class="share-poster-block">
          <van-button
            block
            type="primary"
            class="share-poster-btn"
            :loading="posterGenerating"
            loading-text="海报生成中..."
            :disabled="posterGenerating"
            @click="generatePoster"
          >
            生成分享海报
          </van-button>

          <div v-if="posterUrl" class="share-poster-preview-box">
            <img :src="posterUrl" alt="分享海报预览" class="share-poster-preview" />
            <van-button
              block
              plain
              type="primary"
              class="share-save-btn"
              icon="down"
              @click="savePoster"
            >
              保存海报
            </van-button>
          </div>
        </div>
      </div>
    </van-action-sheet>

    <!-- 海报离屏画布（750×1000，仅用于绘制后 toDataURL，不直接展示） -->
    <canvas
      ref="posterCanvasRef"
      class="share-poster-canvas"
      width="750"
      height="1000"
      aria-hidden="true"
    ></canvas>
  </div>
</template>

<style scoped>
.job-detail-page {
  padding-bottom: 88px;
}

.job-hero-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
}

.job-title {
  flex: 1;
  min-width: 0;
  margin: 0;
  font-size: 20px;
  font-weight: 600;
  line-height: 1.4;
  color: var(--zpy-ink);
  word-break: break-word;
}

.job-salary {
  flex-shrink: 0;
  font-size: 18px;
  font-weight: 600;
  line-height: 1.5;
  color: var(--zpy-accent);
  text-align: right;
}

.job-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 12px;
}

.job-headcount {
  margin: 12px 0 0;
  font-size: 13px;
  color: var(--zpy-ink-2);
}

.company-card {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}

.company-card.clickable {
  cursor: pointer;
  transition:
    background-color var(--zpy-dur-fast) var(--zpy-ease),
    border-color var(--zpy-dur-fast) var(--zpy-ease);
}

@media (hover: hover) {
  .company-card.clickable:hover {
    background-color: var(--zpy-surface-2);
    border-color: var(--zpy-line-strong);
  }
}

.company-card.clickable:active {
  background-color: var(--zpy-surface-3);
}

.company-card-main {
  min-width: 0;
}

.company-card-name {
  margin: 0;
  overflow: hidden;
  font-size: 15px;
  font-weight: 600;
  color: var(--zpy-ink);
  text-overflow: ellipsis;
  white-space: nowrap;
}

.company-card-meta {
  margin: 4px 0 0;
  font-size: 12px;
  color: var(--zpy-ink-3);
}

.company-card-arrow {
  flex-shrink: 0;
  font-size: 14px;
  color: var(--zpy-ink-3);
}

.job-description {
  margin: 0;
  font-size: 14px;
  line-height: 1.8;
  color: var(--zpy-ink-2);
  white-space: pre-wrap;
  word-break: break-word;
}

.profile-block + .profile-block {
  margin-top: 16px;
  padding-top: 16px;
  border-top: 1px solid var(--zpy-line);
}

.profile-label {
  margin: 0 0 8px;
  font-size: 13px;
  font-weight: 600;
  color: var(--zpy-ink-2);
  letter-spacing: 0.02em;
}

.profile-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.dimension-list {
  margin: 0;
  padding: 0;
  list-style: none;
}

.dimension-item + .dimension-item {
  margin-top: 12px;
}

.dimension-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.dimension-name {
  font-size: 14px;
  font-weight: 500;
  color: var(--zpy-ink);
}

.dimension-weight {
  flex-shrink: 0;
  font-size: 12px;
  color: var(--zpy-accent);
}

.dimension-req {
  margin: 4px 0 0;
  font-size: 13px;
  line-height: 1.6;
  color: var(--zpy-ink-2);
  white-space: pre-wrap;
  word-break: break-word;
}

.profile-summary {
  margin: 0;
  font-size: 14px;
  line-height: 1.7;
  color: var(--zpy-ink-2);
  white-space: pre-wrap;
  word-break: break-word;
}

.resume-sheet {
  padding: 4px 12px 16px;
}

.resume-sheet-tip {
  margin: 0 4px 10px;
  font-size: 13px;
  color: var(--zpy-ink-3);
}

.resume-sheet-actions {
  margin-top: 16px;
  padding: 0 4px;
}

.resume-sheet-actions .van-button,
.report-sheet-actions .van-button {
  height: 44px;
  font-size: 15px;
  border-radius: var(--van-radius-md);
}

.job-actions-row {
  display: flex;
  justify-content: center;
  gap: 12px;
  padding: 16px 16px 0;
}

.job-action-btn.van-button {
  height: 32px;
  margin-left: 0;
  padding: 0 12px;
  font-size: 12px;
  color: var(--zpy-ink-2);
  background-color: var(--zpy-surface);
  border-color: var(--zpy-line-strong);
  border-radius: var(--van-radius-md);
}

.job-report-btn.van-button:active {
  background-color: var(--zpy-surface-3);
}

.job-favorite-btn.is-active.van-button {
  color: var(--zpy-accent);
  background-color: var(--zpy-accent-soft);
  border-color: var(--zpy-accent-line);
}

.report-sheet {
  padding: 4px 12px 16px;
}

.report-sheet-tip {
  margin: 0 4px 8px;
  font-size: 13px;
  color: var(--zpy-ink-3);
}

.report-detail {
  margin-top: 12px;
  padding: 0 4px;
}

.report-detail-field {
  padding: 8px 12px;
  background-color: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--van-radius-md);
}

.report-sheet-actions {
  margin-top: 16px;
  padding: 0 4px;
}

/* ============================== 分享弹层 ============================== */

.share-sheet {
  padding: 4px 16px 16px;
}

.share-link-box {
  padding: 14px;
  background-color: var(--zpy-surface-2);
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius-lg);
}

.share-link-label {
  margin: 0;
  font-size: 12px;
  line-height: 1.4;
  color: var(--zpy-ink-3);
}

.share-link-url {
  margin: 6px 0 0;
  font-size: 12px;
  line-height: 1.5;
  color: var(--zpy-ink);
  word-break: break-all;
}

.share-copy-btn.van-button {
  height: 32px;
  margin-top: 10px;
  margin-left: 0;
  padding: 0 12px;
  font-size: 12px;
  border-radius: var(--van-radius-md);
}

.share-poster-block {
  margin-top: 16px;
}

.share-poster-btn.van-button {
  height: 44px;
  font-size: 15px;
  border-radius: var(--van-radius-md);
}

.share-poster-preview-box {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 12px;
  margin-top: 14px;
}

.share-poster-preview {
  display: block;
  width: 168px;
  height: auto;
  border: 1px solid var(--zpy-line);
  border-radius: var(--zpy-radius);
  box-shadow: var(--zpy-shadow-sm);
}

.share-save-btn.van-button {
  height: 40px;
  font-size: 14px;
  border-radius: var(--van-radius-md);
}

/* 离屏画布：移出视口且不占位（绘制不依赖可见性） */
.share-poster-canvas {
  position: fixed;
  top: 0;
  left: -9999px;
  width: 750px;
  height: 1000px;
  pointer-events: none;
  opacity: 0;
}
</style>
