-- 用户服务 V5（M8 个人中心 / 找回密码 / 警告与审计）：users 邮箱与注销字段、验证码表、管理审计事件表
-- 库：zpy；schema：user_svc；说明：V1~V4 已发布不可修改，本迁移只做增量。
-- 注意：注销账号时 phone 写入 del_{id}_{epochMillis}（最长约 37 字符），原 VARCHAR(20) 在 id ≥ 100 时会溢出，故放宽至 VARCHAR(40)。

ALTER TABLE user_svc.users ADD COLUMN IF NOT EXISTS email VARCHAR(100);
ALTER TABLE user_svc.users ADD COLUMN IF NOT EXISTS deactivated_at TIMESTAMPTZ;
CREATE UNIQUE INDEX IF NOT EXISTS uk_users_email_lower ON user_svc.users (lower(email)) WHERE email IS NOT NULL;
ALTER TABLE user_svc.users ALTER COLUMN phone TYPE VARCHAR(40);

CREATE TABLE IF NOT EXISTS user_svc.verification_codes (
  id BIGSERIAL PRIMARY KEY,
  target VARCHAR(120) NOT NULL,          -- email(小写) 或 phone
  channel VARCHAR(10) NOT NULL,          -- EMAIL / SMS
  scene VARCHAR(30) NOT NULL,            -- REGISTER / RESET_PASSWORD
  code_hash VARCHAR(64) NOT NULL,        -- sha256(code + ":" + target + ":" + scene)
  expires_at TIMESTAMPTZ NOT NULL,
  used BOOLEAN NOT NULL DEFAULT FALSE,
  attempts INT NOT NULL DEFAULT 0,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_verification_codes_lookup ON user_svc.verification_codes (target, scene, created_at DESC);

CREATE TABLE IF NOT EXISTS user_svc.admin_audit_events (
  id BIGSERIAL PRIMARY KEY,
  admin_id BIGINT NOT NULL,
  action VARCHAR(50) NOT NULL,
  target_id BIGINT,
  detail TEXT,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_admin_audit_events_created ON user_svc.admin_audit_events (created_at DESC);
