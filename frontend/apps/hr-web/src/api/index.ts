/**
 * 业务接口层入口（M0 占位）。
 * 后续所有业务 API 统一通过 `@zpy/shared/request` 发起请求（baseURL `/api`），
 * 示例：import { request } from '@zpy/shared/request';
 */
export { API_BASE_URL, ApiError, get, getToken, post, request, setToken } from '@zpy/shared/request';
export type { QueryValue, RequestOptions } from '@zpy/shared/request';
