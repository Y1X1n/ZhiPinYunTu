/**
 * 业务接口层入口：统一转出 `@zpy/shared` 的请求封装、登录态存储与认证 API，
 * 以及管理端 M1 业务接口（`./admin`：企业认证审核、职位内容风控）。
 * 后续业务 API 统一通过 `@zpy/shared` 发起请求（baseURL `/api`）。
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
  PageResult,
  QueryValue,
  RegisterPayload,
  RequestOptions,
  UserRole,
} from '@zpy/shared';
export * from './admin';
