import type { CertStatus } from '../api/company';
import type { JobStatus, WorkType } from '../api/job';
import type { ApplicationStatus, MatchDimensions, MatchStatus } from '../api/application';

/** Element Plus el-tag 的 type 取值 */
export type TagType = 'primary' | 'success' | 'info' | 'warning' | 'danger';

/* ------------------------------ 企业认证 ------------------------------ */

export const CERT_STATUS_LABEL: Record<CertStatus, string> = {
  DRAFT: '草稿',
  REVIEWING: '审核中',
  APPROVED: '已认证',
  REJECTED: '已驳回',
};

export const CERT_STATUS_TAG: Record<CertStatus, TagType> = {
  DRAFT: 'info',
  REVIEWING: 'warning',
  APPROVED: 'success',
  REJECTED: 'danger',
};

/** 企业规模可选项（M1 契约约定） */
export const COMPANY_SCALE_OPTIONS: string[] = [
  '1-49人',
  '50-99人',
  '100-499人',
  '500-999人',
  '1000人以上',
];

/* -------------------------------- 职位 -------------------------------- */

export const JOB_STATUS_LABEL: Record<JobStatus, string> = {
  DRAFT: '草稿',
  REVIEWING: '审核中',
  REJECTED: '已驳回',
  PUBLISHED: '招聘中',
  PAUSED: '已暂停',
  OFFLINE: '已下线',
  EXPIRED: '已过期',
};

export const JOB_STATUS_TAG: Record<JobStatus, TagType> = {
  DRAFT: 'info',
  REVIEWING: 'warning',
  REJECTED: 'danger',
  PUBLISHED: 'success',
  PAUSED: 'primary',
  OFFLINE: 'info',
  EXPIRED: 'info',
};

/** 职位列表状态筛选（全部 + 契约状态） */
export const JOB_STATUS_FILTER_OPTIONS: { label: string; value: JobStatus | '' }[] = [
  { label: '全部', value: '' },
  { label: '草稿', value: 'DRAFT' },
  { label: '审核中', value: 'REVIEWING' },
  { label: '已驳回', value: 'REJECTED' },
  { label: '招聘中', value: 'PUBLISHED' },
  { label: '已暂停', value: 'PAUSED' },
  { label: '已下线', value: 'OFFLINE' },
];

export const WORK_TYPE_LABEL: Record<WorkType, string> = {
  FULL_TIME: '全职',
  PART_TIME: '兼职',
  INTERN: '实习',
};

export const WORK_TYPE_OPTIONS: { label: string; value: WorkType }[] = [
  { label: '全职', value: 'FULL_TIME' },
  { label: '兼职', value: 'PART_TIME' },
  { label: '实习', value: 'INTERN' },
];

/** 工作类型中文展示（未知值原样返回） */
export function workTypeLabel(value?: string | null): string {
  if (!value) {
    return '-';
  }
  return WORK_TYPE_LABEL[value as WorkType] ?? value;
}

/** 职位状态中文展示（未知值原样返回） */
export function jobStatusLabel(value?: string | null): string {
  if (!value) {
    return '-';
  }
  return JOB_STATUS_LABEL[value as JobStatus] ?? value;
}

/** 职位状态标签类型（未知值回退 info） */
export function jobStatusTag(value?: string | null): TagType {
  return JOB_STATUS_TAG[value as JobStatus] ?? 'info';
}

/* ------------------------------ 投递 / 候选人 ------------------------------ */

export const APPLICATION_STATUS_LABEL: Record<ApplicationStatus, string> = {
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

export const APPLICATION_STATUS_TAG: Record<ApplicationStatus, TagType> = {
  SUBMITTED: 'info',
  MATCHING: 'warning',
  TO_REVIEW: 'primary',
  CHATTING: 'primary',
  INVITED: 'warning',
  INTERVIEWING: 'warning',
  INTERVIEW_DONE: 'success',
  OFFER_SENT: 'primary',
  ACCEPTED: 'success',
  DECLINED: 'danger',
  OFFER_EXPIRED: 'info',
  REJECTED: 'danger',
};

/** 投递状态中文展示（未知值原样返回） */
export function applicationStatusLabel(value?: string | null): string {
  if (!value) {
    return '-';
  }
  return APPLICATION_STATUS_LABEL[value as ApplicationStatus] ?? value;
}

/** 投递状态标签类型（未知值回退 info） */
export function applicationStatusTag(value?: string | null): TagType {
  return APPLICATION_STATUS_TAG[value as ApplicationStatus] ?? 'info';
}

/** 匹配评估状态中文 */
export const MATCH_STATUS_LABEL: Record<MatchStatus, string> = {
  PENDING: '待评估',
  RUNNING: '评估中',
  DONE: '已完成',
  FAILED: '评估失败',
};

/** 匹配评估状态中文展示（未知值返回空串） */
export function matchStatusLabel(value?: string | null): string {
  if (!value) {
    return '';
  }
  return MATCH_STATUS_LABEL[value as MatchStatus] ?? '';
}

/** 匹配评分 5 维度（AI-MTC-02：技能 40% / 经验 25% / 学历 10% / 薪资 15% / 城市 10%） */
export const MATCH_DIMENSION_ITEMS: { key: keyof MatchDimensions; label: string }[] = [
  { key: 'skill', label: '技能' },
  { key: 'experience', label: '经验' },
  { key: 'education', label: '学历' },
  { key: 'salary', label: '薪资' },
  { key: 'city', label: '城市' },
];

/** 时间线操作者类型中文 */
export const OPERATOR_TYPE_LABEL: Record<string, string> = {
  USER: '求职者',
  HR: 'HR',
  ADMIN: '平台管理员',
  SYSTEM: '系统',
};
