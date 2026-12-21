import { get, request } from '@zpy/shared';
import type { AuthUser } from '@zpy/shared';

/**
 * 个人中心 / 找回密码接口（/api/user，见 docs/M8_CONTRACTS.md §1.2、§1.3）：
 * - GET  /api/user/me                     当前登录用户（含 email）
 * - PUT  /api/user/me                     修改昵称 / 邮箱（email 传空串表示清空）
 * - POST /api/user/me/avatar              上传头像（multipart 字段名 file，jpg/jpeg/png/webp ≤2MB）
 * - PUT  /api/user/me/phone               更换手机号（body {newPhone, password}）
 * - PUT  /api/user/me/password            修改密码（body {oldPassword, newPassword}）
 * - POST /api/user/me/deactivate          账号注销（body {password}）
 * - POST /api/user/auth/code              发送验证码（body {scene, account}）
 * - POST /api/user/auth/password/reset    验证码重置密码（body {account, code, newPassword}）
 */

/** 用户信息（UserResponse，AuthUser 已含可选 email 字段） */
export type UserProfile = AuthUser;

/** PUT /api/user/me 请求体：email 传空串表示清空邮箱 */
export interface UpdateProfilePayload {
  nickname?: string;
  email?: string;
  avatarUrl?: string;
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

/** POST /api/user/me/deactivate 请求体 */
export interface DeactivatePayload {
  password: string;
}

/** 验证码场景 */
export type AuthCodeScene = 'REGISTER' | 'RESET_PASSWORD';

/** POST /api/user/auth/code 请求体 */
export interface SendAuthCodePayload {
  scene: AuthCodeScene;
  account: string;
}

/** POST /api/user/auth/code 返回 */
export interface AuthCodeResponse {
  channel: 'EMAIL' | 'SMS';
  expiresInSeconds: number;
  cooldownSeconds: number;
}

/** POST /api/user/auth/password/reset 请求体 */
export interface ResetPasswordPayload {
  account: string;
  code: string;
  newPassword: string;
}

/** 当前登录用户（含 email） */
export function fetchProfile(): Promise<UserProfile> {
  return get<UserProfile>('/user/me');
}

/** 修改个人资料（昵称 / 邮箱；email 空串=清空） */
export function updateProfile(payload: UpdateProfilePayload): Promise<UserProfile> {
  return request<UserProfile>('/user/me', { method: 'PUT', body: payload });
}

/** 上传头像（multipart 字段名 file），返回最新用户信息 */
export function uploadAvatar(file: File): Promise<UserProfile> {
  const form = new FormData();
  form.append('file', file);
  return request<UserProfile>('/user/me/avatar', { method: 'POST', body: form });
}

/** 更换手机号（校验当前密码），返回最新用户信息 */
export function updatePhone(payload: UpdatePhonePayload): Promise<UserProfile> {
  return request<UserProfile>('/user/me/phone', { method: 'PUT', body: payload });
}

/** 修改登录密码（校验旧密码） */
export function changePassword(payload: ChangePasswordPayload): Promise<void> {
  return request<void>('/user/me/password', { method: 'PUT', body: payload });
}

/** 账号注销（校验当前密码；成功后旧登录态失效） */
export function deactivateAccount(payload: DeactivatePayload): Promise<void> {
  return request<void>('/user/me/deactivate', { method: 'POST', body: payload });
}

/** 发送验证码（找回密码 / 注册场景） */
export function sendAuthCode(payload: SendAuthCodePayload): Promise<AuthCodeResponse> {
  return request<AuthCodeResponse>('/user/auth/code', { method: 'POST', body: payload });
}

/** 通过验证码重置密码 */
export function resetPassword(payload: ResetPasswordPayload): Promise<void> {
  return request<void>('/user/auth/password/reset', { method: 'POST', body: payload });
}
