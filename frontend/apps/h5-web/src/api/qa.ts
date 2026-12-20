import { post } from '@zpy/shared';
import type { QaChatRequest, QaChatResult } from './types';

/**
 * POST /api/ai/qa/chat：求职助手多轮问答（M3_CONTRACTS §5 AI-QA-01/02）。
 * 约束：messages 非空、最后一条 role=user、总条数 ≤ 20、单条 ≤ 2000 字（否则 422）。
 */
export function chatWithAssistant(payload: QaChatRequest): Promise<QaChatResult> {
  return post<QaChatResult>('/ai/qa/chat', payload);
}
