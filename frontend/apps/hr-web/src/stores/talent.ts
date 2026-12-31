import { defineStore } from 'pinia';
import { getTalentContext } from '../api/talentMember';
import type { TalentContextInfo } from '../api/talentShared';

export const TALENT_MENU_ITEMS: Array<{ path: string; title: string; perm: string; group: string }> = [
  { path: '/talent/dashboard', title: '人才管理工作台', perm: 'coach:dashboard', group: '人才发展' },
  { path: '/talent/coach', title: '识人对练大厅', perm: 'coach:practice', group: '识人对练' },
  { path: '/talent/inventory', title: '人才盘点批次', perm: 'inv:view', group: '人才盘点' },
  { path: '/talent/development', title: '员工发展总览', perm: 'dev:view', group: '员工发展' },
  { path: '/talent/my-development', title: '我的发展意愿', perm: 'dev:wish_self', group: '员工发展' },
  { path: '/talent/knowledge', title: '知识与胜任锚点库', perm: 'kb:view', group: '知识与规则' },
  { path: '/talent/rules', title: '规则参数配置', perm: 'kb:view', group: '知识与规则' },
  { path: '/talent/access', title: '业务角色与数据权限', perm: 'talent:member_manage', group: '权限治理' },
];

export function canShowTalentMenuItem(item: { path: string; perm: string }, ctx: TalentContextInfo): boolean {
  return ctx.permissions.includes(item.perm);
}

export const useTalentStore = defineStore('talent', {
  state: () => ({
    context: null as TalentContextInfo | null,
    loaded: false,
    loading: false,
    // In-memory only. Never include employee searches in URLs or persistent storage.
    listReturn: null as null | { path: string; filters: Record<string, string | number> },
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
      } catch {
        // 无企业/未分配人才角色/接口不可用：静默降级，不清理原 HR 登录态
        this.context = null;
        this.unavailable = true;
      } finally {
        this.loaded = true;
        this.loading = false;
      }
      return this.context;
    },
    hasPerm(perm: string): boolean {
      if (!this.context) return false;
      return this.context.permissions.includes(perm);
    },
    takeListFilters(path: string) {
      const saved = this.listReturn;
      this.listReturn = null;
      return saved?.path === path ? saved.filters : {};
    },
    clear(): void {
      this.listReturn = null;
      this.context = null;
      this.loaded = false;
      this.unavailable = false;
    },
  },
});
