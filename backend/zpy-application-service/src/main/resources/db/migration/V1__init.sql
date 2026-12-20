-- 投递服务初始化迁移（JS-JOB 投递 / 状态机见 PRD §6.3）
-- 库：zpy；schema：application_svc；表：applications、application_timeline

CREATE TABLE IF NOT EXISTS application_svc.applications (
    id               BIGSERIAL PRIMARY KEY,
    job_id           BIGINT      NOT NULL,
    company_id       BIGINT      NOT NULL,
    seeker_user_id   BIGINT      NOT NULL,
    resume_id        BIGINT,
    resume_snapshot  JSONB,
    status           VARCHAR(30) NOT NULL DEFAULT 'SUBMITTED',
    source           VARCHAR(20) NOT NULL DEFAULT 'APPLY',
    match_score      INT,
    match_dimensions JSONB,
    match_reason     TEXT,
    match_status     VARCHAR(20) DEFAULT 'PENDING',
    version          INT         NOT NULL DEFAULT 0,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at       TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_applications_status CHECK (status IN (
        'SUBMITTED', 'MATCHING', 'TO_REVIEW', 'CHATTING', 'INVITED', 'INTERVIEWING',
        'INTERVIEW_DONE', 'OFFER_SENT', 'ACCEPTED', 'DECLINED', 'OFFER_EXPIRED', 'REJECTED'
    )),
    CONSTRAINT ck_applications_match_status CHECK (match_status IS NULL OR match_status IN ('PENDING', 'RUNNING', 'DONE', 'FAILED')),
    -- 防重（JS-JOB-04 / 40001）：resume_id 允许为空（首版简历存文档库 / 附件投递尚未回填 id），
    -- 故以业务语义 (job_id, seeker_user_id) 唯一作为主防重：同一求职者对同一职位仅可投递一次（换简历亦不可重复投递）。
    CONSTRAINT uniq_application_job_seeker UNIQUE (job_id, seeker_user_id)
);

-- 简历维度的双重保护：仅对 resume_id 非空的行生效（部分唯一索引）
CREATE UNIQUE INDEX IF NOT EXISTS uniq_application_job_resume
    ON application_svc.applications (job_id, resume_id) WHERE resume_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_applications_company_status ON application_svc.applications (company_id, status);
CREATE INDEX IF NOT EXISTS idx_applications_seeker_created ON application_svc.applications (seeker_user_id, created_at);

COMMENT ON TABLE application_svc.applications IS '投递（状态机主体；resume_snapshot 固化投递时的简历快照，version 乐观锁）';
COMMENT ON COLUMN application_svc.applications.status IS '投递状态（英文码，PRD §6.3）';
COMMENT ON COLUMN application_svc.applications.source IS '来源：APPLY 主动投递 / RECOMMEND 推荐';
COMMENT ON COLUMN application_svc.applications.match_status IS '匹配评估状态：PENDING / RUNNING / DONE / FAILED';
COMMENT ON COLUMN application_svc.applications.version IS '乐观锁版本号';

-- 状态变更时间线（只追加；记录操作者、触发来源、前后状态、时间）
CREATE TABLE IF NOT EXISTS application_svc.application_timeline (
    id             BIGSERIAL PRIMARY KEY,
    application_id BIGINT      NOT NULL REFERENCES application_svc.applications (id),
    from_status    VARCHAR(30),
    to_status      VARCHAR(30) NOT NULL,
    operator_type  VARCHAR(20),
    operator_id    BIGINT,
    remark         TEXT,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT ck_application_timeline_operator_type CHECK (operator_type IS NULL OR operator_type IN ('USER', 'HR', 'ADMIN', 'SYSTEM'))
);

CREATE INDEX IF NOT EXISTS idx_application_timeline_application_id ON application_svc.application_timeline (application_id);

COMMENT ON TABLE application_svc.application_timeline IS '投递状态流转时间线（追加式留痕）';
