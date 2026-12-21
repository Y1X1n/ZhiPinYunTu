import { API_BASE_URL, ApiError, UNAUTHENTICATED_CODE, clearAuth, getToken, post } from '@zpy/shared';
import type { QaChatRequest, QaChatResult } from './types';

/**
 * POST /api/ai/qa/chat：求职助手多轮问答（M3_CONTRACTS §5 AI-QA-01/02）。
 * 约束：messages 非空、最后一条 role=user、总条数 ≤ 20、单条 ≤ 2000 字（否则 422）。
 */
export function chatWithAssistant(payload: QaChatRequest): Promise<QaChatResult> {
  return post<QaChatResult>('/ai/qa/chat', payload);
}

export interface StreamQaChatOptions {
  /** 收到文本增量帧时回调（增量文本；累积结果由返回的 reply 给出） */
  onDelta?: (delta: string) => void;
  /** 取消信号（组件卸载 / 清空会话时 abort） */
  signal?: AbortSignal;
}

const STREAM_URL = `${API_BASE_URL}/ai/qa/chat/stream`;
const NETWORK_ERROR_MESSAGE = '网络异常，请检查网络连接后重试';
const INTERRUPTED_MESSAGE = '回答中断，请重试';

function isAbortError(err: unknown): boolean {
  return err instanceof DOMException && err.name === 'AbortError';
}

/** 提取 SSE `data:` 行的负载文本（非 data 行 / 空行返回 null） */
function parseSseData(line: string): string | null {
  const normalized = line.replace(/\r$/, '');
  if (!normalized.startsWith('data:')) {
    return null;
  }
  const payload = normalized.slice(5).trim();
  return payload.length > 0 ? payload : null;
}

/**
 * POST /api/ai/qa/chat/stream：求职助手流式问答（M8_CONTRACTS §10.1、§12.3）。
 * - fetch + Bearer token；非 2xx 解析 JSON 错误体抛 ApiError(message, code, httpStatus)；
 * - response.body.getReader() + TextDecoder 逐行解析 SSE `data: ` 行：
 *   `{"delta"}` 累积并回调、`{"done":true}` 或 `[DONE]` 结束、
 *   `{"error":{message}}` 抛 ApiError(message, -1, 200)；
 * - 处理跨 chunk 行拼接；网络异常抛 ApiError('网络异常，请检查网络连接后重试', -1, 0)；
 * - abort 时原样抛出 AbortError（由调用方静默忽略）。
 */
export async function streamQaChat(
  payload: QaChatRequest,
  options: StreamQaChatOptions = {},
): Promise<{ reply: string }> {
  const headers: Record<string, string> = {
    'Content-Type': 'application/json',
    Accept: 'text/event-stream',
  };
  const token = getToken();
  if (token) {
    headers.Authorization = `Bearer ${token}`;
  }

  let response: Response;
  try {
    response = await fetch(STREAM_URL, {
      method: 'POST',
      headers,
      body: JSON.stringify(payload),
      signal: options.signal,
    });
  } catch (err) {
    if (isAbortError(err)) {
      throw err;
    }
    throw new ApiError(NETWORK_ERROR_MESSAGE, -1, 0);
  }

  if (!response.ok) {
    let message = `请求失败（HTTP ${response.status}）`;
    let code = -1;
    try {
      const body = (await response.json()) as { code?: unknown; message?: unknown } | null;
      if (body && typeof body.message === 'string' && body.message) {
        message = body.message;
      }
      if (body && typeof body.code === 'number') {
        code = body.code;
      }
    } catch {
      // 非 JSON 错误体：保留默认文案
    }
    if (response.status === 401 || code === UNAUTHENTICATED_CODE) {
      clearAuth();
    }
    throw new ApiError(message, code, response.status);
  }

  const body = response.body;
  if (!body) {
    throw new ApiError('流式响应不可用，请稍后重试', -1, response.status);
  }

  const reader = body.getReader();
  const decoder = new TextDecoder('utf-8');
  let buffer = '';
  let reply = '';
  let sawDone = false;
  let finished = false;

  const handleLine = (rawLine: string): void => {
    const dataText = parseSseData(rawLine);
    if (!dataText) {
      return;
    }
    if (dataText === '[DONE]') {
      sawDone = true;
      finished = true;
      return;
    }
    let frame: unknown;
    try {
      frame = JSON.parse(dataText);
    } catch {
      // 忽略无法解析的帧
      return;
    }
    if (!frame || typeof frame !== 'object' || Array.isArray(frame)) {
      return;
    }
    const record = frame as Record<string, unknown>;
    const error = record.error;
    if (error && typeof error === 'object' && !Array.isArray(error)) {
      const errorRecord = error as Record<string, unknown>;
      const message =
        typeof errorRecord.message === 'string' && errorRecord.message
          ? errorRecord.message
          : 'AI 服务暂不可用，请稍后重试';
      throw new ApiError(message, -1, 200);
    }
    if (typeof record.delta === 'string' && record.delta.length > 0) {
      reply += record.delta;
      options.onDelta?.(record.delta);
    }
    if (record.done === true) {
      sawDone = true;
      finished = true;
    }
  };

  const flushBuffer = (): void => {
    if (!buffer || finished) {
      return;
    }
    const lines = buffer.split('\n');
    buffer = '';
    for (const line of lines) {
      if (finished) {
        break;
      }
      handleLine(line);
    }
  };

  try {
    while (!finished) {
      const { value, done: streamDone } = await reader.read();
      if (streamDone) {
        buffer += decoder.decode();
        flushBuffer();
        break;
      }
      buffer += decoder.decode(value, { stream: true });
      let newlineIndex = buffer.indexOf('\n');
      while (newlineIndex >= 0 && !finished) {
        const line = buffer.slice(0, newlineIndex);
        buffer = buffer.slice(newlineIndex + 1);
        handleLine(line);
        newlineIndex = buffer.indexOf('\n');
      }
    }
  } catch (err) {
    if (err instanceof ApiError || isAbortError(err)) {
      throw err;
    }
    throw new ApiError(NETWORK_ERROR_MESSAGE, -1, 0);
  } finally {
    try {
      await reader.cancel();
    } catch {
      // 忽略取消 / 释放异常
    }
  }

  if (!sawDone) {
    if (reply.trim().length === 0) {
      throw new ApiError('AI 服务暂不可用，请稍后重试', -1, 200);
    }
    throw new ApiError(INTERRUPTED_MESSAGE, -1, 200);
  }
  return { reply };
}
