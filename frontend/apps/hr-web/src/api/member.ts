import { get, post, request } from '@zpy/shared';

/**
 * 企业成员协作接口（HR-ENT-05，见 docs/M5_CONTRACTS.md §1.2、§3）：
 * - GET    /api/company/members             成员列表（HR：owner 或成员均可；无公司 30003）
 * - POST   /api/company/members             owner 按手机号邀请成员（21001 用户不存在 / 30012 仅 HR 可加入 / 30010 已是成员）
 * - DELETE /api/company/members/{userId}    owner 移除成员（30011 成员不存在）
 */
export type CompanyMemberRole = 'OWNER' | 'MEMBER';

/** 企业成员记录（GET 列表项 / POST 邀请返回；phone 由后端脱敏，如 139****1234） */
export interface CompanyMember {
  userId: number;
  /** 脱敏手机号（后端已脱敏，前端原样展示） */
  phone: string;
  nickname: string;
  /** 加入时间（ISO-8601） */
  joinedAt: string;
}

/** GET /api/company/members 返回（members 不含 owner 本人） */
export interface CompanyMembersResult {
  companyId: number;
  ownerUserId: number;
  /** 我的角色：OWNER 主账号 / MEMBER 成员 */
  myRole: CompanyMemberRole;
  members: CompanyMember[];
}

/** DELETE /api/company/members/{userId} 返回 */
export interface RemoveMemberResult {
  removed: boolean;
  userId: number;
}

/** 当前 HR 所属企业的成员列表（无公司 → 30003 COMPANY_NOT_FOUND） */
export function getMembers(): Promise<CompanyMembersResult> {
  return get<CompanyMembersResult>('/company/members');
}

/** owner 邀请成员加入企业（body：{ phone }，11 位手机号） */
export function inviteMember(phone: string): Promise<CompanyMember> {
  return post<CompanyMember>('/company/members', { phone });
}

/** owner 移除企业成员 */
export function removeMember(userId: number): Promise<RemoveMemberResult> {
  return request<RemoveMemberResult>(`/company/members/${userId}`, { method: 'DELETE' });
}
