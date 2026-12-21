-- 职位服务 V5（M8）：渠道分发（CHN-01 / CHN-02，M8_CONTRACTS §5.1）
-- 表：dist_channels（分发渠道）/ dist_deliveries（分发记录）/ dist_callbacks（回传记录）
-- 删除渠道时投递与回传记录级联删除。

CREATE TABLE job_svc.dist_channels (
  id BIGSERIAL PRIMARY KEY,
  name VARCHAR(50) NOT NULL,
  webhook_url VARCHAR(300) NOT NULL,
  secret VARCHAR(100) NOT NULL,
  enabled BOOLEAN NOT NULL DEFAULT TRUE,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE TABLE job_svc.dist_deliveries (
  id BIGSERIAL PRIMARY KEY,
  channel_id BIGINT NOT NULL REFERENCES job_svc.dist_channels(id) ON DELETE CASCADE,
  job_id BIGINT NOT NULL,
  event VARCHAR(20) NOT NULL,       -- PUBLISH / OFFLINE / PING
  status VARCHAR(10) NOT NULL,      -- SUCCESS / FAILED
  http_status INT,
  error VARCHAR(300),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_dist_deliveries_channel ON job_svc.dist_deliveries (channel_id, created_at DESC);
CREATE TABLE job_svc.dist_callbacks (
  id BIGSERIAL PRIMARY KEY,
  channel_id BIGINT NOT NULL REFERENCES job_svc.dist_channels(id) ON DELETE CASCADE,
  job_id BIGINT NOT NULL,
  event VARCHAR(20) NOT NULL,       -- VIEW / APPLICATION / CLICK
  count INT NOT NULL DEFAULT 1,
  external_ref VARCHAR(100),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_dist_callbacks_channel ON job_svc.dist_callbacks (channel_id, created_at DESC);
