-- 用户服务 V2（M4-OPS）：管理端操作留痕（M4_CONTRACTS §3.1，ADM-SYS-03）
-- 库：zpy；schema：user_svc；表：admin_operations
-- 说明：V1 已发布不可修改，本迁移只做增量新建；管理端状态变更成功时追加一条记录，供 analytics 聚合操作日志。

CREATE TABLE IF NOT EXISTS user_svc.admin_operations (
    id             BIGSERIAL PRIMARY KEY,
    admin_id       BIGINT      NOT NULL,
    target_user_id BIGINT      NOT NULL,
    action         VARCHAR(30) NOT NULL,        -- USER_ENABLED / USER_DISABLED
    detail         TEXT,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_admin_operations_created ON user_svc.admin_operations (created_at DESC);

COMMENT ON TABLE user_svc.admin_operations IS '管理端操作留痕（只追加；操作日志聚合来源之一）';
COMMENT ON COLUMN user_svc.admin_operations.admin_id IS '操作管理员用户 id';
COMMENT ON COLUMN user_svc.admin_operations.target_user_id IS '被操作用户 id';
COMMENT ON COLUMN user_svc.admin_operations.action IS '操作类型：USER_ENABLED 启用用户 / USER_DISABLED 禁用用户';
COMMENT ON COLUMN user_svc.admin_operations.detail IS '操作明细（如 status: ACTIVE → DISABLED）';
