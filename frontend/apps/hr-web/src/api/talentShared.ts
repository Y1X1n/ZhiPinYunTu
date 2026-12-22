import { API_BASE_URL, getToken, request } from '@zpy/shared';
import type { PageResult } from '@zpy/shared';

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
  const resp = await fetch(url, { method, headers, body: payload });
  if (!resp.ok) {
    let message = `下载失败（HTTP ${resp.status}）`;
    try {
      const j = (await resp.json()) as { message?: string };
      if (j?.message) message = j.message;
    } catch {
      // ignore non-json error body
    }
    throw new Error(message);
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
}
