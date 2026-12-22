-- 人才发展服务初始化迁移 V1（GJ-KB / GJ-COM）：组织、岗位序列、员工主档、成员角色、知识与规则配置
-- 库：zpy；schema：talent_svc；表数：9

CREATE SCHEMA IF NOT EXISTS talent_svc;

CREATE OR REPLACE FUNCTION talent_svc.reject_append_only_mutation()
RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  RAISE EXCEPTION 'append-only table % does not allow %', TG_TABLE_NAME, TG_OP;
END;
$$;

CREATE TABLE IF NOT EXISTS talent_svc.talent_orgs (
  id BIGSERIAL PRIMARY KEY,
  company_id BIGINT NOT NULL,
  org_code VARCHAR(40) NOT NULL,
  org_name VARCHAR(80) NOT NULL,
  parent_id BIGINT REFERENCES talent_svc.talent_orgs(id),
  org_level INT NOT NULL CHECK (org_level >= 1),
  sort_order INT NOT NULL DEFAULT 0,
  enabled BOOLEAN NOT NULL DEFAULT TRUE,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT uk_talent_orgs_code UNIQUE (company_id, org_code)
);
CREATE INDEX IF NOT EXISTS idx_talent_orgs_parent ON talent_svc.talent_orgs (company_id, parent_id);

CREATE TABLE IF NOT EXISTS talent_svc.talent_positions (
  id BIGSERIAL PRIMARY KEY,
  company_id BIGINT NOT NULL,
  position_code VARCHAR(40) NOT NULL,
  position_name VARCHAR(80) NOT NULL,
  org_id BIGINT REFERENCES talent_svc.talent_orgs(id),
  job_family VARCHAR(40) NOT NULL,
  min_level VARCHAR(20),
  max_level VARCHAR(20),
  is_key_position BOOLEAN NOT NULL DEFAULT FALSE,
  min_successors INT NOT NULL DEFAULT 2 CHECK (min_successors >= 0),
  enabled BOOLEAN NOT NULL DEFAULT TRUE,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT uk_talent_positions_code UNIQUE (company_id, position_code)
);
CREATE INDEX IF NOT EXISTS idx_talent_positions_family ON talent_svc.talent_positions (company_id, job_family, is_key_position);

CREATE TABLE IF NOT EXISTS talent_svc.talent_job_levels (
  id BIGSERIAL PRIMARY KEY,
  company_id BIGINT NOT NULL,
  job_family VARCHAR(40) NOT NULL,
  level_code VARCHAR(20) NOT NULL,
  level_name VARCHAR(40) NOT NULL,
  level_rank INT NOT NULL CHECK (level_rank > 0),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT uk_talent_level_code UNIQUE (company_id, job_family, level_code),
  CONSTRAINT uk_talent_level_rank UNIQUE (company_id, job_family, level_rank)
);

CREATE TABLE IF NOT EXISTS talent_svc.talent_employees (
  id BIGSERIAL PRIMARY KEY,
  company_id BIGINT NOT NULL,
  employee_no VARCHAR(32) NOT NULL,
  display_name VARCHAR(40) NOT NULL,
  org_id BIGINT NOT NULL REFERENCES talent_svc.talent_orgs(id),
  position_id BIGINT NOT NULL REFERENCES talent_svc.talent_positions(id),
  job_family VARCHAR(40) NOT NULL,
  job_level VARCHAR(20) NOT NULL,
  hire_date DATE,
  bound_user_id BIGINT,
  employment_status VARCHAR(16) NOT NULL DEFAULT 'ACTIVE' CHECK (employment_status IN ('ACTIVE','INACTIVE')),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT uk_talent_emp_no UNIQUE (company_id, employee_no)
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_talent_emp_bound_user ON talent_svc.talent_employees (company_id, bound_user_id) WHERE bound_user_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_talent_emp_org ON talent_svc.talent_employees (company_id, org_id);

CREATE TABLE IF NOT EXISTS talent_svc.talent_employee_projects (
  id BIGSERIAL PRIMARY KEY,
  company_id BIGINT NOT NULL,
  employee_id BIGINT NOT NULL REFERENCES talent_svc.talent_employees(id),
  project_code VARCHAR(64) NOT NULL,
  project_name VARCHAR(120) NOT NULL,
  project_type VARCHAR(32),
  role_in_project VARCHAR(80) NOT NULL,
  start_date DATE,
  end_date DATE,
  outcome_summary TEXT,
  skill_tags JSONB NOT NULL DEFAULT '[]'::jsonb,
  source_type VARCHAR(16) NOT NULL CHECK (source_type IN ('IMPORT','SELF','MANAGER')),
  verification_status VARCHAR(16) NOT NULL DEFAULT 'VERIFIED' CHECK (verification_status IN ('UNVERIFIED','VERIFIED')),
  source_batch_id BIGINT,
  verified_by BIGINT,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT uk_talent_emp_project UNIQUE (company_id, employee_id, project_code)
);
CREATE INDEX IF NOT EXISTS idx_talent_emp_project_emp ON talent_svc.talent_employee_projects (company_id, employee_id);

CREATE TABLE IF NOT EXISTS talent_svc.talent_member_roles (
  id BIGSERIAL PRIMARY KEY,
  company_id BIGINT NOT NULL,
  user_id BIGINT NOT NULL,
  role_code VARCHAR(32) NOT NULL CHECK (role_code IN ('HR_MANAGER','BIZ_MANAGER','INTERVIEWER','REVIEWER')),
  scope_org_id BIGINT REFERENCES talent_svc.talent_orgs(id),
  employee_id BIGINT,
  extra_permissions JSONB NOT NULL DEFAULT '[]'::jsonb,
  enabled BOOLEAN NOT NULL DEFAULT TRUE,
  assigned_by BIGINT NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT ck_member_roles_scope CHECK (role_code <> 'BIZ_MANAGER' OR scope_org_id IS NOT NULL),
  CONSTRAINT uk_member_roles UNIQUE NULLS NOT DISTINCT (company_id, user_id, role_code, scope_org_id)
);
CREATE INDEX IF NOT EXISTS idx_member_roles_user ON talent_svc.talent_member_roles (user_id, enabled);

CREATE TABLE IF NOT EXISTS talent_svc.talent_kb_packages (
  id BIGSERIAL PRIMARY KEY,
  company_id BIGINT NOT NULL,
  version_no INT NOT NULL,
  name VARCHAR(100) NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT','PUBLISHED','ARCHIVED')),
  base_version_id BIGINT,
  is_default BOOLEAN NOT NULL DEFAULT FALSE,
  remark TEXT,
  created_by BIGINT NOT NULL,
  published_by BIGINT,
  published_at TIMESTAMPTZ,
  version BIGINT NOT NULL DEFAULT 0,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT uk_kb_packages_version UNIQUE (company_id, version_no)
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_kb_packages_default ON talent_svc.talent_kb_packages (company_id) WHERE is_default = TRUE AND status = 'PUBLISHED';
CREATE INDEX IF NOT EXISTS idx_kb_packages_status ON talent_svc.talent_kb_packages (company_id, status);

CREATE TABLE IF NOT EXISTS talent_svc.talent_kb_items (
  id BIGSERIAL PRIMARY KEY,
  package_id BIGINT NOT NULL REFERENCES talent_svc.talent_kb_packages(id),
  company_id BIGINT NOT NULL,
  item_code VARCHAR(64) NOT NULL,
  kb_type VARCHAR(24) NOT NULL CHECK (kb_type IN ('COMPETENCY','STAR_METHOD','ANCHOR','ATTRACTION','DEV_MEASURE')),
  title VARCHAR(120) NOT NULL,
  job_family VARCHAR(40),
  job_level VARCHAR(20),
  position_id BIGINT,
  dimension_code VARCHAR(48),
  content TEXT NOT NULL,
  structured JSONB NOT NULL DEFAULT '{}'::jsonb,
  weight NUMERIC(6,2),
  enabled BOOLEAN NOT NULL DEFAULT TRUE,
  vector_status VARCHAR(16) NOT NULL DEFAULT 'PENDING' CHECK (vector_status IN ('PENDING','SYNCED','FAILED','SKIPPED')),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT uk_kb_items_code UNIQUE (package_id, item_code)
);
CREATE INDEX IF NOT EXISTS idx_kb_items_pkg_type ON talent_svc.talent_kb_items (package_id, kb_type, enabled);
CREATE INDEX IF NOT EXISTS idx_kb_items_family ON talent_svc.talent_kb_items (company_id, kb_type, job_family);

CREATE TABLE IF NOT EXISTS talent_svc.talent_rule_configs (
  id BIGSERIAL PRIMARY KEY,
  company_id BIGINT NOT NULL,
  rule_set VARCHAR(24) NOT NULL CHECK (rule_set IN ('INVENTORY','COACH_SCORE','DEV_GATE')),
  version_no INT NOT NULL,
  config_json JSONB NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT','PUBLISHED','ARCHIVED')),
  is_active BOOLEAN NOT NULL DEFAULT FALSE,
  created_by BIGINT NOT NULL,
  published_by BIGINT,
  published_at TIMESTAMPTZ,
  version BIGINT NOT NULL DEFAULT 0,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT uk_rule_configs_version UNIQUE (company_id, rule_set, version_no)
);
CREATE UNIQUE INDEX IF NOT EXISTS uk_rule_configs_active ON talent_svc.talent_rule_configs (company_id, rule_set) WHERE is_active = TRUE AND status = 'PUBLISHED';
