-- 投递服务迁移 V2（M1-B3）：补充职位快照冗余列 + resume_id 适配简历 UUID 主键
-- 说明：V1 已发布不改，本迁移只做增量变更（DEV_STANDARDS §4.4）。

-- 1) 列表 / 详情需返回 jobTitle / companyName（M1_CONTRACTS §6）；投递时从 job-service 职位快照固化，
--    避免列表跨服务联查（job-service 不可用时列表仍可用）。
ALTER TABLE application_svc.applications ADD COLUMN IF NOT EXISTS job_title VARCHAR(200);
ALTER TABLE application_svc.applications ADD COLUMN IF NOT EXISTS company_name VARCHAR(200);

-- 2) resume-service 简历主键为 MongoDB UUID 字符串（_id），resume_id 由 BIGINT 调整为 VARCHAR(64)（保持可空）；
--    依赖它的部分唯一索引 uniq_application_job_resume 由 PostgreSQL 自动重建。
ALTER TABLE application_svc.applications ALTER COLUMN resume_id TYPE VARCHAR(64) USING resume_id::text;

COMMENT ON COLUMN application_svc.applications.job_title IS '投递时固化的职位名称（快照，来自 job-service）';
COMMENT ON COLUMN application_svc.applications.company_name IS '投递时固化的企业名称（快照，来自 job-service）';
COMMENT ON COLUMN application_svc.applications.resume_id IS '简历 id（resume-service MongoDB _id，UUID 字符串）';
