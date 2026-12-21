/**
 * 业务接口层入口：统一转出 `@zpy/shared` 的请求封装、登录态存储与认证 API，
 * 以及应聘端各业务域 API（职责拆分见同目录 resume/job/application/notify/company/qa/fair/report.ts）。
 * 所有请求统一经 `@zpy/shared` 发起（baseURL `/api`，自动携带 token 与错误封装）。
 */
export {
  API_BASE_URL,
  ApiError,
  clearAuth,
  extractAuthUser,
  fetchMe,
  get,
  getToken,
  getUser,
  login,
  post,
  register,
  request,
  setAuth,
  setToken,
  setUser,
} from '@zpy/shared';
export type {
  ApiResult,
  AuthResult,
  AuthUser,
  QueryValue,
  RegisterPayload,
  RequestOptions,
  UserRole,
} from '@zpy/shared';

export * from './types';
export * from './user';
export * from './resume';
export * from './job';
export * from './application';
export * from './notify';
export * from './company';
export * from './interview';
export * from './offer';
export * from './voice';
export * from './chat';
export * from './qa';
export * from './fair';
export * from './report';
export * from './announcement';
