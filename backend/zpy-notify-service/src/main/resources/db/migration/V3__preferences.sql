-- 通知服务 M8 迁移：通知偏好（M8_CONTRACTS §3.1；NTF-06）
-- 每个用户每个分类一行；无记录默认启用（enabled=true）
CREATE TABLE notify_svc.notification_preferences (
  user_id BIGINT NOT NULL,
  category VARCHAR(30) NOT NULL,
  enabled BOOLEAN NOT NULL DEFAULT TRUE,
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY (user_id, category)
);
