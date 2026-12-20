# M1 接口与集成契约（M1_CONTRACTS）

| 项 | 内容 |
| --- | --- |
| 版本 | v1.0（2026-12-20） |
| 依据 | [PRD.md](PRD.md) v0.7、[DEV_STANDARDS.md](DEV_STANDARDS.md)、[error-codes.md](error-codes.md) |
| 适用范围 | M1 正向闭环：企业入驻认证 → 职位发布（AI 生成 + 风控 + ES/Redis 同步）→ 简历（AI 解析/诊断）→ 搜索/推荐/投递 → 匹配评估（中枢 + AI）→ 站内信 |

**所有子代理必须严格按本契约实现**（路径、字段名、状态码、错误码）。如有冲突或需偏离，先停下来在汇报中说明。

---

## 0. 全局约定

- 网关 `http://localhost:18080`，所有前端/外部调用经网关；`Result<T>` 信封：`{ "code": 0, "message": "ok", "data": ..., "traceId": "..." }`；失败 `code != 0`。
- 鉴权：`Authorization: Bearer <JWT>`，JWT claims：`uid`（long）、`role`（`SEEKER` / `HR` / `ADMIN`）。
- 角色约束：HR 接口要求 role=HR；ADMIN 接口要求 role=ADMIN；SEEKER 接口要求 role=SEEKER；不符合 → `20003`。
- 时间字段一律 ISO-8601 带时区字符串（如 `2026-12-20T23:00:00+08:00`）；分页请求 `page`（从 1 起）/ `pageSize`（默认 10/20，最大 100）；分页响应 `{ "total": n, "page": p, "pageSize": s, "items": [...] }`。
- 状态枚举用英文大写（见各域）；中文文案由前端映射。
- 内部接口：`@InternalApi` + 请求头 `X-Internal-Token: <INTERNAL_TOKEN，默认 zpy-internal-dev-token>`，错误 20003；内部接口直连服务端口（8203/8205 等，不走网关）。
- 服务间 HTTP 地址用环境变量（默认本机端口）：`ZPY_COMPANY_SERVICE_URL=http://127.0.0.1:8102`、`ZPY_JOB_SERVICE_URL=http://127.0.0.1:8103`、`ZPY_RESUME_SERVICE_URL=http://127.0.0.1:8104`、`ZPY_APPLICATION_SERVICE_URL=http://127.0.0.1:8105`、`ZPY_NOTIFY_SERVICE_URL=http://127.0.0.1:8107`、`AI_SERVICE_URL=http://127.0.0.1:8200`。
- Kafka：`bootstrap-servers ${KAFKA_BOOTSTRAP:127.0.0.1:9092}`；消息信封 `{eventId(uuid), eventType, occurredAt(ISO), traceId, payload}`，序列化为 UTF-8 JSON 字符串。
- 对象存储（S3，本地 RustFS）：endpoint `${S3_ENDPOINT:http://127.0.0.1:9000}`，accessKey `${S3_ACCESS_KEY:minioadmin}`，secretKey `${S3_SECRET_KEY:minioadmin}`，bucket `${S3_BUCKET:zpy}`（首次自动创建）。
- 服务端口：user 8101 · company 8102 · job 8103 · resume 8104 · application 8105 · fair 8106 · notify 8107 · analytics 8108 · hub 8109 · AI 8200。中间件：PG 5432（库 zpy，用户 zpy，密码 zpy_dev_password）、Redis 6379、Mongo 27017（库 zpy）、ES 9200（无安全）、Kafka 9092、Nacos 8848、S3 9000、Milvus 19530、Neo4j 7687。
- 所有后端服务启动参数：`NACOS_ENABLED=true` 时注册 Nacos（默认 false 也能跑，联调时建议 true）。

---

## 1. 公共基础设施（zpy-common 新增，由 B1 完成）

1. `com.zhipinyuntu.common.auth.@InternalApi` 注解 + `AuthInterceptor` 支持：方法/类标注 `@InternalApi` 时校验 `X-Internal-Token` 请求头，等于 `${INTERNAL_TOKEN:zpy-internal-dev-token}` 才放行（不要求 JWT）。
2. `com.zhipinyuntu.common.storage.S3StorageClient`（MinIO Java SDK `io.minio:minio:8.5.17`，在 common 中 `<optional>true</optional>`，仅引入该依赖的服务启用）：
   - 配置 `zpy.s3.endpoint/access-key/secret-key/bucket`（均有默认值，见 §0）。
   - 方法：`put(String key, byte[] data, String contentType)`、`byte[] get(String key)`、`String presignedGetUrl(String key, int expirySeconds)`（默认 600s）、`delete(String key)`；构造后自动确保 bucket 存在。
   - 自动装配条件：classpath 有 `io.minio.MinioClient` 且配置了 `zpy.s3.endpoint`。
3. `com.zhipinyuntu.common.mq.EventPublisher`（`org.springframework.kafka:spring-kafka` 在 common 中 `<optional>true</optional>`；自动装配条件：存在 `KafkaTemplate` bean）：
   - `void publish(String topic, String eventType, Object payload)`：构造信封（eventId=UUID、eventType、occurredAt=now、traceId 取 TraceContext 或 UUID、payload 序列化）、`KafkaTemplate.send(topic, eventId, json)`。
   - `void notifyUser(long userId, String type, String title, String content)`：等价于向 `zpy.notify.event` 发 `eventType="notify.event"`、`payload={userId,type,title,content}`。
   - 引入 spring-kafka 的服务需在 yml 配：`spring.kafka.bootstrap-servers: ${KAFKA_BOOTSTRAP:127.0.0.1:9092}`、`spring.kafka.producer.key-serializer: org.apache.kafka.common.serialization.StringSerializer`、`value-serializer: ...StringSerializer`。
4. 网关 `JwtGatewayFilter` 调整（B1）：带 `Authorization` 时验签（无效/过期 → 401 `code:20001`）；**无 `Authorization` 时直接放行**（下游 `@PublicApi`/`AuthInterceptor` 最终鉴权，双层校验）；同步更新单测。
5. 新增错误码已在 `docs/error-codes.md` 登记，各服务在**各自包内**定义 `ErrorCode` 枚举（实现 `com.zhipinyuntu.common.error.ErrorCode`），不要再改 `CommonErrorCode`。

---

## 2. company-service（8102）`/api/company`

错误码（company 包内枚举）：30003 COMPANY_NOT_FOUND `企业资料不存在`、30004 COMPANY_INFO_INCOMPLETE `请完善企业资料与资质后再提交`、30005 COMPANY_AUDIT_STATE_INVALID `当前认证状态不可执行该操作`、60004 FILE_UPLOAD_FAILED `文件上传失败`、60005 FILE_TOO_LARGE `文件大小超出限制`。
迁移：新增 `V2__add_qual_files.sql`：`ALTER TABLE company_svc.companies ADD COLUMN IF NOT EXISTS qual_files JSONB;`

公司对象（前端/管理端共用）：
```json
{ "id": 1, "ownerUserId": 4, "name": "某某科技", "creditCode": "91310000XXXX", "industry": "互联网", "scale": "100-499人",
  "city": "上海", "address": "...", "description": "...", "logoUrl": null,
  "qualFiles": [{ "fileKey": "company/cert/uuid.pdf", "fileName": "营业执照.pdf" }],
  "certStatus": "DRAFT", "rejectReason": null, "submittedAt": null, "reviewedAt": null,
  "createdAt": "...", "updatedAt": "..." }
```
`certStatus`：`DRAFT` / `REVIEWING` / `APPROVED` / `REJECTED`。

| 方法 | 路径 | 权限 | 说明 |
| --- | --- | --- | --- |
| POST | `/api/company/files` | HR | multipart `file`（jpg/jpeg/png/pdf，≤10MB）；存 S3 key `company/cert/{uuid}.{ext}`；返回 `{fileKey, fileName}`；类型不符 60001，超限 60005 |
| GET | `/api/company/companies/mine` | HR | 返回自己的公司对象；无则 `data: null` |
| PUT | `/api/company/companies/mine` | HR | 新建/更新自己公司（仅 `DRAFT`/`REJECTED` 可改，否则 30005）；body `{name, creditCode, industry, scale, city, address, description, logoUrl?, qualFiles?}`；`name` 必填；返回公司对象 |
| POST | `/api/company/companies/mine/submit` | HR | 提交认证：`REVIEWING`→30002、`APPROVED`→30005、缺 `name/creditCode/city` 或 `qualFiles` 为空→30004；置 `REVIEWING`、`submittedAt=now`、清 `rejectReason`；写 `company_audits(action=SUBMIT)`；返回公司对象 |
| GET | `/api/company/companies/{id}` | `@PublicApi` | 企业主页（仅 `APPROVED` 可见，否则 30003）：`{id,name,industry,scale,city,address,description,logoUrl}` |
| GET | `/api/company/admin/audits?status=REVIEWING&page=1&pageSize=10&keyword=` | ADMIN | 列表（默认 REVIEWING）：`PageResult<{id,name,creditCode,industry,scale,city,certStatus,submittedAt,rejectReason}>`（keyword 按 name 模糊） |
| GET | `/api/company/admin/audits/{companyId}` | ADMIN | `{company: <公司对象>, qualFileUrls: [{fileKey,fileName,url}], audits: [{id,action,reason,auditorId,createdAt}]}`；url 用 S3 presignedGetUrl(600s) |
| POST | `/api/company/admin/audits/{companyId}/approve` | ADMIN | 仅 `REVIEWING`（否则 30005）→ `APPROVED`、`reviewedAt=now`、`reviewerId=uid`；audit(APPROVE)；Kafka 通知 owner：`type="COMPANY_AUDIT"`, title `企业认证通过`, content `<name> 的企业认证已通过审核`；返回公司对象 |
| POST | `/api/company/admin/audits/{companyId}/reject` | ADMIN | body `{reason}` 必填；仅 `REVIEWING` → `REJECTED`、`rejectReason=reason`；audit(REJECT, reason)；通知 owner：`type="COMPANY_AUDIT"`, title `企业认证被驳回`, content `驳回原因：<reason>`；返回公司对象 |

依赖：spring-kafka + S3（minio SDK）、PostgreSQL/Flyway（已有）。外部调用：无。

---

## 3. notify-service（8107）`/api/notify`

迁移：`V2__add_event_id.sql`：`ALTER TABLE notify_svc.notifications ADD COLUMN IF NOT EXISTS event_id VARCHAR(100); CREATE UNIQUE INDEX IF NOT EXISTS uniq_notifications_event_id ON notify_svc.notifications (event_id) WHERE event_id IS NOT NULL;`
Kafka 消费：`@KafkaListener(topics = "zpy.notify.event", groupId = "zpy-notify")`；解析信封 `payload={userId,type,title,content}` → 插入 `notifications`（`event_id=eventId`，重复 eventId 忽略；`channel=IN_APP`）；消费异常只记日志不抛出（避免无限重试）。consumer 配置：StringDeserializer、`auto-offset-reset: earliest`。

| 方法 | 路径 | 权限 | 说明 |
| --- | --- | --- | --- |
| GET | `/api/notify/notifications?page=1&pageSize=20&unreadOnly=false` | 登录 | 当前用户站内信，按 `created_at desc`：`PageResult<{id,type,title,content,channel,isRead,createdAt}>` |
| GET | `/api/notify/notifications/unread-count` | 登录 | `{ "count": n }` |
| POST | `/api/notify/notifications/{id}/read` | 登录（本人） | 标已读；非本人 20003；返回 `{id,isRead:true}` |
| POST | `/api/notify/notifications/read-all` | 登录 | 全部标已读；返回 `{updated: n}` |

---

## 4. job-service（8103）`/api/job`

错误码：40010 JOB_NOT_FOUND `职位不存在`、40011 JOB_STATE_INVALID `当前职位状态不可执行该操作`、40012 JOB_COMPANY_REQUIRED `请先完成企业入驻与认证`、40013 AI_GENERATE_FAILED `智能生成失败，请稍后重试`、40014 JOB_REVIEW_NOT_FOUND `审核任务不存在`。
迁移：`V2__add_hr_user_id.sql`：`ALTER TABLE job_svc.jobs ADD COLUMN IF NOT EXISTS hr_user_id BIGINT;`（创建者 HR 的 uid）。
依赖：`spring-boot-starter-data-elasticsearch`、`spring-boot-starter-data-redis`、`spring-kafka`、`spring-boot-starter-validation`；yml 增加：
```yaml
spring:
  elasticsearch:
    uris: ${ES_URIS:http://127.0.0.1:9200}
  data:
    redis:
      host: ${REDIS_HOST:127.0.0.1}
      port: ${REDIS_PORT:6379}
  kafka: # 生产者 String 序列化（见 §1.3）
zpy:
  ai-service-url: ${AI_SERVICE_URL:http://127.0.0.1:8200}
  company-service-url: ${ZPY_COMPANY_SERVICE_URL:http://127.0.0.1:8102}
  resume-service-url: ${ZPY_RESUME_SERVICE_URL:http://127.0.0.1:8104}
  internal-token: ${INTERNAL_TOKEN:zpy-internal-dev-token}
```
状态机：`DRAFT` →(submit)→ `REVIEWING` →(approve)→ `PUBLISHED` / →(reject)→ `REJECTED`（可编辑后重新 submit）；`PUBLISHED` ⇄ `PAUSED`；`PUBLISHED/PAUSED` →(offline/违规下架)→ `OFFLINE`；`PUBLISHED` →(deadline)→ `EXPIRED`（M1 可不做定时）。
ES 索引 `zpy_jobs`（id=jobId）：`title, category, city, workType, salaryMin, salaryMax, salaryNegotiable, experience, education, description, companyId, companyName, status, createdAt`。仅 `PUBLISHED` 可被搜索；状态变更同步更新/删除文档；Redis 详情缓存 key `zpy:job:detail:{id}` TTL 120s（变更时删除）；热词/列表缓存可选。
公司校验：调 company-service `GET /api/company/companies/mine`（转发 HR 的 `Authorization` 头）→ 无公司 40012；提交发布要求 `certStatus=APPROVED`，否则 30001。

**HR 接口**（role=HR，均校验职位属于当前 HR：`job.hrUserId == uid`，否则 20003）：
| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/job/jobs` | body `{title*, category, city*, workType, salaryMin, salaryMax, salaryNegotiable, experience, education, headcount, deadline?}`；校验 HR 已有公司（company-service），建 `DRAFT`（hrUserId=uid, companyId, companyName）；返回完整职位 |
| PUT | `/api/job/jobs/{id}` | 仅 `DRAFT`/`REJECTED` 可编辑（否则 40011）；可改全部字段含 `description`、`profile` |
| POST | `/api/job/jobs/{id}/generate` | 调 AI `POST /api/ai/job/generate`（传职位字段+companyName/industry）；AI 失败→40013；成功后把 `description`、`profile` 存入职位并返回 `{description, profile}` |
| POST | `/api/job/jobs/{id}/submit` | 仅 `DRAFT`/`REJECTED`；公司需 `APPROVED`（否则 30001，无公司 40012）；`description` 非空（否则 10002）；调 AI `POST /api/ai/compliance/check` `{title, description, companyName}` 得 `{riskLevel, hitItems, summary}` → 写 `job_reviews`（decision 空、risk_level、hit_items、summary）→ 置 `REVIEWING`、清 rejectReason；返回职位 |
| POST | `/api/job/jobs/{id}/pause` / `resume` | `PUBLISHED`→`PAUSED`；`PAUSED`→`PUBLISHED`（其他状态 40011）；同步 ES/Redis |
| POST | `/api/job/jobs/{id}/offline` | HR 下线：`PUBLISHED/PAUSED`→`OFFLINE`；同步 ES/Redis |
| GET | `/api/job/jobs/mine?status=&page=&pageSize=` | 本 HR 发布的职位 `PageResult<职位卡片>`（含 status, rejectReason, viewCount, applyCount, createdAt） |
| GET | `/api/job/jobs/{id}/manage` | 本人职位详情（含 description, profile, status, rejectReason, 最新 review `{riskLevel, hitItems, summary, decision, reason}`） |

**管理端接口**（role=ADMIN）：
| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/job/admin/reviews?status=REVIEWING&page=&pageSize=&keyword=` | 审核队列 PageResult：`{jobId, title, companyName, city, category, salaryMin, salaryMax, submittedAt(updatedAt), riskLevel, hitItems}`（联查最新 job_reviews；keyword 按 title/companyName） |
| GET | `/api/job/admin/jobs/{id}` | 完整职位 + 最新 review |
| POST | `/api/job/admin/reviews/{jobId}/approve` | 仅 `REVIEWING`（否则 40011）；`→PUBLISHED`；更新 job_reviews `decision=APPROVE, reviewer_id=uid`；写 ES；清缓存；通知 HR（`job.hrUserId`）：`type="JOB_REVIEW"`, title `职位审核通过`, content `《<title>》已通过审核并上线`；返回职位 |
| POST | `/api/job/admin/reviews/{jobId}/reject` | body `{reason}` 必填；`REVIEWING→REJECTED` + rejectReason；review `decision=REJECT, reason, reviewer_id`；通知 HR：`type="JOB_REVIEW"`, title `职位审核驳回`, content `《<title>》被驳回：<reason>`；返回职位 |
| POST | `/api/job/admin/jobs/{jobId}/offline` | body `{reason?}`；`PUBLISHED/PAUSED→OFFLINE`；从 ES 移除/置状态；通知 HR：`type="JOB_REVIEW"`, title `职位已被平台下架`, content；返回职位 |

**求职者公开接口**：
| 方法 | 路径 | 权限 | 说明 |
| --- | --- | --- | --- |
| GET | `/api/job/jobs/search?keyword=&city=&category=&workType=&salaryMin=&salaryMax=&experience=&education=&sort=latest` | `@PublicApi` | ES 查询 `status=PUBLISHED`；`keyword` 对 title/description/companyName multi_match；其余 term 过滤；`sort=latest`（默认）或 `relevance`；`PageResult<JobCard>`：`{id,title,companyId,companyName,city,category,workType,salaryMin,salaryMax,salaryNegotiable,experience,education,createdAt}`；ES 不可用可退回 PG 简单查询（ILIKE title）保底 |
| GET | `/api/job/jobs/{id}` | `@PublicApi` | 详情（仅 `PUBLISHED`/`PAUSED`? 仅 `PUBLISHED` 对外可见，否则 40002）：`{id,title,category,city,workType,salaryMin,salaryMax,salaryNegotiable,experience,education,headcount,description,profile,companyId,companyName,status,viewCount,applyCount,createdAt}`；Redis 缓存 120s；浏览数 +1（DB 更新即可） |
| GET | `/api/job/jobs/recommend?limit=10` | SEEKER | 推荐：调 resume-service `GET /api/resume/resumes/mine`（转发 seeker 的 `Authorization`）拿默认简历 `intent`（`expectedCity`/`expectedCategory`）+ `skills`；ES 查询 PUBLISHED：city 过滤（若意向城市）、multi_match（意向职位+技能 权重 title^3/category^2/description）→ 不足则补最新职位；无简历/无意向则返回最新；响应 `{items:[JobCard...], strategy:"INTENT_MATCH"|"LATEST"}` |

**内部接口**（`@InternalApi`）：
| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/job/internal/jobs/{id}` | 完整职位快照（不分状态）：`{id, hrUserId, companyId, companyName, title, description, profile, city, category, workType, salaryMin, salaryMax, salaryNegotiable, experience, education, status}`（无则 40010） |
| POST | `/api/job/internal/jobs/{id}/apply-count` | `apply_count = apply_count + 1`（无则 40010） |

---

## 5. resume-service（8104）`/api/resume`（MongoDB + S3 + AI）

错误码：41001 RESUME_NOT_FOUND `简历不存在`、41003 AI_DIAGNOSE_FAILED `简历诊断失败，请稍后重试`、41004 RESUME_PARSE_FAILED `简历解析失败，请检查文件内容`、60004/60005。
依赖：`spring-boot-starter-data-mongodb`、minio SDK（S3）、`spring-boot-starter-validation`、spring-web（已有）。yml 增加：
```yaml
spring:
  data:
    mongodb:
      uri: ${MONGO_URI:mongodb://127.0.0.1:27017/zpy}
zpy:
  ai-service-url: ${AI_SERVICE_URL:http://127.0.0.1:8200}
  s3: { endpoint: "${S3_ENDPOINT:http://127.0.0.1:9000}", access-key: "${S3_ACCESS_KEY:minioadmin}", secret-key: "${S3_SECRET_KEY:minioadmin}", bucket: "${S3_BUCKET:zpy}" }
```
Mongo 集合 `resumes`，文档结构（`id` 用 UUID 字符串 `_id`）：
```json
{ "_id": "uuid", "userId": 5, "isDefault": true,
  "basic": { "name": "张三", "phone": "139...", "email": "...", "gender": null, "birthday": null },
  "intent": { "expectedCity": "上海", "expectedCategory": "Java开发", "expectedSalaryMin": 15000, "expectedSalaryMax": 25000, "workType": "FULL_TIME" },
  "educations": [{ "school": "...", "major": "...", "degree": "本科", "startDate": "2018-09", "endDate": "2022-06" }],
  "experiences": [{ "company": "...", "title": "...", "startDate": "...", "endDate": "...", "description": "..." }],
  "projects": [{ "name": "...", "role": "...", "startDate": "...", "endDate": "...", "description": "..." }],
  "skills": ["Java", "Spring Boot"],
  "selfEvaluation": "...",
  "attachment": { "fileKey": "...", "fileName": "..." },
  "lastDiagnosis": { /* AI 诊断返回结构 */ }, "diagnosedAt": "...",
  "createdAt": "...", "updatedAt": "..." }
```
| 方法 | 路径 | 权限 | 说明 |
| --- | --- | --- | --- |
| GET | `/api/resume/resumes/mine` | 登录 | 本人简历列表（默认简历排前） |
| POST | `/api/resume/resumes` | 登录 | 创建（首份自动 `isDefault=true`）；body 为除 `_id/userId/isDefault` 外字段；返回完整简历 |
| PUT | `/api/resume/resumes/{id}` | 登录（本人） | 更新；非本人 20003 |
| GET | `/api/resume/resumes/{id}` | 登录（本人或 ADMIN） | 单份简历（application-service 会以求职者 token 调用来取快照） |
| DELETE | `/api/resume/resumes/{id}` | 登录（本人） | 删除；删默认简历时把最早一份设为默认 |
| POST | `/api/resume/resumes/{id}/diagnose` | 登录（本人） | 调 AI `POST /api/ai/resume/diagnose` `{resume: <文档>}`；失败 41003；保存 `lastDiagnosis`+`diagnosedAt`；返回诊断结果 `{completenessScore, issues:[{severity,field,message}], suggestions:[{field,suggestion}], matchAdvice, summary}` |
| POST | `/api/resume/attachments` | 登录 | multipart `file`（pdf/doc/docx ≤10MB，否则 60001/60005）；存 S3 `resume/attachments/{uuid}.{ext}`；再 multipart 转发给 AI `POST /api/ai/resume/parse`（字段名 `file`）；AI 失败 41004；返回 `{fileKey, fileName, parsed:{basic,intent,educations,experiences,projects,skills,selfEvaluation}}`（不落库，前端确认后走 PUT） |

---

## 6. application-service（8105）`/api/application`

错误码：40001/40002/40003/40004（已有，common）；40030 APPLICATION_NOT_FOUND `投递记录不存在`。
依赖：spring-kafka（生产者）、`spring-boot-starter-validation`；yml：kafka 生产者、`zpy.job-service-url`、`zpy.company-service-url`、`zpy.resume-service-url`、`zpy.internal-token`。
状态（`applications.status`）：`SUBMITTED` → `MATCHING` → `TO_REVIEW` → (`CHATTING`/`INVITED`/`INTERVIEWING`/`INTERVIEW_DONE`/`OFFER_SENT` → M2) / `REJECTED`。
`match_status`：`PENDING` / `RUNNING` / `DONE` / `FAILED`。

| 方法 | 路径 | 权限 | 说明 |
| --- | --- | --- | --- |
| POST | `/api/application/applications` | SEEKER | body `{jobId*, resumeId*}`：① 内部调 job-service `GET /api/job/internal/jobs/{jobId}`（X-Internal-Token）：不存在 40010、`status != PUBLISHED` → 40002；② 调 resume-service `GET /api/resume/resumes/{resumeId}`（**转发 seeker 的 Authorization**）：不存在/非本人 → 41001/20003；③ 重复投递（`job_id+seeker_user_id` 唯一）→ 40001；④ 落库 `status=SUBMITTED, match_status=PENDING, source=APPLY, resume_snapshot=<简历快照>`、timeline(→SUBMITTED, operator USER)；⑤ 发 Kafka `zpy.application.submitted`：`payload={applicationId, seekerUserId, job:{id,title,companyName,description,profile,city,category,workType,salaryMin,salaryMax,salaryNegotiable,experience,education,hrUserId}, resume:<快照>}`；⑥ 通知 HR（`job.hrUserId`）：`type="APPLICATION_NEW"`, title `收到新的投递`, content `有候选人投递了《<job.title>》`；⑦ best-effort 调 job-service `POST /api/job/internal/jobs/{jobId}/apply-count`（失败忽略）；返回投递详情（HR 视角字段但仅本人数据） |
| GET | `/api/application/applications/mine?page=&pageSize=` | SEEKER | 本人投递 `PageResult<{id,jobId,jobTitle,companyName,status,matchStatus,createdAt,updatedAt}>`（**不返回 matchScore 等评分字段，D8**） |
| GET | `/api/application/applications/{id}` | SEEKER 本人 / HR（本企业） | SEEKER：`{id,jobId,jobTitle,companyName,status,matchStatus,resumeSnapshot,timeline:[{fromStatus,toStatus,operatorType,remark,createdAt}],createdAt,updatedAt}`（不含评分与理由）；HR：同上 + `seekerUserId`、`matchScore`、`matchDimensions`、`matchReason`（HR 归属：调 company-service `GET /api/company/companies/mine` 转发 HR token 取 `companyId` 比对，不一致 20003）；其他 20003；不存在 40030 |
| GET | `/api/application/applications?jobId=&status=&page=&pageSize=` | HR | 本企业投递候选人列表（companyId 同上报）；**默认排序 `match_score DESC NULLS LAST, created_at DESC`**；items：`{id,jobId,jobTitle,seekerUserId,seekerName(简历快照 basic.name),status,matchStatus,matchScore,createdAt,updatedAt}` |
| POST | `/api/application/applications/{id}/reject` | HR（本企业） | body `{remark?}`；允许状态 `TO_REVIEW`/`CHATTING`/`INTERVIEW_DONE`（M1 至少 `TO_REVIEW`）否则 40003；`→REJECTED`；timeline；通知 seeker：`type="APPLICATION_STATUS"`, title `投递状态更新`, content `您投递的《<jobTitle>》暂不合适`；返回投递 |
| POST | `/api/application/internal/applications/{id}/match-status` | `@InternalApi` | body `{status:"RUNNING"}`；若当前 `SUBMITTED` → `MATCHING`、`match_status=RUNNING`、timeline(SYSTEM)；幂等；返回 `{id,status,matchStatus}` |
| POST | `/api/application/internal/applications/{id}/match-result` | `@InternalApi` | body `{success:true, score, dimensions:{skill,experience,education,salary,city}, reason}` 或 `{success:false, error}`；不存在 40030；写入：成功→`match_score/dimensions/reason`、`match_status=DONE`；失败→`match_status=FAILED`；**仅当 status ∈ {SUBMITTED, MATCHING} 时**才 `→TO_REVIEW` 并写 timeline（终态不覆盖，幂等）；返回 `{id,status,matchScore,matchStatus}` |

---

## 7. hub-service（8109）智能调度中枢（Kafka 消费 + 任务编排）

依赖：spring-kafka、`zpy.application-service-url`、`zpy.ai-service-url`、`zpy.internal-token`；yml kafka 消费者（StringDeserializer、group `zpy-hub`、`auto-offset-reset: earliest`）。
`@KafkaListener(topics="zpy.application.submitted", groupId="zpy-hub")`：
1. 解析信封 `{eventId, payload:{applicationId, seekerUserId, job, resume}}`；**幂等**：`INSERT INTO hub_svc.hub_tasks(task_type='MATCH_EVALUATE', biz_id=applicationId, event_id=eventId, status='RUNNING', input=payloadJson) ON CONFLICT (event_id) DO NOTHING`；若未插入（已存在）→ 直接返回。`hub_tasks` 需加唯一约束 `event_id`（`V2__add_event_id.sql`）。
2. best-effort 调 application-service `POST /api/application/internal/applications/{id}/match-status {status:"RUNNING"}`（失败忽略）。
3. 调 AI `POST /api/ai/matching/evaluate`，body `{applicationId, job:{title, description, profile, city, category, experience, education, salaryMin, salaryMax}, resume:<快照>}`；超时 90s；失败重试 2 次（间隔 1s/2s）。
4. 成功：调 application-service `POST /api/application/internal/applications/{id}/match-result {success:true, score, dimensions, reason}`；更新 hub_task `status=DONE, output=结果 JSON`。
5. 终失败：调 match-result `{success:false, error}`；更新 hub_task `status=FAILED, error_msg`；记日志（不抛出让 Kafka 无限重投）。
6. 所有任务记录 `trace_id`；每步日志带 applicationId/eventId。

---

## 8. AI 服务（8200）M1 实现（真实 DeepSeek）

沿用现有 `/api/ai` 路由与 501 占位；M1 实现以下 6 个（**复用 `app/services/llm.py` DeepSeek 客户端，结构化 JSON + pydantic 校验 + 超时/重试/日志**；模型沿用 `DEEPSEEK_CHAT_MODEL`，.env 已配的有效 key 不要改）；其余接口保持 501。

| 编号 | 方法/路径 | 请求 body | 响应 data（严格 JSON，pydantic 校验） |
| --- | --- | --- | --- |
| AI-JOB-01 | POST `/api/ai/job/generate` | `{title, category?, city?, workType?, salaryMin?, salaryMax?, experience?, education?, headcount?, companyName?, companyIndustry?}` | `{description: string, profile: {skills: [string], dimensions: [{name: string, weight: number(0-1), requirement: string}], summary: string}}` |
| AI-CRC-01 | POST `/api/ai/compliance/check` | `{title, description, companyName?}` | `{riskLevel: "LOW"|"MEDIUM"|"HIGH", hitItems: [{category: string, keyword: string, reason: string}], summary: string}` |
| AI-MTC-02 | POST `/api/ai/matching/evaluate` | `{applicationId?, job: {title, description?, profile?, city?, category?, workType?, experience?, education?, salaryMin?, salaryMax?}, resume: object}` | `{score: int 0-100, dimensions: {skill:int, experience:int, education:int, salary:int, city:int}, reason: string}`（维度权重：技能 40%、经验 25%、学历 10%、薪资 15%、城市 10%，总分=加权四舍五入；缺信息维度取中性 60 并在 reason 说明） |
| AI-PRS-02 | POST `/api/ai/resume/diagnose` | `{resume: object}` | `{completenessScore: int 0-100, issues: [{severity:"HIGH"|"MEDIUM"|"LOW", field: string, message: string}], suggestions: [{field: string, suggestion: string}], matchAdvice: string, summary: string}` |
| AI-PRS-01 | POST `/api/ai/resume/parse` | multipart `file`（pdf/doc/docx） | `{parsed: {basic:{name,phone,email,gender,birthday}, intent:{expectedCity,expectedCategory,expectedSalaryMin,expectedSalaryMax,workType}, educations:[...], experiences:[...], projects:[...], skills:[string], selfEvaluation: string}}`（用 pypdf + python-docx 抽文本（doc 旧格式可降级为报错 41004 对应语义），再 LLM 抽取；非简历/无文本 → 422 `{code:"RESUME_PARSE_FAILED", message, requirement:"AI-PRS-01"}`） |

- 现有 `/api/ai/job/generate` 不存在：需在 `app/routers/` 新增（如 `job.py` 或并入 `matching.py`，路径必须一致）；`resume/diagnose` 同理新增。
- 错误格式沿用 `{code, message, requirement}` + 合理 HTTP 状态（超时 504、上游失败 502、校验失败 422）；LLM 超时重试（1-2 次）；日志记录耗时与 token。
- 新增依赖：`pypdf`、`python-docx`（写入 requirements.txt 并安装到 .venv）。
- 更新 `ai-service/README.md` 接口状态表。
- **真实验证**：启动 AI 服务，用真实 curl 调 `job/generate`、`compliance/check`、`matching/evaluate`、`resume/diagnose`（给一份样例简历 JSON）、`resume/parse`（生成一个测试 PDF 或 docx），确认返回结构通过 pydantic 校验、字段合理；汇报贴关键输出摘要与耗时。

---

## 9. 前端 M1 页面（严格按 §2–§8 接口）

通用：请求走 `@zpy/shared`（已带 token/错误处理）；401/20001 由路由守卫兜底；状态码→中文映射各自维护；不要写死假数据；`pnpm -r build` 必须过；不要改 `packages/shared`（如需小改先汇报）；不要动其它 app 目录。

### 9.1 hr-web（招聘端 PC）
- `/onboarding`（企业认证）：加载 `GET /api/company/companies/mine`（null 则新建表单）→ 表单（企业名称*、统一社会信用代码*、行业、规模、城市*、地址、简介、Logo URL 可省）+ 资质文件上传（`el-upload` 自定义 `http-request` 调 `POST /api/company/files`，维护 `qualFiles[{fileKey,fileName}]`，可删除）→ 保存（PUT mine）→ 提交认证（POST submit）。展示 `certStatus` 标签与 `rejectReason`（REJECTED 可改后重提；REVIEWING 只读+提示审核中；APPROVED 显示已认证并给「去发布职位」入口）。
- `/jobs`（职位管理）：`GET /api/job/jobs/mine` 分页+状态筛选（全部/DRAFT/REVIEWING/REJECTED/PUBLISHED/PAUSED/OFFLINE）；行操作：编辑、提交发布（DRAFT/REJECTED，调用 submit，提交前提示将触发风控审核）、暂停/恢复、下线；显示驳回原因（REJECTED）、浏览/投递数；右上「新建职位」→ `/jobs/new`。
- `/jobs/new` 与新增路由 `/jobs/:id/edit`：表单（title*、category、city*、workType 下拉 FULL_TIME/PART_TIME/INTERN、salaryMin/Max/negotiable、experience、education、headcount、deadline）；「AI 生成职位描述与画像」按钮（编辑态调 `POST /api/job/jobs/{id}/generate`；新建时先保存草稿再生成）→ 展示/编辑 `description` 文本域 + `profile`（skills 标签、dimensions 表格、summary）；按钮「保存草稿」（POST/PUT）、「保存并提交发布」（保存后调 submit，提示风控审核）；错误提示走 ApiError.message。
- `/candidates`：`GET /api/application/applications?jobId=&status=&page=&pageSize=`；顶部职位筛选（`GET /api/job/jobs/mine` 提供下拉）；表格列：候选人（seekerName）、职位、状态（中文映射）、匹配分（matchScore，matchStatus=RUNNING/FAILED 时显示「评估中/评估失败」占位）、投递时间；点击行 → `/candidates/:applicationId`；默认按后端返回（评分降序）。
- `/candidates/:applicationId`：`GET /api/application/applications/{id}`（HR 视角）展示：候选人姓名/职位/状态、匹配评分卡片（总分 + 5 维度：技能/经验/学历/薪资/城市 + reason）、简历快照（基本信息/求职意向/教育/工作/项目/技能/自我评价）、时间线；按钮「标记不合适」（`POST .../reject {remark}`，确认弹窗）；邀请面试/沟通按钮占位禁用（M2）。
- `/dashboard` 可轻量更新：调用 mine 公司状态 + jobs mine（统计各状态数量）+ applications 第一页，展示简单卡片（认证状态、在招职位数、新投递数）；失败静默降级占位即可。

### 9.2 h5-web（应聘端 H5）
- `/h5/resume`：在线简历编辑（基础信息 name/phone/email、求职意向 expectedCity/expectedCategory/expectedSalaryMin/expectedSalaryMax/workType、教育/工作/项目动态列表可增删、技能 tags 输入、自我评价）；加载 `GET /api/resume/resumes/mine`（空则引导创建 POST）；保存（POST/PUT）；显示诊断摘要（如有 lastDiagnosis）；按钮跳 `/h5/resume/diagnosis`；入口「上传附件解析」→ `/h5/resume/upload`。
- `/h5/resume/upload`：文件选择（pdf/doc/docx ≤10MB）→ `POST /api/resume/attachments`（multipart，字段 `file`）→ 展示解析结果（基本信息/意向/教育/工作/项目/技能）→ 「确认回填到简历」（把解析结果合并进当前简历并 PUT 保存，成功后跳回 `/h5/resume`；无简历时先创建再保存）；失败展示后端 message（41004 等）。
- `/h5/resume/diagnosis`：加载当前简历；按钮「开始 AI 诊断」→ `POST /api/resume/resumes/{id}/diagnose` → 展示完整度分数、summary、issues 列表（severity 标签）、suggestions、matchAdvice。
- `/h5` 首页：推荐职位 `GET /api/job/jobs/recommend?limit=10`（展示 strategy 标签：意向匹配/最新职位）+ 搜索框（跳 `/h5/jobs?keyword=`）；职位卡片（title、companyName、city、薪资区间、experience/education）。
- `/h5/jobs`：搜索栏（keyword + city 输入 + 简单筛选 chip：全部/最新）+ `GET /api/job/jobs/search` 列表分页加载（加载更多）；卡片点击进 `/h5/jobs/:id`。
- `/h5/jobs/:id`：`GET /api/job/jobs/{id}` 详情（JD 文本、profile 技能标签/维度、公司信息、薪资、城市等）；底部「投递简历」按钮（有 token 的前提下）：弹窗选择本人简历（`GET /api/resume/resumes/mine`；无简历 → 提示并跳 `/h5/resume`）→ `POST /api/application/applications {jobId, resumeId}` → 成功提示并跳 `/h5/applications`；重复投递（40001）/已下线（40002）等展示 message。
- `/h5/applications`：`GET /api/application/applications/mine` 分页列表（jobTitle、companyName、状态中文、时间）→ 点击进 `/h5/applications/:id`。
- `/h5/applications/:id`：`GET /api/application/applications/{id}` 详情 + 状态时间线（timeline 按时间展示 toStatus 中文 + remark）。
- `/h5/messages`：`GET /api/notify/notifications` 列表（标题、内容、时间、未读点）+「全部已读」（POST read-all）+ 点击单条标已读（POST {id}/read）；顶部显示未读数（unread-count）。
- `/h5/companies/:id`：如时间允许做简单展示（`GET /api/company/companies/{id}`），否则保留占位。

### 9.3 admin-web（管理端 PC）
- `/admin/company-audits`：Tab（待审核 REVIEWING / 已通过 APPROVED / 已驳回 REJECTED）+ 关键字 + 分页 `GET /api/company/admin/audits`；表格：企业名称、信用代码、行业、城市、提交时间、状态；点击详情 → `/admin/company-audits/:id`。
- `/admin/company-audits/:id`：`GET /api/company/admin/audits/{id}`：企业资料全字段 + 资质文件列表（`qualFileUrls[].url` 新窗口打开/图片预览）+ 审核记录；按钮「通过」（confirm → `POST .../approve`）、「驳回」（弹窗填 reason* → `POST .../reject`）；操作后提示成功并返回列表。
- `/admin/content-reviews`：审核队列 `GET /api/job/admin/reviews?status=REVIEWING` + 分页；表格：职位、公司、城市、薪资、提交时间、风险等级（HIGH 红/MEDIUM 橙/LOW 绿/LOW? 未知 灰）、命中项摘要；行操作「查看」→ 打开详情抽屉或路由（前端自定；可调 `GET /api/job/admin/jobs/{id}` 展示 description、profile、review）；操作「通过」「驳回（填 reason*）」「下架（填 reason）」分别对应 `POST /api/job/admin/reviews/{id}/approve|reject`、`POST /api/job/admin/jobs/{id}/offline`；操作后刷新列表。
- `/admin/dashboard` 保留占位（M3 数据看板）。

---

## 10. 分工边界（文件归属）

| 代理 | 可改范围 |
| --- | --- |
| B1 | `backend/zpy-common/**`、`backend/zpy-gateway/**`、`backend/zpy-company-service/**`、`backend/zpy-notify-service/**`、`backend/README.md` |
| B2 | `backend/zpy-job-service/**` |
| B3 | `backend/zpy-resume-service/**`、`backend/zpy-application-service/**`、`backend/zpy-hub-service/**` |
| AI | `ai-service/**` |
| F-A | `frontend/apps/hr-web/**`、`frontend/README.md` |
| F-B | `frontend/apps/h5-web/**` |
| F-C | `frontend/apps/admin-web/**` |

- 任何代理**不要 git add/commit/push**；不要改 `docs/`（除 AI 代理可改 `ai-service/README.md`）。新错误码必须使用本契约已登记编码；确实需要新增先不改 `docs/error-codes.md`，在汇报中列出由主会话登记。
- 验证后必须清理自己启动的后台进程（`taskkill //PID <pid> //F`；Git Bash 的 `kill` 对 Windows java 无效）。
