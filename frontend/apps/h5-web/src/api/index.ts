/**
 * 业务接口层入口：统一转出 `@zpy/shared` 的请求封装、登录态存储与认证 API。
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
  QueryValue,
  RegisterPayload,
  RequestOptions,
  UserRole,
} from '@zpy/shared';
