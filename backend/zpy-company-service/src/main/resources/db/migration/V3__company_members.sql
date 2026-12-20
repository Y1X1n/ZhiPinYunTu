-- 企业服务 M5 增量迁移：企业成员协作（M5_CONTRACTS §1.2）
-- 成员由企业 owner 邀请加入；owner 本人记录在 companies.owner_user_id，不在本表
CREATE TABLE IF NOT EXISTS company_svc.company_members (
  id BIGSERIAL PRIMARY KEY,
  company_id BIGINT NOT NULL,
  user_id BIGINT NOT NULL,
  phone VARCHAR(20),
  nickname VARCHAR(64),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE (company_id, user_id)
);
CREATE INDEX IF NOT EXISTS idx_company_members_user ON company_svc.company_members (user_id);

COMMENT ON TABLE company_svc.company_members IS '企业成员（owner 邀请的 HR 成员，共享企业职位与候选人数据）';
