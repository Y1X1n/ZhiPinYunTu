import { defineStore } from 'pinia';
import { ApiError } from '@zpy/shared';
import { getTalentContext } from '../api/talentMember';
import type { TalentContextInfo } from '../api/talentShared';

/**
 * 人才上下文「确定性不可用」的业务码（docs/error-codes.md）：
 * - 20003 FORBIDDEN：未分配人才管理业务角色 / 非 HR；
 * - 43001 TALENT_TENANT_REQUIRED：未关联企业。
 * 两者均以 HTTP 200 + Result 信封返回，由 @zpy/shared request 解析为 ApiError.code；重试无意义。
 */
const PERMANENT_UNAVAILABLE_CODES: ReadonlySet<number> = new Set([20003, 43001]);

/** 区分「业务上确定不可用」与「网络 / 5xx / 超时等临时故障」：后者应允许下次导航重试 */
export function isTalentContextPermanentlyUnavailable(err: unknown): boolean {
  if (!(err instanceof ApiError)) return false;
  if (err.httpStatus === 403) return true;
  return PERMANENT_UNAVAILABLE_CODES.has(err.code);
}

export const TALENT_MENU_ITEMS: Array<{ path: string; title: string; perm: string; group: string }> = [
  { path: '/talent/dashboard', title: '人才管理工作台', perm: 'coach:dashboard', group: '人才发展' },
  { path: '/talent/coach', title: '识人对练大厅', perm: 'coach:practice', group: '识人对练' },
  { path: '/talent/inventory', title: '人才盘点批次', perm: 'inv:view', group: '人才盘点' },
  { path: '/talent/development', title: '员工发展总览', perm: 'dev:view', group: '员工发展' },
  { path: '/talent/my-development', title: '我的发展意愿', perm: '__SELF_EMPLOYEE__', group: '员工发展' },
  { path: '/talent/knowledge', title: '知识与胜任锚点库', perm: 'kb:view', group: '知识与规则' },
  { path: '/talent/rules', title: '规则参数配置', perm: 'kb:view', group: '知识与规则' },
  { path: '/talent/access', title: '业务角色与数据权限', perm: 'talent:member_manage', group: '权限治理' },
];

export function canShowTalentMenuItem(item: { path: string; perm: string }, ctx: TalentContextInfo): boolean {
  if (item.perm === '__SELF_EMPLOYEE__') {
    // 与路由守卫对齐：/talent/my-development 要求 dev:wish_self，可见即可进。
    // 后端 hasWishSelfEntry 已给出同一判定，返回时优先采用；旧后端未返回则回退到权限列表判断。
    // 不再按 employeeId 放行：否则仅绑定员工档案但无 dev:wish_self 的角色会「可见却被守卫重定向」。
    if (typeof ctx.hasWishSelfEntry === 'boolean') return ctx.hasWishSelfEntry;
    return ctx.permissions.includes('dev:wish_self');
  }
  return ctx.permissions.includes(item.perm);
}

export const useTalentStore = defineStore('talent', {
  state: () => ({
    context: null as TalentContextInfo | null,
    loaded: false,
    loading: false,
    unavailable: false,
  }),
  getters: {
    permissions(state): Set<string> {
      return new Set(state.context?.permissions ?? []);
    },
  },
  actions: {
    async load(force = false): Promise<TalentContextInfo | null> {
      if (this.loaded && !force) return this.context;
      if (this.loading) {
        while (this.loading) {
          await new Promise((resolve) => window.setTimeout(resolve, 50));
        }
        return this.context;
      }
      this.loading = true;
      try {
        this.context = await getTalentContext();
        this.unavailable = false;
        this.loaded = true;
      } catch (err) {
        // 无企业 / 未分配人才角色（业务码 43001 / 20003）：确定性不可用，标记 loaded 避免反复请求；
        // 网络异常 / 5xx / 超时等临时故障：loaded 保持 false，下次导航或页面挂载时重试，
        // 避免一次抖动把用户锁在所有 /talent/** 之外直到手动刷新。两种情况均静默降级，不清理原 HR 登录态。
        this.context = null;
        this.unavailable = true;
        this.loaded = isTalentContextPermanentlyUnavailable(err);
      } finally {
        this.loading = false;
      }
      return this.context;
    },
    hasPerm(perm: string): boolean {
      if (!this.context) return false;
      return this.context.permissions.includes(perm);
    },
    clear(): void {
      this.context = null;
      this.loaded = false;
      this.unavailable = false;
    },
  },
});
