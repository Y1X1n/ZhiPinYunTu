import { get, post, type PageResult, type QueryValue } from '@zpy/shared';
import { del, put } from './talentShared';

export interface KbPackageItem {
  id: number;
  versionNo: number;
  name: string;
  status: string;
  isDefault?: boolean;
  itemCount?: number;
  publishedAt?: string | null;
  remark?: string | null;
  version: number;
  [key: string]: unknown;
}

export interface KbEntry {
  id: number;
  packageId: number;
  itemCode: string;
  kbType: 'COMPETENCY' | 'STAR_METHOD' | 'ANCHOR' | 'ATTRACTION' | 'DEV_MEASURE' | string;
  title: string;
  jobFamily?: string | null;
  jobLevel?: string | null;
  positionId?: number | null;
  dimensionCode?: string | null;
  content: string;
  structured: Record<string, unknown>;
  weight?: number | null;
  enabled: boolean;
  vectorStatus?: string;
  version?: number;
  [key: string]: unknown;
}

export function listKbPackages(params: Record<string, string | number | undefined> = {}): Promise<PageResult<KbPackageItem>> {
  return get('/talent/kb/packages', params as Record<string, QueryValue>);
}

export function createKbPackage(body: Record<string, unknown>): Promise<KbPackageItem> {
  return post('/talent/kb/packages', body);
}

export function getKbPackage(id: number): Promise<Record<string, unknown>> {
  return get(`/talent/kb/packages/${id}`);
}

export function updateKbPackage(id: number, body: Record<string, unknown>): Promise<KbPackageItem> {
  return put(`/talent/kb/packages/${id}`, body);
}

export function createKbItem(packageId: number, body: Record<string, unknown>): Promise<KbEntry> {
  return post(`/talent/kb/packages/${packageId}/items`, body);
}

export function updateKbItem(itemId: number, body: Record<string, unknown>): Promise<KbEntry> {
  return put(`/talent/kb/items/${itemId}`, body);
}

export function deleteKbItem(itemId: number, version?: number): Promise<{ deleted: boolean }> {
  return del(`/talent/kb/items/${itemId}`, { version });
}

export function previewKbSearch(packageId: number, body: Record<string, unknown>): Promise<Record<string, unknown>> {
  return post(`/talent/kb/packages/${packageId}/preview-search`, body);
}

export function publishKbPackage(id: number, isDefault = false): Promise<KbPackageItem> {
  return post(`/talent/kb/packages/${id}/publish`, { isDefault });
}

export function archiveKbPackage(id: number, version: number): Promise<KbPackageItem> {
  return post(`/talent/kb/packages/${id}/archive`, { version });
}

export function getKbPackageDiff(id: number, otherId: number): Promise<Record<string, unknown>> {
  return get(`/talent/kb/packages/${id}/diff/${otherId}`);
}

export function rebuildKbVectors(packageId: number): Promise<Record<string, unknown>> {
  return post('/talent/kb/vector/rebuild', { packageId });
}

export function listRuleConfigs(ruleSet?: string): Promise<Record<string, unknown>[]> {
  return get('/talent/rules', { ruleSet } as Record<string, QueryValue>);
}

export function createRuleConfig(body: Record<string, unknown>): Promise<Record<string, unknown>> {
  return post('/talent/rules', body);
}

export function updateRuleConfig(id: number, body: Record<string, unknown>): Promise<Record<string, unknown>> {
  return put(`/talent/rules/${id}`, body);
}

export function trialRunRuleConfig(id: number, batchId?: number): Promise<Record<string, unknown>> {
  return post(`/talent/rules/${id}/trial-run`, { batchId });
}

export function publishRuleConfig(id: number, isActive = true): Promise<Record<string, unknown>> {
  return post(`/talent/rules/${id}/publish`, { isActive });
}
