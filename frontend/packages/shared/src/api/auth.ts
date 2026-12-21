import { get, post } from '../request';
import { ApiError } from '../request';
import type { AuthResult, AuthUser, RegisterPayload, UserRole } from '../types';

/**
 * 认证相关 API（固定契约，见 M0-3 任务说明；统一经 `request` 走 `/api` 前缀）：
 * - POST /api/user/auth/login    body { phone, password }            → data: { token, expiresAt, user }
 * - POST /api/user/auth/register body { phone, password, role, nickname } → 同登录结构（自动登录）
 * - GET  /api/user/me            Authorization: Bearer <token>       → data: user 或 { user }
 *
 * 说明：登录 / 注册接口只返回结果、不落本地存储；是否保存由调用方在角色校验通过后 `setAuth`。
 */

const AUTH_BASE = '/user/auth';
const USER_ROLES: readonly UserRole[] = ['SEEKER', 'HR', 'ADMIN'];

function isUserRole(value: unknown): value is UserRole {
  return typeof value === 'string' && (USER_ROLES as readonly string[]).includes(value);
}

function asUserLike(value: unknown): Record<string, unknown> | null {
  if (!value || typeof value !== 'object' || Array.isArray(value)) {
    return null;
  }
  const record = value as Record<string, unknown>;
  if (isUserRole(record.role) && (record.id !== undefined || record.userId !== undefined)) {
    return record;
  }
  return null;
}

function toUserId(value: unknown): number {
  if (typeof value === 'number' && Number.isFinite(value)) {
    return value;
  }
  if (typeof value === 'string' && value.trim() !== '' && Number.isFinite(Number(value))) {
    return Number(value);
  }
  return 0;
}

function normalizeAuthUser(record: Record<string, unknown>): AuthUser {
  const user: AuthUser = {
    id: toUserId(record.id ?? record.userId),
    phone: typeof record.phone === 'string' ? record.phone : '',
    nickname: typeof record.nickname === 'string' ? record.nickname : null,
    avatarUrl: typeof record.avatarUrl === 'string' ? record.avatarUrl : null,
    role: record.role as UserRole,
    status: typeof record.status === 'string' ? record.status : '',
  };
  // 仅当响应对象存在 email 键时设置（string → 字符串，其它 → null）；缺键保持 undefined
  if ('email' in record) {
    user.email = typeof record.email === 'string' ? record.email : null;
  }
  return user;
}

/**
 * 兼容解析用户信息：payload 可能直接是 user，也可能是 `{ user: {...} }` 包装。
 * 无法识别时返回 null。
 */
export function extractAuthUser(payload: unknown): AuthUser | null {
  if (!payload || typeof payload !== 'object' || Array.isArray(payload)) {
    return null;
  }
  const record = payload as Record<string, unknown>;
  const direct = asUserLike(record);
  if (direct) {
    return normalizeAuthUser(direct);
  }
  const nested = asUserLike(record.user);
  if (nested) {
    return normalizeAuthUser(nested);
  }
  return null;
}

function normalizeAuthResult(data: unknown): AuthResult {
  if (!data || typeof data !== 'object') {
    throw new ApiError('登录响应数据格式错误', -1, 200);
  }
  const record = data as Record<string, unknown>;
  const token =
    typeof record.token === 'string'
      ? record.token
      : typeof record.accessToken === 'string'
        ? record.accessToken
        : '';
  if (!token) {
    throw new ApiError('登录响应缺少令牌', -1, 200);
  }
  const user = extractAuthUser(record.user ?? record);
  if (!user) {
    throw new ApiError('登录响应缺少用户信息', -1, 200);
  }
  return {
    token,
    expiresAt: typeof record.expiresAt === 'string' ? record.expiresAt : null,
    user,
  };
}

/** 账号密码登录 */
export async function login(phone: string, password: string): Promise<AuthResult> {
  const data = await post<unknown>(`${AUTH_BASE}/login`, { phone, password });
  return normalizeAuthResult(data);
}

/** 注册并自动登录（HR / SEEKER；管理员账号不开放前端注册） */
export async function register(payload: RegisterPayload): Promise<AuthResult> {
  const data = await post<unknown>(`${AUTH_BASE}/register`, {
    phone: payload.phone,
    password: payload.password,
    role: payload.role,
    nickname: payload.nickname,
  });
  return normalizeAuthResult(data);
}

/** 获取当前登录用户（兼容 data 直接为 user 或 `{ user }` 两种结构） */
export async function fetchMe(): Promise<AuthUser> {
  const data = await get<unknown>('/user/me');
  const user = extractAuthUser(data);
  if (!user) {
    throw new ApiError('当前用户信息解析失败', -1, 200);
  }
  return user;
}
