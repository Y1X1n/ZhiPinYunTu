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

/* ========================================================================== */
/* M4 新增：操作日志 / 中枢任务（M4_CONTRACTS §3、§5.3）                           */
/* ========================================================================== */

function hasOwnKey(map: Record<string, unknown>, key: string): boolean {
  return Object.prototype.hasOwnProperty.call(map, key);
}

/**
 * 操作日志来源类型（§3.2 type；M8_CONTRACTS §4.1 追加 USER_WARN / ADMIN_OP，GJ-SEC 追加 TALENT_AUDIT，
 * 顺序与后端聚合类型顺序一致）：
 * COMPANY_AUDIT 企业审核 / JOB_REVIEW 职位审核 / REPORT_HANDLE 举报处置 / USER_STATUS 用户管理 /
 * USER_WARN 用户警告 / ADMIN_OP 管理操作 / TALENT_AUDIT 人才管理操作
 */
export const LOG_TYPE: Record<string, TagMeta> = {
  COMPANY_AUDIT: { label: '企业审核', type: 'primary' },
  JOB_REVIEW: { label: '职位审核', type: 'warning' },
  REPORT_HANDLE: { label: '举报处置', type: 'danger' },
  USER_STATUS: { label: '用户管理', type: 'info' },
  USER_WARN: { label: '用户警告', type: 'warning' },
  ADMIN_OP: { label: '管理操作', type: 'primary' },
  TALENT_AUDIT: { label: '人才管理操作', type: 'success' },
};

/** 操作日志对象类型（§3.2 targetType；M8_CONTRACTS §4.1 追加 SYSTEM；GJ-SEC 追加人才域对象类型，未列出的原样回退） */
export const TARGET_TYPE: Record<string, string> = {
  COMPANY: '企业',
  JOB: '职位',
  REPORT: '举报',
  USER: '用户',
  SYSTEM: '系统配置',
  INVENTORY_BATCH: '盘点批次',
  INVENTORY_CALIBRATION: '盘点校准',
  INVENTORY_ISSUE: '盘点异常',
  COACH_SESSION: '对练会话',
  COACH_REPORT: '对练报告',
  KB_PACKAGE: '知识包',
  KB_ITEM: '知识条目',
  RULE_CONFIG: '规则配置',
  DEV_PLAN: '发展计划',
  DEV_WISH: '发展意愿',
  EMPLOYEE: '员工',
  MEMBER_ROLE: '成员角色',
  OFFICIAL_EVALUATION: '正式评价',
};

/** 中枢任务类型（§3.3 taskType）：MATCH_EVALUATE 匹配评估 / INTERVIEW_QUESTIONS 面试出题 / INTERVIEW_EVALUATE 面试评估 */
export const TASK_TYPE: Record<string, TagMeta> = {
  MATCH_EVALUATE: { label: '匹配评估', type: 'primary' },
  INTERVIEW_QUESTIONS: { label: '面试出题', type: 'warning' },
  INTERVIEW_EVALUATE: { label: '面试评估', type: 'success' },
};

/** 中枢任务状态（§3.3 status）：PENDING 待处理 / RUNNING 执行中 / DONE 已完成 / FAILED 失败 */
export const TASK_STATUS: Record<string, TagMeta> = {
  PENDING: { label: '待处理', type: 'warning' },
  RUNNING: { label: '执行中', type: 'primary' },
  DONE: { label: '已完成', type: 'success' },
  FAILED: { label: '失败', type: 'danger' },
};

/** 操作日志类型 → 中文标签 + 标签颜色；未知值原样展示 */
export function logTypeMeta(logType: string | null | undefined): TagMeta {
  if (logType && hasOwnKey(LOG_TYPE, logType)) {
    return LOG_TYPE[logType];
  }
  return { label: logType ? logType : '未知', type: 'info' };
}

/** 操作日志对象类型 → 中文标签（企业 / 职位 / 举报 / 用户 / 系统配置 / 人才域对象类型）；未知值原样展示 */
export function targetTypeLabel(targetType: string | null | undefined): string {
  if (targetType && hasOwnKey(TARGET_TYPE, targetType)) {
    return TARGET_TYPE[targetType];
  }
  return targetType ? targetType : '未知';
}

/** 中枢任务类型 → 中文标签 + 标签颜色；未知值原样展示 */
export function taskTypeMeta(taskType: string | null | undefined): TagMeta {
  if (taskType && hasOwnKey(TASK_TYPE, taskType)) {
    return TASK_TYPE[taskType];
  }
  return { label: taskType ? taskType : '未知', type: 'info' };
}

/** 中枢任务状态 → 中文标签 + 标签颜色；未知值原样展示 */
export function taskStatusMeta(status: string | null | undefined): TagMeta {
  if (status && hasOwnKey(TASK_STATUS, status)) {
    return TASK_STATUS[status];
  }
  return { label: status ? status : '未知', type: 'info' };
}

