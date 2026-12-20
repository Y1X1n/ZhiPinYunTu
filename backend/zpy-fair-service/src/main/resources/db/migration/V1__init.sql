-- 招聘会服务初始化迁移（M3_CONTRACTS §1：招聘会 + 参展报名 + 关联职位）
-- 库：zpy；schema：fair_svc；表：job_fairs、fair_companies、fair_jobs

CREATE TABLE IF NOT EXISTS fair_svc.job_fairs (
    id          BIGSERIAL PRIMARY KEY,
    title       VARCHAR(200) NOT NULL,
    type        VARCHAR(20)  NOT NULL DEFAULT 'SOCIAL',
    start_at    TIMESTAMPTZ  NOT NULL,
    end_at      TIMESTAMPTZ  NOT NULL,
    location    VARCHAR(200),
    online_url  VARCHAR(500),
    description TEXT,
    cover_url   VARCHAR(500),
    status      VARCHAR(20)  NOT NULL DEFAULT 'DRAFT',
    created_by  BIGINT,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_fair_status CHECK (status IN ('DRAFT', 'PUBLISHED', 'OFFLINE')),
    CONSTRAINT ck_fair_type CHECK (type IN ('CAMPUS', 'SOCIAL'))
);

CREATE INDEX IF NOT EXISTS idx_job_fairs_status_start_at ON fair_svc.job_fairs (status, start_at DESC);

COMMENT ON TABLE fair_svc.job_fairs IS '招聘会（校园 CAMPUS / 社会 SOCIAL）';
COMMENT ON COLUMN fair_svc.job_fairs.status IS '状态：DRAFT 草稿 / PUBLISHED 已发布 / OFFLINE 已下线';

CREATE TABLE IF NOT EXISTS fair_svc.fair_companies (
    id            BIGSERIAL PRIMARY KEY,
    fair_id       BIGINT       NOT NULL,
    company_id    BIGINT       NOT NULL,
    company_name  VARCHAR(200),
    status        VARCHAR(20)  NOT NULL DEFAULT 'PENDING',
    applied_by    BIGINT,
    reviewed_by   BIGINT,
    reject_reason TEXT,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    UNIQUE (fair_id, company_id),
    CONSTRAINT ck_fair_companies_status CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED'))
);

CREATE INDEX IF NOT EXISTS idx_fair_companies_fair_status ON fair_svc.fair_companies (fair_id, status);
CREATE INDEX IF NOT EXISTS idx_fair_companies_company_id ON fair_svc.fair_companies (company_id);

COMMENT ON TABLE fair_svc.fair_companies IS '招聘会参展报名（企业报名 + 平台审核）';
COMMENT ON COLUMN fair_svc.fair_companies.status IS '状态：PENDING 待审核 / APPROVED 已通过 / REJECTED 已驳回';
COMMENT ON COLUMN fair_svc.fair_companies.applied_by IS '报名 HR 用户 id（审核结果站内信通知对象）';

CREATE TABLE IF NOT EXISTS fair_svc.fair_jobs (
    id         BIGSERIAL PRIMARY KEY,
    fair_id    BIGINT      NOT NULL,
    company_id BIGINT      NOT NULL,
    job_id     BIGINT      NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (fair_id, job_id)
);

CREATE INDEX IF NOT EXISTS idx_fair_jobs_fair_company ON fair_svc.fair_jobs (fair_id, company_id);

COMMENT ON TABLE fair_svc.fair_jobs IS '招聘会关联职位（仅 APPROVED 参展企业可关联本企业在招职位）';
