import { get, post, type QueryValue } from '@zpy/shared';
import { del, put, type PageResult, type TalentContextInfo } from './talentShared';

export function getTalentContext(): Promise<TalentContextInfo> {
  return get<TalentContextInfo>('/talent/me/context');
}

export function initializeTalentOwner(): Promise<{ initialized: boolean; role: string }> {
  return post('/talent/me/initialize-owner', {});
}

export interface OrgTreeNode {
  id: number;
  orgCode: string;
  orgName: string;
  parentId: number | null;
  employeeCount?: number;
  children?: OrgTreeNode[];
}

export function getOrgTree(): Promise<OrgTreeNode[]> {
  return get<OrgTreeNode[]>('/talent/orgs/tree');
}

export interface PositionItem {
  id: number;
  positionCode: string;
  positionName: string;
  orgId: number | null;
  jobFamily: string;
  isKeyPosition: boolean;
  minSuccessors: number;
}

export function getTalentPositions(jobFamily?: string): Promise<PositionItem[]> {
  return get<PositionItem[]>('/talent/positions', { jobFamily } as Record<string, QueryValue>);
}

export interface JobLevelItem {
  id: number;
  jobFamily: string;
  levelCode: string;
  levelName: string;
  levelRank: number;
}

export function getTalentJobLevels(jobFamily?: string): Promise<JobLevelItem[]> {
  return get<JobLevelItem[]>('/talent/job-levels', { jobFamily } as Record<string, QueryValue>);
}

export interface TalentMemberRoleRow {
  id: number;
  userId: number;
  phoneMasked?: string | null;
  nickname?: string | null;
  roleCode: string;
  scopeOrgId: number | null;
  scopeOrgName?: string | null;
  employeeId: number | null;
  employeeNo?: string | null;
  extraPermissions: string[];
  enabled: boolean;
  version: number;
  [key: string]: unknown;
}

export function listTalentMembers(params: Record<string, string | number | undefined> = {}): Promise<PageResult<TalentMemberRoleRow>> {
  return get<PageResult<TalentMemberRoleRow>>('/talent/members', params as Record<string, QueryValue>);
}

export function createTalentMemberRole(body: Record<string, unknown>): Promise<TalentMemberRoleRow> {
  return post('/talent/members/roles', body);
}

export function updateTalentMemberRole(id: number, body: Record<string, unknown>): Promise<TalentMemberRoleRow> {
  return put(`/talent/members/roles/${id}`, body);
}

export function deleteTalentMemberRole(id: number, expectedVersion: number): Promise<{ removed: boolean }> {
  return del(`/talent/members/roles/${id}`, { expectedVersion });
}

export function getTalentAuditEvents(params: Record<string, string | number | undefined> = {}): Promise<PageResult<Record<string, unknown>>> {
  return get('/talent/audit-events', params as Record<string, QueryValue>);
}
