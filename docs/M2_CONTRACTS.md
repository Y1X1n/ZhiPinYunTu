# M2 接口与集成契约（M2_CONTRACTS）

| 项 | 内容 |
| --- | --- |
| 版本 | v1.0（2026-12-20） |
| 依据 | [PRD.md](PRD.md) v0.8（待同步：D20）、[M1_CONTRACTS.md](M1_CONTRACTS.md)、[DEV_STANDARDS.md](DEV_STANDARDS.md)、[error-codes.md](error-codes.md) |
| 适用范围 | M2 回程闭环：沟通（站内会话）→ 面试邀约 → AI 面试（出题/追问/作答/评分/报告，语音可选降级）→ HR 决策与 Offer → 接受 Offer 入职结案 |

**所有子代理严格按本契约实现**；与 M1 契约 §0 全局约定一致（信封、鉴权、分页、时间、内部接口 X-Internal-Token、Kafka 信封、服务间 env URL 等继续适用）。

---

## 0. 全局新增

### 0.1 新错误码（已登记到 docs/error-codes.md，服务包内枚举实现 ErrorCode）

| 码 | 常量 | 含义 |
| --- | --- | --- |
| 40040 | INVITE_NOT_FOUND | 面试邀约不存在 |
| 40041 | INVITE_STATE_INVALID | 当前邀约状态不可执行该操作 |
| 40042 | INVITE_EXPIRED | 面试邀约已过期 |
| 40043 | INTERVIEW_NOT_READY | 面试题目正在准备中，请稍后重试 |
| 40044 | INTERVIEW_SESSION_STATE_INVALID | 面试不可作答（未开始/已完成/状态异常） |
| 40045 | OFFER_NOT_FOUND | Offer 不存在 |
| 40046 | OFFER_REQUIRES_INTERVIEW | 须完成 AI 面试并生成报告后方可发放 Offer |
| 40047 | OFFER_STATE_INVALID | 当前 Offer 状态不可执行该操作 |
| 40048 | OFFER_EXPIRED | Offer 已过期 |
| 40049 | CONVERSATION_NOT_FOUND | 会话不存在 |
| 40050 | REPORT_NOT_READY | 面试评估报告生成中，请稍后重试 |
| 50002 | ASR_FAILED（已有） | 语音识别失败，可改用文字作答 |

### 0.2 新增 Kafka Topic（信封同 M1 §0）

| Topic | 生产方 | 消费方/组 | payload |
| --- | --- | --- | --- |
| `zpy.interview.confirmed` | application-service（候选人确认邀约时） | hub-service（group `zpy-hub`） | `{inviteId, applicationId, job:{title, description, profile, city, category, experience, education}, resume:<投递快照>, focus}` |
| `zpy.interview.completed` | application-service（作答完成时） | hub-service（group `zpy-hub`） | `{inviteId, applicationId, job:{title}, resume:<投递快照>, items:[{index, question, dimension, answer, followupQuestion?, followupAnswer?}]}` |

### 0.3 状态枚举补充（前端中文映射）
- `interview_invites.status`：`PENDING` 待确认 · `CONFIRMED` 已确认（待作答/作答中）· `DECLINED` 已拒绝 · `COMPLETED` 已完成 · `EXPIRED` 已过期 · `WITHDRAWN` 已撤回（预留）
- `offers.status`：`SENT` 待接受 · `ACCEPTED` 已接受 · `DECLINED` 已拒绝 · `EXPIRED` 已过期
- 报告 `suggestion`：`HIRE` 建议录用 · `CONSIDER` 待定 · `NO_HIRE` 不建议录用
- `applications.status` 继续沿用 M1（`INVITED`/`INTERVIEWING`/`INTERVIEW_DONE`/`OFFER_SENT`/`ACCEPTED`/`DECLINED`/`OFFER_EXPIRED` 在 M2 启用）

---

## 1. application-service 扩展（8105）

新增依赖：`spring-boot-starter-data-mongodb`、`io.minio:minio:8.5.17`（S3 转写留存）、`spring-boot-starter-validation`（已有）。yml 增加：
```yaml
spring:
  data:
    mongodb:
      uri: ${MONGO_URI:mongodb://127.0.0.1:27017/zpy}
  kafka: # 已有生产者配置
zpy:
  ai-service-url: ${AI_SERVICE_URL:http://127.0.0.1:8200}
  s3: { endpoint: "${S3_ENDPOINT:http://127.0.0.1:9000}", access-key: "${S3_ACCESS_KEY:minioadmin}", secret-key: "${S3_SECRET_KEY:minioadmin}", bucket: "${S3_BUCKET:zpy}" }
```
（`job-service-url`/`company-service-url`/`resume-service-url`/`internal-token` 已有。）

### 1.1 沟通（conversation / message）
迁移 `V3__chat.sql`：
```sql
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
```
| 方法 | 路径 | 权限 | 说明 |
| --- | --- | --- | --- |
| POST | `/api/application/applications/{id}/conversation` | HR（本企业） | 获取或创建该投递的会话（`hr_user_id=uid, seeker_user_id=app.seekerUserId`）。新建且投递状态为 `TO_REVIEW` → 置 `CHATTING` + timeline(remark `HR 发起沟通`)；终态（REJECTED/ACCEPTED/DECLINED/OFFER_EXPIRED）→ 40003。返回 `{id, applicationId, hrUserId, seekerUserId, lastMessageAt, createdAt}`。幂等：已存在直接返回 |
| GET | `/api/application/conversations/mine?page=&pageSize=` | 登录（HR 或 SEEKER） | HR 看 `hr_user_id=uid`，SEEKER 看 `seeker_user_id=uid`；按 `last_message_at DESC NULLS LAST, id DESC`；items：`{id, applicationId, jobTitle, companyName, peerName, lastMessagePreview, lastMessageAt, unreadCount}`（HR 视角 peerName=简历快照 `basic.name`；SEEKER 视角 peerName=companyName；unreadCount=对方发来且未读条数） |
| GET | `/api/application/conversations/{id}/messages?afterId=&limit=50` | 参与者本人 | 非参与者 20003；不存在 40049。`afterId` 省略 → 返回最近 `limit` 条（升序）；提供 → 返回 `id > afterId` 的最多 limit 条（升序）。响应 `{items:[{id, conversationId, senderId, senderRole, content, isRead, createdAt}], latestId}` |
| POST | `/api/application/conversations/{id}/messages` | 参与者本人 | body `{content}`（去首尾空白后 1–2000 字，否则 10002）；入库（sender_role=当前角色）；更新会话 `last_message_at=now`；Kafka 通知对方：`notifyUser(peerUserId, "CHAT_MESSAGE", "收到新消息", content 前 100 字)`；返回消息对象 |
| POST | `/api/application/conversations/{id}/read` | 参与者本人 | 把会话中 `sender_id != uid` 的消息置 `is_read=true`；返回 `{updated: n}` |

### 1.2 面试邀约（interview_invites）
迁移 `V4__interview.sql`：
```sql
CREATE TABLE IF NOT EXISTS application_svc.interview_invites (
  id BIGSERIAL PRIMARY KEY,
  application_id BIGINT NOT NULL,
  job_id BIGINT NOT NULL,
  company_id BIGINT NOT NULL,
  seeker_user_id BIGINT NOT NULL,
  hr_user_id BIGINT NOT NULL,
  status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
  note TEXT,
  focus TEXT,
  confirm_deadline TIMESTAMPTZ NOT NULL,
  answer_deadline TIMESTAMPTZ NOT NULL,
  questions JSONB,
  questions_ready BOOLEAN NOT NULL DEFAULT FALSE,
  report_ready BOOLEAN NOT NULL DEFAULT FALSE,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT ck_invites_status CHECK (status IN ('PENDING','CONFIRMED','DECLINED','COMPLETED','EXPIRED','WITHDRAWN'))
);
CREATE INDEX IF NOT EXISTS idx_invites_application ON application_svc.interview_invites (application_id);
CREATE INDEX IF NOT EXISTS idx_invites_seeker ON application_svc.interview_invites (seeker_user_id, status);
CREATE INDEX IF NOT EXISTS idx_invites_company ON application_svc.interview_invites (company_id, status);
```
Mongo 集合 `interview_sessions`（`_id` = string 形式的 inviteId）：
```json
{ "_id": "<inviteId>", "inviteId": 1, "applicationId": 2, "status": "IN_PROGRESS|COMPLETED|EXPIRED",
  "items": [{ "index": 0, "question": "...", "dimension": "专业能力", "answer": null, "followupQuestion": null, "followupAnswer": null, "audioKeys": [] }],
  "currentIndex": 0, "startedAt": "...", "completedAt": null,
  "itemScores": [{ "index": 0, "dimension": "...", "score": 85, "comment": "...", "coveredPoints": ["..."] }],
  "report": null }
```
**懒过期规则**（在读取/操作邀约时执行）：`PENDING` 且 `now > confirm_deadline` → `EXPIRED`；`CONFIRMED` 且 `now > answer_deadline`（且未 COMPLETED）→ `EXPIRED`，并置投递 `INVITED/INTERVIEWING → CHATTING` + timeline(remark `面试邀约已过期`)。

| 方法 | 路径 | 权限 | 说明 |
| --- | --- | --- | --- |
| POST | `/api/application/applications/{id}/interview-invites` | HR（本企业） | body `{note?, focus?, confirmDeadline?, answerDeadline?}`（ISO 时间）；投递状态须为 `TO_REVIEW`/`CHATTING`，或 `INVITED` 且最新邀约为 `DECLINED/EXPIRED/WITHDRAWN`（否则 40003）；默认 `confirmDeadline=now+72h`、`answerDeadline=max(now+120h, confirmDeadline+24h)`；校验 `confirmDeadline>now && answerDeadline>confirmDeadline` 否则 10002；新建邀请 `PENDING`，投递 `→INVITED`（timeline），通知候选人：`type="INTERVIEW_INVITE"`, title `收到面试邀约`, content `《<jobTitle>》邀请您参加 AI 面试，请在 <confirmDeadline> 前确认`；返回邀约 |
| GET | `/api/application/interview-invites?status=&page=&pageSize=` | HR（本企业，调 company `/mine` 取 companyId） | 本企业邀约列表 `PageResult<{id, applicationId, jobId, jobTitle, seekerUserId, seekerName(简历快照 basic.name), status, confirmDeadline, answerDeadline, questionsReady, reportReady, createdAt}>`（先做懒过期） |
| GET | `/api/application/interview-invites/mine?page=&pageSize=` | SEEKER | 本人邀约列表（按 created_at DESC）items：`{id, applicationId, jobTitle, companyName, status, note, focus, confirmDeadline, answerDeadline, questionsReady, reportReady, createdAt}`（**不含 report/评分，D8**） |
| GET | `/api/application/interview-invites/{id}` | SEEKER 本人 / HR（本企业） | 不存在 40040；SEEKER：`{id, applicationId, jobTitle, companyName, status, note, focus, confirmDeadline, answerDeadline, questionsReady, reportReady, createdAt, updatedAt}`；HR：同结构 + `seekerName`、`sessionProgress:{answeredCount,total,completedAt}`（有会话时）或 null；仅当 `reportReady=true` 时附 `report`（Mongo 报告）否则 report=null |
| POST | `/api/application/interview-invites/{id}/confirm` | SEEKER 本人 | 仅 `PENDING`（否则 40041）；已过确认截止 → 置 EXPIRED、投递 `INVITED→CHATTING`、报 40042；置 `CONFIRMED`；通知 HR：`type="INVITE_CONFIRMED"`, title `候选人已确认面试邀约`, content `《<jobTitle>》候选人已确认参加面试`；发 Kafka `zpy.interview.confirmed`（信封 payload 见 §0.2，resume=app.resume_snapshot）；返回邀约 |
| POST | `/api/application/interview-invites/{id}/decline` | SEEKER 本人 | 仅 `PENDING`（否则 40041）；置 `DECLINED`；投递 `INVITED→CHATTING` + timeline；通知 HR `INVITE_DECLINED`（title `候选人拒绝了面试邀约`）；返回邀约 |
| PUT | `/api/application/internal/interview-invites/{id}/questions` | `@InternalApi` | body `{questions:[{index, text, dimension, difficulty?}]}`；写 `questions` + `questions_ready=true`；仅当邀约仍 `CONFIRMED` 时生效（其他状态幂等返回成功不写入）；返回 `{id, questionsReady:true}` |
| POST | `/api/application/internal/interview-invites/{id}/report` | `@InternalApi` | body `{report: {...}, itemScores:[...]}`；写 Mongo 会话文档 `report`/`itemScores`（无文档时创建最小文档），置 `report_ready=true`（幂等）；若投递处于 `INTERVIEW_DONE` 保持并追加 timeline(remark `面试评估报告已生成`)；通知 HR：`type="INTERVIEW_REPORT"`, title `AI 面试评估报告已生成`, content `《<jobTitle>》候选人面试报告已生成，请查看`；通知候选人：`type="INTERVIEW_DONE"`, title `面试已完成`, content `您已完成《<jobTitle>》AI 面试，请等待企业评估`；返回 `{id, reportReady:true}` |

### 1.3 AI 面试作答（面试房间）
会话文档在 Mongo `interview_sessions`。题目来自邀约 `questions`（`[{index, text, dimension, difficulty?}]`）。
| 方法 | 路径 | 权限 | 说明 |
| --- | --- | --- | --- |
| POST | `/api/application/interviews/{inviteId}/start` | SEEKER 本人 | 不存在 40040；状态须 `CONFIRMED`（`EXPIRED`→40042；`COMPLETED`→允许返回已完成视图；其他→40041）；已过作答截止 → 懒过期 + 40042；`questionsReady=false` → 40043；投递 `INVITED→INTERVIEWING` + timeline；Mongo 会话不存在则创建（items 由 questions 初始化，currentIndex=0, status=IN_PROGRESS），已存在幂等返回；返回会话视图（见下） |
| GET | `/api/application/interviews/{inviteId}/session` | SEEKER 本人 | 无会话 → 40044；返回会话视图：`{inviteId, status, total, currentIndex, answeredCount, currentQuestion:{index, text, dimension, followupQuestion?}, completedAt}`（`currentQuestion.followupQuestion` 仅在当前题已答主问题且待答追问时出现；`COMPLETED` 时返回 `{inviteId, status:"COMPLETED", total, completedAt}`；**不含评分/报告**） |
| POST | `/api/application/interviews/{inviteId}/answers` | SEEKER 本人 | body `{questionIndex, text, isFollowup?: false}`。校验：会话存在且 `IN_PROGRESS`（否则 40044）；邀约占时未过期（过期→懒过期+40042）；`questionIndex==currentIndex`（否则 10002）；`text` 去空白后 1–5000 字（否则 10002）。**主问题作答**（isFollowup=false）：写 `item.answer`；调 AI `POST /api/ai/interview/followup`（body `{question, answer, jobTitle, history:[前序问答]}`，超时 30s；**AI 失败/超时降级为 NEXT**）→ 若 `action=="FOLLOW_UP"` 且 `followupQuestion` 非空：写 `item.followupQuestion`，返回 `{action:"FOLLOW_UP", followupQuestion, currentIndex, total, answeredCount}`；否则按下一题/完成处理（同下）。**追问作答**（isFollowup=true）：要求 `item.followupQuestion` 存在且 `followupAnswer` 为空（否则 40044）；写 `item.followupAnswer`，推进 `currentIndex+1`；若 `currentIndex>=total`：会话 `COMPLETED`、`completedAt=now`；邀约 `COMPLETED`；投递 `INTERVIEWING→INTERVIEW_DONE` + timeline(remark `AI 面试完成，等待评估`)；发 Kafka `zpy.interview.completed`（payload 见 §0.2）；返回 `{action:"NEXT", completed:true, currentIndex, total}`；否则返回 `{action:"NEXT", completed:false, currentIndex, answeredCount, total, currentQuestion:{index, text, dimension}}` |
| POST | `/api/application/interviews/{inviteId}/transcribe` | SEEKER 本人 | 可选语音：multipart `file`（wav/webm/mp3 ≤ 5MB，否则 60001/60005；D21 起 H5 在浏览器端转 16kHz 16-bit PCM WAV 上传）；先 S3 存 `interview/audio/{inviteId}/{uuid}.{ext}`（记录 `audioKeys` 到当前 item，失败不阻塞）；转发 AI `POST /api/ai/voice/asr`（multipart `file`）；AI 非 2xx/超时/未配置 → 50002 ASR_FAILED `语音识别失败，可改用文字作答`；成功返回 `{text, audioKey}`（前端拿到 text 后照常调 `/answers`） |

### 1.4 Offer 与入职结案
迁移 `V5__offer.sql`：
```sql
CREATE TABLE IF NOT EXISTS application_svc.offers (
  id BIGSERIAL PRIMARY KEY,
  application_id BIGINT NOT NULL UNIQUE,
  company_id BIGINT NOT NULL,
  seeker_user_id BIGINT NOT NULL,
  hr_user_id BIGINT NOT NULL,
  job_title VARCHAR(200) NOT NULL,
  position VARCHAR(200) NOT NULL,
  salary_detail TEXT NOT NULL,
  onboard_date DATE,
  work_location VARCHAR(200),
  valid_until TIMESTAMPTZ NOT NULL,
  remark TEXT,
  status VARCHAR(20) NOT NULL DEFAULT 'SENT',
  sent_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  responded_at TIMESTAMPTZ,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT ck_offers_status CHECK (status IN ('SENT','ACCEPTED','DECLINED','EXPIRED'))
);
CREATE INDEX IF NOT EXISTS idx_offers_seeker ON application_svc.offers (seeker_user_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_offers_company ON application_svc.offers (company_id, created_at DESC);
```
**懒过期**：`SENT` 且 `now > valid_until` → `EXPIRED`，投递 `OFFER_SENT → OFFER_EXPIRED` + timeline。

| 方法 | 路径 | 权限 | 说明 |
| --- | --- | --- | --- |
| POST | `/api/application/applications/{id}/offer` | HR（本企业） | body `{position*, salaryDetail*, onboardDate?, workLocation?, validUntil*, remark?}`；**D9 规则**：投递须为 `INTERVIEW_DONE`（否则 40046），或处于 `OFFER_EXPIRED`/`DECLINED`（允许重新发放，否则 40003，如 `OFFER_SENT`/`ACCEPTED`）；`validUntil > now` 否则 10002；upsert offer（替换字段，`status=SENT`、`sent_at=now`、`responded_at=null`）；投递 `→OFFER_SENT` + timeline；通知候选人：`type="OFFER_SENT"`, title `收到 Offer`, content `《<jobTitle>》已向您发放 Offer，请在 <validUntil> 前回应`；返回 offer `{id, applicationId, jobTitle, position, salaryDetail, onboardDate, workLocation, validUntil, remark, status, sentAt, respondedAt}` |
| GET | `/api/application/offers/mine?page=&pageSize=` | SEEKER | 本人 Offer（懒过期），items：`{id, applicationId, jobTitle, companyName, position, salaryDetail, onboardDate, workLocation, validUntil, remark, status, sentAt, respondedAt}` |
| GET | `/api/application/offers/{id}` | SEEKER 本人 / HR（本企业） | 不存在 40045；懒过期后返回当前状态；HR 视角额外 `seekerName` |
| GET | `/api/application/offers?page=&pageSize=` | HR（本企业） | 本企业 Offer 列表 items：`{id, applicationId, jobId, jobTitle, seekerName, position, status, validUntil, sentAt, respondedAt}` |
| POST | `/api/application/offers/{id}/accept` | SEEKER 本人 | 仅 `SENT`（否则 40047）；已过期 → 懒过期 + 40048；置 `ACCEPTED`、`responded_at=now`；投递 `OFFER_SENT→ACCEPTED` + timeline(remark `候选人接受 Offer，入职结案`)；通知 HR：`type="OFFER_ACCEPTED"`, title `候选人已接受 Offer`, content `《<jobTitle>》候选人已接受 Offer，入职结案`；返回 offer |
| POST | `/api/application/offers/{id}/decline` | SEEKER 本人 | 仅 `SENT`（否则 40047）；已过期 → 40048；置 `DECLINED`、`responded_at=now`；投递 `OFFER_SENT→DECLINED` + timeline；通知 HR `OFFER_DECLINED`（title `候选人拒绝了 Offer`）；返回 offer |

### 1.5 既有接口调整
- `GET /api/application/applications/{id}` 响应增加：`conversationId`（可空）、`latestInvite`（最新邀约摘要 `{id, status, confirmDeadline, answerDeadline, questionsReady, reportReady}` 可空）、`offer`（摘要 `{id, position, status, validUntil}` 可空；仅 HR/本人可见自己投递的）。
- `POST /api/application/applications/{id}/reject` 允许状态扩展：`TO_REVIEW/CHATTING/INVITED/INTERVIEWING/INTERVIEW_DONE/OFFER_EXPIRED/DECLINED` → `REJECTED`（不再限定）；若存在 `PENDING/CONFIRMED` 邀约，同步置 `WITHDRAWN`；timeline；通知候选人（同 M1）。
- `GET /api/application/applications/mine`（SEEKER）与 HR 列表无需新增评分字段（D8）。

---

## 2. hub-service 扩展（8109）

新增两个 `@KafkaListener`（同 group `zpy-hub`，幂等用 `hub_tasks.event_id` 唯一约束，`ON CONFLICT DO NOTHING`；消费异常不外抛）：

| Topic | task_type | 流程 |
| --- | --- | --- |
| `zpy.interview.confirmed` | `INTERVIEW_QUESTIONS` | 解析 payload → 插入 hub_task(RUNNING) 幂等 → 调 AI `POST /api/ai/interview/questions` body `{job, resume, focus}`（超时 90s，失败重试 2 次 1s/2s）→ 成功调内部 `PUT {application-service}/api/application/internal/interview-invites/{inviteId}/questions {questions}` → hub_task DONE(output=题目数)；终失败 hub_task FAILED + error_msg（记日志，不重投） |
| `zpy.interview.completed` | `INTERVIEW_EVALUATE` | 解析 payload → 插入 hub_task(RUNNING) 幂等 → 对 `items` 逐题调 AI `POST /api/ai/interview/score`（body `{question:{index, text, dimension}, answer, followupQuestion?, followupAnswer?}`，每题失败重试 1 次，超时 60s）→ 汇总调 AI `POST /api/ai/interview/report`（body `{jobTitle, candidateName?, items:[{index, question, dimension, answer, followupQuestion?, followupAnswer?, score:{dimension, score, comment}}]}`，重试 2 次）→ 成功调内部 `POST {application-service}/api/application/internal/interview-invites/{inviteId}/report {report, itemScores}` → hub_task DONE(output=overallScore)；任意终失败 → hub_task FAILED + 日志（**不调用 report 接口**，报告保持未就绪，HR 侧显示评估中） |

说明：逐题评分可顺序调用（5 题约 5 次 LLM）；`itemScores[i] = {index, dimension, score, comment, coveredPoints}` 由 AI-INT-03 响应组装。

---

## 3. AI 服务 M2 实现（8200，真实 DeepSeek；AI-MTC-01/03 保持 501）

| 编号 | 方法/路径 | 请求 body | 响应 data（严格 JSON + pydantic 校验） |
| --- | --- | --- | --- |
| AI-INT-01 | POST `/api/ai/interview/questions` | `{job:{title, description?, profile?, city?, category?, experience?, education?}, resume: object, focus?: string}` | `{questions: [{index:int(0..N-1), text: string, dimension: string, difficulty?: "EASY"|"MEDIUM"|"HARD"}]}`；N 默认 5（env `INTERVIEW_QUESTION_COUNT` 可配 3–8）；`dimension ∈ {专业能力, 经验匹配, 沟通表达, 逻辑思维}` 且每维度至少 1 题；index 连续从 0；问题需结合简历与岗位画像（不编造简历没有的经历，可追问细节） |
| AI-INT-02 | POST `/api/ai/interview/followup` | `{question: string, answer: string, jobTitle?: string, history?: [{question, answer}]}` | `{action: "FOLLOW_UP"|"NEXT", followupQuestion?: string, reason?: string}`；回答空泛/回避/有可疑细节时 FOLLOW_UP 提 1 个针对性追问；回答充分时 NEXT；FOLLOW_UP 时 followupQuestion 必须非空 |
| AI-INT-03 | POST `/api/ai/interview/score` | `{question:{index, text, dimension}, answer: string, followupQuestion?: string, followupAnswer?: string}` | `{dimension: string, score: int 0-100, coveredPoints: [string], comment: string}`；dimension 默认回填 question.dimension；score 钳制 0–100 |
| AI-INT-04 | POST `/api/ai/interview/report` | `{jobTitle: string, candidateName?: string, items: [{index, question, dimension, answer, followupQuestion?, followupAnswer?, score: {dimension, score, comment}}]}` | `{overallScore: int 0-100, dimensionScores: [{dimension, score}], strengths: [string], risks: [string], suggestion: "HIRE"|"CONSIDER"|"NO_HIRE", summary: string}`；**overallScore 由 Python 计算**（各 item score 平均四舍五入）；dimensionScores 按维度取平均；strengths/risks/suggestion/summary 由 LLM 生成，suggestion 枚举校验失败重试 |
| AI-VOC-01 | POST `/api/ai/voice/asr` | multipart `file`（16-bit PCM WAV 或 Ogg Opus，≤8MiB、≤120 秒；语言自动检测） | **[D21 更新]** 缺少 `DEEPSEEK_API_KEY` → HTTP 503 `{code:"ASR_NOT_CONFIGURED", message:"语音识别未配置，请改用文字作答", requirement:"AI-VOC-01"}`；否则 POST `{DEEPSEEK_BASE_URL}/v1/tools/asr`（Bearer key，multipart 仅 `file`，无 model/language 参数）→ 解析 `{request_id,text,duration_ms}` 返回 `{text, durationMs}`；上游非 2xx / 连接异常 / 响应非法 → 502 `{code:"ASR_FAILED", ...}`；超时（含上游 504）→ 504 `ASR_FAILED` |
| AI-VOC-02 | POST `/api/ai/voice/tts` | JSON `{text, voiceId?: "stella"\|"tide", format?: "wav"\|"pcm", filterMarkdown?: bool}`（text 非空、≤10000 计费字符（中文按 2 计）、请求体 ≤64KiB） | 缺少 `DEEPSEEK_API_KEY` → 503 `{code:"TTS_NOT_CONFIGURED", ...}`；否则 POST `{DEEPSEEK_BASE_URL}/v1/tools/tts` → 200 音频流（默认 `audio/wav`，`format=pcm` 为 24kHz 16-bit 有符号单声道裸流 `audio/pcm`；响应头 `X-TTS-Voice` / `X-TTS-Format`；流式 WAV 的 `0xFFFFFFFF` 占位长度由服务端规范化为实际长度）；上游 400（不可读 / 内容审核）→ 422 `TTS_TEXT_REJECTED`；429/503/5xx/连接异常/响应非法或截断 → 502 `TTS_FAILED`；超时（含上游 504）→ 504 `TTS_FAILED` |

- **D21 更正（2026-12-21，修正 D20）**：D20 所称「DeepSeek 官方 API 无音频端点」为误判（当时仅探测了 OpenAI 风格的 `/audio/transcriptions`、`/audio/speech`）；官方 Tools API 实际提供 `POST /v1/tools/asr` 与 `POST /v1/tools/tts`，AI-VOC-01/02 已改为真实调用（复用 `DEEPSEEK_API_KEY` 与 `DEEPSEEK_BASE_URL`，不再有 `DEEPSEEK_ASR_*` / `DEEPSEEK_TTS_*` 环境变量）。H5 面试录音在浏览器端转为 16kHz 16-bit PCM WAV 后上传；TTS 为开关式播报（默认关，偏好存 localStorage，失败静默降级不影响作答）；ASR 失败仍由 application-service 映射 50002 提示改用文字作答。
- 提示词放 `app/prompts/interview.py` 带版本号；全部沿用 M1 的 llm.py 封装（超时/重试/JSON 校验/脱敏日志/防注入/去歧视维度——**AI-INT-01/02/03/04 不得询问性别、婚育、民族、宗教、健康等与岗位无关的敏感信息**）。
- 更新 `ai-service/README.md` 接口状态表与 `.env.example`。

---

## 4. 前端 M2 页面

状态→中文映射表（三端各自维护，与 §0.3 一致）：见上。

### 4.1 hr-web（招聘端 PC）
1. **候选人详情 `/candidates/:applicationId` 扩展**（基于 `GET /api/application/applications/{id}` 新增字段）：
   - 「发起沟通 / 进入沟通」按钮（非终态时显示）：调 `POST /api/application/applications/{id}/conversation` 拿到 `conversationId` → 跳 `/messages?conversationId={id}`。
   - 「邀请面试」按钮（status 为 `TO_REVIEW`/`CHATTING`，或 `INVITED` 且 latestInvite.status 为 `DECLINED`/`EXPIRED`/`WITHDRAWN`，或 `INTERVIEWING` 时禁用）：弹窗表单：`note`（text）、`focus`（text，考察重点）、`confirmDeadline` / `answerDeadline`（el-date-picker type=datetime，可留空用后端默认）；提交 `POST /api/application/applications/{id}/interview-invites` → 成功刷新详情并提示；展示最新邀约卡片：状态标签、note/focus、确认/作答截止时间、「题目准备中/已就绪」「报告生成中/已生成」；`reportReady` 时按钮「查看面试报告」→ `/interviews/{inviteId}/report`。
   - 「发放 Offer」按钮：当 status === `INTERVIEW_DONE`（或 `OFFER_EXPIRED`/`DECLINED` 允许重新发放）显示；弹窗表单：`position*`、`salaryDetail*`、`onboardDate`（date）、`workLocation`、`validUntil*`（datetime）、`remark`；提交 `POST /api/application/applications/{id}/offer` → 刷新详情并提示。展示 Offer 摘要卡片（position、status 中文、validUntil；`OFFER_SENT` 待候选人回应）。
   - 「标记不合适」保持（调用 reject，后端已扩展可接受状态）；被拒/入职后禁用相关操作；`ACCEPTED` 显示入职结案状态与「招聘流程已完成」。
2. **`/messages` 消息/沟通页**（替换占位）：左右布局：左会话列表 `GET /api/application/conversations/mine`（peerName、jobTitle、lastMessagePreview、时间、unreadCount 徽标）；右聊天窗：选中会话（或 query `conversationId` 直达）→ `GET .../messages?afterId=` 加载最近 50 条 + 每 3 秒轮询 `afterId=latestId` 增量；进入/收到新消息时 `POST .../read`；底部输入框+发送（`POST .../messages {content}`，回车发送，空消息禁止，发送中 loading，成功后追加并滚动到底）；切换会话重置轮询；空态与错误提示；组件卸载清除定时器。
3. **`/interviews` 面试管理列表**（替换占位）：`GET /api/application/interview-invites?status=&page=&pageSize=10`（HR）：筛选状态（全部/PENDING/CONFIRMED/COMPLETED/DECLINED/EXPIRED）；表格：候选人 seekerName、职位 jobTitle、状态标签、确认截止、作答截止、题目/报告就绪标记、提交时间；操作：`reportReady` → 「查看报告」→ `/interviews/:id/report`；未就绪显示「题目准备中/评估中」；分页。
4. **`/interviews/:id/report` 面试评估报告页**（替换占位）：`GET /api/application/interview-invites/{id}`（HR 视角）：头部候选人/职位/完成状态；若 `reportReady=false` → 「评估中，请稍后刷新」+ 刷新按钮（内容不显示）；有 `report` 时展示：综合评分大数字 `overallScore`、结论 `suggestion`（HIRE 绿/ CONSIDER 蓝 / NO_HIRE 红，中文）、维度评分（dimensionScores 列表/进度条）、`strengths`、`risks`、`summary`、逐题明细（结合 `report.items` 或会话明细字段：题目、维度、主回答、追问、追问回答、得分、评语；字段名以实际返回为准，做兼容解析）；返回面试列表按钮。
5. **`/offers` Offer 管理**（替换占位）：`GET /api/application/offers?page=&pageSize=10`：表格：候选人 seekerName、职位 jobTitle、岗位 position、状态标签（SENT 待接受 / ACCEPTED 已接受 / DECLINED 已拒绝 / EXPIRED 已过期）、有效期 validUntil、发放时间 sentAt、回应时间 respondedAt；分页；刷新。

### 4.2 h5-web（应聘端 H5）
1. **`/h5/interviews` 邀约列表**（替换占位）：`GET /api/application/interview-invites/mine`：卡片显示 jobTitle、companyName、状态标签、note/focus、确认截止/作答截止；操作按状态：`PENDING` → 「确认参加」（`POST .../confirm`，成功 toast + 刷新；若 questionsReady=false 提示「题目准备中，请稍后进入」）/「拒绝」（确认弹窗 → `POST .../decline`）；`CONFIRMED` → 若 questionsReady 显示「进入面试」→ `/h5/interviews/:id/session`，否则显示「题目准备中」+ 刷新按钮；`COMPLETED` 显示已完成；`EXPIRED`/`DECLINED` 只读；空态与加载更多。
2. **`/h5/interviews/:id/session` AI 面试房间**（替换占位）：进入先 `POST /api/application/interviews/{id}/start`；处理错误码：40043 → 「题目准备中，请稍后重试」+ 重试；40042 → 「邀约已过期」返回；40041/40044 → 对应提示；成功展示：进度（第 `currentIndex+1` / `total` 题）、维度标签、题目文本（若有 `followupQuestion` 待答疑则显示追问文本与「追问」标记）、textarea、提交按钮（loading）；提交 `POST /api/application/interviews/{id}/answers {questionIndex, text, isFollowup}`：响应 `action=FOLLOW_UP` → 展示 followupQuestion 并切到追问作答（isFollowup=true）；响应 `completed=true` → 完成页「面试已完成，等待企业评估」+ 返回邀约列表；响应 `action=NEXT, completed=false` → 展示 `currentQuestion` 下一题；**语音作答（可选）**：录音按钮（MediaRecorder；不支持的浏览器隐藏），录完调 `POST /api/application/interviews/{id}/transcribe`（multipart `file`）→ 成功把 `text` 填入 textarea；失败（含 50002）toast「语音识别失败，可改用文字作答」；若实现成本高可仅保留文字作答（不要放无功能的假按钮）。断点恢复：重新进入时 start（已存在会话幂等）后按返回视图继续。
3. **`/h5/offers/:id` Offer 详情**（替换占位）：`GET /api/application/offers/{id}`：展示 companyName、jobTitle、position、salaryDetail、onboardDate、workLocation、validUntil、remark、状态；`SENT` 且未过期 → 「接受 Offer」「拒绝」按钮（确认弹窗 → `POST .../accept` 或 `/decline`）；成功刷新并提示；`ACCEPTED` 显示「🎉 已接受 Offer，入职结案」（不要 emoji，用文字「已接受 Offer，入职结案」）；过期/拒绝展示对应状态。
4. **沟通**：新增路由 `/h5/chat/:conversationId` 聊天页：`GET /api/application/conversations/{id}/messages?afterId=`（初始最近 50 条 + 3s 轮询增量）、`POST /messages {content}` 发送、进入时 `POST .../read`；顶部显示对方名称（从 query `peer` 传入或简单显示「沟通」）；在 `/h5/applications/:id` 详情页：若 `conversationId` 非空显示「联系 HR」按钮跳 `/h5/chat/{conversationId}`；为空时显示「HR 发起沟通后可在此回复」。`/h5/messages` 顶部增加「沟通会话」区（`GET /api/application/conversations/mine`，点击跳聊天页），站内信列表保持原有。
5. 路由调整：在 h5-web router 增补 `/h5/chat/:conversationId`。

---

## 5. 分工边界（文件归属）

| 代理 | 可改范围 |
| --- | --- |
| M2-AI | `ai-service/**` |
| M2-FA | `frontend/apps/hr-web/**` |
| M2-FB | `frontend/apps/h5-web/**` |
| M2-APP | `backend/zpy-application-service/**`、`backend/zpy-hub-service/**`（等 B3 完成后派发） |

- 都**不要 git add/commit**；不要改 docs/、其他目录；新错误码只用本契约 §0.1 已登记编码；需要新增时在汇报中列出。
- 构建只构建自己的模块/应用：B 端 `$MVN -q -pl zpy-application-service,zpy-hub-service -DskipTests package`（不跑全量 reactor）；前端 `pnpm --filter hr-web build` / `pnpm --filter h5-web build`。
- 清理自己启动的进程（`taskkill //PID <pid> //F`）。
