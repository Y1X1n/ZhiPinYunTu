import type { WorkType } from '../api';

/** 工作类型选项（简历求职意向 & 职位展示共用；枚举值严格按契约 FULL_TIME/PART_TIME/INTERN） */
export const WORK_TYPE_OPTIONS: { value: WorkType; label: string }[] = [
  { value: 'FULL_TIME', label: '全职' },
  { value: 'PART_TIME', label: '兼职' },
  { value: 'INTERN', label: '实习' },
];

export const WORK_TYPE_LABELS: Record<string, string> = {
  FULL_TIME: '全职',
  PART_TIME: '兼职',
  INTERN: '实习',
};

/** 投递状态中文映射（§6：applications.status） */
export const APPLICATION_STATUS_LABELS: Record<string, string> = {
  SUBMITTED: '已投递',
  MATCHING: '匹配评估中',
  TO_REVIEW: '待查看',
  CHATTING: '沟通中',
  INVITED: '已邀约',
  INTERVIEWING: '面试中',
  INTERVIEW_DONE: '面试完成',
  OFFER_SENT: 'Offer已发放',
  ACCEPTED: '已入职',
  DECLINED: '已拒绝',
  OFFER_EXPIRED: 'Offer已过期',
  REJECTED: '不合适',
};

export type VanTagType = 'primary' | 'success' | 'warning' | 'danger' | 'default';

/** VanTagType → 全局软色标签修饰类（配合 .soft-tag 使用，低饱和底 + 同色系墨字） */
export function softTagTone(type?: VanTagType | null): string {
  switch (type) {
    case 'primary':
      return 'soft-tag--primary';
    case 'success':
      return 'soft-tag--success';
    case 'warning':
      return 'soft-tag--warning';
    case 'danger':
      return 'soft-tag--danger';
    default:
      return 'soft-tag--neutral';
  }
}

/** 投递状态对应的标签配色 */
export const APPLICATION_STATUS_TAG_TYPES: Record<string, VanTagType> = {
  SUBMITTED: 'primary',
  MATCHING: 'warning',
  TO_REVIEW: 'primary',
  CHATTING: 'success',
  INVITED: 'primary',
  INTERVIEWING: 'warning',
  INTERVIEW_DONE: 'success',
  OFFER_SENT: 'success',
  ACCEPTED: 'success',
  DECLINED: 'default',
  OFFER_EXPIRED: 'default',
  REJECTED: 'danger',
};

export function applicationStatusLabel(status?: string | null): string {
  if (!status) {
    return '-';
  }
  return APPLICATION_STATUS_LABELS[status] ?? status;
}

export function applicationStatusTagType(status?: string | null): VanTagType {
  if (!status) {
    return 'default';
  }
  return APPLICATION_STATUS_TAG_TYPES[status] ?? 'default';
}

/** 面试邀约状态中文映射（M2_CONTRACTS §0.3：interview_invites.status） */
export const INVITE_STATUS_LABELS: Record<string, string> = {
  PENDING: '待确认',
  CONFIRMED: '已确认·待作答',
  COMPLETED: '已完成',
  DECLINED: '已拒绝',
  EXPIRED: '已过期',
  WITHDRAWN: '已撤回',
};

export const INVITE_STATUS_TAG_TYPES: Record<string, VanTagType> = {
  PENDING: 'warning',
  CONFIRMED: 'primary',
  COMPLETED: 'success',
  DECLINED: 'default',
  EXPIRED: 'default',
  WITHDRAWN: 'default',
};

export function inviteStatusLabel(status?: string | null): string {
  if (!status) {
    return '-';
  }
  return INVITE_STATUS_LABELS[status] ?? status;
}

export function inviteStatusTagType(status?: string | null): VanTagType {
  if (!status) {
    return 'default';
  }
  return INVITE_STATUS_TAG_TYPES[status] ?? 'default';
}

/** Offer 状态中文映射（M2_CONTRACTS §0.3：offers.status） */
export const OFFER_STATUS_LABELS: Record<string, string> = {
  SENT: '待接受',
  ACCEPTED: '已接受',
  DECLINED: '已拒绝',
  EXPIRED: '已过期',
};

export const OFFER_STATUS_TAG_TYPES: Record<string, VanTagType> = {
  SENT: 'warning',
  ACCEPTED: 'success',
  DECLINED: 'default',
  EXPIRED: 'default',
};

export function offerStatusLabel(status?: string | null): string {
  if (!status) {
    return '-';
  }
  return OFFER_STATUS_LABELS[status] ?? status;
}

export function offerStatusTagType(status?: string | null): VanTagType {
  if (!status) {
    return 'default';
  }
  return OFFER_STATUS_TAG_TYPES[status] ?? 'default';
}

/** 推荐策略标签（GET /api/job/jobs/recommend 返回的 strategy） */
export const RECOMMEND_STRATEGY_LABELS: Record<string, string> = {
  INTENT_MATCH: '意向匹配',
  LATEST: '最新职位',
  VECTOR_MATCH: '语义向量匹配',
};

export function recommendStrategyLabel(strategy?: string | null): string {
  if (!strategy) {
    return '';
  }
  return RECOMMEND_STRATEGY_LABELS[strategy] ?? strategy;
}

export interface SeverityMeta {
  /** 中文标签 */
  label: string;
  /** 语气：对应软色标签（danger 红 / warning 橙 / neutral 灰） */
  tone: 'danger' | 'warning' | 'neutral';
}

const SEVERITY_META: Record<string, SeverityMeta> = {
  HIGH: { label: '严重', tone: 'danger' },
  MEDIUM: { label: '中等', tone: 'warning' },
  LOW: { label: '轻微', tone: 'neutral' },
};

export function diagnosisSeverityMeta(severity?: string | null): SeverityMeta {
  const key = (severity ?? '').toUpperCase();
  return SEVERITY_META[key] ?? { label: severity || '提示', tone: 'neutral' };
}

/** 招聘会类型中文映射（M3_CONTRACTS §1：job_fairs.type） */
export const FAIR_TYPE_LABELS: Record<string, string> = {
  CAMPUS: '校园招聘会',
  SOCIAL: '社会招聘会',
};

export const FAIR_TYPE_TAG_TYPES: Record<string, VanTagType> = {
  CAMPUS: 'primary',
  SOCIAL: 'success',
};

export function fairTypeLabel(type?: string | null): string {
  if (!type) {
    return '-';
  }
  return FAIR_TYPE_LABELS[type] ?? type;
}

export function fairTypeTagType(type?: string | null): VanTagType {
  if (!type) {
    return 'default';
  }
  return FAIR_TYPE_TAG_TYPES[type] ?? 'default';
}

/** 职位举报原因选项（M3_CONTRACTS §6.1，默认选中第一项） */
export const JOB_REPORT_REASONS: string[] = [
  '虚假职位',
  '薪资不实',
  '涉嫌传销或诈骗',
  '歧视性内容',
  '其他',
];

/** 职位状态中文映射（M4 收藏列表：status !== 'PUBLISHED' 时置灰并标注；未知状态原样展示） */
export const JOB_STATUS_LABELS: Record<string, string> = {
  PUBLISHED: '招聘中',
  PAUSED: '已暂停',
  OFFLINE: '已下线',
};

export function jobStatusLabel(status?: string | null): string {
  const key = String(status ?? '').trim();
  if (!key) {
    return '';
  }
  return JOB_STATUS_LABELS[key.toUpperCase()] ?? key;
}

/** 求职助手欢迎语（M3_CONTRACTS §6.1） */
export const QA_WELCOME_MESSAGE =
  '你好，我是智聘云图求职助手，可以帮你优化简历、准备面试、解读职位。有什么可以帮你？';

/** 求职助手默认快捷问题（接口返回 suggestions 时将被替换） */
export const QA_DEFAULT_SUGGESTIONS: string[] = [
  '如何优化我的简历？',
  '帮我准备面试',
  '这个平台怎么投递职位？',
];

/** 求职助手会话 localStorage 键名（仅保存 role/content 数组） */
export const QA_STORAGE_KEY = 'zpy_qa_messages_v1';

/** 求职助手本地最多保留的消息条数 */
export const QA_MAX_STORED_MESSAGES = 40;

/** 求职助手单次请求最多携带的历史消息条数（与后端 AI-QA 限制一致） */
export const QA_MAX_REQUEST_MESSAGES = 20;

/** 求职助手单条消息最大长度（与后端 AI-QA 限制一致） */
export const QA_MAX_MESSAGE_LENGTH = 2000;

/** 求职助手网络失败提示文案 */
export const QA_ERROR_REPLY = '网络开小差了，请稍后重试';
