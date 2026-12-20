-- 数据服务初始化迁移（M3_CONTRACTS §2）
-- 库：zpy；schema：analytics_svc（仅占位：统计接口只读跨 schema 查询 user_svc / company_svc / job_svc /
-- application_svc / hub_svc，不在本 schema 建业务表）。

CREATE SCHEMA IF NOT EXISTS analytics_svc;
