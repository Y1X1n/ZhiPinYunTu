-- 人才发展服务迁移 V2（GJ-COA）：识人模拟对练场景、候选人模板、会话与人工复核
-- schema：talent_svc；新增表 10–13（共 4 张）

CREATE TABLE IF NOT EXISTS talent_svc.talent_coach_scenarios (
  id BIGSERIAL PRIMARY KEY,
  company_id BIGINT NOT NULL,
  code VARCHAR(40) NOT NULL,
  name VARCHAR(80) NOT NULL,
  scenario_type VARCHAR(32) NOT NULL CHECK (scenario_type IN ('STAR_BEHAVIOR','PROFESSIONAL_DEEP','ATTRACTION_MIXED','MIXED_FULL')),
  default_mode VARCHAR(16) NOT NULL DEFAULT 'FREE' CHECK (default_mode IN ('FREE','GUIDED')),
  job_family VARCHAR(40) NOT NULL,
  position_id BIGINT,
  kb_package_id BIGINT NOT NULL REFERENCES talent_svc.talent_kb_packages(id),
  rule_config_id BIGINT NOT NULL REFERENCES talent_svc.talent_rule_configs(id),
  candidate_style VARCHAR(24) NOT NULL DEFAULT 'CONCISE' CHECK (candidate_style IN ('CONCISE','JUMPY','STRUCTURED')),
  expected_checkpoints JSONB NOT NULL DEFAULT '[]'::jsonb,
  max_turns INT NOT NULL DEFAULT 24 CHECK (max_turns BETWEEN 6 AND 40),
  enabled BOOLEAN NOT NULL DEFAULT TRUE,
  version BIGINT NOT NULL DEFAULT 0,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT uk_coach_scenarios_code UNIQUE (company_id, code)
);
CREATE INDEX IF NOT EXISTS idx_coach_scenarios_enabled ON talent_svc.talent_coach_scenarios (company_id, enabled);

CREATE TABLE IF NOT EXISTS talent_svc.talent_coach_candidates (
  id BIGSERIAL PRIMARY KEY,
  company_id BIGINT NOT NULL,
  code VARCHAR(40) NOT NULL,
  label VARCHAR(60) NOT NULL,
  job_family VARCHAR(40) NOT NULL,
  position_id BIGINT,
  resume_snapshot JSONB NOT NULL,
  public_facts JSONB NOT NULL DEFAULT '[]'::jsonb,
  hidden_layers JSONB NOT NULL DEFAULT '[]'::jsonb,
  attraction_concerns JSONB NOT NULL DEFAULT '[]'::jsonb,
  kb_package_id BIGINT REFERENCES talent_svc.talent_kb_packages(id),
  created_by BIGINT NOT NULL,
  version BIGINT NOT NULL DEFAULT 0,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT uk_coach_candidates_code UNIQUE (company_id, code)
);

CREATE TABLE IF NOT EXISTS talent_svc.talent_coach_sessions (
  id BIGSERIAL PRIMARY KEY,
  company_id BIGINT NOT NULL,
  interviewer_user_id BIGINT NOT NULL,
  org_id BIGINT REFERENCES talent_svc.talent_orgs(id),
  scenario_id BIGINT NOT NULL REFERENCES talent_svc.talent_coach_scenarios(id),
  candidate_profile_id BIGINT REFERENCES talent_svc.talent_coach_candidates(id),
  resume_source VARCHAR(16) NOT NULL CHECK (resume_source IN ('TEMPLATE','UPLOAD','CUSTOM')),
  resume_snapshot JSONB NOT NULL,
  kb_package_id BIGINT NOT NULL,
  rule_config_id BIGINT NOT NULL,
  scenario_snapshot JSONB NOT NULL,
  candidate_persona_snapshot JSONB NOT NULL,
  mode VARCHAR(16) NOT NULL CHECK (mode IN ('FREE','GUIDED')),
  status VARCHAR(24) NOT NULL DEFAULT 'READY' CHECK (status IN ('READY','IN_PROGRESS','GENERATING_REPORT','COMPLETED','REPORT_FAILED','ABORTED')),
  turn_count INT NOT NULL DEFAULT 0 CHECK (turn_count >= 0),
  report_status VARCHAR(16) NOT NULL DEFAULT 'NONE' CHECK (report_status IN ('NONE','PENDING','RUNNING','DONE','FAILED')),
  active_report_token VARCHAR(64),
  overall_score NUMERIC(5,1) CHECK (overall_score BETWEEN 0 AND 100),
  dimension_scores JSONB,
  rule_metrics_json JSONB,
  report_json JSONB,
  guard_report JSONB,
  ai_model VARCHAR(64),
  prompt_version VARCHAR(64),
  trace_id VARCHAR(64),
  error_message VARCHAR(500),
  started_at TIMESTAMPTZ,
  completed_at TIMESTAMPTZ,
  version BIGINT NOT NULL DEFAULT 0,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_coach_sessions_owner ON talent_svc.talent_coach_sessions (company_id, interviewer_user_id, status);
CREATE INDEX IF NOT EXISTS idx_coach_sessions_org ON talent_svc.talent_coach_sessions (company_id, org_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_coach_sessions_report_status ON talent_svc.talent_coach_sessions (report_status);

CREATE TABLE IF NOT EXISTS talent_svc.talent_coach_report_reviews (
  id BIGSERIAL PRIMARY KEY,
  company_id BIGINT NOT NULL,
  session_id BIGINT NOT NULL REFERENCES talent_svc.talent_coach_sessions(id),
  reviewer_user_id BIGINT NOT NULL,
  review_scope VARCHAR(16) NOT NULL DEFAULT 'OVERALL' CHECK (review_scope IN ('OVERALL','DIMENSION')),
  dimension_code VARCHAR(48),
  original_score NUMERIC(5,1),
  review_score NUMERIC(5,1) CHECK (review_score BETWEEN 0 AND 100),
  comment VARCHAR(1000) NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT ck_coach_review_dim CHECK (review_scope = 'OVERALL' OR dimension_code IS NOT NULL)
);
CREATE INDEX IF NOT EXISTS idx_coach_reviews_session ON talent_svc.talent_coach_report_reviews (session_id, created_at DESC);

CREATE TRIGGER trg_coach_reviews_append_only
  BEFORE UPDATE OR DELETE ON talent_svc.talent_coach_report_reviews
  FOR EACH ROW EXECUTE FUNCTION talent_svc.reject_append_only_mutation();
