-- 智能调度中枢初始化迁移（HUB 事件消费 · 任务派发 · 结果回传）
-- 库：zpy；schema：hub_svc；表：hub_tasks

CREATE TABLE IF NOT EXISTS hub_svc.hub_tasks (
    id          BIGSERIAL PRIMARY KEY,
    -- 消费幂等键（Kafka 消息信封 eventId，DEV_STANDARDS §6.3）；可为空，非空时全局唯一
    event_id    VARCHAR(100) CONSTRAINT uk_hub_tasks_event_id UNIQUE,
    task_type   VARCHAR(50)  NOT NULL,
    biz_id      VARCHAR(100) NOT NULL,
    status      VARCHAR(20)  NOT NULL DEFAULT 'PENDING',
    retry_count INT          NOT NULL DEFAULT 0,
    input       JSONB,
    output      JSONB,
    error_msg   TEXT,
    trace_id    VARCHAR(64),
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    CONSTRAINT ck_hub_tasks_status CHECK (status IN ('PENDING', 'RUNNING', 'DONE', 'FAILED'))
);

CREATE INDEX IF NOT EXISTS idx_hub_tasks_type_status ON hub_svc.hub_tasks (task_type, status);
CREATE INDEX IF NOT EXISTS idx_hub_tasks_biz_id ON hub_svc.hub_tasks (biz_id);

COMMENT ON TABLE hub_svc.hub_tasks IS '中枢调度任务（可观测与补偿；event_id 用于消费幂等）';
COMMENT ON COLUMN hub_svc.hub_tasks.input IS '任务输入摘要';
COMMENT ON COLUMN hub_svc.hub_tasks.output IS '任务输出摘要';
