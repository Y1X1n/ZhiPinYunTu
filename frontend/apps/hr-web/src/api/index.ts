/**
 * 业务接口层入口：统一转出 `@zpy/shared` 的请求封装、登录态存储与认证 API，
 * 以及招聘端各业务域 API（企业认证 / 企业主页 / 企业成员 / 职位 / 投递候选人 / 沟通 / 面试邀约与录音 / Offer / 招聘会 / 招聘数据与预测 / 人才搜索 / 公共数据字典 / 个人中心与通知偏好）。
 * 所有业务 API 统一通过 `@zpy/shared` 发起请求（baseURL `/api`）。
 */
export {
  API_BASE_URL,
  ApiError,
  UNAUTHENTICATED_CODE,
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
  PageQuery,
  PageResult,
  QueryValue,
  RegisterPayload,
  RequestOptions,
  UserRole,
} from '@zpy/shared';
export * from './company';
export * from './member';
export * from './job';
export * from './application';
export * from './conversation';
export * from './interview';
export * from './offer';
export * from './fair';
export * from './analytics';
export * from './talent';
export * from './dict';
export * from './user';
export * from './notify';
