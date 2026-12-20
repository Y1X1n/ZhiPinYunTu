-- 职位服务 V4（M4）：收藏职位（M4_CONTRACTS §1，JS-JOB-07）。
-- 说明：V1–V3 已发布不可修改，收藏表在本迁移中新建。

CREATE TABLE IF NOT EXISTS job_svc.job_favorites (
    id BIGSERIAL PRIMARY KEY,
    user_id BIGINT NOT NULL,
    job_id BIGINT NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    UNIQUE (user_id, job_id)
);
CREATE INDEX IF NOT EXISTS idx_favorites_user ON job_svc.job_favorites (user_id, created_at DESC);

COMMENT ON TABLE job_svc.job_favorites IS '职位收藏（UNIQUE(user_id, job_id) 保证同一用户对同一职位仅收藏一次）';
