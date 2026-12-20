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
  /** 标签底色：HIGH 红 / MEDIUM 橙 / LOW 灰 */
  color: string;
}

const SEVERITY_META: Record<string, SeverityMeta> = {
  HIGH: { label: '严重', color: '#ee0a24' },
  MEDIUM: { label: '中等', color: '#ff976a' },
  LOW: { label: '轻微', color: '#969799' },
};

export function diagnosisSeverityMeta(severity?: string | null): SeverityMeta {
  const key = (severity ?? '').toUpperCase();
  return SEVERITY_META[key] ?? { label: severity || '提示', color: '#969799' };
}
