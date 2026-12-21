import type { CertStatus } from '../api/company';
import type { JobStatus, WorkType } from '../api/job';
import type { ApplicationStatus, MatchDimensions, MatchStatus } from '../api/application';
import type { InviteStatus, Suggestion } from '../api/interview';
import type { OfferStatus } from '../api/offer';
import type { FairStatus, FairType, ParticipationStatus } from '../api/fair';
import type { CompanyMemberRole } from '../api/member';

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

/* ------------------------------ 面试邀约（M2） ------------------------------ */

export const INVITE_STATUS_LABEL: Record<InviteStatus, string> = {
  PENDING: '待确认',
  CONFIRMED: '已确认·待作答',
  COMPLETED: '已完成',
  DECLINED: '已拒绝',
  EXPIRED: '已过期',
  WITHDRAWN: '已撤回',
};

export const INVITE_STATUS_TAG: Record<InviteStatus, TagType> = {
  PENDING: 'warning',
  CONFIRMED: 'primary',
  COMPLETED: 'success',
  DECLINED: 'danger',
  EXPIRED: 'info',
  WITHDRAWN: 'info',
};

/** 面试邀约状态中文展示（未知值原样返回） */
export function inviteStatusLabel(value?: string | null): string {
  if (!value) {
    return '-';
  }
  return INVITE_STATUS_LABEL[value as InviteStatus] ?? value;
}

/** 面试邀约状态标签类型（未知值回退 info） */
export function inviteStatusTag(value?: string | null): TagType {
  return INVITE_STATUS_TAG[value as InviteStatus] ?? 'info';
}

/** 面试管理列表状态筛选（全部 + 契约状态；筛选按钮用短文案） */
export const INVITE_STATUS_FILTER_OPTIONS: { label: string; value: InviteStatus | '' }[] = [
  { label: '全部', value: '' },
  { label: '待确认', value: 'PENDING' },
  { label: '已确认', value: 'CONFIRMED' },
  { label: '已完成', value: 'COMPLETED' },
  { label: '已拒绝', value: 'DECLINED' },
  { label: '已过期', value: 'EXPIRED' },
];

/* -------------------------------- Offer（M2） -------------------------------- */

export const OFFER_STATUS_LABEL: Record<OfferStatus, string> = {
  SENT: '待接受',
  ACCEPTED: '已接受',
  DECLINED: '已拒绝',
  EXPIRED: '已过期',
};

export const OFFER_STATUS_TAG: Record<OfferStatus, TagType> = {
  SENT: 'warning',
  ACCEPTED: 'success',
  DECLINED: 'danger',
  EXPIRED: 'info',
};

/** Offer 状态中文展示（未知值原样返回） */
export function offerStatusLabel(value?: string | null): string {
  if (!value) {
    return '-';
  }
  return OFFER_STATUS_LABEL[value as OfferStatus] ?? value;
}

/** Offer 状态标签类型（未知值回退 info） */
export function offerStatusTag(value?: string | null): TagType {
  return OFFER_STATUS_TAG[value as OfferStatus] ?? 'info';
}

/* --------------------------- 面试评估结论（M2） --------------------------- */

export const SUGGESTION_LABEL: Record<Suggestion, string> = {
  HIRE: '建议录用',
  CONSIDER: '待定',
  NO_HIRE: '不建议录用',
};

export const SUGGESTION_TAG: Record<Suggestion, TagType> = {
  HIRE: 'success',
  CONSIDER: 'primary',
  NO_HIRE: 'danger',
};

/** 评估结论中文展示（未知值原样返回） */
export function suggestionLabel(value?: string | null): string {
  if (!value) {
    return '-';
  }
  const key = value.toUpperCase();
  return SUGGESTION_LABEL[key as Suggestion] ?? value;
}

/** 评估结论标签类型（未知值回退 info） */
export function suggestionTag(value?: string | null): TagType {
  if (!value) {
    return 'info';
  }
  return SUGGESTION_TAG[value.toUpperCase() as Suggestion] ?? 'info';
}

/* ------------------------------ 招聘会（M3） ------------------------------ */

export const FAIR_TYPE_LABEL: Record<FairType, string> = {
  CAMPUS: '校园招聘会',
  SOCIAL: '社会招聘会',
};

export const FAIR_TYPE_TAG: Record<FairType, TagType> = {
  CAMPUS: 'primary',
  SOCIAL: 'success',
};

/** 招聘会状态中文（DRAFT 草稿 / PUBLISHED 已发布 / OFFLINE 已下线） */
export const FAIR_STATUS_LABEL: Record<FairStatus, string> = {
  DRAFT: '草稿',
  PUBLISHED: '已发布',
  OFFLINE: '已下线',
};

export const FAIR_STATUS_TAG: Record<FairStatus, TagType> = {
  DRAFT: 'info',
  PUBLISHED: 'success',
  OFFLINE: 'info',
};

/** 参展报名状态中文（PENDING 报名审核中 / APPROVED 已通过 / REJECTED 已驳回） */
export const PARTICIPATION_STATUS_LABEL: Record<ParticipationStatus, string> = {
  PENDING: '报名审核中',
  APPROVED: '已通过',
  REJECTED: '已驳回',
};

export const PARTICIPATION_STATUS_TAG: Record<ParticipationStatus, TagType> = {
  PENDING: 'warning',
  APPROVED: 'success',
  REJECTED: 'danger',
};

/** 招聘会类型中文展示（未知值原样返回） */
export function fairTypeLabel(value?: string | null): string {
  if (!value) {
    return '-';
  }
  return FAIR_TYPE_LABEL[value as FairType] ?? value;
}

/** 招聘会类型标签类型（未知值回退 info） */
export function fairTypeTag(value?: string | null): TagType {
  return FAIR_TYPE_TAG[value as FairType] ?? 'info';
}

/** 招聘会状态中文展示（未知值原样返回） */
export function fairStatusLabel(value?: string | null): string {
  if (!value) {
    return '-';
  }
  return FAIR_STATUS_LABEL[value as FairStatus] ?? value;
}

/** 招聘会状态标签类型（未知值回退 info） */
export function fairStatusTag(value?: string | null): TagType {
  return FAIR_STATUS_TAG[value as FairStatus] ?? 'info';
}

/** 参展报名状态中文展示（未知值原样返回） */
export function participationStatusLabel(value?: string | null): string {
  if (!value) {
    return '-';
  }
  return PARTICIPATION_STATUS_LABEL[value as ParticipationStatus] ?? value;
}

/** 参展报名状态标签类型（未知值回退 info） */
export function participationStatusTag(value?: string | null): TagType {
  return PARTICIPATION_STATUS_TAG[value as ParticipationStatus] ?? 'info';
}

/* ------------------------------ 企业成员（M5） ------------------------------ */

export const MEMBER_ROLE_LABEL: Record<CompanyMemberRole, string> = {
  OWNER: '主账号',
  MEMBER: '成员',
};

export const MEMBER_ROLE_TAG: Record<CompanyMemberRole, TagType> = {
  OWNER: 'warning',
  MEMBER: 'info',
};

/** 企业成员角色中文展示（OWNER 主账号 / MEMBER 成员；未知值原样返回） */
export function memberRoleLabel(value?: string | null): string {
  if (!value) {
    return '-';
  }
  return MEMBER_ROLE_LABEL[value as CompanyMemberRole] ?? value;
}

/** 企业成员角色标签类型（未知值回退 info） */
export function memberRoleTag(value?: string | null): TagType {
  if (!value) {
    return 'info';
  }
  return MEMBER_ROLE_TAG[value as CompanyMemberRole] ?? 'info';
}

/* --------------------------- AI 趋势预测（M8） --------------------------- */

/** 需求趋势等级中文（RISING 上升 / STABLE 平稳 / FALLING 下降） */
export const FORECAST_TREND_LABEL: Record<string, string> = {
  RISING: '上升',
  STABLE: '平稳',
  FALLING: '下降',
};

export const FORECAST_TREND_TAG: Record<string, TagType> = {
  RISING: 'primary',
  STABLE: 'info',
  FALLING: 'warning',
};

/** 招聘难度等级中文（LOW 低 / MEDIUM 中 / HIGH 高） */
export const FORECAST_DIFFICULTY_LABEL: Record<string, string> = {
  LOW: '低',
  MEDIUM: '中',
  HIGH: '高',
};

export const FORECAST_DIFFICULTY_TAG: Record<string, TagType> = {
  LOW: 'success',
  MEDIUM: 'warning',
  HIGH: 'danger',
};

/** 需求趋势等级中文展示（未知值原样返回） */
export function forecastTrendLabel(value?: string | null): string {
  if (!value) {
    return '-';
  }
  const key = value.toUpperCase();
  return FORECAST_TREND_LABEL[key] ?? value;
}

/** 需求趋势等级标签类型（未知值回退 info） */
export function forecastTrendTag(value?: string | null): TagType {
  if (!value) {
    return 'info';
  }
  return FORECAST_TREND_TAG[value.toUpperCase()] ?? 'info';
}

/** 招聘难度等级中文展示（未知值原样返回） */
export function forecastDifficultyLabel(value?: string | null): string {
  if (!value) {
    return '-';
  }
  const key = value.toUpperCase();
  return FORECAST_DIFFICULTY_LABEL[key] ?? value;
}

/** 招聘难度等级标签类型（未知值回退 info） */
export function forecastDifficultyTag(value?: string | null): TagType {
  if (!value) {
    return 'info';
  }
  return FORECAST_DIFFICULTY_TAG[value.toUpperCase()] ?? 'info';
}
