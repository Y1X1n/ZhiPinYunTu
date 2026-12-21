/**
 * 业务接口层入口：统一转出 `@zpy/shared` 的请求封装、登录态存储与认证 API，
 * 以及管理端业务接口：
 * - `./admin`：企业认证审核、职位内容风控（M1/M2）
 * - `./fair`：招聘会管理、参展报名审核（M3）
 * - `./report`：职位举报处理（M3）
 * - `./user`：用户管理（M3）
 * - `./analytics`：数据总览、AI 运营分析 / 趋势预测与报表导出（M3 / M8）
 * - `./logs`：操作日志聚合与中枢任务观测（M4）
 * - `./rbac`：当前管理员 / 角色权限 / 管理员账号（M7）
 * - `./settings`：数据字典 / 公告管理 / 风控规则 / 敏感词库（M7）
 * - `./channels`：渠道分发（渠道 CRUD / 测试推送 / 事件列表，M8）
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
export * from './fair';
export * from './report';
export * from './user';
export * from './analytics';
export * from './logs';
export * from './rbac';
export * from './settings';
export * from './channels';
