-- 投递服务迁移 V3（M2-APP）：沟通（站内会话 + 消息；M2_CONTRACTS §1.1）
-- 说明：V1 / V2 已发布不改，本迁移只做增量变更（DEV_STANDARDS §4.4）。

CREATE TABLE IF NOT EXISTS application_svc.conversations (
  id BIGSERIAL PRIMARY KEY,
  application_id BIGINT NOT NULL UNIQUE,
  hr_user_id BIGINT NOT NULL,
  seeker_user_id BIGINT NOT NULL,
  last_message_at TIMESTAMPTZ,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE TABLE IF NOT EXISTS application_svc.messages (
  id BIGSERIAL PRIMARY KEY,
  conversation_id BIGINT NOT NULL,
  sender_id BIGINT NOT NULL,
  sender_role VARCHAR(20) NOT NULL,
  content TEXT NOT NULL,
  is_read BOOLEAN NOT NULL DEFAULT FALSE,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX IF NOT EXISTS idx_messages_conv_created ON application_svc.messages (conversation_id, created_at);
CREATE INDEX IF NOT EXISTS idx_conversations_hr ON application_svc.conversations (hr_user_id, last_message_at DESC);
CREATE INDEX IF NOT EXISTS idx_conversations_seeker ON application_svc.conversations (seeker_user_id, last_message_at DESC);

COMMENT ON TABLE application_svc.conversations IS '沟通会话（一条投递最多一个会话；hr_user_id / seeker_user_id 为双方参与者）';
COMMENT ON TABLE application_svc.messages IS '沟通消息（sender_role=HR/SEEKER；is_read 由接收方调用 read 接口置位）';
