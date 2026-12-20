-- 通知服务初始化迁移（NTF 通知服务：站内信 · 邮件/短信 · 未读数）
-- 库：zpy；schema：notify_svc；表：notifications

CREATE TABLE IF NOT EXISTS notify_svc.notifications (
    id         BIGSERIAL PRIMARY KEY,
    user_id    BIGINT       NOT NULL,
    type       VARCHAR(30)  NOT NULL,
    title      VARCHAR(200) NOT NULL,
    content    TEXT,
    channel    VARCHAR(20)  NOT NULL DEFAULT 'IN_APP',
    is_read    BOOLEAN      NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- 按「某用户未读通知倒序」的查询路径建索引
CREATE INDEX IF NOT EXISTS idx_notifications_user_read_created
    ON notify_svc.notifications (user_id, is_read, created_at DESC);

COMMENT ON TABLE notify_svc.notifications IS '通知（站内信 / 邮件 / 短信）';
COMMENT ON COLUMN notify_svc.notifications.type IS '通知类型（业务事件类型码）';
COMMENT ON COLUMN notify_svc.notifications.channel IS '渠道：IN_APP / EMAIL / SMS';
