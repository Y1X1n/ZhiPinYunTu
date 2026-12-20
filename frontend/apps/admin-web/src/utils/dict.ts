/**
 * 管理端状态枚举 → 中文文案与 Element Plus 标签颜色映射
 * （M1_CONTRACTS §0：状态枚举英文大写，中文文案由前端映射）。
 */

/** 与 el-tag / el-timeline-item 的 type 取值对齐 */
export type TagType = 'primary' | 'success' | 'info' | 'warning' | 'danger';

export interface TagMeta {
  label: string;
  type: TagType;
}

/** 企业认证状态（§2 certStatus）：REVIEWING 审核中蓝 / APPROVED 已认证绿 / REJECTED 已驳回红 */
export function certStatusMeta(status: string | null | undefined): TagMeta {
  switch (status) {
    case 'REVIEWING':
      return { label: '审核中', type: 'primary' };
    case 'APPROVED':
      return { label: '已认证', type: 'success' };
    case 'REJECTED':
      return { label: '已驳回', type: 'danger' };
    case 'DRAFT':
      return { label: '草稿', type: 'info' };
    default:
      return { label: '未知', type: 'info' };
  }
}

/** 企业认证审核记录动作（§2 audits.action） */
export function auditActionMeta(action: string | null | undefined): TagMeta {
  switch (action) {
    case 'SUBMIT':
      return { label: '提交', type: 'info' };
    case 'APPROVE':
      return { label: '通过', type: 'success' };
    case 'REJECT':
      return { label: '驳回', type: 'danger' };
    default:
      return { label: action ? action : '未知', type: 'info' };
  }
}

/** 职位审核风险等级（§8 AI-CRC-01）：HIGH 红 / MEDIUM 橙 / LOW 绿 / 空 灰「未知」 */
export function riskLevelMeta(level: string | null | undefined): TagMeta {
  switch (level) {
    case 'HIGH':
      return { label: '高风险', type: 'danger' };
    case 'MEDIUM':
      return { label: '中风险', type: 'warning' };
    case 'LOW':
      return { label: '低风险', type: 'success' };
    default:
      return { label: '未知', type: 'info' };
  }
}

/** 职位状态（§4 状态机） */
export function jobStatusMeta(status: string | null | undefined): TagMeta {
  switch (status) {
    case 'DRAFT':
      return { label: '草稿', type: 'info' };
    case 'REVIEWING':
      return { label: '审核中', type: 'primary' };
    case 'PUBLISHED':
      return { label: '招聘中', type: 'success' };
    case 'REJECTED':
      return { label: '已驳回', type: 'danger' };
    case 'PAUSED':
      return { label: '已暂停', type: 'warning' };
    case 'OFFLINE':
      return { label: '已下线', type: 'info' };
    case 'EXPIRED':
      return { label: '已过期', type: 'info' };
    default:
      return { label: '未知', type: 'info' };
  }
}

/** 工作类型（§4 workType） */
export function workTypeLabel(workType: string | null | undefined): string {
  switch (workType) {
    case 'FULL_TIME':
      return '全职';
    case 'PART_TIME':
      return '兼职';
    case 'INTERN':
      return '实习';
    default:
      return workType ? workType : '-';
  }
}

/** 职位审核结论（job_reviews.decision） */
export function reviewDecisionLabel(decision: string | null | undefined): string {
  switch (decision) {
    case 'APPROVE':
      return '通过';
    case 'REJECT':
      return '驳回';
    case null:
    case undefined:
    case '':
      return '待审核';
    default:
      return decision;
  }
}

/* ========================================================================== */
/* M3 新增：招聘会 / 参展报名 / 举报 / 用户 / 投递状态（M3_CONTRACTS §1~§4）        */
/* ========================================================================== */

/** 招聘会状态（M3_CONTRACTS §1）：DRAFT 草稿 / PUBLISHED 已发布 / OFFLINE 已下线 */
export function fairStatusMeta(status: string | null | undefined): TagMeta {
  switch (status) {
    case 'DRAFT':
      return { label: '草稿', type: 'info' };
    case 'PUBLISHED':
      return { label: '已发布', type: 'success' };
    case 'OFFLINE':
      return { label: '已下线', type: 'warning' };
    default:
      return { label: '未知', type: 'info' };
  }
}

/** 招聘会类型（M3_CONTRACTS §1）：CAMPUS 校园 / SOCIAL 社会 */
export function fairTypeMeta(type: string | null | undefined): TagMeta {
  switch (type) {
    case 'CAMPUS':
      return { label: '校园', type: 'primary' };
    case 'SOCIAL':
      return { label: '社会', type: 'warning' };
    default:
      return { label: type ? type : '未知', type: 'info' };
  }
}

/** 参展报名状态（M3_CONTRACTS §1）：PENDING 待审核 / APPROVED 已通过 / REJECTED 已驳回 */
export function participationStatusMeta(status: string | null | undefined): TagMeta {
  switch (status) {
    case 'PENDING':
      return { label: '待审核', type: 'warning' };
    case 'APPROVED':
      return { label: '已通过', type: 'success' };
    case 'REJECTED':
      return { label: '已驳回', type: 'danger' };
    default:
      return { label: '未知', type: 'info' };
  }
}

/** 举报状态（M3_CONTRACTS §3）：PENDING 待处理 / RESOLVED 已处理 / DISMISSED 已忽略 */
export function reportStatusMeta(status: string | null | undefined): TagMeta {
  switch (status) {
    case 'PENDING':
      return { label: '待处理', type: 'warning' };
    case 'RESOLVED':
      return { label: '已处理', type: 'success' };
    case 'DISMISSED':
      return { label: '已忽略', type: 'info' };
    default:
      return { label: '未知', type: 'info' };
  }
}

/** 用户状态（M3_CONTRACTS §4）：ACTIVE 正常 / DISABLED 已禁用 */
export function userStatusMeta(status: string | null | undefined): TagMeta {
  switch (status) {
    case 'ACTIVE':
      return { label: '正常', type: 'success' };
    case 'DISABLED':
      return { label: '已禁用', type: 'danger' };
    default:
      return { label: '未知', type: 'info' };
  }
}

/** 用户角色（§9.1）：SEEKER 求职者 / HR 招聘方 / ADMIN 管理员 */
export function userRoleMeta(role: string | null | undefined): TagMeta {
  switch (role) {
    case 'SEEKER':
      return { label: '求职者', type: 'primary' };
    case 'HR':
      return { label: '招聘方', type: 'success' };
    case 'ADMIN':
      return { label: '管理员', type: 'danger' };
    default:
      return { label: '未知', type: 'info' };
  }
}

/** 投递状态（M1_CONTRACTS §6 / M2_CONTRACTS §1，与 hr-web / h5-web 中文映射保持一致） */
export function applicationStatusMeta(status: string | null | undefined): TagMeta {
  switch (status) {
    case 'SUBMITTED':
      return { label: '已投递', type: 'info' };
    case 'MATCHING':
      return { label: '匹配评估中', type: 'warning' };
    case 'TO_REVIEW':
      return { label: '待查看', type: 'primary' };
    case 'CHATTING':
      return { label: '沟通中', type: 'primary' };
    case 'INVITED':
      return { label: '已邀约', type: 'warning' };
    case 'INTERVIEWING':
      return { label: '面试中', type: 'warning' };
    case 'INTERVIEW_DONE':
      return { label: '面试完成', type: 'success' };
    case 'OFFER_SENT':
      return { label: 'Offer已发放', type: 'primary' };
    case 'ACCEPTED':
      return { label: '已入职', type: 'success' };
    case 'DECLINED':
      return { label: '已拒绝', type: 'danger' };
    case 'OFFER_EXPIRED':
      return { label: 'Offer已过期', type: 'info' };
    case 'REJECTED':
      return { label: '不合适', type: 'danger' };
    default:
      return { label: status ? status : '未知', type: 'info' };
  }
}

