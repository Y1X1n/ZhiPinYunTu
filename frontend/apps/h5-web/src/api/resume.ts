import { get, post, request } from '@zpy/shared';
import type {
  Resume,
  ResumeAttachmentParseResult,
  ResumeDiagnosis,
  ResumePayload,
  ResumeVisibility,
  ResumeVisibilityResult,
} from './types';

/** GET /api/resume/resumes/mine：本人简历列表（默认简历排前） */
export function getMyResumes(): Promise<Resume[]> {
  return get<Resume[]>('/resume/resumes/mine');
}

/**
 * POST /api/resume/resumes：创建简历（首份自动 isDefault=true）。
 * 「新建简历」场景传最小初始数据（见 ResumeView 的 minimalResumePayload）。
 */
export function createResume(payload: ResumePayload): Promise<Resume> {
  return post<Resume>('/resume/resumes', payload);
}

/** PUT /api/resume/resumes/{id}：更新简历（不包含 visibility，后端保留原可见性） */
export function updateResume(id: string, payload: ResumePayload): Promise<Resume> {
  return request<Resume>(`/resume/resumes/${encodeURIComponent(id)}`, {
    method: 'PUT',
    body: payload,
  });
}

/** POST /api/resume/resumes/{id}/default：将简历设为默认（同用户其余置非默认），返回简历对象 */
export function setDefaultResume(id: string): Promise<Resume> {
  return post<Resume>(`/resume/resumes/${encodeURIComponent(id)}/default`);
}

/**
 * PUT /api/resume/resumes/{id}/visibility：设置简历可见性（M4_CONTRACTS §2）。
 * body `{visibility}`（非法 10002）；返回 `{id, visibility}`。
 */
export function setResumeVisibility(
  id: string,
  visibility: ResumeVisibility,
): Promise<ResumeVisibilityResult> {
  return request<ResumeVisibilityResult>(`/resume/resumes/${encodeURIComponent(id)}/visibility`, {
    method: 'PUT',
    body: { visibility },
  });
}

/** DELETE /api/resume/resumes/{id}：删除简历（本人；删默认简历时后端自动把剩余最早一份设为默认） */
export function deleteResume(id: string): Promise<void> {
  return request<void>(`/resume/resumes/${encodeURIComponent(id)}`, { method: 'DELETE' });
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
