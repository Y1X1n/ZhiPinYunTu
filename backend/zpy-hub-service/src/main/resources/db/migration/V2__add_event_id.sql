-- 智能调度中枢迁移 V2（M1-B3）：hub_tasks 事件幂等键 event_id（M1_CONTRACTS §7）
-- 说明：V1 已发布不改，本迁移只做增量变更（DEV_STANDARDS §4.4）。
-- event_id 可空；非空时全局唯一（部分唯一索引），用于 Kafka 消费幂等（ON CONFLICT (event_id) DO NOTHING）。
ALTER TABLE hub_svc.hub_tasks ADD COLUMN IF NOT EXISTS event_id VARCHAR(100);
CREATE UNIQUE INDEX IF NOT EXISTS uniq_hub_tasks_event_id ON hub_svc.hub_tasks (event_id) WHERE event_id IS NOT NULL;
