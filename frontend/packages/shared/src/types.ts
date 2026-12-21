/**
 * 智聘云图前端公共类型（@zpy/shared）
 * 与后端统一响应体 / 分页约定对齐，见 docs/DEV_STANDARDS.md §4.1、§4.2。
 */

/** 后端统一响应体：code=0 成功；非 0 为业务错误码（docs/error-codes.md） */
export interface ApiResult<T = unknown> {
  code: number;
  message: string;
  data: T;
  traceId?: string;
}

/** 分页查询参数：page 从 1 起，pageSize 默认 20、最大 100 */
export interface PageQuery {
  page: number;
  pageSize: number;
}

/** 分页结果：items 为当前页数据 */
export interface PageResult<T> {
  total: number;
  page: number;
  pageSize: number;
  items: T[];
}

/** 三端用户角色（PRD 9.1：求职者 / HR / 管理员；与后端 UserRole 枚举对齐） */
export type UserRole = 'SEEKER' | 'HR' | 'ADMIN';

/** 登录用户信息（POST /api/user/auth/login、POST /api/user/auth/register、GET /api/user/me） */
export interface AuthUser {
  /** 用户 id */
  id: number;
  /** 手机号 */
  phone: string;
  /** 昵称（后端可能返回 null，展示时回退手机号） */
  nickname: string | null;
  /** 头像 URL（可能为 null） */
  avatarUrl: string | null;
  /** 联系邮箱（可能为 null；M8 个人中心） */
  email?: string | null;
  /** 角色：求职者 / HR / 管理员 */
  role: UserRole;
  /** 账号状态（如 ACTIVE） */
  status: string;
}

/** 登录 / 注册成功返回的数据（统一响应体中的 data 字段） */
export interface AuthResult {
  /** JWT 令牌 */
  token: string;
  /** 过期时间（ISO-8601；后端未返回时为 null） */
  expiresAt: string | null;
  /** 当前登录用户 */
  user: AuthUser;
}

/** 注册请求体（POST /api/user/auth/register；管理员账号不开放前端注册） */
export interface RegisterPayload {
  phone: string;
  password: string;
  role: Exclude<UserRole, 'ADMIN'>;
  nickname: string;
}
