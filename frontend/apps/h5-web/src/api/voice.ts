import { ApiError, getToken } from '@zpy/shared';

export type TtsVoiceId = 'stella' | 'tide';

/**
 * POST /api/ai/voice/tts（AI-VOC-02）：文本 → 语音音频（audio/wav Blob）。
 * 响应为二进制音频流（非 Result 信封）；错误响应为 AI 服务统一错误体 {code,message,requirement}。
 */
export async function synthesizeSpeech(
  text: string,
  options: { voiceId?: TtsVoiceId; signal?: AbortSignal } = {},
): Promise<Blob> {
  const headers: Record<string, string> = { 'Content-Type': 'application/json' };
  const token = getToken();
  if (token) {
    headers.Authorization = `Bearer ${token}`;
  }
  let response: Response;
  try {
    response = await fetch('/api/ai/voice/tts', {
      method: 'POST',
      headers,
      body: JSON.stringify({ text, voiceId: options.voiceId ?? 'stella' }),
      signal: options.signal,
    });
  } catch (err) {
    if (err instanceof DOMException && err.name === 'AbortError') {
      throw err;
    }
    throw new ApiError('语音播报暂不可用，请稍后重试', -1, 0);
  }
  if (!response.ok) {
    let message = '语音播报暂不可用，请稍后重试';
    try {
      const body = (await response.json()) as { message?: unknown };
      if (typeof body?.message === 'string' && body.message) {
        message = body.message;
      }
    } catch {
      // 非 JSON 错误体：使用默认提示
    }
    throw new ApiError(message, -1, response.status);
  }
  const blob = await response.blob();
  if (blob.size <= 0) {
    throw new ApiError('语音播报暂不可用，请稍后重试', -1, response.status);
  }
  return blob.type ? blob : new Blob([blob], { type: 'audio/wav' });
}
