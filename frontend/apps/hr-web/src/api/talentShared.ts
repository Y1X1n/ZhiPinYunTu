import { API_BASE_URL, ApiError, UNAUTHENTICATED_CODE, clearAuth, getToken, request } from '@zpy/shared';
import type { ApiResult, PageResult } from '@zpy/shared';

export type { PageResult };

export function put<T = unknown>(path: string, body?: unknown): Promise<T> {
  return request<T>(path, { method: 'PUT', body });
}

export function del<T = unknown>(path: string, params?: Record<string, string | number | boolean | null | undefined>): Promise<T> {
  return request<T>(path, { method: 'DELETE', params });
}

export function uploadForm<T = unknown>(path: string, formData: FormData, method = 'POST'): Promise<T> {
  return request<T>(path, { method, body: formData });
}

/**
 * 解析错误响应体为 ApiError（与 api/interview.ts fetchInterviewRecordingBlob 一致）：
 * 兼容 HTTP 非 2xx 与 HTTP 200 + Result 信封（BizException）两种形态，优先取后端 message；
 * 401 / 20001 时清除本地登录态，由路由守卫接管跳转。
 */
async function parseErrorBody(resp: Response, fallback: string): Promise<ApiError> {
  let message = fallback;
  let code = -1;
  try {
    const body = (await resp.json()) as Partial<ApiResult<unknown>>;
    if (body && typeof body.message === 'string' && body.message) {
      message = body.message;
    }
    if (body && typeof body.code === 'number') {
      code = body.code;
    }
  } catch {
    // 非 JSON 错误体：使用兜底文案
  }
  if (resp.status === 401 || code === UNAUTHENTICATED_CODE) {
    clearAuth();
  }
  return new ApiError(message, code, resp.status);
}

/** 二进制下载（录音 / 模板 / 导出 CSV / 纪要），返回 Blob 与 Content-Disposition 文件名（若有） */
export async function fetchBinary(
  path: string,
  params?: Record<string, string | number | boolean | null | undefined>,
  method = 'GET',
  body?: unknown,
): Promise<{ blob: Blob; fileName: string | null }> {
  const search = new URLSearchParams();
  if (params) {
    for (const [k, v] of Object.entries(params)) {
      if (v !== undefined && v !== null) search.append(k, String(v));
    }
  }
  const qs = search.toString();
  const url = `${API_BASE_URL}${path.startsWith('/') ? path : `/${path}`}${qs ? `?${qs}` : ''}`;
  const headers: Record<string, string> = {};
  const token = getToken();
  if (token) headers.Authorization = `Bearer ${token}`;
  let payload: BodyInit | undefined;
  if (body !== undefined && body !== null) {
    headers['Content-Type'] = 'application/json';
    payload = JSON.stringify(body);
  }
  let resp: Response;
  try {
    resp = await fetch(url, { method, headers, body: payload });
  } catch {
    throw new ApiError('网络异常，请检查网络连接后重试', -1, 0);
  }
  if (!resp.ok) {
    throw await parseErrorBody(resp, `下载失败（HTTP ${resp.status}）`);
  }
  // 业务异常以 HTTP 200 + JSON Result 信封返回（如 20003 无权限 / 43001 未关联企业）：
  // 此时响应体不是文件，必须抛出 ApiError 而不是返回一个损坏的 Blob
  const contentType = resp.headers.get('Content-Type') ?? '';
  if (contentType.includes('application/json')) {
    throw await parseErrorBody(resp, '下载失败，请稍后重试');
  }
  const blob = await resp.blob();
  const cd = resp.headers.get('Content-Disposition') || '';
  const match = /filename\*?=(?:UTF-8'')?["']?([^;"']+)/i.exec(cd);
  const fileName = match ? decodeURIComponent(match[1].trim()) : null;
  return { blob, fileName };
}

/** 触发浏览器保存文件（纯本地下载，不打开新窗口） */
export function saveBlob(blob: Blob, fileName: string): void {
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = fileName;
  document.body.appendChild(a);
  a.click();
  document.body.removeChild(a);
  window.setTimeout(() => URL.revokeObjectURL(url), 1000);
}

export interface TalentContextInfo {
  userId: number;
  companyId: number;
  orgIds: number[];
  dataScope: 'ALL_COMPANY' | 'ORG_TREE' | string;
  roles: string[];
  permissions: string[];
  employeeId: number | null;
  canInitializeSelf?: boolean;
  /** 后端 /talent/me/context 直接给出：是否可见「我的发展意愿」入口（等价于持有 dev:wish_self）；旧后端可能不返回 */
  hasWishSelfEntry?: boolean;
}
