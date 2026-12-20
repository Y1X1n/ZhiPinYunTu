-- 企业服务 M1 增量迁移：企业资质文件列表（M1_CONTRACTS §2）
-- qual_files 为 JSONB 数组：[{ "fileKey": "company/cert/uuid.pdf", "fileName": "营业执照.pdf" }]
ALTER TABLE company_svc.companies ADD COLUMN IF NOT EXISTS qual_files JSONB;
