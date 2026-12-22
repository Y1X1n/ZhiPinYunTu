import { get, post, type PageResult, type QueryValue } from '@zpy/shared';
import { fetchBinary, uploadForm } from './talentShared';

export interface CoachScenario {
  id: number;
  code: string;
  name: string;
  scenarioType: string;
  defaultMode: string;
  jobFamily: string;
  positionId: number | null;
  kbPackageId: number;
  kbVersionLabel?: string | null;
  candidateStyle: string;
  expectedCheckpoints?: Array<Record<string, unknown>>;
  maxTurns: number;
  [key: string]: unknown;
}

export interface CoachCandidateCard {
  id: number;
  code: string;
  label: string;
  jobFamily: string;
  positionId: number | null;
  resumeSnapshot: Record<string, unknown>;
  publicFacts?: Array<Record<string, unknown>>;
  attractionConcerns?: Array<Record<string, unknown>>;
  [key: string]: unknown;
}

export interface CoachSessionSummary {
  id: number;
  scenarioId: number;
  scenarioName?: string;
  candidateLabel?: string;
  mode: string;
  status: string;
  reportStatus: string;
  turnCount: number;
  overallScore: number | null;
  interviewerUserId?: number;
  orgId?: number | null;
  createdAt?: string;
  startedAt?: string | null;
  completedAt?: string | null;
  [key: string]: unknown;
}

export function listCoachScenarios(jobFamily?: string): Promise<CoachScenario[]> {
  return get('/talent/coach/scenarios', { jobFamily } as Record<string, QueryValue>);
}

export function listCoachCandidates(jobFamily?: string): Promise<CoachCandidateCard[]> {
  return get('/talent/coach/candidates', { jobFamily } as Record<string, QueryValue>);
}

export function createCoachCandidate(body: Record<string, unknown>): Promise<CoachCandidateCard> {
  return post('/talent/coach/candidates', body);
}

export function parseCoachResume(file: File): Promise<Record<string, unknown>> {
  const fd = new FormData();
  fd.append('file', file);
  return uploadForm('/talent/coach/candidates/parse-resume', fd);
}

export function listCoachSessions(params: Record<string, string | number | undefined> = {}): Promise<PageResult<CoachSessionSummary>> {
  return get('/talent/coach/sessions', params as Record<string, QueryValue>);
}

export function createCoachSession(body: Record<string, unknown>): Promise<CoachSessionSummary> {
  return post('/talent/coach/sessions', body);
}

export function startCoachSession(id: number): Promise<Record<string, unknown>> {
  return post(`/talent/coach/sessions/${id}/start`, {});
}

export function getCoachSession(id: number): Promise<Record<string, unknown>> {
  return get(`/talent/coach/sessions/${id}`);
}

export function transcribeCoachAudio(id: number, file: Blob | File, fileName = 'question.wav'): Promise<{ audioKey: string | null; rawAsrText: string; durationMs?: number | null }> {
  const fd = new FormData();
  fd.append('file', file, fileName);
  return uploadForm(`/talent/coach/sessions/${id}/transcribe`, fd);
}

export function submitCoachTurn(id: number, body: Record<string, unknown>): Promise<Record<string, unknown>> {
  return post(`/talent/coach/sessions/${id}/turns`, body);
}

export async function fetchCoachTts(id: number, turnNo: number): Promise<Blob> {
  const { blob } = await fetchBinary(`/talent/coach/sessions/${id}/tts`, undefined, 'POST', { turnNo });
  return blob;
}

export async function fetchCoachAudio(id: number, key: string): Promise<Blob> {
  const { blob } = await fetchBinary(`/talent/coach/sessions/${id}/audio`, { key });
  return blob;
}

export function finishCoachSession(id: number, expectedVersion: number): Promise<Record<string, unknown>> {
  return post(`/talent/coach/sessions/${id}/finish`, { expectedVersion });
}

export function abortCoachSession(id: number, expectedVersion: number): Promise<Record<string, unknown>> {
  return post(`/talent/coach/sessions/${id}/abort`, { expectedVersion });
}

export function retryCoachReport(id: number): Promise<Record<string, unknown>> {
  return post(`/talent/coach/sessions/${id}/report/retry`, {});
}

export function resumeCoachSession(id: number, expectedVersion: number): Promise<Record<string, unknown>> {
  return post(`/talent/coach/sessions/${id}/report/resume`, { expectedVersion });
}

export function getCoachReport(id: number): Promise<Record<string, unknown>> {
  return get(`/talent/coach/sessions/${id}/report`);
}

export function addCoachReportReview(id: number, body: Record<string, unknown>): Promise<Record<string, unknown>> {
  return post(`/talent/coach/sessions/${id}/reviews`, body);
}
