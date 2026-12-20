import type { ApiResult } from './types';
import { clearAuth, getToken } from './auth';

/** 保持 `@zpy/shared/request` 既有导出兼容：token 存取实现位于 `./auth` */
export { TOKEN_STORAGE_KEY, getToken, setToken } from './auth';

/** 所有环境统一的 API 前缀：开发环境由 Vite 代理到网关 http://localhost:18080（DEV_STANDARDS §2.1、§7） */
export const API_BASE_URL = '/api';

/** 未登录 / Token 失效业务错误码（docs/error-codes.md：20001 UNAUTHENTICATED） */
export const UNAUTHENTICATED_CODE = 20001;

export type QueryValue = string | number | boolean | null | undefined;

export interface RequestOptions extends Omit<RequestInit, 'body' | 'headers'> {
  /** 查询参数，自动拼接到 URL（null / undefined 忽略） */
  params?: Record<string, QueryValue>;
  /** 请求体：普通对象走 JSON 序列化；FormData / Blob / string 原样发送 */
  body?: unknown;
  headers?: Record<string, string>;
}

/**
 * 统一错误：HTTP 非 2xx 或业务码 code !== 0 时抛出。
 * - `code`：业务错误码（响应体 code；解析失败 / 网络异常为 -1）
 * - `httpStatus`：HTTP 状态码（网络异常为 0）
 * - `message`：优先使用后端返回的 message，可直接展示给用户
 */
export class ApiError extends Error {
  readonly code: number;
  readonly httpStatus: number;
  /** @deprecated 等价于 `httpStatus`，保留旧字段名兼容 */
  readonly status: number;

  constructor(message: string, code: number, httpStatus: number) {
    super(message);
    this.name = 'ApiError';
    this.code = code;
    this.httpStatus = httpStatus;
    this.status = httpStatus;
  }
}

function buildUrl(path: string, params?: Record<string, QueryValue>): string {
  const url = /^https?:\/\//i.test(path)
    ? path
    : `${API_BASE_URL}${path.startsWith('/') ? path : `/${path}`}`;

  if (!params) {
    return url;
  }

  const search = new URLSearchParams();
  for (const [key, value] of Object.entries(params)) {
    if (value !== undefined && value !== null) {
      search.append(key, String(value));
    }
  }
  const query = search.toString();
  if (!query) {
    return url;
  }
  return `${url}${url.includes('?') ? '&' : '?'}${query}`;
}

/**
 * 统一请求封装：fetch + 相对 baseURL `/api` + 统一 JSON 解析与错误抛出。
 * - 自动注入 `Authorization: Bearer <token>`（本地存在 token 时）；
 * - 成功（HTTP 2xx 且 body.code === 0）返回 data；
 * - 失败（HTTP 非 2xx / body.code !== 0 / 网络异常）抛出 ApiError（含 code、message、httpStatus）；
 * - HTTP 401 或业务码 20001 时清除本地登录态（token + user），但不在此处硬跳转，
 *   由调用方或路由守卫负责重定向到登录页（避免循环跳转）。
 */
export async function request<T = unknown>(
  path: string,
  options: RequestOptions = {},
): Promise<T> {
  const { params, body, headers, ...init } = options;

  const requestHeaders: Record<string, string> = {
    Accept: 'application/json',
    ...headers,
  };

  let payload: BodyInit | undefined;
  if (body !== undefined && body !== null) {
    if (typeof body === 'string' || body instanceof FormData || body instanceof Blob) {
      payload = body;
    } else {
      if (!requestHeaders['Content-Type']) {
        requestHeaders['Content-Type'] = 'application/json';
      }
      payload = JSON.stringify(body);
    }
  }

  const token = getToken();
  if (token && !requestHeaders.Authorization) {
    requestHeaders.Authorization = `Bearer ${token}`;
  }

  let response: Response;
  try {
    response = await fetch(buildUrl(path, params), {
      ...init,
      headers: requestHeaders,
      body: payload,
    });
  } catch {
    throw new ApiError('网络异常，请检查网络连接后重试', -1, 0);
  }

  if (response.status === 204) {
    return undefined as T;
  }

  let result: ApiResult<T> | null;
  try {
    result = (await response.json()) as ApiResult<T> | null;
  } catch {
    if (response.status === 401) {
      clearAuth();
    }
    throw new ApiError(
      response.ok ? '响应数据解析失败' : `请求失败（HTTP ${response.status}）`,
      -1,
      response.status,
    );
  }

  if (!result || typeof result !== 'object') {
    throw new ApiError(
      response.ok ? '响应数据格式错误' : `请求失败（HTTP ${response.status}）`,
      -1,
      response.status,
    );
  }

  const code = typeof result.code === 'number' ? result.code : -1;

  if (!response.ok || code !== 0) {
    // 登录态失效：清除本地 token / user，交由调用方或路由守卫跳转登录页
    if (response.status === 401 || code === UNAUTHENTICATED_CODE) {
      clearAuth();
    }
    throw new ApiError(
      result.message || `请求失败（HTTP ${response.status}）`,
      code,
      response.status,
    );
  }

  return result.data;
}

/** 语法糖：GET 查询 */
export function get<T = unknown>(path: string, params?: Record<string, QueryValue>): Promise<T> {
  return request<T>(path, { method: 'GET', params });
}

/** 语法糖：POST 提交 */
export function post<T = unknown>(path: string, body?: unknown): Promise<T> {
  return request<T>(path, { method: 'POST', body });
}
