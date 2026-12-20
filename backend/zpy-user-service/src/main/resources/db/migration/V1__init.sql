-- 用户服务初始化迁移（ACC-01 注册 / ACC-02 登录 / ACC-03 权限 / ACC-04 个人中心）
-- 库：zpy；schema：user_svc；表：users
-- 说明：phone 上的命名唯一约束 uk_users_phone 自动创建唯一索引，同时满足手机号唯一与按 phone 查询的索引需求。

CREATE TABLE IF NOT EXISTS user_svc.users (
    id            BIGSERIAL PRIMARY KEY,
    phone         VARCHAR(20)  NOT NULL CONSTRAINT uk_users_phone UNIQUE,
    password_hash VARCHAR(100) NOT NULL,
    nickname      VARCHAR(64),
    avatar_url    VARCHAR(500),
    role          VARCHAR(20)  NOT NULL,
    status        VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at    TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_users_role CHECK (role IN ('SEEKER', 'HR', 'ADMIN')),
    CONSTRAINT ck_users_status CHECK (status IN ('ACTIVE', 'DISABLED'))
);

COMMENT ON TABLE user_svc.users IS '用户（三端统一用户中心）';
COMMENT ON COLUMN user_svc.users.role IS '角色：SEEKER 求职者 / HR 企业 HR / ADMIN 平台管理员';
COMMENT ON COLUMN user_svc.users.status IS '状态：ACTIVE 正常 / DISABLED 已禁用';
COMMENT ON COLUMN user_svc.users.password_hash IS 'BCrypt 密码哈希（禁止存明文）';
