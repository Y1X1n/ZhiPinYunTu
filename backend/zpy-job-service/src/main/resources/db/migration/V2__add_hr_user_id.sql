-- 职位服务 V2（M1-B2）：补充职位创建者 HR、公司名称（冗余展示/搜索）与审核摘要列。
-- 说明：V1 已发布不可修改，新增列统一在本迁移中以 IF NOT EXISTS 追加。

-- 创建者 HR 的 uid（契约 §4：归属校验 job.hrUserId == uid）
ALTER TABLE job_svc.jobs ADD COLUMN IF NOT EXISTS hr_user_id BIGINT;

-- 公司名称快照（创建职位时由 company-service 取得，用于搜索展示 / 审核队列 / 站内信文案）
ALTER TABLE job_svc.jobs ADD COLUMN IF NOT EXISTS company_name VARCHAR(200);

-- 内容风控审核摘要（AI-CRC-01 summary，写入 job_reviews 供管理端详情展示）
ALTER TABLE job_svc.job_reviews ADD COLUMN IF NOT EXISTS summary TEXT;

CREATE INDEX IF NOT EXISTS idx_jobs_hr_user_id ON job_svc.jobs (hr_user_id, status);
