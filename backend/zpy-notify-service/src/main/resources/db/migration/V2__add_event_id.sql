-- 通知服务 M1 增量迁移：事件幂等键 event_id（M1_CONTRACTS §3）
-- 消费端以 Kafka 信封 eventId 去重：重复 eventId 忽略（唯一索引仅约束非空 event_id）
ALTER TABLE notify_svc.notifications ADD COLUMN IF NOT EXISTS event_id VARCHAR(100);
CREATE UNIQUE INDEX IF NOT EXISTS uniq_notifications_event_id ON notify_svc.notifications (event_id) WHERE event_id IS NOT NULL;
