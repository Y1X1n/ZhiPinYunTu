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
