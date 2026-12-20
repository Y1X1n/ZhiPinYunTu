-- 职位服务 V3（M3）：职位举报与处置（M3_CONTRACTS §3 `/api/job/jobs/{id}/report`、`/api/job/admin/reports`）。
-- 说明：V1/V2 已发布不可修改，举报表在本迁移中新建。

CREATE TABLE IF NOT EXISTS job_svc.reports (
    id BIGSERIAL PRIMARY KEY,
    job_id BIGINT NOT NULL,
    job_title VARCHAR(200),
    reporter_user_id BIGINT NOT NULL,
    reason VARCHAR(100) NOT NULL,
    detail TEXT,
    status VARCHAR(20) NOT NULL DEFAULT 'PENDING',   -- PENDING / RESOLVED / DISMISSED
    handled_by BIGINT, handle_note TEXT, handled_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_reports_status ON job_svc.reports (status, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_reports_job ON job_svc.reports (job_id);

COMMENT ON TABLE job_svc.reports IS '职位举报记录（status：PENDING 待处理 / RESOLVED 已处理 / DISMISSED 已忽略）';
