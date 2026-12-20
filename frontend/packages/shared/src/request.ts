import type { ApiResult } from './types';

/** 所有环境统一的 API 前缀：开发环境由 Vite 代理到网关 http://localhost:18080（DEV_STANDARDS §2.1、§7） */
export const API_BASE_URL = '/api';

/** 本地存储中的登录令牌键名（M0 约定，待后端登录接口联调后确认） */
export const TOKEN_STORAGE_KEY = 'zpy_token';

export type QueryValue = string | number | boolean | null | undefined;

export interface RequestOptions extends Omit<RequestInit, 'body' | 'headers'> {
  /** 查询参数，自动拼接到 URL（null / undefined 忽略） */
  params?: Record<string, QueryValue>;
  /** 请求体：普通对象走 JSON 序列化；FormData / Blob / string 原样发送 */
  body?: unknown;
  headers?: Record<string, string>;
}

/** 统一错误：HTTP 非 2xx 或业务码 code !== 0 时抛出 */
export class ApiError extends Error {
  readonly code: number;
  readonly status: number;

  constructor(message: string, code: number, status: number) {
    super(message);
    this.name = 'ApiError';
    this.code = code;
    this.status = status;
  }
}

/** 读取本地 token（占位；存储不可用时返回 null） */
export function getToken(): string | null {
  try {
    return globalThis.localStorage?.getItem(TOKEN_STORAGE_KEY) ?? null;
  } catch {
    return null;
  }
}

/** 写入 / 清除本地 token（占位） */
export function setToken(token: string | null): void {
  try {
    if (token) {
      globalThis.localStorage?.setItem(TOKEN_STORAGE_KEY, token);
    } else {
      globalThis.localStorage?.removeItem(TOKEN_STORAGE_KEY);
    }
  } catch {
    // 忽略隐私模式等存储不可用场景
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
 * 轻量请求封装占位：fetch + 相对 baseURL `/api` + 统一 JSON 解析与错误抛出。
 * - 成功（HTTP 2xx 且 code === 0）返回 data；
 * - 失败抛出 ApiError（携带 HTTP 状态码与业务错误码）。
 * TODO(M1)：按 DEV_STANDARDS §7 补齐 401 跳登录、错误码统一提示、超时 / 取消。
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

  const response = await fetch(buildUrl(path, params), {
    ...init,
    headers: requestHeaders,
    body: payload,
  });

  if (response.status === 204) {
    return undefined as T;
  }

  let result: ApiResult<T>;
  try {
    result = (await response.json()) as ApiResult<T>;
  } catch {
    throw new ApiError(
      response.ok ? '响应数据解析失败' : `请求失败（HTTP ${response.status}）`,
      -1,
      response.status,
    );
  }

  if (!response.ok || result.code !== 0) {
    throw new ApiError(
      result.message || `请求失败（HTTP ${response.status}）`,
      typeof result.code === 'number' ? result.code : -1,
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
