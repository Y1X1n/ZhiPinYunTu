import { asRecord, normalizePotential, normalizeReadiness, potentialLabel, readinessLabel } from './inventoryMeta';

// Canonical import columns and the spreadsheet headings accepted by InventoryParser.
const headings: Record<string, string[]> = {
  employee_no: ['工号', '员工工号', '员工编号', '人员编号'],
  display_name: ['姓名', '姓名/代号', '姓名或代号'],
  org_code: ['部门编码', '部门代码'],
  org_name: ['部门名称'],
  position_code: ['岗位编码', '岗位代码'],
  position_name: ['岗位名称'],
  job_family: ['岗位序列', '序列'],
  job_level: ['职级'],
  performance_rating: ['绩效等级', '绩效'],
  potential_level: ['潜力等级', '潜力'],
  level_tenure_months: ['现职级任职月数'],
  tenure_years: ['司龄（年）', '司龄'],
  is_key_position: ['是否关键岗位'],
  authorized_headcount: ['核定编制人数', '核定编制'],
  reported_headcount: ['上报在岗人数', '上报人数'],
  min_successors: ['最低后备人数', '最低后备人数要求'],
  candidate_employee_no: ['后备员工工号', '后备工号', '候选人工号'],
  readiness: ['上岗准备度', '准备度'],
  nomination_source: ['提名人角色'],
  project_code: ['项目编码'],
  project_name: ['项目名称'],
  project_type: ['项目类型'],
  role_in_project: ['承担角色'],
  start_date: ['开始日期'],
  end_date: ['结束日期'],
  outcome_summary: ['成果与职责说明', '成果说明'],
  skill_tags: ['技能标签', '技能/能力标签'],
  control_headcount: ['自报总人数', '控制人数'],
  reported_high_potential_pct: ['自报高潜占比'],
  reported_share_pct: ['自报结构占比'],
};

const columns = new Map<string, string>();
for (const [key, labels] of Object.entries(headings)) {
  columns.set(key, key);
  for (const label of labels) columns.set(label, key);
}
function columnKey(header: string) {
  const name = header.trim().replace(/^extra:/, '');
  const normalized = name.replace(/\s+/g, '').replace(/[A-Z]/g, c => '_' + c.toLowerCase());
  return columns.get(normalized) ?? name;
}

export function fieldLabel(header: string) {
  const key = columnKey(header);
  return Object.hasOwn(headings, key) ? headings[key][0] : key;
}

function cellText(value: unknown): string {
  if (value == null || value === '') return '（空）';
  if (Array.isArray(value)) return value.map(cellText).join('、') || '（空）';
  if (typeof value === 'object') {
    return Object.entries(value).map(([k, v]) => `${fieldLabel(k)} ${cellText(v)}`).join('、') || '（空）';
  }
  return String(value);
}

export function displayValue(key: string, value: unknown): string {
  const text = cellText(value);
  if (key === 'potential_level') return potentialLabel(normalizePotential(value) || text);
  if (key === 'readiness') return readinessLabel(normalizeReadiness(value) || text);
  if (key === 'is_key_position' || typeof value === 'boolean') {
    if (/^(true|1|yes|y)$/i.test(text)) return '是';
    if (/^(false|0|no|n)$/i.test(text)) return '否';
  }
  return text;
}

type Row = Record<string, unknown>;
export function buildDirectory(rows: Array<{ orgCode: string; orgName: string; positionCode: string; positionName: string }>) {
  const directory = new Map<string, string>();
  for (const row of rows) {
    if (row.orgCode && row.orgName) directory.set(row.orgCode, row.orgName);
    if (row.orgCode && row.positionCode && row.positionName) {
      directory.set(`${row.orgCode}/${row.positionCode}`, row.positionName);
    }
  }
  return directory;
}

function rowCode(row: Row, code: string) {
  for (const data of [row.parsedJson, row.rawJson]) {
    const record = asRecord(data);
    if (record[code] != null) return cellText(record[code]);
    const entry = Object.entries(record).find(([key]) => columnKey(key) === code);
    if (entry && entry[1] != null) return cellText(entry[1]);
  }
  return '';
}

export function jobNames(row: Row, directory: Map<string, string>) {
  const org = rowCode(row, 'org_code');
  const position = rowCode(row, 'position_code');
  return {
    org: rowCode(row, 'org_name') || directory.get(org) || (org && `部门 ${org}`),
    position: rowCode(row, 'position_name') || directory.get(`${org}/${position}`) || (position && `岗位 ${position}`),
    level: rowCode(row, 'job_level'),
  };
}

export function inventoryFields(row: Row, highlight?: string | null, directory?: Map<string, string>) {
  const raw = Object.entries(asRecord(row.rawJson));
  const parsed = new Map(Object.entries(asRecord(row.parsedJson)).map(([key, v]) => [columnKey(key), v]));
  const seen = new Set<string>();
  const org = rowCode(row, 'org_code');
  function entry(header: string, original?: unknown) {
    const key = columnKey(header);
    const recognized = parsed.has(key);
    const value = recognized ? parsed.get(key) : original;
    let result = recognized ? displayValue(key, value) : '未识别';
    if (directory && recognized) {
      if (key === 'org_code') result = directory.get(result) || result;
      if (key === 'position_code') result = directory.get(`${org}/${result}`) || result;
    }
    seen.add(key);
    return {
      label: fieldLabel(header),
      source: original === undefined ? '无此列' : cellText(original),
      result,
      preview: displayValue(key, value),
      highlighted: !!highlight && columnKey(highlight) === key,
    };
  }
  const entries = raw.map(([header, value]) => entry(header, value));
  for (const key of parsed.keys()) if (!seen.has(key)) entries.push(entry(key));
  return entries;
}
