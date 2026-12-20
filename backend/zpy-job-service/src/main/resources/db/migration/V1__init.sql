-- 职位服务初始化迁移（HR-JOB 职位发布与管理 / ADM-CRC 内容风控）
-- 库：zpy；schema：job_svc；表：jobs、job_reviews

CREATE TABLE IF NOT EXISTS job_svc.jobs (
    id                BIGSERIAL PRIMARY KEY,
    company_id        BIGINT       NOT NULL,
    title             VARCHAR(200) NOT NULL,
    category          VARCHAR(50),
    city              VARCHAR(50),
    work_type         VARCHAR(20),
    salary_min        INT,
    salary_max        INT,
    salary_negotiable BOOLEAN      NOT NULL DEFAULT FALSE,
    experience        VARCHAR(50),
    education         VARCHAR(50),
    headcount         INT,
    description       TEXT,
    profile           JSONB,
    status            VARCHAR(20)  NOT NULL DEFAULT 'DRAFT',
    reject_reason     TEXT,
    deadline          DATE,
    fair_id           BIGINT,
    view_count        INT          NOT NULL DEFAULT 0,
    apply_count       INT          NOT NULL DEFAULT 0,
    version           INT          NOT NULL DEFAULT 0,
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at        TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_jobs_status CHECK (status IN ('DRAFT', 'REVIEWING', 'REJECTED', 'PUBLISHED', 'PAUSED', 'OFFLINE', 'EXPIRED')),
    CONSTRAINT ck_jobs_salary_range CHECK (salary_min IS NULL OR salary_max IS NULL OR salary_min <= salary_max)
);

CREATE INDEX IF NOT EXISTS idx_jobs_company_status ON job_svc.jobs (company_id, status);
CREATE INDEX IF NOT EXISTS idx_jobs_status_city ON job_svc.jobs (status, city);
CREATE INDEX IF NOT EXISTS idx_jobs_category ON job_svc.jobs (category);

COMMENT ON TABLE job_svc.jobs IS '职位（状态机见 PRD §6.2；version 乐观锁）';
COMMENT ON COLUMN job_svc.jobs.salary_min IS '薪资下限（元/月）';
COMMENT ON COLUMN job_svc.jobs.salary_max IS '薪资上限（元/月）';
COMMENT ON COLUMN job_svc.jobs.version IS '乐观锁版本号';

-- 内容风控审核记录（只追加）
CREATE TABLE IF NOT EXISTS job_svc.job_reviews (
    id          BIGSERIAL PRIMARY KEY,
    job_id      BIGINT      NOT NULL REFERENCES job_svc.jobs (id),
    risk_level  VARCHAR(20),
    hit_items   JSONB,
    decision    VARCHAR(20),
    reason      TEXT,
    reviewer_id BIGINT,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_job_reviews_decision CHECK (decision IS NULL OR decision IN ('APPROVE', 'REJECT'))
);

CREATE INDEX IF NOT EXISTS idx_job_reviews_job_id ON job_svc.job_reviews (job_id);

COMMENT ON TABLE job_svc.job_reviews IS '职位内容风控审核记录（追加式留痕）';
