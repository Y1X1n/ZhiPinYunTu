-- 投递服务迁移 V4（M2-APP）：面试邀约（interview_invites；M2_CONTRACTS §1.2）
-- 说明：V1 / V2 / V3 已发布不改，本迁移只做增量变更（DEV_STANDARDS §4.4）。

CREATE TABLE IF NOT EXISTS application_svc.interview_invites (
  id BIGSERIAL PRIMARY KEY,
  application_id BIGINT NOT NULL,
  job_id BIGINT NOT NULL,
  company_id BIGINT NOT NULL,
  seeker_user_id BIGINT NOT NULL,
  hr_user_id BIGINT NOT NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
  note TEXT,
  focus TEXT,
  confirm_deadline TIMESTAMPTZ NOT NULL,
  answer_deadline TIMESTAMPTZ NOT NULL,
  questions JSONB,
  questions_ready BOOLEAN NOT NULL DEFAULT FALSE,
  report_ready BOOLEAN NOT NULL DEFAULT FALSE,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT ck_invites_status CHECK (status IN ('PENDING','CONFIRMED','DECLINED','COMPLETED','EXPIRED','WITHDRAWN'))
);
CREATE INDEX IF NOT EXISTS idx_invites_application ON application_svc.interview_invites (application_id);
CREATE INDEX IF NOT EXISTS idx_invites_seeker ON application_svc.interview_invites (seeker_user_id, status);
CREATE INDEX IF NOT EXISTS idx_invites_company ON application_svc.interview_invites (company_id, status);

COMMENT ON TABLE application_svc.interview_invites IS '面试邀约（PENDING → CONFIRMED/DECLINED/EXPIRED；作答完成 → COMPLETED；HR 拒绝投递 → WITHDRAWN）';
COMMENT ON COLUMN application_svc.interview_invites.questions IS 'AI 出题结果 [{index, text, dimension, difficulty?}]（hub-service 回写）';
COMMENT ON COLUMN application_svc.interview_invites.questions_ready IS '题目是否已就绪（hub-service 回写 questions 后置 true）';
COMMENT ON COLUMN application_svc.interview_invites.report_ready IS '评估报告是否已生成（hub-service 回写 report 后置 true）';
