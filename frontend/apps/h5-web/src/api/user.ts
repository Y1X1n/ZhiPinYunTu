import { ApiError, extractAuthUser, get, post, request } from '@zpy/shared';
import type { AuthUser } from '@zpy/shared';

/**
 * 个人中心 / 找回密码接口（M8_CONTRACTS §1.2、§1.3、§12.3）：
 * - POST /api/user/auth/code            发送验证码（scene: REGISTER | RESET_PASSWORD）
 * - POST /api/user/auth/password/reset  校验验证码并重置密码
 * - GET  /api/user/me                   当前用户信息（含 M8 新增 email）
 * - PUT  /api/user/me                   修改昵称 / 邮箱（email 传空串表示清空）
 * - POST /api/user/me/avatar            multipart 上传头像（字段 `file`）
 * - PUT  /api/user/me/phone             更换手机号（新手机号 + 当前密码）
 * - PUT  /api/user/me/password          修改密码（旧密码 + 新密码）
 * - POST /api/user/me/deactivate        账号注销（输入登录密码）
 */

/** 验证码场景 */
export type AuthCodeScene = 'REGISTER' | 'RESET_PASSWORD';

/** 验证码发送渠道：EMAIL 邮件 / SMS 短信 */
export type AuthCodeChannel = 'EMAIL' | 'SMS' | string;

export interface SendAuthCodePayload {
  scene: AuthCodeScene;
  account: string;
}

/** POST /api/user/auth/code 响应 */
export interface SendAuthCodeResult {
  channel: AuthCodeChannel;
  expiresInSeconds?: number;
  cooldownSeconds?: number;
}

/** POST /api/user/auth/password/reset 请求体 */
export interface ResetPasswordPayload {
  account: string;
  code: string;
  newPassword: string;
}

/** PUT /api/user/me 请求体（email 传空串表示解除绑定） */
export interface UpdateProfilePayload {
  nickname?: string;
  email?: string | null;
  avatarUrl?: string | null;
}

/** PUT /api/user/me/phone 请求体 */
export interface UpdatePhonePayload {
  newPhone: string;
  password: string;
}

/** PUT /api/user/me/password 请求体 */
export interface ChangePasswordPayload {
  oldPassword: string;
  newPassword: string;
}

function asRecord(value: unknown): Record<string, unknown> | null {
  return value && typeof value === 'object' && !Array.isArray(value)
    ? (value as Record<string, unknown>)
    : null;
}

/**
 * 解析 UserResponse → AuthUser。
 * 共享层 `extractAuthUser` 尚未读取 M8 新增的 `email` 字段，这里补充解析（兼容 `{user:{...}}` 包装）。
 */
function normalizeUser(data: unknown): AuthUser {
  const base = extractAuthUser(data);
  if (!base) {
    throw new ApiError('用户信息解析失败', -1, 200);
  }
  const record = asRecord(data);
  const source = (record ? asRecord(record.user) : null) ?? record;
  if (!source || !('email' in source)) {
    return base;
  }
  return {
    ...base,
    email: typeof source.email === 'string' ? source.email : null,
  };
}

/** POST /api/user/auth/code：发送验证码（找回密码使用 scene=RESET_PASSWORD） */
export function sendAuthCode(payload: SendAuthCodePayload): Promise<SendAuthCodeResult> {
  return post<SendAuthCodeResult>('/user/auth/code', {
    scene: payload.scene,
    account: payload.account.trim(),
  });
}

/** POST /api/user/auth/password/reset：验证码校验通过后重置密码 */
export async function resetPassword(payload: ResetPasswordPayload): Promise<void> {
  await post<null>('/user/auth/password/reset', {
    account: payload.account.trim(),
    code: payload.code.trim(),
    newPassword: payload.newPassword,
  });
}

/** GET /api/user/me：当前登录用户信息（包含 email） */
export async function getMyProfile(): Promise<AuthUser> {
  const data = await get<unknown>('/user/me');
  return normalizeUser(data);
}

/**
 * PUT /api/user/me：修改昵称 / 邮箱（null/空邮箱 = 解除绑定，后端归一为 null；被占用返回 21010）。
 * 返回更新后的用户信息。
 */
export async function updateProfile(payload: UpdateProfilePayload): Promise<AuthUser> {
  const body: Record<string, unknown> = {};
  if (payload.nickname !== undefined) {
    body.nickname = payload.nickname.trim();
  }
  if (payload.email !== undefined) {
    body.email = payload.email === null ? '' : payload.email.trim().toLowerCase();
  }
  if (payload.avatarUrl !== undefined) {
    body.avatarUrl = payload.avatarUrl;
  }
  const data = await request<unknown>('/user/me', { method: 'PUT', body });
  return normalizeUser(data);
}

/**
 * POST /api/user/me/avatar：multipart 上传头像（字段 `file`，jpg/jpeg/png/webp ≤ 2MB；错误 60001/60005/60004）。
 * 经共享 request 发送 FormData：自动带 Bearer、不手动设置 Content-Type（由浏览器生成 boundary），返回 UserResponse。
 */
export async function uploadAvatar(file: File): Promise<AuthUser> {
  const form = new FormData();
  form.append('file', file, file.name || 'avatar.png');
  const data = await request<unknown>('/user/me/avatar', { method: 'POST', body: form });
  return normalizeUser(data);
}

/** PUT /api/user/me/phone：更换手机号（新手机号 + 当前密码），返回更新后的用户信息 */
export async function updatePhone(payload: UpdatePhonePayload): Promise<AuthUser> {
  const data = await request<unknown>('/user/me/phone', {
    method: 'PUT',
    body: { newPhone: payload.newPhone.trim(), password: payload.password },
  });
  return normalizeUser(data);
}

/** PUT /api/user/me/password：修改密码（旧密码错误 20004；新密码 8-64 位） */
export async function changePassword(payload: ChangePasswordPayload): Promise<void> {
  await request<null>('/user/me/password', {
    method: 'PUT',
    body: { oldPassword: payload.oldPassword, newPassword: payload.newPassword },
  });
}

/** POST /api/user/me/deactivate：注销账号（输入登录密码；成功后本地需 clearAuth） */
export async function deactivateAccount(password: string): Promise<void> {
  await post<null>('/user/me/deactivate', { password });
}
