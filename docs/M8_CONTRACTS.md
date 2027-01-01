# M8 契约 · 全量补齐（个人中心 / 企业主页 / 警告 / 日志 / 网关 / 通道 / 流式 / 偏好 / 录音 / 预测 / 导出 / 渠道 / 向量 / 中枢限流）

| 项 | 内容 |
| --- | --- |
| 日期 | 2026-12-21 |
| 范围 | PRD 剩余全部功能：HR-ENT-04、ACC-02/04/05/06/08、ADM-CRC-02、ADM-SYS-03 扩展、NFR-04、NTF-03/04/05/06、HUB-06、JS-QA-01/AI-QA-01 流式、HR-INT-03 录音回放、HR-ANA-03/AI-ANL-02 预测、ADM-ANA-03 导出、CHN-01/02/03、AI-MTC-01/03 Milvus 向量召回（D19 更新） |
| 涉及模块 | common 不动；user / company / notify / analytics / job / resume / application / hub / gateway / ai-service / admin-web / hr-web / h5-web / scripts |
| 说明 | 通用约定不变：Java 统一 `Result` 信封 `{code,message,data,traceId}`；`PageResult.of(total,page,pageSize,items)`；业务异常用 `BizException` + 已登记错误码；JSON camelCase；时间 `OffsetDateTime`；Java 模块只跑各自 `mvn -q -pl <module> test`（**不 install、不重启服务、不杀进程**）；前端只跑 `pnpm --filter <app> build`；禁止 git commit/push；禁止改他人负责文件与 docs。 |

---

## 0. 新增错误码（同步 docs/error-codes.md，已由 leader 登记）

| 错误码 | 常量名 | 含义 | 场景 |
| --- | --- | --- | --- |
| 20008 | ACCOUNT_NOT_FOUND | 账号不存在，请检查手机号或邮箱 | user-service 找回密码/发码 |
| 20009 | VERIFICATION_CODE_INVALID | 验证码错误或已过期 | user-service 校验验证码 |
| 20010 | CODE_SEND_TOO_FREQUENT | 验证码发送过于频繁，请稍后再试 | user-service 发码冷却 60s |
| 21008 | MAIL_NOT_CONFIGURED | 邮件服务未配置，请联系管理员 | user-service 邮件通道未配置 |
| 21009 | SMS_NOT_CONFIGURED | 短信服务未配置，请联系管理员 | user-service 短信通道未配置 |
| 21010 | EMAIL_ALREADY_USED | 邮箱已被使用 | user-service 绑定/改邮箱 |
| 21011 | CODE_SEND_FAILED | 验证码发送失败，请稍后重试 | 上游通道发送失败 |
| 40016 | CHANNEL_NOT_FOUND | 分发渠道不存在 | job-service 渠道 |
| 40051 | RECORDING_NOT_FOUND | 面试录音不存在 | application-service |

AI 服务新增 code（非整型映射）：`EMBEDDING_NOT_CONFIGURED`（HTTP 503，本地向量模型未安装）、`MILVUS_UNAVAILABLE`（HTTP 503，向量检索服务暂不可用）。

---

## 1. user-service（M8-2 / M8-3 / M8-4 写入 / M8-6）

### 1.1 迁移 `V5__account_center_m8.sql`

```sql
ALTER TABLE user_svc.users ADD COLUMN IF NOT EXISTS email VARCHAR(100);
ALTER TABLE user_svc.users ADD COLUMN IF NOT EXISTS deactivated_at TIMESTAMPTZ;
CREATE UNIQUE INDEX IF NOT EXISTS uk_users_email_lower ON user_svc.users (lower(email)) WHERE email IS NOT NULL;

CREATE TABLE user_svc.verification_codes (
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
CREATE INDEX idx_verification_codes_lookup ON user_svc.verification_codes (target, scene, created_at DESC);

CREATE TABLE user_svc.admin_audit_events (
  id BIGSERIAL PRIMARY KEY,
  admin_id BIGINT NOT NULL,
  action VARCHAR(50) NOT NULL,
  target_id BIGINT,
  detail TEXT,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_admin_audit_events_created ON user_svc.admin_audit_events (created_at DESC);
```

- `User` record 增加 `String email`、`Instant deactivatedAt`；`UserResponse` 增加 `String email`（其余字段不变，`from(User)` 同步）。既有测试构造同步修正。
- `user-service/application.yml` 增加：`zpy.s3`（照抄 company-service：`S3_ENDPOINT/S3_ACCESS_KEY/S3_SECRET_KEY/S3_BUCKET` 默认值）、`zpy.mail`（`host: ${MAIL_HOST:}`、`port: ${MAIL_PORT:1025}`、`username: ${MAIL_USERNAME:}`、`password: ${MAIL_PASSWORD:}`、`from: ${MAIL_FROM:noreply@zhipinyuntu.local}`、`auth: ${MAIL_SMTP_AUTH:false}`、`starttls: ${MAIL_STARTTLS:false}`、`ssl: ${MAIL_SSL:false}`）、`zpy.sms`（`webhook-url: ${SMS_WEBHOOK_URL:}`、`webhook-token: ${SMS_WEBHOOK_TOKEN:}`）、`zpy.auth.register-require-code: ${REGISTER_REQUIRE_CODE:false}`、`spring.kafka` producer（照抄 application-service：`${KAFKA_BOOTSTRAP:127.0.0.1:9092}`，String/String 序列化，max.block.ms 5000）。
- `pom.xml` 增加 `spring-boot-starter-mail`（版本随 Boot BOM）与 `spring-kafka`（若 common 未传递）。

### 1.2 个人中心（ACC-04 / ACC-05）

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| PUT | `/api/user/me` | 现有接口扩展：body `{nickname?, avatarUrl?, email?}`（`UpdateProfileRequest` 加可选 `email`：格式 `^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}$`、≤100、去空白小写；空串→清空 null；被其他用户占用→21010）。其余行为不变 |
| POST | `/api/user/me/avatar` | multipart `file`（jpg/jpeg/png/webp ≤2MB；类型 60001、超限 60005、上传失败 60004）；存 S3 `user/avatar/{uid}/{uuid}.{ext}`；更新 `avatar_url = /api/user/files/public/user/avatar/{uid}/{uuid}.{ext}`；返回 `UserResponse` |
| GET | `/api/user/files/public/{*key}` | `@PublicApi`：仅允许 `user/avatar/` 前缀（否则 10002「文件不存在」）；S3 取字节返回 `ResponseEntity<byte[]>`，按扩展名 Content-Type，`Cache-Control: public, max-age=86400`；缺失→10002「文件不存在」 |
| PUT | `/api/user/me/phone` | body `{newPhone, password}`；手机号格式不合法 10002；密码错误→`BizException(CommonErrorCode.INVALID_CREDENTIALS, "密码错误")`；与当前相同 10002；已被占用 20006；更新并返回 `UserResponse` |
| POST | `/api/user/me/deactivate` | body `{password}`；密码错误 20004；置 `status=DISABLED`、`deactivated_at=now()`、`phone='del_{id}_{epochMillis}'`、`nickname='已注销用户'`、`avatar_url=null`、`email=null`、`password_hash=随机值`；`data:null`。注销后旧手机号登录 20004，当前登录态后续 `requireActiveUser` 逻辑保持 20005 |
| PUT | `/api/user/me/password` | 既有接口不变 |

### 1.3 找回密码 / 验证码（ACC-02 / ACC-06）

- `MailClient`（user-service 组件）：`configured()` = host 非空；`send(to, subject, text)` 用 `JavaMailSenderImpl` 动态构造（auth/starttls/ssl 由配置决定）；失败抛异常由调用方映射 21011。
- `SmsClient`（user-service 组件）：`configured()` = webhook-url 非空；`sendCode(phone, code, scene)` → `POST {webhook-url}` JSON `{"type":"CODE","phone":"...","code":"123456","scene":"RESET_PASSWORD"}`，`Authorization: Bearer {webhook-token}`（token 为空则不带），超时 connect 3s / read 5s；非 2xx/异常 → 失败。
- `VerificationCodeService`：6 位数字（SecureRandom）；同一 `target+scene` 冷却 60s（20010）；有效期 10 分钟；校验时取最新未用未过期记录，错误 `attempts+1`（≥5 次即失效），成功后标记 used 并作废同 target+scene 其它未用码；日志脱敏（不记录验证码明文）。
- 接口（AuthController，`@PublicApi`）：

| 方法 | 路径 | 请求 | 响应 / 错误 |
| --- | --- | --- | --- |
| POST | `/api/user/auth/code` | `{scene: "REGISTER"\|"RESET_PASSWORD", account}` | REGISTER：account=手机号（格式 10002；已注册 20006）→ 短信通道（未配置 21009）；RESET：account=手机号或邮箱（去空白；邮箱小写），查不到用户或已注销 → 20008；含 `@` → 邮件通道（未配置 21008，发送到该邮箱），否则 → 短信通道（未配置 21009，发送到该手机）；冷却 60s → 20010；发送失败 → 21011；成功 `{channel:"EMAIL"\|"SMS", expiresInSeconds:600, cooldownSeconds:60}`。邮件主题「智聘云图 · 重置密码验证码」/「智聘云图 · 注册验证码」，正文含验证码与 10 分钟有效提示 |
| POST | `/api/user/auth/password/reset` | `{account, code, newPassword}` | account 同 RESET 归一；用户不存在/已注销 20008；newPassword 8-64（否则 10002）；验证码缺失/错误/过期/超次 → 20009；成功更新 BCrypt 密码，`data:null` |
| POST | `/api/user/auth/register` | 既有 `RegisterRequest` 增加可选 `code` | 仅当 `zpy.auth.register-require-code=true` 时：必须提供并校验 REGISTER 场景验证码（对 phone），缺失/错误 → 20009；默认 false，行为与现状完全一致 |

### 1.4 警告与审计写入（M8-3 / M8-4）

- `POST /api/user/admin/users/{id}/warn`（权限 `user:manage`）body `{reason}`（去空白 1–200，否则 10002）：目标不存在 21001；目标 role=ADMIN → 20003「不可操作管理员账号」；写 `admin_operations(admin_id, target_user_id, action='USER_WARNED', detail=reason)`；并经 Kafka `zpy.notify.event` 通知目标用户（`notifyUser(id, "PLATFORM_WARNING", "平台违规警告", "您的账号因违规收到平台警告：" + reason + "。请遵守平台规则，多次违规将面临账号禁用等处置。")`，发送失败只记 warn 不影响主流程）；返回 `Result.ok(null)`。
- `AdminAuditService.record(adminId, action, targetId, detail)` 写 `user_svc.admin_audit_events`，在以下操作成功后调用（同事务）：
  - 管理员：`ADMIN_CREATED`（target=新管理员 id，detail=`phone={phone}, role={roleCode}`）、`ADMIN_STATUS`（detail=`status: {old} → {new}`）、`ADMIN_ROLE_CHANGED`（detail=`role: {oldCode} → {newCode}`）、`ADMIN_PASSWORD_RESET`；
  - 角色：`ROLE_CREATED` / `ROLE_UPDATED` / `ROLE_DELETED`（target=角色 id，detail 含 code 与名称或权限）；
  - 字典：`DICT_CREATED` / `DICT_UPDATED` / `DICT_DELETED`（target=字典 id，detail=`{type}: {label}`）；
  - 公告：`ANNOUNCEMENT_CREATED` / `ANNOUNCEMENT_UPDATED` / `ANNOUNCEMENT_DELETED`（target=公告 id，detail=标题）；
  - 风控：`RISK_CONFIG_UPDATED`（detail=`sensitiveEnabled={x}, blockOnHigh={y}`）、`SENSITIVE_WORD_CREATED` / `SENSITIVE_WORD_UPDATED` / `SENSITIVE_WORD_DELETED`（target=词 id，detail=词）、`SENSITIVE_WORDS_BATCH`（detail=`created={x}, skipped={y}`）。
  - 注意：`admin_audit_events` 与既有 `admin_operations` 互补，既有用户启禁用仍只写 `admin_operations`（action USER_ENABLED/USER_DISABLED）。
- 内部接口：`GET /api/user/internal/users/{id}/contact`（`@InternalApi`）→ `{id, phone, email, nickname, status}`；不存在 21001。

---

## 2. company-service（M8-1 HR-ENT-04）

- `PUT /api/company/companies/mine/homepage`（HR，**owner-only**，成员 20003；仅 `APPROVED` 且未冻结可改，否则 30005/30003 语义按现有 saveMine 校验复用）：body `{description?, logoUrl?, address?, scale?, industry?, city?}`（全部可选，传值即覆盖；description ≤2000、address ≤300、scale ≤50、industry ≤100、city ≤50、logoUrl ≤500），不改 name/creditCode/资质；返回 `CompanyResponse`。写一条操作？无需 admin 日志（HR 自身操作）。
- `POST /api/company/files/logo`（HR，owner-only 或 HR 均可——与 `/files` 一致即可）：multipart `file`（jpg/jpeg/png/webp ≤2MB，否则 60001/60005）→ 存 S3 `company/logo/{uuid}.{ext}` → 返回 `{logoUrl: "/api/company/files/public/company/logo/{uuid}.{ext}"}`。
- `GET /api/company/files/public/{*key}`（`@PublicApi`）：仅允许 `company/logo/` 前缀（否则 10002「文件不存在」）；返回字节 + Content-Type + `Cache-Control: public, max-age=86400`。
- 公开主页 `GET /api/company/companies/{id}` 响应不变（`logoUrl` 原样返回，前端拼相对路径 `/api/...` 直接可用）。
- 单测：homepage 更新权限/状态/字段校验、logo 上传类型大小、公共文件前缀限制。

---

## 3. notify-service（M8-6 通知邮件/短信 + M8-9 通知偏好）

### 3.1 迁移 `V3__preferences.sql`

```sql
CREATE TABLE notify_svc.notification_preferences (
  user_id BIGINT NOT NULL,
  category VARCHAR(30) NOT NULL,
  enabled BOOLEAN NOT NULL DEFAULT TRUE,
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY (user_id, category)
);
```

### 3.2 通知偏好（NTF-06）

- 5 个固定分类（顺序固定）：`APPLICATION` 投递与面试（投递进展、面试邀约/报告）、`OFFER` Offer 与入职、`MESSAGE` 沟通消息、`COMPANY` 企业与职位（企业认证、职位审核、招聘会、成员）、`SYSTEM` 平台与系统（违规警告、其他）。
- 分类规则（`NotificationCategory.classify(type)`）：`OFFER_*`→OFFER；`CHAT_MESSAGE`→MESSAGE；`APPLICATION_*`/`INTERVIEW_*`/`INVITE_*`→APPLICATION；`COMPANY_*`/`JOB_*`/`FAIR_*`/`MEMBER_*`→COMPANY；其余（含 `PLATFORM_WARNING`）→SYSTEM。
- `GET /api/notify/preferences`（登录任意角色）：`[{category, name, description, enabled}]`（无记录默认 enabled=true）。
- `PUT /api/notify/preferences` body `{items:[{category, enabled}]}`（1–5 项，category 非法 10002，enabled 必填布尔）→ upsert 并返回同 GET 结构。
- 消费端 `NotificationEventConsumer`：先分类查偏好，`enabled=false` → 跳过（不写站内信、不发邮件/短信，记 info 日志）并直接返回；启用 → 既有站内信写入不变。

### 3.3 邮件/短信通道（NTF-03/04/05）

- `notify-service/application.yml` + `pom.xml`：`spring-boot-starter-mail`；`zpy.notify.mail`（`host: ${MAIL_HOST:}`, `port: ${MAIL_PORT:1025}`, `username: ${MAIL_USERNAME:}`, `password: ${MAIL_PASSWORD:}`, `from: ${MAIL_FROM:noreply@zhipinyuntu.local}`, `auth: ${MAIL_SMTP_AUTH:false}`, `starttls: ${MAIL_STARTTLS:false}`, `ssl: ${MAIL_SSL:false}`，host 非空即启用；`exclude-categories: MESSAGE` 默认不邮件推送聊天消息）；`zpy.notify.sms`（`enabled: ${NOTIFY_SMS_ENABLED:false}`, `webhook-url: ${SMS_WEBHOOK_URL:}`, `webhook-token: ${SMS_WEBHOOK_TOKEN:}`）；`zpy.user-service-url: ${ZPY_USER_SERVICE_URL:http://127.0.0.1:8101}`。
- 站内信写入成功后（best-effort，try/catch 不抛）：经 `UserContactClient`（RestClient 或 HttpClient，头 `X-Internal-Token: ${zpy.internal-token:...}`，超时 1s/2s，失败返回空）调 `GET /api/user/internal/users/{userId}/contact` 取 {email, phone, nickname}：
  - 邮件：MAIL host 配置且分类不在 exclude 且 email 非空 → SMTP 发 `[智聘云图] {title}`，正文 `{nickname}，您好：\n\n{content}\n\n——智聘云图（本邮件由系统自动发送，请勿直接回复）`；
  - 短信：`zpy.notify.sms.enabled=true` 且 webhook-url 配置且 phone 非空 → POST `{"type":"NOTIFY","phone":"...","title":"...","content":"..."}`（Bearer token），超时 3s/5s。
  - 均只记录日志（含 userId/type/channel/成功与否，不打印邮箱/手机号明文，可脱敏）。
- 单测覆盖分类规则、偏好跳过、未配置跳过、邮件/短信发送分支（mock sender/client）。

---

## 4. analytics-service（M8-4 读取 + M8-11 预测 + M8-12 导出）

### 4.1 操作日志扩展（ADM-SYS-03）

- 新增来源：
  - `USER_WARN`：`user_svc.admin_operations WHERE action = 'USER_WARNED'`（column 映射同 ADMIN_OPERATIONS：actor=admin_id、target=target_user_id、action='USER_WARNED'、reason=detail）；`USER_STATUS` 来源 SQL 追加 `AND action IN ('USER_ENABLED','USER_DISABLED')` 防重复。
  - `ADMIN_OP`：`user_svc.admin_audit_events`（log_type='ADMIN_OP'，row_id=id，actor_id=admin_id，target_id=COALESCE(target_id,0)，action=action，reason=detail，created_at=created_at）。
- 聚合类型顺序：`COMPANY_AUDIT, JOB_REVIEW, REPORT_HANDLE, USER_STATUS, USER_WARN, ADMIN_OP`；`type` 参数合法集合同步。
- `AuditLogItem.targetType` 新增：`USER_WARN`→`USER`；`ADMIN_OP`→`SYSTEM`。`summary` 映射：`USER_WARN`→「用户警告」（detail=reason）；`ADMIN_OP` 按 action：
  `ADMIN_CREATED` 管理员账号：创建 / `ADMIN_STATUS` 管理员账号：启用/禁用（按 detail 含 → ACTIVE 判断，否则「管理员账号：状态变更」亦可：固定用「管理员账号：状态变更」）/ `ADMIN_ROLE_CHANGED` 管理员账号：修改角色 / `ADMIN_PASSWORD_RESET` 管理员账号：重置密码 / `ROLE_CREATED` 角色权限：新建角色 / `ROLE_UPDATED` 角色权限：修改角色 / `ROLE_DELETED` 角色权限：删除角色 / `DICT_CREATED` 数据字典：新增 / `DICT_UPDATED` 数据字典：修改 / `DICT_DELETED` 数据字典：删除 / `ANNOUNCEMENT_CREATED` 公告管理：新建 / `ANNOUNCEMENT_UPDATED` 公告管理：修改 / `ANNOUNCEMENT_DELETED` 公告管理：删除 / `RISK_CONFIG_UPDATED` 风控规则：更新配置 / `SENSITIVE_WORD_CREATED` 敏感词库：新增 / `SENSITIVE_WORD_UPDATED` 敏感词库：修改 / `SENSITIVE_WORD_DELETED` 敏感词库：删除 / `SENSITIVE_WORDS_BATCH` 敏感词库：批量新增 / 其它原样 action。detail 统一取 row.reason()。
- 同步更新 `AnalyticsRepository` / `AuditLogService` 及单测。

### 4.2 AI 预测分析（AI-ANL-02 / HR-ANA-03）

- 新增 AI 客户端调用 `POST {ai-service}/api/ai/analysis/forecast`（复用现有洞察调用的 client/异常映射方式）。
- `POST /api/analytics/hr/forecast`（HR；带 Authorization 解析 companyId，同 hrInsight 模式）：组装真实 stats（复用 hrDashboard 数据 + `recentApplications`/`recentJobs` 趋势或近 30 天趋势；可加 `avgOfferResponseDays` 查询 offers `responded_at IS NOT NULL` 平均 `responded_at-created_at`，没有数据时为 null）→ 调 AI（scope=HR）→ 返回 AI 响应体原样。AI 失败错误映射与 hrInsight 一致（50001/60003 等）。
- `POST /api/analytics/admin/forecast`（ADMIN，权限 `analytics:view`）：平台 stats（复用 adminDashboard + trend）→ AI scope=PLATFORM → 返回 AI 响应原样。
- 返回结构（即 AI 响应）：`{summary, demandTrend:{level:"RISING"|"STABLE"|"FALLING", score, reasons[]}, recruitmentDifficulty:{level:"LOW"|"MEDIUM"|"HIGH", score, reasons[]}, timeToHire:{estimatedDays, rangeMin, rangeMax, basis}, supplyGap:{ratio, conclusion}, risks[], actions[]}`。

### 4.3 报表导出（ADM-ANA-03）

- `GET /api/analytics/admin/export?type=overview|audit-logs&logType=`（ADMIN）：
  - `type=overview` 需权限 `analytics:view`：CSV（UTF-8 BOM `\uFEFF`），`Content-Type: text/csv; charset=utf-8`，`Content-Disposition: attachment; filename="zpy-overview-<yyyyMMdd-HHmmss>.csv"`；列 `指标,数值`，行：`users.seekers/hrs/admins`、`companies.total/approved/reviewing/rejected`、`jobs.total/published/reviewing/paused/offline`、`applications.total` 及每个状态 `applications.status.<STATUS>`、`interviews.total/completed`、`offers.total/accepted/declined/expired`、`hub.done/failed/failRate`、`trend.<date>.applications`、`trend.<date>.jobs`；字段含逗号/引号按 CSV 规则转义。
  - `type=audit-logs` 需权限 `log:view`：列 `时间,类型,操作人ID,对象类型,对象ID,摘要,详情`；`logType` 可选过滤（校验同 audit-logs，含新类型）；取前 5000 条（按现有倒序）。
  - 非法 type → 10002；返回 `ResponseEntity<byte[]>`。
- 单测：CSV 内容与 BOM/转义、权限校验、type 校验。

---

## 5. job-service（M8-13 渠道分发 + M8-14 职位向量 + 推荐）

### 5.1 迁移 `V5__channels.sql`

```sql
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
```

### 5.2 渠道分发接口（ADM / CHN-01、CHN-02）

- 管理端（全部 `Roles.requireAdmin("system:manage")`，前缀 `/api/job/admin/channels`）：
  - `GET /api/job/admin/channels` → `[{id, name, webhookUrl, enabled, createdAt, updatedAt, stats:{deliveries, success, failed, callbacks}}]`（**不返回 secret**）。
  - `POST /api/job/admin/channels` body `{name*, webhookUrl*, secret*, enabled?}`：name 1–50；webhookUrl ≤300 且 `http://`/`https://` 开头；secret 8–64；enabled 默认 true；返回 `{id, name, webhookUrl, enabled, createdAt, updatedAt}`。
  - `PUT /api/job/admin/channels/{id}` body `{name?, webhookUrl?, secret?, enabled?}`（secret 缺省/空=不变）；不存在 40016。
  - `DELETE /api/job/admin/channels/{id}` → 不存在 40016；级联删除 delivery/callback；`data:null`。
  - `POST /api/job/admin/channels/{id}/test` → 同步向 webhook 发 `{"event":"PING","occurredAt":ISO,"job":null}`（带 §5.3 签名头），记录一条 job_id=0/event=PING 的 delivery，返回 `{status:"SUCCESS"|"FAILED", httpStatus, error}`。
  - `GET /api/job/admin/channels/{id}/events?page=&pageSize=` → `PageResult<{kind:"DELIVERY"|"CALLBACK", id, event, jobId, status?, httpStatus?, detail?, createdAt}>`（`created_at DESC, id DESC`；delivery.detail=error 或 null；callback.detail=externalRef 或 null；两表合并后分页）。
- 推送（`ChannelDispatchService`，best-effort，不阻塞主流程：单线程/小线程池异步执行；测试可同步等待）：在职位进入 `PUBLISHED`（审核通过、恢复招聘）时对全部启用渠道发 `event=PUBLISH`；离开 PUBLISHED（HR 下线、到期过期、暂停）发 `event=OFFLINE`（暂停也发 OFFLINE，恢复再发 PUBLISH）。Payload（UTF-8 JSON）：
  ```json
  {"event":"PUBLISH","occurredAt":"ISO-8601","job":{"id":1,"title":"...","category":"...","city":"...","workType":"...","salaryMin":20000,"salaryMax":30000,"salaryNegotiable":false,"experience":"...","education":"...","headcount":2,"description":"...","companyId":7,"companyName":"..."}}
  ```
  请求头：`Content-Type: application/json`、`X-Zpy-Event: PUBLISH|OFFLINE|PING`、`X-Zpy-Delivery: <uuid>`、`X-Zpy-Signature: sha256=<hex(HMAC_SHA256(secret, rawBody))>`；超时 connect 2s/read 5s；2xx → SUCCESS，否则/异常 → FAILED 并记 httpStatus/error（截断 300）；每次写 `dist_deliveries`。
- 回传接口：`POST /api/job/channels/{channelId}/callback`（`@PublicApi` + 签名鉴权）：读取原始 body 字节 → 按 `channelId` 取渠道（不存在 40016）→ 校验 `X-Zpy-Signature`（HMAC-SHA256 同算法，常量时间比较；不符 → 20003）→ 解析 `{jobId, event: "VIEW"|"APPLICATION"|"CLICK", count?, externalRef?}`（event 非法 10002；count 缺省 1，钳制 1–10000；externalRef ≤100；jobId 必填）→ 写 `dist_callbacks` → 返回 `{received: true}`。
- Controller 注入进 JobService/JobAuditService/JobExpireService 的既有构造函数时同步修正测试（既有 Mockito 测试对 dispatch 莫�认无操作即可；新增渠道单测）。

### 5.3 职位向量同步与推荐（AI-MTC-01/03，D19 更新）

- `application.yml` 新增（`zpy` 段）：`ai-service-url` 已有；`RestClientConfig` 新增 `aiVectorRestClient`（AI base url，连接 1s / 读取 8s）。
- 新增 `AiVectorClient`（`com.zhipinyuntu.job.client`）：
  - `embedJob(Job job)` → POST `/api/ai/matching/embed` body `{items:[{id: String.valueOf(job.id()), type:"JOB", text: <见下>, city, category, status: job.status()}]}`；文本 = `title + "\n" + category + " " + city + " " + experience + " " + education + "\n" + profile.skills(逗号) + "\n" + description(截断 1500)`；
  - `removeJob(long jobId)` → POST `/api/ai/matching/embed/remove` body `{type:"JOB", ids:[String.valueOf(jobId)]}`；
  - `recommendJobs({queryId, queryText, city, topK})` → POST `/api/ai/matching/recommend` body `{sourceType:"RESUME", queryId, queryText, targetType:"JOB", topK, city}` → 解析 `{items:[{id, score,...}]}`。
  - 所有方法异常/非 2xx/非 0 均吞掉记 debug/warn 并返回空/void（向量不可用不影响主流程）。
- 调用点（best-effort）：审核通过（PUBLISHED）与恢复招聘 → `embedJob`；下线（HR 下线、过期扫描、暂停）→ `removeJob`（在事务提交后与 ES 同步一起/同等位置执行）。新增 `POST /api/job/admin/vectors/reindex`（权限 `review:content`）→ 对全部 PUBLISHED 职位逐个 embed，返回 `{total, embedded, failed}`（用于存量回填/验收）。
- `JobQueryService.recommend` 升级为混合召回：
  1. 通过 `ResumeClient.fetchDefaultResumeIntent` 取默认简历（扩展解析 `resumeId` 与 `profileText`：`skills + intent + selfEvaluation + 最近一段经历/项目摘要`，保留旧字段兼容；`ResumeIntent` 增加 `resumeId`、`profileText`）。
  2. 若有简历：调用 `aiVectorClient.recommendJobs(resumeId, profileText, expectedCity, min(limit*2, 30))` → 得到按相似度排序 jobIds → 从 DB 取 `PUBLISHED` 职位卡片（按返回顺序；新 `JobRepository` 方法）。
  3. 合并顺序：向量命中 → 既有意向/ES 匹配（去重）→ 最新职位补齐到 limit。
  4. `strategy`：有向量命中 → `VECTOR_MATCH`（`RecommendResponse.STRATEGY_VECTOR_MATCH`）；否则维持既有 `INTENT_MATCH` / `LATEST` 逻辑。无简历/向量失败时行为与现状完全一致。
- 单测：`AiVectorClientTest`、`JobQueryServiceTest` 向量命中/降级合并/策略、渠道服务与签名校验；既有测试全绿。

---

## 6. resume-service（M8-14 简历向量 + 人才推荐）

- `AiClient` 增加（base url 用现有 `zpy.ai-service-url`；超时短、异常吞掉记日志）：
  - `embedResume(ResumeDocument doc)` → POST `/api/ai/matching/embed` body `{items:[{id: doc.getId(), type:"RESUME", text: <skills + intent.expectedCategory + intent.expectedCity + selfEvaluation + experiences(title/company/description) + projects(name/description) + educations(school/major/degree)，截断 1500>, city: intent.expectedCity, category: intent.expectedCategory, visibility: doc.getVisibility()}]}`；
  - `removeResume(String id)` → `/api/ai/matching/embed/remove` `{type:"RESUME", ids:[id]}`；
  - `recommendResumes({queryId, queryText, topK})` → POST `/api/ai/matching/recommend` `{sourceType:"JOB", queryId, queryText, targetType:"RESUME", topK}`。
- `ResumeService`：create / update / setDefault / setVisibility 成功后调用 `embedResume`（读取最新 doc，含 visibility）；delete 成功后 `removeResume`；全部 best-effort 不影响主流程（同步调用，内部 catch）。
- `TalentRecommendService.recommend`（HR-CAND-07）：保留既有规则打分与排序为主序；额外调 `recommendResumes({queryId: String.valueOf(jobId), queryText: job.title() + " " + keywords.join(" "), topK: min(limit*2, 30)})` → 对返回的简历 id 取 Mongo 文档（visibility 必须 `OPEN_TO_RECOMMEND`）→ 若不在既有结果中，用现有 `score` 计算 matchCount/matchedSkills（可能 0）并生成同样脱敏 `Item` 追加到末尾（去重），直到 limit。响应结构不变（`jobId, jobTitle, keywords, items`）；向量失败/无命中时与现状一致（E2E M5 E1 断言保持通过：命中简历唯一出现且 matchCount≥1、matchedSkills≥1）。
- 单测更新 `ResumeServiceTest` / `TalentRecommendServiceTest` / `AiClientTest`；既有全绿。

---

## 7. application-service（M8-10 录音回放，D12 / HR-INT-03）

- 新增错误码 `ApplicationErrorCode.RECORDING_NOT_FOUND(40051, "面试录音不存在")`。
- 接口（`InterviewInviteController` 或新控制器，前缀 `/api/application`；权限：**HR 且属于该邀约所属企业**，沿用 HR 查看邀约详情/报告的鉴权逻辑；非 HR 或跨企业 20003；邀约不存在 40040）：
  - `GET /api/application/interviews/{inviteId}/recordings` → `{inviteId, items: [{index, questionIndex, question, recordings: [{key, fileName, contentType}]}]}`：读 Mongo 会话 items，仅返回 `audioKeys` 非空的题目；`questionIndex = item.getIndex()`；`fileName` 取 key 最后一段；contentType 按扩展名 `wav→audio/wav, webm→audio/webm, mp3→audio/mpeg, ogg→audio/ogg, m4a→audio/mp4` 缺省 `application/octet-stream`。无会话/无录音返回 `{inviteId, items: []}`。
  - `GET /api/application/interviews/{inviteId}/recording?key=...` → 校验 `key` 以 `interview/audio/{inviteId}/` 开头（否则 10002「录音标识不合法」）；`s3StorageClient.get(key)` 取字节；缺失/异常 → 40051；返回 `ResponseEntity<byte[]>`，`Content-Type` 按扩展名，`Content-Disposition: inline; filename="..."`。
- 单测：鉴权（SEEKER/跨企业 20003、不存在 40040）、key 前缀校验、二进制返回与 40051。

---

## 8. hub-service（M8-7 HUB-06 限流与优先级）

- `HubProperties` 增加：`aiMaxConcurrency`（env `HUB_AI_MAX_CONCURRENCY`，默认 3）、`batchMaxConcurrency`（env `HUB_BATCH_MAX_CONCURRENCY`，默认 1）。`application.yml` 绑定说明。
- 新增 `AiQuotaGate`（`service` 包）：全局 AI 调用并发闸门：
  - 总并发 ≤ `aiMaxConcurrency`；`MATCH_EVALUATE`（批量匹配/低优先级）另受 `batchMaxConcurrency` 限制；面试类（`INTERVIEW_QUESTIONS` / `INTERVIEW_EVALUATE`，高优先级）只受总并发限制、释放时优先唤醒高优先级等待者（ReentrantLock + 2 个 Condition 或等价实现，带公平性）。
  - `acquire(boolean highPriority, long timeoutMs)` 返回是否获取成功；`release(boolean highPriority)`；`snapshot()` 返回 `{maxTotal, maxBatch, activeTotal, activeBatch, waitingHigh, waitingLow}`。
- 三个 Processor（`MatchEvaluateProcessor` / `InterviewQuestionsProcessor` / `InterviewEvaluateProcessor`）在每次调用 AI（匹配评估、出题、评分、报告）前后以 `try/finally` 使用 `AiQuotaGate`（匹配 low，面试 high）；获取超时（如 120s）视为本次 AI 失败走既有失败/重试逻辑。
- 新增 `GET /api/hub/admin/quota`（`Roles.requireAdmin("log:view")`）→ `AiQuotaGate.snapshot()`。
- 单测：并发上限（多线程断言）、批量上限、高优先级优先获取、快照计数、超时返回 false；既有 76 项测试全绿（Processor 构造器变更同步更新测试，测试中用真实 gate 或默认可注入 gate）。

---

## 9. gateway（M8-5 NFR-04 限流 + 熔断）

- `pom.xml` 增加 `spring-boot-starter-data-redis-reactive`、`spring-cloud-starter-circuitbreaker-reactor-resilience4j`（版本由 BOM 管理；若 Maven 下载失败立即在汇报中说明并改用无新增依赖的自研实现替代方案）。
- `application.yml`：
  - `spring.data.redis.host: ${REDIS_HOST:127.0.0.1}` / `port: ${REDIS_PORT:6379}`；
  - `spring.cloud.gateway.server.webflux.httpclient.connect-timeout: 3000`、`response-timeout: 90s`；
  - 每条业务路由单独配置 `CircuitBreaker` 过滤器（name = 路由/服务名，如 `zpy-user-service`；fallbackUri `forward:/fallback/service-unavailable`；`statusCodes: 500`）。2027-01-01 安全评审后不再使用全局 `default-filters` 共用 `zpyBackend`：某一下游故障只打开该服务的熔断器，避免全部服务一起降级；未单独命名的熔断器仍回落到 `resilience4j` 注册表默认配置。
  - `resilience4j.circuitbreaker.configs.default`：slidingWindowSize 20、minimumNumberOfCalls 10、failureRateThreshold 50、waitDurationInOpenState 10s、permittedNumberOfCallsInHalfOpenState 5、automaticTransitionFromOpenToHalfOpenEnabled true；`resilience4j.timelimiter.configs.default.timeoutDuration: 90s`（如 Gateway 版本需要）。
  - `zpy.gateway.rate-limit`：`enabled: ${GATEWAY_RATE_LIMIT_ENABLED:true}`、`default-limit: ${GATEWAY_RATE_LIMIT_DEFAULT:3000}`、`default-window-seconds: 60`、`auth-limit: ${GATEWAY_RATE_LIMIT_AUTH:30}`（路径 `/api/user/auth/login`、`/api/user/auth/register`、`/api/user/auth/code`、`/api/user/auth/password/reset`）、`auth-window-seconds: 60`。
- `RateLimitFilter`（GlobalFilter，order 介于 JwtGatewayFilter(-100) 与路由之间，如 -80）：
  - 仅 `/api/**`；取规则：auth 路径用 auth-limit，其余用 default-limit（固定窗口 key=`zpy:rl:{rule}:{ip}`，ip 取 remoteAddress；OPTIONS 放行）；
  - 用 Redis Lua 原子 `INCR` + 首次 `EXPIRE`（通过 `ReactiveStringRedisTemplate.execute`）；超限返回 HTTP 429 JSON `{"code":60002,"message":"请求过于频繁，请稍后再试","data":null,"traceId":"..."}`（`Content-Type: application/json`）；Redis 异常时 fail-open（记 warn，不阻断请求）。
  - 抽象一个 `RateLimitCounter` 接口（`Mono<Long> increment(String key, long windowSeconds)`）+ Redis 实现，便于单测注入内存实现。
- `FallbackController`（`@RestController`，`@RequestMapping("/fallback")`）：`@RequestMapping("/service-unavailable")` 任意方法返回 HTTP 503 JSON `Result`（code 60003，message「服务暂不可用，请稍后重试」，含 traceId 如可取）。注意该路径不在 `/api/**` 下，不受 JWT 过滤器影响。
- 测试：`RateLimitFilterTest`（内存 counter：未超限放行、超限 429/60002、OPTIONS 放行、Redis 异常放行）；`FallbackControllerTest`（503/60003）；如可行加 `@SpringBootTest` 或独立 WebTestClient 验证下游 5xx 触发 fallback（若上下文过重可跳过并在汇报说明）；既有 `JwtGatewayFilterTest` 全绿。
- 验收时节点：真实 Redis 运行中；E2E 会用错误密码连续请求 `/api/user/auth/login` 触发 429/60002（脚本最后执行）。

---

## 10. ai-service：流式问答 + 预测（M8-8 / M8-11）

> 只允许改：`app/routers/qa.py`、`app/services/qa.py`、`app/schemas/qa.py`、`app/prompts/qa.py`、`app/services/llm.py`、`app/routers/analysis.py`、`app/services/analysis.py`、`app/schemas/analysis.py`、`app/prompts/analysis.py`。**不要改** `config.py`（leader 已加字段）、`main.py`、`errors.py`、`routers/__init__.py`、`requirements.txt`、其他 router/service。可用 **8210** 端口临时起服务自测（不碰 8200 主进程，测完关掉）。

### 10.1 流式求职助手（JS-QA-01 / AI-QA-01）

- `llm.py` 新增 `async def chat_stream(self, messages, *, trace_id=None, requirement, prompt_version, temperature=0.4, max_tokens=1500) -> AsyncIterator[str]`：基于 `AsyncOpenAI` 的 `chat.completions.create(..., stream=True)` 逐块 yield `delta.content`（跳过空块）；未配置 Key → `LLMNotConfiguredError`；超时 → `LLMTimeoutError`；其它失败 → `LLMUpstreamError`（不重试已输出部分）。
- `prompts/qa.py` 新增 `build_stream_messages(data)`：沿用安全边界与 `<data>` 数据块，要求输出纯文本中文回答（可含换行/短列表，不要 JSON、不要代码围栏），基于真实上下文、不编造；提示词版本 `AI-QA-01:stream-v1`。
- 路由 `POST /api/ai/qa/chat/stream`（请求体同 `QaChatRequest`，校验 422 同非流式）→ 返回 `StreamingResponse(media_type="text/event-stream")`，响应头 `Cache-Control: no-cache`、`X-Accel-Buffering: no`：
  - 文本增量帧：`data: {"delta": "<文本>"}\n\n`
  - 正常结束：`data: {"done": true}\n\n` 然后 `data: [DONE]\n\n`
  - 流中错误：`data: {"error": {"code": "AI_TIMEOUT|AI_UPSTREAM_ERROR|AI_INVALID_OUTPUT|AI_NOT_CONFIGURED", "message": "..."}}\n\n` 然后 `data: [DONE]\n\n`
  - Key 未配置在开始流之前就返回 HTTP 503 JSON `AI_NOT_CONFIGURED`（保持统一错误体）。
- 既有 `/api/ai/qa/chat` 保持不变。

### 10.2 预测分析（AI-ANL-02）

- 路由 `POST /api/ai/analysis/forecast`：
  - 请求 `{scope: "HR"|"PLATFORM", stats: object(非空), horizonDays?: int(7-90，默认 30，越界钳制), traceId?}`；scope 非法 / stats 非对象或空 → 422 `VALIDATION_ERROR`。
  - 响应（pydantic 校验，JSON 校验失败带纠错重试一次，仍失败 → 502 `AI_INVALID_OUTPUT`；超时/上游错误 504/502 同 insight）：
    ```json
    {
      "summary": "string",
      "demandTrend": {"level": "RISING|STABLE|FALLING", "score": 0, "reasons": ["2-4 条"]},
      "recruitmentDifficulty": {"level": "LOW|MEDIUM|HIGH", "score": 0, "reasons": ["2-4 条"]},
      "timeToHire": {"estimatedDays": 20, "rangeMin": 14, "rangeMax": 30, "basis": "string"},
      "supplyGap": {"ratio": 1.2 or null, "conclusion": "string"},
      "risks": ["2-5 条"],
      "actions": ["2-5 条"]
    }
    ```
  - 服务端规范化：score 钳制 0–100 取整；`rangeMin ≥ 1`、`rangeMax ≥ rangeMin`、`estimatedDays` 钳制在 `[rangeMin, rangeMax]`；reasons 2–4、risks/actions 2–5 截断/不足重试（参考 `schemas/analysis.py` 现有校验方式）；`supplyGap.ratio` 可空。提示词 `AI-ANL-02:v1`，只依据 stats 中真实数字，禁止编造指标；结合 horizonDays 预测需求趋势、招聘难度、预计到岗周期与供需缺口。
- 自测：8210 端口用真实 DeepSeek 调 stream（多次增量、done/DONE）与 forecast（结构合法、字段范围合法）。

---

## 11. ai-service：本地 Embedding + Milvus 向量召回（M8-14 / AI-MTC-01、AI-MTC-03）

> 只允许改：`app/routers/matching.py`、`app/schemas/matching.py`、新建 `app/services/embedding.py`、`app/services/milvus_store.py`、`app/services/matching_vector.py`（或类似新文件）、`requirements.txt`、`requirements.lock`、新建 `scripts/download_embedding_model.py`、`ai-service/.gitignore`。**不要改**：`config.py`、`main.py`、`services/llm.py`、`services/capabilities.py` 的既有 evaluate 逻辑（`/api/ai/matching/evaluate` 保持不变）、其他 router。可用 **8211** 端口临时起服务自测（测完关掉）。
> `config.py` 已加字段：`settings.embedding_model_dir`（默认空 → 用 `BASE_DIR/models/bge-small-zh-v1.5`）、`settings.embedding_model_path` 属性（Path）、`settings.milvus_uri`（默认 `http://127.0.0.1:19530`）、`settings.milvus_token`。

### 11.1 依赖与模型

- 在 `ai-service/.venv` 安装（清华镜像 `-i https://pypi.tuna.tsinghua.edu.cn/simple`）：`onnxruntime`、`tokenizers`、`numpy`、`pymilvus`；把锁定版本写入 `requirements.txt`；`pip freeze > requirements.lock` 同步（若 diff 过大可只追加新增包，但需保证 lock 与实际一致）。
  - 注意 pymilvus 与 Milvus 服务端 2.4.15 兼容：先试最新版连接 `MilvusClient(uri="http://127.0.0.1:19530")` 做 list_collections；若报版本/协议不兼容，改装 `pymilvus>=2.4,<2.6` 再验证。最终版本以实测可用为准。
- 模型：`BAAI/bge-small-zh-v1.5` 的 ONNX 版本（Xenova 转换，512 维）。`scripts/download_embedding_model.py` 从 `HF_ENDPOINT`（默认 `https://hf-mirror.com`）下载 `Xenova/bge-small-zh-v1.5/resolve/main/onnx/model.onnx`（约 95MB）与 `tokenizer.json`（必要时其他 tokenizer 文件）到 `ai-service/models/bge-small-zh-v1.5/`；已存在则跳过；支持断点/重试；打印进度；`ai-service/.gitignore` 追加 `models/`。**务必实际执行脚本把模型下载到本地**（验收要用），并确认 onnxruntime 推理可运行（输入名可能是 `input_ids`/`attention_mask`/`token_type_ids`，按实际 session 输入适配；CLS pooling 取 last_hidden_state[:,0] 再 L2 归一化；`tokenizers.Tokenizer.from_file(tokenizer.json)` + padding/truncation max_length=512）。
- `app/services/embedding.py`：懒加载（首次调用初始化并缓存）；`embed_texts(texts) -> list[list[float]]`；模型文件缺失 → `AIError(code="EMBEDDING_NOT_CONFIGURED", message="向量模型未安装，请先运行下载脚本", requirement=..., status_code=503, trace_id=...)`；`provider="local"`、`model="bge-small-zh-v1.5"`、`dimension=512`。推理错误 → `AIError(code="AI_UPSTREAM_ERROR", ..., status_code=502)`。
- `app/services/milvus_store.py`：封装 `MilvusClient`（连接 `settings.milvus_uri`，token `settings.milvus_token` 仅非空时传）；集合 `zpy_jobs_vec`、`zpy_resumes_vec`：字段 `id VARCHAR(64)` 主键、`vector FLOAT_VECTOR(512)`、`city VARCHAR(100)`、`category VARCHAR(100)`、`status VARCHAR(30)`（jobs）/ `visibility VARCHAR(30)`（resumes）；向量索引 COSINE（如 `AUTOINDEX` 或 `IVF_FLAT` nlist 128）并 `load_collection`；首次使用自动创建（幂等）；Milvus 不可达/调用异常 → `AIError(code="MILVUS_UNAVAILABLE", message="向量检索服务暂不可用", requirement=..., status_code=503, trace_id=...)`。方法：`upsert_jobs(records)` / `upsert_resumes(records)` / `delete(type, ids)` / `get_vector(type, id)` / `search_jobs(vector, top_k, city=None, category=None)` / `search_resumes(vector, top_k, city=None, category=None)`（过滤表达式：jobs `status == "PUBLISHED"` + 可选 `city == "..."`/`category == "..."`；resumes `visibility == "OPEN_TO_RECOMMEND"` + 可选过滤；字符串值需转义/拒绝引号反斜杠）；输出字段 `["id","city","category"]` 等与 score（Milvus COSINE 返回的 distance 即相似度，直接作 score，保留 4 位小数）。

### 11.2 接口（`routers/matching.py`，替换原 501 占位）

- `POST /api/ai/matching/embed`（AI-MTC-01）：请求 `{items: [{id, type: "JOB"|"RESUME", text, city?, category?, status?, visibility?}]，traceId?}`（1–100 条；id 1–64；text 去空白非空 ≤4000，超长截断 2000 字符再送模型；JOB 默认 status="PUBLISHED"，RESUME 默认 visibility="PRIVATE"）→ 本地 embedding → upsert 对应集合 → 返回 `{provider:"local", model:"bge-small-zh-v1.5", dimension:512, count:n, ids:[...]}`（200）。
- `POST /api/ai/matching/embed/remove`：请求 `{type: "JOB"|"RESUME", ids: [str]}`（1–200）→ `{"deleted": n}`（集合不存在视为 0）。
- `POST /api/ai/matching/recommend`（AI-MTC-03）：请求 `{sourceType: "JOB"|"RESUME", queryId?, queryText?, targetType: "JOB"|"RESUME", topK? ∈1..50, city?, category?, traceId?}`；校验：`sourceType != targetType`（否则 422）、`queryId` 或 `queryText` 至少一个（否则 422）。逻辑：优先 `queryId` 从 sourceType 集合取向量（取不到且有 queryText → 用 queryText 嵌入；都取不到 → `queryMode:"NONE", items:[]`）；否则 queryText 嵌入（`queryMode:"TEXT"`）或 `"ID"`；搜索 targetType 集合（过滤规则见上，按 score 降序 topK）→ 返回 `{targetType, queryMode: "ID"|"TEXT"|"NONE", items: [{id, score, city, category}]}`。
- 校验失败 422（`VALIDATION_ERROR`，requirement `AI-MTC-01`/`AI-MTC-03`）；错误体沿用统一 `{code,message,requirement,traceId}`。
- 自测（8211 端口真实调用）：embed 两条职位 + 两条简历 → recommend（queryId / queryText / 过滤 / 不匹配 id 返回 NONE）→ remove；记录 Milvus 集合数据佐证。

---

## 12. 前端

### 12.1 admin-web（M8-3 / M8-4 / M8-11 / M8-12 / M8-13）
- `UsersView.vue`：非 ADMIN 行增加「警告」操作（弹窗填原因 1–200，`POST /user/admin/users/{id}/warn {reason}` → 成功提示）。
- `LogsView.vue`：日志类型筛选与标签增加 `USER_WARN`（用户警告）、`ADMIN_OP`（管理操作）；`targetType` 标签增加 `SYSTEM`（系统配置）；操作日志 Tab 增加「导出明细」按钮（`GET /analytics/admin/export?type=audit-logs&logType=` 带 token fetch → blob 下载 `zpy-audit-logs-*.csv`）。
- `AnalyticsView.vue`：新增「AI 趋势预测」卡片（按钮触发 `POST /analytics/admin/forecast`，展示 summary、demandTrend/recruitmentDifficulty 等级标签与分数、timeToHire 天数与区间、supplyGap、risks、actions；loading/error）；页头增加「导出汇总报表」按钮（`/analytics/admin/export?type=overview` 下载 CSV）。
- `SystemSettingsView.vue`：新增第 4 个 Tab「渠道分发」：渠道表格（名称、Webhook 地址、启用、分发成功/失败、回传数、操作：测试推送 / 事件 / 编辑 / 删除）+「新建渠道」对话框（名称、Webhook URL、签名密钥、启用）+ 编辑（密钥留空不改）+ 测试推送结果提示 + 事件抽屉（分页：类型 分发/回传、事件、职位 ID、状态、时间；`GET /job/admin/channels/{id}/events`）。
- API 模块：`api/user.ts` 加 warnUser；`api/analytics.ts` 加 forecast/export 类型与函数（导出用带 token fetch blob + a[download]）；`api/channels.ts` 新建并在 `api/index.ts` 导出。

### 12.2 hr-web（M8-1 / M8-2 / M8-6 / M8-9 / M8-10 / M8-11）
- `/company` 新页面 `CompanyView.vue`（替换占位）：加载 `/company/companies/mine`；未认证/审核中/驳回/冻结展示状态卡片与对应入口/说明；`APPROVED` 展示「主页展示信息」表单（Logo 上传 `POST /company/files/logo` + 预览图、简介 textarea、地址、规模下拉 COMPANY_SCALE_OPTIONS、行业/城市下拉来自字典 `loadDictOptions`）→ 保存 `PUT /company/companies/mine/homepage`；右侧（或下方）主页预览卡（Logo/名称/行业·规模·城市/简介，链接到 `/h5/companies/{id}` 新窗口打开）；保存成功提示并刷新数据。
- `/settings` 新页面 `SettingsView.vue`（替换占位；`PlaceholderPage.vue` 不再被引用后删除）：
  - 个人资料：头像（上传 `POST /user/me/avatar`，multipart，成功后 `setUser` 更新本地登录态）、昵称、邮箱（保存 `PUT /user/me`）、更换手机号（弹窗：新手机号 + 当前密码 → `PUT /user/me/phone`）、修改密码（弹窗：旧密码 + 新密码 + 确认 → `PUT /user/me/password`，成功后可保留登录态）；
  - 通知偏好：5 类开关（`GET/PUT /notify/preferences`，切换即保存，失败回滚 + 提示）；
  - 成员管理入口（router-link 到 `/members`）；
  - 账号注销：危险区按钮 → 二次确认 + 输入密码 → `POST /user/me/deactivate` → `clearAuth()` → 跳转 `/login`（含数据删除说明文案）。
- `LoginView.vue`：增加「忘记密码」入口 → `components/ForgotPasswordDialog.vue`：输入账号（手机号或邮箱）→「发送验证码」（`POST /user/auth/code {scene:"RESET_PASSWORD", account}`；提示发送渠道「验证码已发送至邮箱/手机」并 60s 倒计时）→ 输入验证码 + 新密码 + 确认（前端校验 8–64 位一致）→ `POST /user/auth/password/reset` → 成功提示并回到登录。
- `InterviewReportView.vue` + `api/interview.ts`：报告就绪后加载 `GET /application/interviews/{id}/recordings`（失败/空静默跳过），逐题卡片内按录音展示「播放录音」按钮；点击时用带 token 的 fetch 取 `GET /application/interviews/{id}/recording?key=...` blob → `URL.createObjectURL` → `<audio controls autoplay>`（多段标「录音 1/2」，组件卸载/切换时 revoke）；错误 toast「录音加载失败」。
- `AnalyticsView.vue`：新增 HR「AI 趋势预测」卡片（`POST /analytics/hr/forecast`，点击生成，展示同 admin 预测字段）。
- API/types 同步（`api/user.ts` 扩展、`api/company.ts` 扩展、`api/notify.ts` 预ferences、`api/analytics.ts` forecast、`api/interview.ts` recordings）。共享 `AuthUser` 已含 `email?: string | null`（leader 已加）。

### 12.3 h5-web（M8-2 / M8-6 / M8-8 / M8-9 / M8-13 / M8-14）
- `LoginView.vue`：增加「忘记密码」入口 → 弹窗/子视图流程（同 hr-web 契约：`POST /user/auth/code` + `POST /user/auth/password/reset`，Vant 风格，含验证码倒计时与渠道提示）。
- `MeView.vue` 升级为个人中心：头像（`<input type=file accept="image/*">` → `POST /user/me/avatar`，更新 `setUser`）、昵称/邮箱编辑（`PUT /user/me`）、更换手机号（弹窗新手机号+密码）、修改密码（弹窗旧+新）、通知偏好（5 个 `van-switch`，`GET/PUT /notify/preferences`，失败回滚）、账号注销（危险操作 → 确认 + 输入密码 → `POST /user/me/deactivate` → `clearAuth()` → `/h5/login`，含数据删除说明）；保留既有头像/昵称展示与退出登录。
- 求职助手流式：`api/qa.ts` 新增 `streamQaChat(payload, { onDelta, signal })`（`fetch('/api/ai/qa/chat/stream', {method:'POST', headers:{Authorization, 'Content-Type':'application/json'}, body})`，校验 `response.ok`，非 OK 解析 JSON 错误抛 `ApiError`；用 `response.body.getReader()` + `TextDecoder` 解析 `data: ` 行：`delta` 累积回调、`done` 结束、`error` 抛出 `ApiError(message)`）；`AssistantView.vue`：发送时走流式，assistant 气泡增量渲染（显示「正在回答…」直到首个增量），流式失败且尚无任何增量 → 自动回退既有非流式 `chatWithAssistant`（真实回退）；已有增量后失败 → 保留已得内容并 toast 错误；卸载/切会话 abort。
- `JobDetailView.vue`：新增「分享」入口（顶部/底部操作区）→ 弹层：分享链接（`${location.origin}/h5/jobs/${id}`）+「复制链接」（`navigator.clipboard.writeText` 失败降级 `document.execCommand` 或提示手动复制）、「生成分享海报」→ canvas 750×1000 绘制（暖纸底 #f5f2eb、墨蓝强调、品牌「智聘云图」、职位标题（自动换行）、薪资、公司名、城市/经验/学历、前 5 个标签（来自职位画像 skills 或现有数据）、底部链接文案与二维码替代文字），`toDataURL('image/png')` 展示预览 +「保存海报」下载（`<a download>`）；样式与既有 h5 设计一致。
- `utils/constants.ts`：`RECOMMEND_STRATEGY_LABELS` 增加 `VECTOR_MATCH: '语义向量匹配'`。
- `CompanyView.vue`（H5 企业主页）：若当前模板未展示 `logoUrl`，补充展示企业 Logo（`<img :src="company.logoUrl">`，相对路径即可）；保持既有信息与职位列表。
- API/types 同步：`api/user.ts`（若已有则扩展 avatar/updateProfile email/phone/password/deactivate）、`api/notify.ts` 偏好、`api/qa.ts` 流式、`api/types.ts`。

---

## 13. 验收脚本（`scripts/e2e/e2e_m8.py`、`scripts/e2e/ui_check_m8.mjs`、`scripts/e2e/m8_channel_sink.py`）

- `m8_channel_sink.py`：本地无计费模拟接收端（Python 标准库 + asyncio）：① SMTP 服务 `127.0.0.1:1025`（最小 SMTP：220 / EHLO→250 / MAIL FROM→250 / RCPT TO→250 / DATA→354 读到 `\r\n.\r\n`→250 / QUIT→221；把 `{type:"EMAIL", to, raw}` 追加到 `%TEMP%/zpy_m8_sink.jsonl`）；② HTTP 服务 `127.0.0.1:18081`：`POST /sms` 记录 `{type:"SMS", body, auth}`；`POST /channel` 记录 `{type:"CHANNEL", headers:{x-zpy-event,x-zpy-signature,x-zpy-delivery}, body}`；`GET /messages?type=` 返回 JSONL 列表（供 E2E 读取验证码/校验推送）。均追加写入 `%TEMP%/zpy_m8_sink.jsonl`；支持 `GET /health`。
- `e2e_m8.py`（经网关 18080，`ai-service/.venv/Scripts/python` 运行，真实数据+唯一 `ts` 后缀，结尾 `finally` 恢复/清理；覆盖并 `rec()` 命名）：
  - A 个人中心：注册 seeker → 更新昵称/邮箱（PUT /me）→ 公开字典式检查？；头像上传（小 PNG）→ 返回 avatarUrl 以 `/api/user/files/public/user/avatar/` 开头且 GET 可访问 200 image/png；改手机号（错误密码 20004 → 正确成功 → 旧手机号登录 20004/新手机号成功）；邮箱重复 21010（用另一账号绑定同邮箱）；注销小号（注册 → deactivate → 旧手机号登录 20004/无法登录）。
  - B 忘记密码通道：对注册时带邮箱的账号走邮箱：`POST /user/auth/code {scene:"RESET_PASSWORD", account:email}` → 200 {channel:"EMAIL"} → 从 `zpy_m8_sink.jsonl` 读取最新 EMAIL 验证码 → `POST /user/auth/password/reset` 错误码 20009 → 正确码成功 → 新密码登录成功；验证码重复使用 20009；60s 内重发 20010（可对另一账号立即重发验证）；手机号走 SMS：`/auth/code {scene:"RESET_PASSWORD", account:phone}` → channel SMS → sink 读取验证码 → reset 成功；不存在账号 20008；未配置测试：仅当服务未配置环境下验证 21008/21009（如已配置则跳过此断言并在输出注明）。register-require-code 默认 false 回归注册无需验证码；发码场景校验非法 scene 10002。
  - C 企业主页：HR 注册+入驻+审核通过 → `POST /company/files/logo`（小 PNG）→ `{logoUrl}` 公开 GET 200 → `PUT /company/companies/mine/homepage` 更新简介/logo/地址/规模/行业/城市 → `GET /company/companies/{id}`（公开）字段一致；同企业成员调用 homepage → 20003（沿用 M5 成员流程或说明跳过）；未认证 HR 调用 → 30005/30003。
  - D 警告与日志：admin 对某 seeker `POST /user/admin/users/{id}/warn {reason}` → 目标用户收站内信（type PLATFORM_WARNING 标题含「违规警告」）；admin 对 ADMIN 警告 → 20003；`GET /analytics/admin/audit-logs?type=USER_WARN` 含该警告；`?type=ADMIN_OP` 含本轮创建管理员/角色/字典/公告/风控操作记录（先做几个 M7 管理操作触发）；非法 type → 10002。
  - E 通知偏好：seeker `GET /notify/preferences` 返回 5 类默认 enabled → `PUT` 关闭 APPLICATION → HR 发起某项触发通知（如投递/状态通知或直接走已有流程）→ 该用户站内信**未新增**该类型通知；恢复开启 → 新通知到达；非法 category → 10002。
  - F 预测与导出：HR `/api/analytics/hr/forecast` → 返回结构完整（summary 非空、level 合法、score 0-100、estimatedDays 在 range 内、reasons/risks/actions 条数合法）；admin `/api/analytics/admin/forecast` 同上；`GET /analytics/admin/export?type=overview` → 200 `text/csv`、以 BOM 开头、含 `指标,数值`、`users.seekers` 行；`type=audit-logs` → 含表头与行；受限角色（无 analytics:view/log:view，用 M7 方式建审核员）调 forecast/export → 20003。
  - G 网关限流（**放在脚本最后**）：连续 35 次 `POST /api/user/auth/login` 错误密码 → 出现 HTTP 429 且 body code=60002；随后停止发送（脚本输出注明需清 Redis 或等待 60s，leader 在脚本运行后清理 Redis `zpy:rl:*` 键）。正常请求此前未触发限流。
  - H 流式问答：`POST /api/ai/qa/chat/stream`（带 seeker token）用 httpx 流式读取 → `text/event-stream`、收到多个 `delta` 帧、以 `done:true` 与 `[DONE]` 结束、拼接文本非空；同时非流式 `/api/ai/qa/chat` 仍可用。
  - I 渠道分发：sink 已起 → admin 创建渠道（webhook `http://127.0.0.1:18081/channel`，secret=固定值）→ 测试推送 → sink 收到 PING 且签名可验证（用 HMAC-SHA256(secret, rawBody) 对比）→ HR 发布职位（沿用 E2E 企业+职位+审核通过流程）→ sink 收到 PUBLISH（job.id 匹配、签名正确）→ 渠道事件列表含 DELIVERY SUCCESS → HR 下线职位 → sink 收到 OFFLINE → 渠道回传 `POST /api/job/channels/{id}/callback` 带合法签名 `{jobId, event:"VIEW", count:2}` → 200，渠道 stats callbacks≥1；非法签名 → 20003；不存在渠道 → 40016；admin 频道列表不含 secret；删除渠道 → 列表消失。
  - J 录音回放：走真实面试链路（可复用 m1_m2 简化流程：已认证企业+职位+投递+邀约+确认+出题就绪 start）→ 用 script 内置合法 16k WAV（由 ai 服务 TTS 生成或内置极简静音 wav，转写失败无妨只要 audioKey 留存：用 TTS 合成真实语音→transcribe 在答题进行中（未完成）上传 → 成功记录 audioKeys）→ HR `GET /api/application/interviews/{inviteId}/recordings` 含该 key；`GET .../recording?key=...` HR 200 audio/wav 非空；SEEKER 调用 recordings → 20003；跨企业 HR → 20003；错误 key 前缀 → 10002；不存在 key → 40051。
  - K 向量召回：直接调 AI（经网关带 token）：`/api/ai/matching/embed` 写入 2 职位+2 简历（唯一 id 前缀 `m8vec<ts>`，文本语义明显：Java 后端 vs 平面设计）→ `/api/ai/matching/recommend {sourceType:"RESUME", queryId: resumeJavaId, targetType:"JOB", topK:5}` 首位为 java 职位且 score 高于设计职位；queryText 版同样；remove 后不再命中；业务链路：发布一个 Java 关键词职位（上面的 F/H 职位）→ `POST /api/job/admin/vectors/reindex`（admin）→ HR talent recommend / seeker 推荐：seeker 默认简历含 Java 技能时 `GET /api/job/jobs/recommend` 返回 `strategy=="VECTOR_MATCH"` 且 items 非空（若本地向量不可用则失败，需保证 AI-2 已装好模型与 Milvus）。
  - L 中枢限流快照：admin `GET /api/hub/admin/quota` → 返回 `{maxTotal, maxBatch, activeTotal, activeBatch, waitingHigh, waitingLow}`（数值合理）。
  - 既有回归（leader 执行）：e2e_m1_m2 / m3 / m5 / m7 复跑通过。
- `ui_check_m8.mjs`（Headless Chrome CDP 9222 + 5173/5174/5175；截图输出 `C:/Users/yixin/AppData/Local/Temp/zpy_shots_m8/`）：hr `/company` 表单与预览、`/settings` 个人资料/通知偏好/注销入口、「忘记密码」弹窗、`/analytics` 预测卡片按钮；admin `/users` 警告按钮、`/logs` 新类型筛选与导出按钮、`/analytics` 预测卡片与导出按钮、`/settings` 渠道分发 Tab 与新建渠道对话框；h5 登录「忘记密码」、`/h5/me` 个人中心（头像/邮箱/通知偏好/注销）、求职助手发一条消息收到流式回复（真实调用，等待非空回复）、职位详情分享弹层 + 生成海报（canvas 预览图出现）；记录控制台错误（排除 favicon）与截图。

---

## 14. 环境与运行约定

- 构建自测命令：Java `cd /e/My_project/ZhiPinYunTu/backend && export JAVA_HOME=/e/Develop/JDK17 && /c/Users/yixin/.m2/wrapper/dists/apache-maven-3.9.9-bin/33b4b2b4/apache-maven-3.9.9/bin/mvn -q -pl <module> test`；前端 `cd /e/My_project/ZhiPinYunTu/frontend && pnpm --filter <app> build`；AI 自测可临时 uvicorn 端口 8210（AI-1）/ 8211（AI-2），测完停止。
- 各服务新增环境变量默认值均可缺省（本地不配置时：邮件/短信通道"未配置"明确报错；向量模型缺失返回 503），不得在启动时因缺省环境变量崩溃。
- **不改** docs、README、.env、已有契约文档；不 git commit/push；不重启正跑着的服务（8200/8101-8109/18080/5173/5174/5175 与 Docker 不动）。AI-2 例外：允许在 `ai-service/.venv` pip install 与下载模型到 `ai-service/models/`。

---

## 15. 审查修复补记（OCR 审查 6fa0caf 后，2026-12-22）

对提交 `6fa0caf` 做 OCR 审查（172 个生产文件，4 分片并行），核实 3 High + 21 Medium 问题后全部修复：

- **AI 向量路由内部鉴权**：`/api/ai/matching/embed`、`/embed/remove`、`/recommend` 现要求请求头 `X-Internal-Token` 等于 `INTERNAL_TOKEN`（默认 `zpy-internal-dev-token`，设置项 `settings.internal_token`），缺失/不符 → HTTP 403 `{"code":"FORBIDDEN","message":"无权限访问该功能","requirement":"AI-MTC-01|AI-MTC-03"}`；网关 JWT 不再足够。业务调用方 `job-service AiVectorClient`、`resume-service AiClient` 直连 8200 并携带同值 Token（`zpy.internal-token`）。e2e_m8 的 K 场景改为直连 AI + 内部 Token，并新增 K0a/K0b/K0c 三项 403 负向断言。
- **验证码安全**：错误尝试计数改为独立事务（`VerificationAttemptRecorder`，`REQUIRES_NEW`）提交，错 5 次真正失效；验证码消费改为原子 `UPDATE ... SET used=TRUE WHERE id=? AND used=FALSE`（影响 0 行即 20009）；发码改为独立事务内 `pg_advisory_xact_lock(hashtext(target:scene))` 串行化「冷却校验 → 写入占位 → 提交」，发送失败 `revokeCode` 撤销后仍抛 21011。e2e_m8 新增 B17 连续 5 次错码 / B18 正确码也失效断言。
- **密码策略**：`PasswordPolicy.requireValid`（8–64 字符且 UTF-8 ≤72 字节，否则 10002）统一接入注册、重置密码、修改密码、管理员创建/重置与初始化。
- **头像隐私与公开文件**：换头像与账号注销时 best-effort 删除旧 S3 对象；公开读取收紧为仅 `user/avatar/` 前缀、前缀后非空、拒绝 `\`/`..`/控制字符、扩展名白名单 jpg/jpeg/png/webp。
- **警告通知**：`warnUser` 的 Kafka 通知改为事务提交后（afterCommit）发送，失败仅日志。
- **通知服务**：偏好查询异常 fail-open（默认启用继续发站内信）；邮件/短信分发改为有界线程池异步（`dispatchAsync`，2 线程 / 队列 200 / 拒绝丢弃记日志 / `@PreDestroy` 关闭）；失败日志只记异常类名，不输出邮箱/手机号明文。
- **CSV 导出（ADM-ANA-03）**：audit-logs 文本列对以 `=`、`+`、`-`、`@`、`\t`、`\r` 开头的值前置 `'` 中和公式注入（overview 数值与 BOM/转义逻辑不变）。
- **渠道 Webhook SSRF**：新增 `WebhookUrlGuard`（解析全部 A/AAAA 并拒绝 loopback/私网/链路本地/CGNAT/0/8/198.18/15/组播/IPv6 ULA/IPv4-mapped/不可解析地址），创建/更新校验 + 每次推送前复检；被拒记 FAILED delivery 不抛异常；`channelWebhookRestClient` 关闭重定向。新增 `zpy.channel.allow-private-hosts`（env `CHANNEL_ALLOW_PRIVATE_HOSTS`，默认 `false`；**本地模拟接收端验收需设 true**，重启脚本已带）。事件分页改为数据库 `UNION ALL ... ORDER BY created_at DESC, id DESC LIMIT/OFFSET`，深页不再全量加载。
- **job-service 推荐/向量**：`JobQueryService.recommend` 移除 `@Transactional`（外部调用不再占 Hikari 连接）；`ResumeClient` 保留仅含 selfEvaluation/经历/项目的 profileText 简历；过期扫描的向量删除改为 `VectorSyncService.removeAsync`（有界单线程）避免阻塞；`AiVectorClient` 携带内部 Token。
- **resume-service**：`embedResume` 清洗 `city`/`category`（去引号/反斜杠/控制字符、截断 ≤100）并在文本为空时跳过，避免 422 后永久缺向量。
- **hub-service `AiQuotaGate`**：高/低等待者超时或中断退出时在锁内补 `signalWaiters()`（修复丢失唤醒）；低优先级按 `min(可用总槽, 批量余量)` 逐个 `signal()`（修复 `batchMaxConcurrency>1` 时插队高优先级）。
- **前端**：共享 `auth.ts getUser()` 与 `api/auth.ts normalizeAuthUser()` 仅在存在 `email` 键时保留（缺失仍为 `undefined`）；H5 `MeView` 与 HR `SettingsView` 保存资料时在 email 未知且表单为空时不提交 email 字段（防止误清空已绑定邮箱）；HR `CompanyView` 的求职端链接改为 `VITE_H5_BASE_URL`（dev 回退 `http://localhost:5174`，prod 回退同源）；H5 流式地址改用 `API_BASE_URL`，`20001` 改用共享 `UNAUTHENTICATED_CODE`。
- **AI 服务小项**：`errors.py` 路径映射补 `/api/ai/matching/embed/remove`（AI-MTC-01）；`ai-service/.env.example` 增 `INTERNAL_TOKEN`；`docs/error-codes.md` 增 `FORBIDDEN` 说明。Milvus 客户端缓存改在锁内检查+重建、`_upsert` 前 `_ensure_loaded`、`queryId` 复用 `EmbedId`（1–64）。

**复验结果**：后端全量单测 **1606** 全绿（user 302 / job 320 / resume 170 / notify 107 / analytics 117 / hub 98 / company 129 / application 210 / fair 69 / gateway 37 / common 47）；M8 E2E **157/157**；回归 M1+M2 35/35、M3 19/19、M4 18/18、M5 26/26、M6 18/18、M7 78/78（累计 E2E 351）；M8 UI 28/28。

**Low 等级清理（2026-12-22 追加）**：OCR 全部 low 项一并处理——`errors.py` 路径映射补 `/api/ai/matching/embed/remove`（AI-MTC-01）；`milvus_store.py` / `embedding.py` 按操作传递 `requirement`（写/删 AI-MTC-01、检索 AI-MTC-03）；`download_embedding_model.py` 416 时校验远端总大小再决定续传/重下；`ChannelDispatchService` 清理未使用 import + 改为有界线程池（2 线程 / 队列 500 / 拒绝丢弃记日志 / `@PreDestroy`）；`ResumeClient` 按 `startDate` 取最近经历/项目；`TalentRecommendService` 向量候选改 `ResumeRepository.findByIds` 批量查询；`AnalyticsExportService` 表头复用常量；`AiInsightClient.readInt` 去掉未使用参数；`AuditLogService` 降级导出每来源 `LIMIT 5000`；`CompanyFileService` 存储异常记 warn；`SmsClient` 请求构造移入 try；内部联系人接口对已注销账号返回 `phone=null`；`AccountRecoveryService` 清理不可达 REGISTER 邮件分支；admin 预测失败清空旧结果；HR 预测类型改为精确联合；H5 海报提示/异步 loading/删除死色值。复验：全量单测 **1618** 全绿（user 306 / job 323 / resume 173 / analytics 119 / company 129 / notify 107 / hub 98 / application 210 / fair 69 / gateway 37 / common 47）；M8 E2E 157/157；回归 194 项全绿；M8 UI 28/28。
