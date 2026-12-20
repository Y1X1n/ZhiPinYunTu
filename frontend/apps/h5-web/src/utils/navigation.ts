import type { Router } from 'vue-router';

/**
 * 返回上一页；无应用内历史可退（如直接打开/刷新详情链接）时跳转兜底路径。
 * Vue Router 4 会把上一页路径记录在 history.state.back（直接进入时为 null），
 * 比判断 window.history.length 更可靠（避免误退出到站外页面）。
 */
export function goBackOr(router: Router, fallback: string): void {
  const state = window.history.state as { back?: unknown } | null;
  if (state && typeof state.back === 'string' && state.back.length > 0) {
    router.back();
    return;
  }
  void router.replace(fallback);
}
