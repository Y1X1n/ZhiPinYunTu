import { get, post, type PageResult, type QueryValue } from '@zpy/shared';
import { fetchBinary, put, saveBlob } from './talentShared';

export function getMyWish(): Promise<Record<string, unknown>> {
  return get('/talent/dev/my/wish');
}

export function submitMyWish(body: Record<string, unknown>): Promise<Record<string, unknown>> {
  return post('/talent/dev/my/wish', body);
}

export function withdrawMyWish(): Promise<Record<string, unknown>> {
  return post('/talent/dev/my/wish/withdraw', {});
}

export function getMySharedPlans(): Promise<Record<string, unknown>[]> {
  return get('/talent/dev/my/plans');
}

export function listDevEmployees(params: Record<string, string | number | undefined> = {}): Promise<PageResult<Record<string, unknown>>> {
  return get('/talent/dev/employees', params as Record<string, QueryValue>);
}

export function getDevEmployeeDetail(employeeId: number): Promise<Record<string, unknown>> {
  return get(`/talent/dev/employees/${employeeId}`);
}

export function addDevEmployeeProject(employeeId: number, body: Record<string, unknown>): Promise<Record<string, unknown>> {
  return post(`/talent/dev/employees/${employeeId}/projects`, body);
}

export function listDevEmployeeWishes(employeeId: number): Promise<Record<string, unknown>[]> {
  return get(`/talent/dev/employees/${employeeId}/wishes`);
}

export function recordDevEmployeeWish(employeeId: number, body: Record<string, unknown>): Promise<Record<string, unknown>> {
  return post(`/talent/dev/employees/${employeeId}/wishes/record`, body);
}

export function listDevPlans(params: Record<string, string | number | undefined> = {}): Promise<PageResult<Record<string, unknown>>> {
  return get('/talent/dev/plans', params as Record<string, QueryValue>);
}

export function createDevPlan(body: Record<string, unknown>): Promise<Record<string, unknown>> {
  return post('/talent/dev/plans', body);
}

export function getDevPlan(id: number): Promise<Record<string, unknown>> {
  return get(`/talent/dev/plans/${id}`);
}

export function saveDevPlanDraft(id: number, body: Record<string, unknown>): Promise<Record<string, unknown>> {
  return put(`/talent/dev/plans/${id}/draft`, body);
}

export function confirmDevPlan(id: number, body: Record<string, unknown>): Promise<Record<string, unknown>> {
  return post(`/talent/dev/plans/${id}/confirm`, body);
}

export function getDevPlanRevisions(id: number, params: Record<string, string | number | undefined> = {}): Promise<Record<string, unknown>> {
  return get(`/talent/dev/plans/${id}/revisions`, params as Record<string, QueryValue>);
}

export function restoreDevPlanRevision(id: number, revision: number, expectedVersion: number): Promise<Record<string, unknown>> {
  return post(`/talent/dev/plans/${id}/revisions/${revision}/restore`, { expectedVersion });
}

export function addDevPlanCommunication(id: number, body: Record<string, unknown>): Promise<Record<string, unknown>> {
  return post(`/talent/dev/plans/${id}/communications`, body);
}

export async function exportDevPlan(id: number): Promise<void> {
  const { blob, fileName } = await fetchBinary(`/talent/dev/plans/${id}/export`);
  saveBlob(blob, fileName || `development_plan_${id}.md`);
}
