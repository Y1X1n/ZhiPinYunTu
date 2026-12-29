import { get, post, type PageResult, type QueryValue } from '@zpy/shared';
import { fetchBinary, put, saveBlob, uploadForm } from './talentShared';

export type { PageResult };

export interface InventoryBatch {
  id: number;
  batchNo: string;
  title: string;
  scopeOrgId: number | null;
  scopeOrgName?: string | null;
  periodLabel: string;
  status: string;
  currentRevision: number;
  employeeRowCount?: number;
  blockerCount?: number;
  warningCount?: number;
  openWarningCount?: number;
  submittedBy?: number | null;
  createdAt?: string;
  updatedAt?: string;
  version: number;
  [key: string]: unknown;
}

export interface InventorySamplePackage {
  code: string;
  name: string;
  description: string;
  expectedIssueHighlights?: string[];
}

export interface InventoryIssue {
  id: number;
  ruleCode: string;
  ruleName?: string;
  severity: 'BLOCKER' | 'WARNING' | 'INFO' | string;
  category: string;
  sheetName?: string | null;
  rowIndex?: number | null;
  bizKey?: string | null;
  fieldName?: string | null;
  rawValue?: string | null;
  expectedDesc?: string | null;
  metricValue?: number | null;
  compareValue?: number | null;
  detail: string;
  status: string;
  relatedRowIds?: number[];
  relatedCount?: number;
  relatedTruncated?: boolean;
  stagingRowId?: number | null;
  [key: string]: unknown;
}

export function listInventoryBatches(params: Record<string, string | number | undefined> = {}): Promise<PageResult<InventoryBatch>> {
  return get('/talent/inventory/batches', params as Record<string, QueryValue>);
}

export function createInventoryBatch(body: Record<string, unknown>): Promise<InventoryBatch> {
  return post('/talent/inventory/batches', body);
}

export function listInventorySamples(): Promise<InventorySamplePackage[]> {
  return get('/talent/inventory/samples');
}

export function getInventoryBatch(id: number): Promise<InventoryBatch> {
  return get(`/talent/inventory/batches/${id}`);
}

export async function downloadInventoryTemplate(format: 'xlsx' | 'csv'): Promise<void> {
  const { blob, fileName } = await fetchBinary('/talent/inventory/template', { format });
  saveBlob(blob, fileName || `talent_inventory_template.${format === 'xlsx' ? 'xlsx' : 'zip'}`);
}

export function uploadInventoryFiles(id: number, files: File[], expectedVersion: number): Promise<Record<string, unknown>> {
  const fd = new FormData();
  files.forEach((f) => fd.append('files', f));
  fd.append('expectedVersion', String(expectedVersion));
  return uploadForm(`/talent/inventory/batches/${id}/imports`, fd);
}

export function importInventorySample(id: number, samplePackageCode: string, expectedVersion: number): Promise<Record<string, unknown>> {
  return post(`/talent/inventory/batches/${id}/imports`, { samplePackageCode, expectedVersion });
}

export function validateInventoryBatch(id: number, expectedVersion: number): Promise<Record<string, unknown>> {
  return post(`/talent/inventory/batches/${id}/validate`, { expectedVersion });
}

export function getInventoryReconcile(id: number): Promise<Record<string, unknown>> {
  return get(`/talent/inventory/batches/${id}/reconcile`);
}

export function getInventoryStagingRows(id: number, params: Record<string, string | number | undefined> = {}): Promise<PageResult<Record<string, unknown>>> {
  return get(`/talent/inventory/batches/${id}/staging-rows`, params as Record<string, QueryValue>);
}

export interface RelatedLocation {
  stagingRowId: number;
  sheetName: string;
  rowIndex: number;
}

export function getRelatedInventoryRows(id: number, issueId: number, revision: number, page: number):
  Promise<{ revision: number; total: number; items: RelatedLocation[] }> {
  return get('/talent/inventory/batches/' + id + '/issues/' + issueId + '/related-rows',
    { revision, page, pageSize: 50 });
}

export function getInventoryIssues(id: number, params: Record<string, string | number | undefined> = {}): Promise<PageResult<InventoryIssue>> {
  return get(`/talent/inventory/batches/${id}/issues`, params as Record<string, QueryValue>);
}

export function ackInventoryIssue(id: number, issueId: number, handleNote: string, expectedVersion: number): Promise<InventoryIssue> {
  return post(`/talent/inventory/batches/${id}/issues/${issueId}/ack`, { handleNote, expectedVersion });
}

export function getInventoryStats(id: number, mode: 'RAW' | 'DEDUP_PREVIEW' | 'CALIBRATION_DRAFT' | 'OFFICIAL' = 'RAW'): Promise<Record<string, unknown>> {
  return get(`/talent/inventory/batches/${id}/stats`, { mode });
}

export function getInventorySuccessors(id: number, keyOnly = true): Promise<Record<string, unknown>> {
  return get(`/talent/inventory/batches/${id}/successors`, { keyOnly });
}

export function getInventoryCalibrations(id: number): Promise<Record<string, unknown>[]> {
  return get(`/talent/inventory/batches/${id}/calibrations`);
}

export function saveInventoryCalibration(id: number, employeeNo: string, body: Record<string, unknown>): Promise<Record<string, unknown>> {
  return put(`/talent/inventory/batches/${id}/calibrations/${encodeURIComponent(employeeNo)}`, body);
}

export function submitInventoryBatch(id: number, expectedVersion: number, comment?: string): Promise<Record<string, unknown>> {
  return post(`/talent/inventory/batches/${id}/submit`, { expectedVersion, comment });
}

export function withdrawInventoryBatch(id: number, comment?: string): Promise<Record<string, unknown>> {
  return post(`/talent/inventory/batches/${id}/withdraw`, { comment });
}

export function approveInventoryBatch(id: number, expectedVersion: number, submitSnapshotHash?: string, comment?: string): Promise<Record<string, unknown>> {
  return post(`/talent/inventory/batches/${id}/approve`, { expectedVersion, submitSnapshotHash, comment });
}

export function rejectInventoryBatch(id: number, expectedVersion: number, comment: string): Promise<Record<string, unknown>> {
  return post(`/talent/inventory/batches/${id}/reject`, { expectedVersion, comment });
}

export function generateInventoryInsights(id: number, force = false): Promise<Record<string, unknown>> {
  return post(`/talent/inventory/batches/${id}/insights`, { force });
}

export function getInventoryInsights(id: number): Promise<Record<string, unknown>> {
  return get(`/talent/inventory/batches/${id}/insights`);
}

export async function exportInventoryCsv(id: number, type: string): Promise<void> {
  const { blob, fileName } = await fetchBinary(`/talent/inventory/batches/${id}/export`, { type });
  saveBlob(blob, fileName || `inventory_${type}_${id}.csv`);
}

export function getInventoryApprovals(id: number): Promise<Record<string, unknown>[]> {
  return get(`/talent/inventory/batches/${id}/approvals`);
}
