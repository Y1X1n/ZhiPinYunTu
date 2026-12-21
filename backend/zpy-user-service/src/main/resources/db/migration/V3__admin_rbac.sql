-- 用户服务 V3（M7 ADM-USR-03）：管理员角色与 RBAC
-- 库：zpy；schema：user_svc；表：admin_roles；users 新增 admin_role_id
-- 说明：内置角色 SUPER_ADMIN / AUDITOR / OPERATOR（builtin = true，不可删除）；
--       既有 ADMIN 账号统一绑定到 SUPER_ADMIN；V3 先于 AdminUserInitializer 执行。

CREATE TABLE IF NOT EXISTS user_svc.admin_roles (
    id          BIGSERIAL PRIMARY KEY,
    code        VARCHAR(40) NOT NULL CONSTRAINT uk_admin_roles_code UNIQUE,
    name        VARCHAR(50) NOT NULL,
    description VARCHAR(200),
    permissions JSONB       NOT NULL DEFAULT '[]'::jsonb,
    builtin     BOOLEAN     NOT NULL DEFAULT FALSE,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

INSERT INTO user_svc.admin_roles (code, name, description, permissions, builtin) VALUES
    ('SUPER_ADMIN', '超级管理员', '拥有全部管理端权限，内置不可修改', '["*"]'::jsonb, TRUE),
    ('AUDITOR', '审核员', '认证审核与内容风控', '["dashboard:view","audit:company","review:content","report:handle"]'::jsonb, TRUE),
    ('OPERATOR', '运营', '数据报表、招聘会管理与日志查看', '["dashboard:view","analytics:view","fair:manage","report:handle","log:view"]'::jsonb, TRUE)
ON CONFLICT (code) DO NOTHING;

ALTER TABLE user_svc.users ADD COLUMN IF NOT EXISTS admin_role_id BIGINT REFERENCES user_svc.admin_roles(id);

UPDATE user_svc.users SET admin_role_id = (SELECT id FROM user_svc.admin_roles WHERE code = 'SUPER_ADMIN')
 WHERE role = 'ADMIN' AND admin_role_id IS NULL;

CREATE INDEX IF NOT EXISTS idx_users_admin_role ON user_svc.users (admin_role_id) WHERE admin_role_id IS NOT NULL;

COMMENT ON TABLE user_svc.admin_roles IS '管理员角色（RBAC 权限点集合；内置角色不可删除）';
COMMENT ON COLUMN user_svc.admin_roles.code IS '角色编码（唯一；自定义角色匹配 ^[A-Z][A-Z0-9_]{1,29}$）';
COMMENT ON COLUMN user_svc.admin_roles.permissions IS '权限点数组（JSONB；["*"] 表示全部权限）';
COMMENT ON COLUMN user_svc.admin_roles.builtin IS '是否内置角色（true 不可删除）';
COMMENT ON COLUMN user_svc.users.admin_role_id IS '管理员角色 id（仅 role=ADMIN 使用）';
