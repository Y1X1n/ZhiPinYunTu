-- 投递服务迁移 V5（M2-APP）：Offer 与入职结案（offers；M2_CONTRACTS §1.4）
-- 说明：V1–V4 已发布不改，本迁移只做增量变更（DEV_STANDARDS §4.4）。

CREATE TABLE IF NOT EXISTS application_svc.offers (
  id BIGSERIAL PRIMARY KEY,
  application_id BIGINT NOT NULL UNIQUE,
  company_id BIGINT NOT NULL,
  seeker_user_id BIGINT NOT NULL,
  hr_user_id BIGINT NOT NULL,
  job_title VARCHAR(200) NOT NULL,
  position VARCHAR(200) NOT NULL,
  salary_detail TEXT NOT NULL,
  onboard_date DATE,
  work_location VARCHAR(200),
  valid_until TIMESTAMPTZ NOT NULL,
  remark TEXT,
  status VARCHAR(20) NOT NULL DEFAULT 'SENT',
  sent_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  responded_at TIMESTAMPTZ,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT ck_offers_status CHECK (status IN ('SENT','ACCEPTED','DECLINED','EXPIRED'))
);
CREATE INDEX IF NOT EXISTS idx_offers_seeker ON application_svc.offers (seeker_user_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_offers_company ON application_svc.offers (company_id, created_at DESC);

COMMENT ON TABLE application_svc.offers IS 'Offer（一条投递最多一个 Offer；OFFER_EXPIRED/DECLINED 后允许 HR 重新发放覆盖）';
COMMENT ON COLUMN application_svc.offers.status IS 'Offer 状态：SENT 待接受 / ACCEPTED 已接受 / DECLINED 已拒绝 / EXPIRED 已过期';
