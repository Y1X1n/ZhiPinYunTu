-- 人才发展服务迁移 V4（GJ-DEV / GJ-SEC）：发展意愿、发展建议版本、修订历史、沟通流水与审计事件
-- schema：talent_svc；新增表 21–25（共 5 张），本迁移后累计 25 张业务表

CREATE TABLE IF NOT EXISTS talent_svc.talent_dev_wishes (
  id BIGSERIAL PRIMARY KEY,
  company_id BIGINT NOT NULL,
  employee_id BIGINT NOT NULL REFERENCES talent_svc.talent_employees(id),
  version_no INT NOT NULL,
  status VARCHAR(16) NOT NULL DEFAULT 'SUBMITTED' CHECK (status IN ('SUBMITTED','WITHDRAWN')),
  target_position_id BIGINT REFERENCES talent_svc.talent_positions(id),
  target_direction VARCHAR(60),
  rotation_scope VARCHAR(20) NOT NULL CHECK (rotation_scope IN ('NO_ROTATION','LOCAL_ONLY','REGIONAL','NATIONWIDE')),
  preferred_actions JSONB NOT NULL,
  career_interest_text VARCHAR(500),
  concerns_text VARCHAR(500),
  valid_until DATE NOT NULL,
  source_type VARCHAR(24) NOT NULL DEFAULT 'EMPLOYEE_SELF' CHECK (source_type IN ('EMPLOYEE_SELF','MANAGER_RECORDED')),
  recorded_by BIGINT NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT uk_dev_wishes_version UNIQUE (employee_id, version_no),
  CONSTRAINT ck_dev_wish_target CHECK (status = 'WITHDRAWN' OR target_position_id IS NOT NULL OR target_direction IS NOT NULL)
);
CREATE INDEX IF NOT EXISTS idx_dev_wishes_emp ON talent_svc.talent_dev_wishes (company_id, employee_id, version_no DESC);

CREATE TABLE IF NOT EXISTS talent_svc.talent_dev_plans (
  id BIGSERIAL PRIMARY KEY,
  company_id BIGINT NOT NULL,
  employee_id BIGINT NOT NULL REFERENCES talent_svc.talent_employees(id),
  plan_no VARCHAR(40) NOT NULL,
  version_no INT NOT NULL,
  target_position_id BIGINT REFERENCES talent_svc.talent_positions(id),
  kb_package_id BIGINT NOT NULL REFERENCES talent_svc.talent_kb_packages(id),
  rule_config_id BIGINT NOT NULL REFERENCES talent_svc.talent_rule_configs(id),
  wish_id BIGINT REFERENCES talent_svc.talent_dev_wishes(id),
  status VARCHAR(24) NOT NULL CHECK (status IN ('GENERATING','NEED_MORE_EVIDENCE','DRAFT','CONFIRMED','COMMUNICATED','GENERATE_FAILED','ARCHIVED')),
  generation_status VARCHAR(16) NOT NULL DEFAULT 'PENDING' CHECK (generation_status IN ('IDLE','PENDING','RUNNING','DONE','FAILED')),
  active_task_token VARCHAR(64),
  evidence_level VARCHAR(16) NOT NULL CHECK (evidence_level IN ('SUFFICIENT','PARTIAL','INSUFFICIENT')),
  evidence_snapshot JSONB NOT NULL,
  missing_evidence JSONB NOT NULL DEFAULT '[]'::jsonb,
  ai_draft_json JSONB,
  current_draft_json JSONB,
  discussion_guide_json JSONB,
  guard_report JSONB,
  manager_summary TEXT,
  confirmed_by BIGINT,
  confirmed_at TIMESTAMPTZ,
  shared_with_employee BOOLEAN NOT NULL DEFAULT FALSE,
  created_by BIGINT NOT NULL,
  version BIGINT NOT NULL DEFAULT 0,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT uk_dev_plans_version UNIQUE (company_id, employee_id, version_no),
  CONSTRAINT uk_dev_plans_no UNIQUE (company_id, plan_no)
);
CREATE INDEX IF NOT EXISTS idx_dev_plans_emp_status ON talent_svc.talent_dev_plans (company_id, employee_id, status);

CREATE TABLE IF NOT EXISTS talent_svc.talent_dev_plan_revisions (
  id BIGSERIAL PRIMARY KEY,
  company_id BIGINT NOT NULL,
  plan_id BIGINT NOT NULL REFERENCES talent_svc.talent_dev_plans(id),
  revision INT NOT NULL,
  editor_id BIGINT,
  edit_note VARCHAR(500),
  draft_snapshot JSONB NOT NULL,
  diff_summary JSONB NOT NULL DEFAULT '{}'::jsonb,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT uk_dev_revisions_version UNIQUE (plan_id, revision)
);

CREATE TRIGGER trg_dev_revisions_append_only
  BEFORE UPDATE OR DELETE ON talent_svc.talent_dev_plan_revisions
  FOR EACH ROW EXECUTE FUNCTION talent_svc.reject_append_only_mutation();

CREATE TABLE IF NOT EXISTS talent_svc.talent_dev_communications (
  id BIGSERIAL PRIMARY KEY,
  company_id BIGINT NOT NULL,
  plan_id BIGINT NOT NULL REFERENCES talent_svc.talent_dev_plans(id),
  employee_id BIGINT NOT NULL REFERENCES talent_svc.talent_employees(id),
  feedback_source VARCHAR(24) NOT NULL CHECK (feedback_source IN ('EMPLOYEE_SELF','MANAGER_RECORDED')),
  author_user_id BIGINT NOT NULL,
  manager_summary VARCHAR(2000),
  employee_feedback VARCHAR(1000),
  next_review_date DATE,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT ck_dev_comm_content CHECK (manager_summary IS NOT NULL OR employee_feedback IS NOT NULL)
);
CREATE INDEX IF NOT EXISTS idx_dev_comm_plan ON talent_svc.talent_dev_communications (plan_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_dev_comm_emp ON talent_svc.talent_dev_communications (employee_id, created_at DESC);

CREATE TRIGGER trg_dev_comm_append_only
  BEFORE UPDATE OR DELETE ON talent_svc.talent_dev_communications
  FOR EACH ROW EXECUTE FUNCTION talent_svc.reject_append_only_mutation();

CREATE TABLE IF NOT EXISTS talent_svc.talent_audit_events (
  id BIGSERIAL PRIMARY KEY,
  company_id BIGINT NOT NULL,
  actor_user_id BIGINT,
  actor_type VARCHAR(16) NOT NULL DEFAULT 'USER' CHECK (actor_type IN ('USER','SYSTEM')),
  action VARCHAR(48) NOT NULL,
  target_type VARCHAR(40) NOT NULL,
  target_id VARCHAR(64) NOT NULL,
  summary VARCHAR(300) NOT NULL,
  before_after JSONB,
  trace_id VARCHAR(64),
  ip VARCHAR(64),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_talent_audit_company_time ON talent_svc.talent_audit_events (company_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_talent_audit_target ON talent_svc.talent_audit_events (company_id, target_type, target_id);

CREATE TRIGGER trg_talent_audit_append_only
  BEFORE UPDATE OR DELETE ON talent_svc.talent_audit_events
  FOR EACH ROW EXECUTE FUNCTION talent_svc.reject_append_only_mutation();
