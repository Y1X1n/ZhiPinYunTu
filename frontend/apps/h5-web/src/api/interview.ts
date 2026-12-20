import { get, post, request } from '@zpy/shared';
import type { PageResult } from '@zpy/shared';
import type {
  EntityId,
  InterviewAnswerPayload,
  InterviewAnswerResult,
  InterviewInviteItem,
  InterviewSessionView,
  InterviewTranscribeResult,
} from './types';

/** GET /api/application/interview-invites/mine：本人面试邀约分页列表（按创建时间倒序） */
export function getMyInterviewInvites(params: {
  page?: number;
  pageSize?: number;
}): Promise<PageResult<InterviewInviteItem>> {
  return get<PageResult<InterviewInviteItem>>('/application/interview-invites/mine', {
    page: params.page ?? 1,
    pageSize: params.pageSize ?? 10,
  });
}

/** POST /api/application/interview-invites/{id}/confirm：确认参加面试（仅 PENDING） */
export function confirmInterviewInvite(id: EntityId): Promise<InterviewInviteItem> {
  return post<InterviewInviteItem>(
    `/application/interview-invites/${encodeURIComponent(String(id))}/confirm`,
  );
}

/** POST /api/application/interview-invites/{id}/decline：拒绝面试邀约（仅 PENDING） */
export function declineInterviewInvite(id: EntityId): Promise<InterviewInviteItem> {
  return post<InterviewInviteItem>(
    `/application/interview-invites/${encodeURIComponent(String(id))}/decline`,
  );
}

/** POST /api/application/interviews/{inviteId}/start：进入 AI 面试房间（断点恢复，幂等） */
export function startInterview(inviteId: EntityId): Promise<InterviewSessionView> {
  return post<InterviewSessionView>(
    `/application/interviews/${encodeURIComponent(String(inviteId))}/start`,
  );
}

/** GET /api/application/interviews/{inviteId}/session：查询当前面试会话视图 */
export function getInterviewSession(inviteId: EntityId): Promise<InterviewSessionView> {
  return get<InterviewSessionView>(
    `/application/interviews/${encodeURIComponent(String(inviteId))}/session`,
  );
}

/** POST /api/application/interviews/{inviteId}/answers：提交主问题 / 追问作答 */
export function submitInterviewAnswer(
  inviteId: EntityId,
  payload: InterviewAnswerPayload,
): Promise<InterviewAnswerResult> {
  return post<InterviewAnswerResult>(
    `/application/interviews/${encodeURIComponent(String(inviteId))}/answers`,
    payload,
  );
}

/**
 * POST /api/application/interviews/{inviteId}/transcribe：上传录音转写（multipart 字段 `file`）
 * 成功返回 `{text, audioKey}`，失败（含 50002 ASR_FAILED）由调用方提示改用文字作答。
 */
export function transcribeInterviewAudio(
  inviteId: EntityId,
  file: Blob,
  fileName?: string,
): Promise<InterviewTranscribeResult> {
  const formData = new FormData();
  if (fileName) {
    formData.append('file', file, fileName);
  } else {
    formData.append('file', file);
  }
  return request<InterviewTranscribeResult>(
    `/application/interviews/${encodeURIComponent(String(inviteId))}/transcribe`,
    { method: 'POST', body: formData },
  );
}
