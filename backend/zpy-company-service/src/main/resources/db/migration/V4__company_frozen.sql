-- 企业服务 M6 增量迁移：企业冻结 / 解冻（M6_CONTRACTS §3）
ALTER TABLE company_svc.companies ADD COLUMN IF NOT EXISTS frozen BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE company_svc.companies ADD COLUMN IF NOT EXISTS frozen_at TIMESTAMPTZ;
ALTER TABLE company_svc.companies ADD COLUMN IF NOT EXISTS frozen_reason TEXT;

COMMENT ON COLUMN company_svc.companies.frozen IS '是否已冻结（M6：冻结后企业主页对外不可见、不可发布职位）';
COMMENT ON COLUMN company_svc.companies.frozen_at IS '冻结时间';
COMMENT ON COLUMN company_svc.companies.frozen_reason IS '冻结原因';
