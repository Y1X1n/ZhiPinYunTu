-- 企业服务初始化迁移（HR-ENT 企业认证与入驻 / ADM-AUD 企业认证审核）
-- 库：zpy；schema：company_svc；表：companies、company_audits

CREATE TABLE IF NOT EXISTS company_svc.companies (
    id            BIGSERIAL PRIMARY KEY,
    owner_user_id BIGINT       NOT NULL,
    name          VARCHAR(200) NOT NULL,
    credit_code   VARCHAR(50),
    industry      VARCHAR(100),
    scale         VARCHAR(50),
    city          VARCHAR(50),
    address       VARCHAR(300),
    description   TEXT,
    logo_url      VARCHAR(500),
    cert_status   VARCHAR(20)  NOT NULL DEFAULT 'DRAFT',
    reject_reason TEXT,
    submitted_at  TIMESTAMPTZ,
    reviewed_at   TIMESTAMPTZ,
    reviewer_id   BIGINT,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_companies_cert_status CHECK (cert_status IN ('DRAFT', 'REVIEWING', 'APPROVED', 'REJECTED'))
);

CREATE INDEX IF NOT EXISTS idx_companies_owner_user_id ON company_svc.companies (owner_user_id);
CREATE INDEX IF NOT EXISTS idx_companies_cert_status ON company_svc.companies (cert_status);

COMMENT ON TABLE company_svc.companies IS '企业（第一版 1 企业 1 主 HR，D10）';
COMMENT ON COLUMN company_svc.companies.cert_status IS '认证状态：DRAFT / REVIEWING / APPROVED / REJECTED';

-- 审核日志只追加不可改（DEV_STANDARDS §4.5）
CREATE TABLE IF NOT EXISTS company_svc.company_audits (
    id         BIGSERIAL PRIMARY KEY,
    company_id BIGINT      NOT NULL REFERENCES company_svc.companies (id),
    action     VARCHAR(20) NOT NULL,
    reason     TEXT,
    auditor_id BIGINT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_company_audits_action CHECK (action IN ('SUBMIT', 'APPROVE', 'REJECT'))
);

CREATE INDEX IF NOT EXISTS idx_company_audits_company_id ON company_svc.company_audits (company_id);

COMMENT ON TABLE company_svc.company_audits IS '企业认证审核记录（追加式留痕）';
