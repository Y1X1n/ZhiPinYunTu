import type { AuthUser, UserRole } from './types';

/**
 * 登录态本地存储（localStorage）：
 * - token 键名 `zpy_token`，用户信息键名 `zpy_user`（JSON）；
 * - 所有读写都做 SSR / 隐私模式安全判断（`typeof localStorage !== 'undefined'` + try/catch）。
 */

/** localStorage 中的 token 键名 */
export const TOKEN_STORAGE_KEY = 'zpy_token';

/** localStorage 中的用户信息 JSON 键名 */
export const USER_STORAGE_KEY = 'zpy_user';

const USER_ROLES: readonly UserRole[] = ['SEEKER', 'HR', 'ADMIN'];

function getStorage(): Storage | null {
  try {
    if (typeof localStorage === 'undefined') {
      return null;
    }
    return localStorage;
  } catch {
    // 某些沙箱 / 隐私模式下访问 localStorage 本身会抛异常
    return null;
  }
}

function isUserRole(value: unknown): value is UserRole {
  return typeof value === 'string' && (USER_ROLES as readonly string[]).includes(value);
}

function isStoredUserLike(value: unknown): value is Record<string, unknown> {
  if (!value || typeof value !== 'object') {
    return false;
  }
  const record = value as Record<string, unknown>;
  if (!isUserRole(record.role)) {
    return false;
  }
  return typeof record.id === 'number' || typeof record.id === 'string';
}

/** 读取本地 token（无 / 存储不可用时返回 null） */
export function getToken(): string | null {
  const storage = getStorage();
  if (!storage) {
    return null;
  }
  try {
    const token = storage.getItem(TOKEN_STORAGE_KEY);
    return token && token.trim() ? token : null;
  } catch {
    return null;
  }
}

/** 写入 / 清除本地 token（传 null 或空串清除） */
export function setToken(token: string | null): void {
  const storage = getStorage();
  if (!storage) {
    return;
  }
  try {
    if (token) {
      storage.setItem(TOKEN_STORAGE_KEY, token);
    } else {
      storage.removeItem(TOKEN_STORAGE_KEY);
    }
  } catch {
    // 忽略存储不可用 / 配额异常
  }
}

/** 读取本地缓存的用户信息（无 / 解析失败 / 结构非法时返回 null） */
export function getUser(): AuthUser | null {
  const storage = getStorage();
  if (!storage) {
    return null;
  }
  try {
    const raw = storage.getItem(USER_STORAGE_KEY);
    if (!raw) {
      return null;
    }
    const parsed: unknown = JSON.parse(raw);
    if (!isStoredUserLike(parsed)) {
      return null;
    }
    const role = parsed.role;
    if (!isUserRole(role)) {
      return null;
    }
    const user: AuthUser = {
      id: typeof parsed.id === 'number' ? parsed.id : Number(parsed.id) || 0,
      phone: typeof parsed.phone === 'string' ? parsed.phone : '',
      nickname: typeof parsed.nickname === 'string' ? parsed.nickname : null,
      avatarUrl: typeof parsed.avatarUrl === 'string' ? parsed.avatarUrl : null,
      role,
      status: typeof parsed.status === 'string' ? parsed.status : '',
    };
    // 仅当存储对象中存在 email 键（string 或 null）才保留；缺键时保持 undefined
    // （页面以 email === undefined 判断"尚未从服务端加载"）。非法类型忽略。
    if ('email' in parsed && (typeof parsed.email === 'string' || parsed.email === null)) {
      user.email = parsed.email;
    }
    return user;
  } catch {
    return null;
  }
}

/** 写入本地用户信息（传 null 清除） */
export function setUser(user: AuthUser | null): void {
  const storage = getStorage();
  if (!storage) {
    return;
  }
  try {
    if (user) {
      storage.setItem(USER_STORAGE_KEY, JSON.stringify(user));
    } else {
      storage.removeItem(USER_STORAGE_KEY);
    }
  } catch {
    // 忽略存储不可用 / 配额异常
  }
}

/** 保存登录态：token + 用户信息（登录 / 注册成功且角色校验通过后调用） */
export function setAuth(token: string, user: AuthUser): void {
  setToken(token);
  setUser(user);
}

/** 清除登录态：移除 token 与用户信息（登出 / 角色不符 / 401 失效时调用） */
export function clearAuth(): void {
  const storage = getStorage();
  if (!storage) {
    return;
  }
  try {
    storage.removeItem(TOKEN_STORAGE_KEY);
  } catch {
    // 忽略
  }
  try {
    storage.removeItem(USER_STORAGE_KEY);
  } catch {
    // 忽略
  }
}
