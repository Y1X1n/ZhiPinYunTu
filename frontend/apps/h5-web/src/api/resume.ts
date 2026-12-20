import { get, post, request } from '@zpy/shared';
import type {
  Resume,
  ResumeAttachmentParseResult,
  ResumeDiagnosis,
  ResumePayload,
} from './types';

/** GET /api/resume/resumes/mine：本人简历列表（默认简历排前） */
export function getMyResumes(): Promise<Resume[]> {
  return get<Resume[]>('/resume/resumes/mine');
}

/** POST /api/resume/resumes：创建简历（首份自动 isDefault=true） */
export function createResume(payload: ResumePayload): Promise<Resume> {
  return post<Resume>('/resume/resumes', payload);
}

/** PUT /api/resume/resumes/{id}：更新简历 */
export function updateResume(id: string, payload: ResumePayload): Promise<Resume> {
  return request<Resume>(`/resume/resumes/${encodeURIComponent(id)}`, {
    method: 'PUT',
    body: payload,
  });
}

/** POST /api/resume/resumes/{id}/diagnose：AI 简历诊断（可重复调用刷新） */
export function diagnoseResume(id: string): Promise<ResumeDiagnosis> {
  return post<ResumeDiagnosis>(`/resume/resumes/${encodeURIComponent(id)}/diagnose`);
}

/**
 * POST /api/resume/attachments：上传简历附件（multipart 字段 `file`，pdf/doc/docx ≤10MB）
 * 返回 `{fileKey, fileName, parsed}`，不落库；前端确认后走 POST/PUT 保存。
 */
export function uploadResumeAttachment(file: File): Promise<ResumeAttachmentParseResult> {
  const formData = new FormData();
  formData.append('file', file);
  return request<ResumeAttachmentParseResult>('/resume/attachments', {
    method: 'POST',
    body: formData,
  });
}
