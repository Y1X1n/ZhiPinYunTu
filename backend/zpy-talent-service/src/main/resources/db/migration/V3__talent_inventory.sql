-- 人才发展服务迁移 V3（GJ-INV）：人才盘点批次、文件、原样暂存行、规则异常、校准、正式评价与审批流水
-- schema：talent_svc；新增表 14–20（共 7 张）

CREATE TABLE IF NOT EXISTS talent_svc.talent_inventory_batches (
  id BIGSERIAL PRIMARY KEY,
  company_id BIGINT NOT NULL,
  batch_no VARCHAR(40) NOT NULL,
  title VARCHAR(120) NOT NULL,
  scope_org_id BIGINT REFERENCES talent_svc.talent_orgs(id),
  period_label VARCHAR(40) NOT NULL,
  status VARCHAR(24) NOT NULL DEFAULT 'DRAFT_IMPORT' CHECK (status IN ('DRAFT_IMPORT','DATA_CHECKED','CALIBRATING','PENDING_APPROVAL','APPROVED','REJECTED','ARCHIVED')),
  current_revision INT NOT NULL DEFAULT 0,
  kb_package_id BIGINT NOT NULL,
  active_rule_config_id BIGINT NOT NULL,
  data_hash VARCHAR(64),
  stats_snapshot JSONB,
  rule_summary_json JSONB,
  insight_status VARCHAR(16) NOT NULL DEFAULT 'NONE' CHECK (insight_status IN ('NONE','PENDING','RUNNING','DONE','FAILED')),
  active_insight_token VARCHAR(64),
  ai_insight_json JSONB,
  ai_guard_report JSONB,
  submitted_by BIGINT,
  submitted_at TIMESTAMPTZ,
  submit_snapshot_hash VARCHAR(64),
  approved_by BIGINT,
  approved_at TIMESTAMPTZ,
  reject_reason VARCHAR(500),
  created_by BIGINT NOT NULL,
  version BIGINT NOT NULL DEFAULT 0,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT uk_inv_batches_no UNIQUE (company_id, batch_no)
);
CREATE INDEX IF NOT EXISTS idx_inv_batches_status ON talent_svc.talent_inventory_batches (company_id, status, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_inv_batches_scope ON talent_svc.talent_inventory_batches (scope_org_id);

CREATE TABLE IF NOT EXISTS talent_svc.talent_inventory_files (
  id BIGSERIAL PRIMARY KEY,
  company_id BIGINT NOT NULL,
  batch_id BIGINT NOT NULL REFERENCES talent_svc.talent_inventory_batches(id),
  revision INT NOT NULL,
  file_role VARCHAR(24) NOT NULL CHECK (file_role IN ('ROSTER','ESTABLISHMENT','SUCCESSOR','PROJECT','BUNDLE_XLSX','CONTROL_SUMMARY')),
  sample_package_code VARCHAR(40),
  file_name VARCHAR(200) NOT NULL,
  s3_key VARCHAR(300) NOT NULL,
  file_hash VARCHAR(64) NOT NULL,
  file_size BIGINT NOT NULL CHECK (file_size > 0),
  encoding VARCHAR(16),
  sheet_names JSONB,
  row_counts JSONB NOT NULL DEFAULT '{}'::jsonb,
  ignored_sensitive_columns JSONB NOT NULL DEFAULT '[]'::jsonb,
  uploaded_by BIGINT NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT uk_inv_files_role UNIQUE (batch_id, revision, file_role)
);
CREATE INDEX IF NOT EXISTS idx_inv_files_batch ON talent_svc.talent_inventory_files (batch_id, revision);

CREATE TABLE IF NOT EXISTS talent_svc.talent_inventory_staging_rows (
  id BIGSERIAL PRIMARY KEY,
  batch_id BIGINT NOT NULL REFERENCES talent_svc.talent_inventory_batches(id),
  revision INT NOT NULL,
  source_file_id BIGINT NOT NULL REFERENCES talent_svc.talent_inventory_files(id),
  entity_type VARCHAR(24) NOT NULL CHECK (entity_type IN ('EMPLOYEE','ESTABLISHMENT','SUCCESSOR','PROJECT','CONTROL_SUM')),
  sheet_name VARCHAR(80) NOT NULL,
  row_index INT NOT NULL,
  biz_key VARCHAR(64),
  raw_json JSONB NOT NULL,
  parsed_json JSONB NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_inv_staging_entity ON talent_svc.talent_inventory_staging_rows (batch_id, revision, entity_type);
CREATE INDEX IF NOT EXISTS idx_inv_staging_key ON talent_svc.talent_inventory_staging_rows (batch_id, revision, biz_key);
CREATE INDEX IF NOT EXISTS idx_inv_staging_row ON talent_svc.talent_inventory_staging_rows (batch_id, revision, sheet_name, row_index);

CREATE TABLE IF NOT EXISTS talent_svc.talent_inventory_issues (
  id BIGSERIAL PRIMARY KEY,
  company_id BIGINT NOT NULL,
  batch_id BIGINT NOT NULL REFERENCES talent_svc.talent_inventory_batches(id),
  revision INT NOT NULL,
  rule_config_id BIGINT NOT NULL,
  rule_code VARCHAR(40) NOT NULL,
  severity VARCHAR(16) NOT NULL CHECK (severity IN ('BLOCKER','WARNING','INFO')),
  category VARCHAR(24) NOT NULL CHECK (category IN ('MISSING','HEADCOUNT','RATIO','SUCCESSOR','PIPELINE','REFERENCE','LOGIC','SCOPE','FORMAT')),
  entity_type VARCHAR(24),
  staging_row_id BIGINT REFERENCES talent_svc.talent_inventory_staging_rows(id),
  related_row_ids JSONB NOT NULL DEFAULT '[]'::jsonb,
  sheet_name VARCHAR(80),
  row_index INT,
  biz_key VARCHAR(64),
  org_id BIGINT,
  field_name VARCHAR(40),
  raw_value TEXT,
  expected_desc VARCHAR(300),
  metric_value NUMERIC(14,2),
  compare_value NUMERIC(14,2),
  detail VARCHAR(500) NOT NULL,
  status VARCHAR(24) NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN','ACKNOWLEDGED')),
  fingerprint VARCHAR(64),
  handled_by BIGINT,
  handle_note VARCHAR(500),
  handled_at TIMESTAMPTZ,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT ck_inv_issue_ack CHECK (NOT (severity = 'BLOCKER' AND status = 'ACKNOWLEDGED'))
);
CREATE INDEX IF NOT EXISTS idx_inv_issues_status ON talent_svc.talent_inventory_issues (batch_id, revision, severity, status);
CREATE INDEX IF NOT EXISTS idx_inv_issues_rule ON talent_svc.talent_inventory_issues (batch_id, revision, rule_code);
CREATE INDEX IF NOT EXISTS idx_inv_issues_org ON talent_svc.talent_inventory_issues (batch_id, revision, org_id);
CREATE INDEX IF NOT EXISTS idx_inv_issues_fingerprint ON talent_svc.talent_inventory_issues (batch_id, revision, fingerprint);

CREATE TABLE IF NOT EXISTS talent_svc.talent_inventory_calibrations (
  id BIGSERIAL PRIMARY KEY,
  company_id BIGINT NOT NULL,
  batch_id BIGINT NOT NULL REFERENCES talent_svc.talent_inventory_batches(id),
  revision INT NOT NULL,
  employee_row_key VARCHAR(32) NOT NULL,
  base_perf VARCHAR(8),
  base_potential VARCHAR(16),
  base_readiness VARCHAR(16),
  proposed_perf VARCHAR(8),
  proposed_potential VARCHAR(16),
  proposed_readiness VARCHAR(16),
  reason_code VARCHAR(32) CHECK (reason_code IS NULL OR reason_code IN ('EVIDENCE_SUPPLEMENT','PROJECT_PERFORMANCE','CROSS_TEAM_CALIBRATION','DATA_CORRECTION','OTHER')),
  reason_detail VARCHAR(1000),
  evidence_note VARCHAR(1000),
  attachment_keys JSONB NOT NULL DEFAULT '[]'::jsonb,
  created_by BIGINT NOT NULL,
  updated_by BIGINT NOT NULL,
  version BIGINT NOT NULL DEFAULT 0,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT uk_inv_calib_emp UNIQUE (batch_id, revision, employee_row_key)
);
CREATE INDEX IF NOT EXISTS idx_inv_calib_batch ON talent_svc.talent_inventory_calibrations (company_id, batch_id, revision);

CREATE TABLE IF NOT EXISTS talent_svc.talent_official_evaluations (
  id BIGSERIAL PRIMARY KEY,
  company_id BIGINT NOT NULL,
  employee_id BIGINT NOT NULL REFERENCES talent_svc.talent_employees(id),
  batch_id BIGINT NOT NULL REFERENCES talent_svc.talent_inventory_batches(id),
  batch_revision INT NOT NULL,
  period_label VARCHAR(40) NOT NULL,
  performance_rating VARCHAR(8) NOT NULL,
  potential_level VARCHAR(16) NOT NULL,
  successor_readiness VARCHAR(16),
  original_snapshot JSONB NOT NULL,
  calibration_id BIGINT REFERENCES talent_svc.talent_inventory_calibrations(id),
  source_type VARCHAR(32) NOT NULL DEFAULT 'INVENTORY_APPROVED',
  approved_by BIGINT NOT NULL,
  approved_at TIMESTAMPTZ NOT NULL,
  supersedes_id BIGINT REFERENCES talent_svc.talent_official_evaluations(id),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT uk_official_eval_batch_emp UNIQUE (employee_id, batch_id)
);
CREATE INDEX IF NOT EXISTS idx_official_eval_emp ON talent_svc.talent_official_evaluations (company_id, employee_id, approved_at DESC);

CREATE TRIGGER trg_official_eval_append_only
  BEFORE UPDATE OR DELETE ON talent_svc.talent_official_evaluations
  FOR EACH ROW EXECUTE FUNCTION talent_svc.reject_append_only_mutation();

CREATE TABLE IF NOT EXISTS talent_svc.talent_inventory_approvals (
  id BIGSERIAL PRIMARY KEY,
  company_id BIGINT NOT NULL,
  batch_id BIGINT NOT NULL REFERENCES talent_svc.talent_inventory_batches(id),
  revision INT NOT NULL,
  action VARCHAR(16) NOT NULL CHECK (action IN ('SUBMIT','WITHDRAW','APPROVE','REJECT')),
  from_status VARCHAR(24) NOT NULL,
  to_status VARCHAR(24) NOT NULL,
  operator_id BIGINT NOT NULL,
  operator_role_snapshot JSONB NOT NULL DEFAULT '[]'::jsonb,
  comment VARCHAR(500),
  snapshot_hash VARCHAR(64) NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT ck_inv_approve_reject_comment CHECK (action <> 'REJECT' OR (comment IS NOT NULL AND length(trim(comment)) >= 5))
);
CREATE INDEX IF NOT EXISTS idx_inv_approvals_batch ON talent_svc.talent_inventory_approvals (batch_id, created_at DESC);

CREATE TRIGGER trg_inv_approvals_append_only
  BEFORE UPDATE OR DELETE ON talent_svc.talent_inventory_approvals
  FOR EACH ROW EXECUTE FUNCTION talent_svc.reject_append_only_mutation();
