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

/** 三端用户角色（PRD 9.1：求职者 / HR / 管理员；枚举值待后端接口联调后最终对齐） */
export type UserRole = 'SEEKER' | 'HR' | 'ADMIN';
