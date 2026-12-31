import { inject, onBeforeUnmount, onMounted, provide, type InjectionKey } from 'vue';
import { onBeforeRouteLeave, onBeforeRouteUpdate } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';

type Check = () => Promise<boolean>;
const logoutChecks: InjectionKey<Set<Check>> = Symbol('logoutChecks');

// Check before the layout clears authentication. A forced sign-in redirect must still work.
export function provideLogoutCheck(): Check {
  const checks = new Set<Check>();
  provide(logoutChecks, checks);
  return async () => {
    for (const check of checks) if (!(await check())) return false;
    return true;
  };
}

export function useUnsavedChanges(
  dirty: () => boolean,
  busy: () => boolean,
  message = '离开后将丢失未保存的内容。',
): Check {
  let confirming = false;
  const check = async () => {
    if (busy()) {
      ElMessage.info('操作正在处理中，请稍候。');
      return false;
    }
    if (!dirty()) return true;
    if (confirming) return false;
    confirming = true;
    try {
      await ElMessageBox.confirm(message, '放弃本次修改？', {
        confirmButtonText: '放弃修改', cancelButtonText: '继续编辑',
        type: 'warning', closeOnClickModal: false, autofocus: false,
      });
      return true;
    } catch {
      return false;
    } finally {
      confirming = false;
    }
  };
  const beforeUnload = (event: BeforeUnloadEvent) => {
    if (!dirty() && !busy()) return;
    event.preventDefault();
    event.returnValue = true;
  };
  const checks = inject(logoutChecks, null);
  onBeforeRouteLeave(to => to.path === '/login' || check());
  onBeforeRouteUpdate((to, from) => to.path === from.path || check());
  onMounted(() => {
    checks?.add(check);
    window.addEventListener('beforeunload', beforeUnload);
  });
  onBeforeUnmount(() => {
    checks?.delete(check);
    window.removeEventListener('beforeunload', beforeUnload);
  });
  return check;
}
