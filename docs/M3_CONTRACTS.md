# M3 接口与集成契约（M3_CONTRACTS）

| 项 | 内容 |
| --- | --- |
| 版本 | v1.0（2026-12-20） |
| 依据 | [PRD.md](PRD.md) v0.9、[M1_CONTRACTS.md](M1_CONTRACTS.md) §0、[M2_CONTRACTS.md](M2_CONTRACTS.md) §0、[DEV_STANDARDS.md](DEV_STANDARDS.md) |
| 适用范围 | M3 运营增强：招聘会（三端）、数据看板与 AI 招聘分析（HR/管理端）、求职助手智能问答（H5）、职位举报与管理端处置、管理端用户管理 |

**所有子代理严格按本契约实现**；全局约定（Result 信封、JWT、角色校验 20003、分页 PageResult、ISO 时间、`@PublicApi`、`@InternalApi` + X-Internal-Token、Kafka 信封 `zpy.notify.event`、服务间 env URL、错误码登记）延续 M1/M2 契约。

---

## 0. 全局新增

### 0.1 新错误码（已登记 docs/error-codes.md，服务包内枚举实现 ErrorCode）

| 码 | 常量 | 含义 | 归属 |
| --- | --- | --- | --- |
| 21001 | USER_NOT_FOUND | 用户不存在 | user-service |
| 42001 | FAIR_NOT_FOUND | 招聘会不存在 | fair-service |
| 42002 | FAIR_STATE_INVALID | 当前招聘会状态不可执行该操作 | fair-service |
| 42003 | FAIR_PARTICIPATION_REQUIRED | 请先报名参展并通过审核 | fair-service |
| 42004 | FAIR_PARTICIPATION_EXISTS | 已报名该招聘会 | fair-service |
| 42005 | FAIR_PARTICIPATION_STATE_INVALID | 当前参展报名状态不可执行该操作 | fair-service |
| 42006 | FAIR_JOB_INVALID | 该职位不存在或不属于本企业 | fair-service |
| 42007 | FAIR_JOB_NOT_PUBLISHED | 仅可关联招聘中的职位 | fair-service |
| 40060 | REPORT_NOT_FOUND | 举报记录不存在 | job-service |
| 40061 | REPORT_STATE_INVALID | 该举报已处理 | job-service |

### 0.2 新增依赖/环境
- fair-service：`spring-boot-starter-validation`（已有 jdbc/postgresql/flyway/common）；schema `fair_svc`；env `ZPY_COMPANY_SERVICE_URL`、`ZPY_JOB_SERVICE_URL`、`INTERNAL_TOKEN`。
- analytics-service：已有 jdbc/postgresql（Flyway 建 schema `analytics_svc` 占位）；**只读跨 schema 查询**（user_svc/company_svc/job_svc/application_svc/hub_svc）；env `ZPY_COMPANY_SERVICE_URL`（HR 取本企业 id）、`AI_SERVICE_URL`。
- job-service：新增迁移 `V3__reports.sql`；无新依赖。
- user-service：无新迁移（复用 `user_svc.users`）。
- ai-service：无新依赖（复用 llm.py 封装与 prompts）。

---

## 1. fair-service（8106）`/api/fair`

迁移 `V1__init.sql`（迁移文件路径 `backend/zpy-fair-service/src/main/resources/db/migration/V1__init.sql`，schema `fair_svc`）：
```sql
CREATE TABLE IF NOT EXISTS fair_svc.job_fairs (
  id BIGSERIAL PRIMARY KEY,
  title VARCHAR(200) NOT NULL,
  type VARCHAR(20) NOT NULL DEFAULT 'SOCIAL',          -- CAMPUS / SOCIAL
  start_at TIMESTAMPTZ NOT NULL,
  end_at TIMESTAMPTZ NOT NULL,
  location VARCHAR(200), online_url VARCHAR(500),
  description TEXT, cover_url VARCHAR(500),
  status VARCHAR(20) NOT NULL DEFAULT 'DRAFT',         -- DRAFT / PUBLISHED / OFFLINE
  created_by BIGINT, created_at TIMESTAMPTZ NOT NULL DEFAULT now(), updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT ck_fair_status CHECK (status IN ('DRAFT','PUBLISHED','OFFLINE')),
  CONSTRAINT ck_fair_type CHECK (type IN ('CAMPUS','SOCIAL'))
);
CREATE TABLE IF NOT EXISTS fair_svc.fair_companies (
  id BIGSERIAL PRIMARY KEY,
  fair_id BIGINT NOT NULL, company_id BIGINT NOT NULL, company_name VARCHAR(200),
  status VARCHAR(20) NOT NULL DEFAULT 'PENDING',       -- PENDING / APPROVED / REJECTED
  applied_by BIGINT, reviewed_by BIGINT, reject_reason TEXT,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(), updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  UNIQUE (fair_id, company_id)
);
CREATE TABLE IF NOT EXISTS fair_svc.fair_jobs (
  id BIGSERIAL PRIMARY KEY,
  fair_id BIGINT NOT NULL, company_id BIGINT NOT NULL, job_id BIGINT NOT NULL,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(), UNIQUE (fair_id, job_id)
);
```
外部依赖调用（RestClient，env 地址，超时 5s）：company-service `GET /api/company/companies/mine`（**转发调用者 Authorization**）取 `{id, name, certStatus}`；job-service `GET /api/job/internal/jobs/{jobId}`（X-Internal-Token）取职位快照 `{id, hrUserId, companyId, companyName, title, status, city, category, workType, salaryMin, salaryMax, salaryNegotiable, experience, education}`。

### 公开接口（`@PublicApi`）
| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/fair/fairs?type=&page=1&pageSize=10` | 仅 `PUBLISHED` 招聘会，`start_at DESC`；items：`{id, title, type, startAt, endAt, location, onlineUrl, description, coverUrl, companyCount}`（companyCount=APPROVED 参展企业数） |
| GET | `/api/fair/fairs/{id}` | 仅 PUBLISHED（否则 42001）；`{id, title, type, startAt, endAt, location, onlineUrl, description, coverUrl, companies:[{companyId, companyName}], jobs:[{id, title, companyName, city, category, workType, salaryMin, salaryMax, salaryNegotiable, experience, education}]}`；jobs=已关联且 job-service 快照 status=PUBLISHED 的职位（内部调用失败则跳过该职位或 jobs 为空并仍返回详情，不阻塞） |

### HR 接口（role=HR，本企业通过 company `/mine` 解析）
| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/api/fair/fairs/{id}/apply` | 报名参展：招聘会须 PUBLISHED（否则 42001/42002）；企业须存在且 `certStatus=APPROVED`（无公司 40012，未认证 30001）；已存在报名记录 → 42004；新建 `PENDING`（company_name/applied_by=uid）；返回报名记录 `{id, fairId, companyId, companyName, status, rejectReason, createdAt}` |
| GET | `/api/fair/my-fairs?page=&pageSize=` | 本企业全部招聘会报名记录 + 招聘会概要：`PageResult<{fairId, title, type, startAt, endAt, location, onlineUrl, fairStatus, participationStatus, rejectReason}>` |
| GET | `/api/fair/fairs/{fairId}/my-fair` | HR 视角招聘会详情：`{fair:{...同公开字段, status}, participation:{status, rejectReason}|null, jobs:[{jobId, title, status}]}`（jobs 取 fair_jobs 中本企业关联的职位 + job-service 内部快照 title/status） |
| POST | `/api/fair/fairs/{fairId}/jobs` | body `{jobId*}`；需本企业报名 `APPROVED`（无记录 42003；非 APPROVED 42005）；招聘会须 PUBLISHED（42002）；调 job 内部快照校验职位存在 42006、`hrUserId==uid && companyId==本企业` 42006、`status==PUBLISHED` 42007；已关联幂等返回；返回 `{fairId, jobId}` |
| DELETE | `/api/fair/fairs/{fairId}/jobs/{jobId}` | 解除本企业职位关联（没有则幂等成功）；返回 `{fairId, jobId}` |

### 管理端接口（role=ADMIN）
| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/fair/admin/fairs?status=&page=&pageSize=` | 全部状态招聘会列表（含 companyCount/pendingCount 可选） |
| POST | `/api/fair/admin/fairs` | body `{title*, type*（CAMPUS/SOCIAL）, startAt*, endAt*, location?, onlineUrl?, description?, coverUrl?}`；校验 `endAt > startAt` 否则 10002；建 DRAFT；返回招聘会 |
| PUT | `/api/fair/admin/fairs/{id}` | 更新字段（OFFLINE 后允许改回？仅 DRAFT/PUBLISHED 可改，OFFLINE→42002） |
| POST | `/api/fair/admin/fairs/{id}/publish` | 仅 DRAFT → PUBLISHED（否则 42002） |
| POST | `/api/fair/admin/fairs/{id}/offline` | PUBLISHED → OFFLINE（否则 42002） |
| GET | `/api/fair/admin/participations?status=PENDING&page=&pageSize=` | 报名审核队列列表：`{id, fairId, fairTitle, companyId, companyName, status, rejectReason, createdAt}`（默认 PENDING） |
| POST | `/api/fair/admin/participations/{id}/approve` | 仅 PENDING → APPROVED（否则 42005）；reviewed_by=uid；通知报名 HR（`applied_by`）：`type="FAIR_AUDIT"`, title `参展报名通过`, content `《<fairTitle>》参展报名已通过，可关联在招职位`；返回记录 |
| POST | `/api/fair/admin/participations/{id}/reject` | body `{reason*}`；仅 PENDING → REJECTED + reject_reason（否则 42005）；通知 HR：`type="FAIR_AUDIT"`, title `参展报名被驳回`, content `《<fairTitle>》参展报名被驳回：<reason>`；返回记录 |

---

## 2. analytics-service（8108）`/api/analytics`（只读统计 + AI 洞察）

- 迁移 `V1__init.sql`：`CREATE SCHEMA IF NOT EXISTS analytics_svc;`（仅占位，Flyway 正常记录）。
- 数据来源（只读 SQL，跨 schema）：`user_svc.users`、`company_svc.companies`、`job_svc.jobs`、`job_svc.job_reviews`、`application_svc.applications`、`application_svc.interview_invites`、`application_svc.offers`、`hub_svc.hub_tasks`。异常降级：单表查询失败该段返回空/0 并记日志，不整体 500（可返回 60003 若数据源不可用——二选一并说明）。
- HR 归属：`GET /api/company/companies/mine`（转发 HR Authorization）取 companyId；无公司 → 返回全 0 指标（不报错）。

| 方法 | 路径 | 权限 | 说明 |
| --- | --- | --- | --- |
| GET | `/api/analytics/hr/dashboard` | HR | 返回 `{jobs:{total,published,reviewing,paused,offline}, applications:{total,statusCounts:{STATUS:count},matchDone,avgMatchScore}, interviews:{total,completed,reportReady}, offers:{total,accepted,declined,expired,sent}, trend:[{date:"YYYY-MM-DD", applications:n}]（近 7 天，含今天，缺失日补 0）, conversion:{applyToInterviewRate(0-100 保留1位), interviewToOfferRate}}`；全部按本企业 companyId 过滤（jobs.company_id / applications.company_id / interview_invites.company_id / offers.company_id）；avgMatchScore 取 match_status='DONE' 的平均分（无则 null） |
| POST | `/api/analytics/hr/insight` | HR | 取 hr/dashboard 同口径统计数据，调 AI `POST /api/ai/analysis/insight` body `{scope:"HR", stats:<dashboard 数据>}` → 转发 `{summary, highlights, suggestions}`；AI 失败 50001/60003 |
| GET | `/api/analytics/admin/dashboard` | ADMIN | `{users:{seekers,hrs,admins}, companies:{total,approved,reviewing,rejected}, jobs:{total,published,reviewing,paused,offline}, applications:{total,statusCounts}, interviews:{total,completed}, offers:{total,accepted,declined,expired,sent}, hub:{done,failed,running,pending,failRate(percent)}, trend:[{date, applications, jobs}]（近 7 天）}` |
| POST | `/api/analytics/admin/insight` | ADMIN | 调 AI `POST /api/ai/analysis/insight` body `{scope:"PLATFORM", stats:<admin dashboard>}` → `{summary, highlights, suggestions}` |

---

## 3. job-service 增量（举报与处置）

迁移 `V3__reports.sql`：
```sql
CREATE TABLE IF NOT EXISTS job_svc.reports (
  id BIGSERIAL PRIMARY KEY,
  job_id BIGINT NOT NULL,
  job_title VARCHAR(200),
  reporter_user_id BIGINT NOT NULL,
  reason VARCHAR(100) NOT NULL,
  detail TEXT,
  status VARCHAR(20) NOT NULL DEFAULT 'PENDING',   -- PENDING / RESOLVED / DISMISSED
  handled_by BIGINT, handle_note TEXT, handled_at TIMESTAMPTZ,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_reports_status ON job_svc.reports (status, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_reports_job ON job_svc.reports (job_id);
```

| 方法 | 路径 | 权限 | 说明 |
| --- | --- | --- | --- |
| POST | `/api/job/jobs/{id}/report` | 登录（任意角色） | body `{reason*, detail?}`（reason 1–100 字）；职位不存在 40010；写 `reports`（job_id、job_title、reporter_user_id=uid、reason、detail、PENDING）；返回 `{id, jobId, status:"PENDING"}`。同用户同职位已有 PENDING 举报则直接返回已有（幂等） |
| GET | `/api/job/admin/reports?status=PENDING&page=&pageSize=` | ADMIN | 列表（created_at DESC）：`PageResult<{id, jobId, jobTitle, reporterUserId, reason, detail, status, createdAt, handledBy, handleNote, handledAt}>` |
| POST | `/api/job/admin/reports/{id}/handle` | ADMIN | body `{action:"RESOLVE"|"DISMISS", offlineJob?: boolean, note?}`；不存在 40060；非 PENDING → 40061；`RESOLVE`：置 `RESOLVED`、handled_*；若 `offlineJob===true` 且职位为 `PUBLISHED/PAUSED` → 执行下架逻辑（置 OFFLINE、ES 移除、通知 HR `JOB_REVIEW`「职位已被平台下架」）；`DISMISS`：置 `DISMISSED`；返回 report |

---

## 4. user-service 增量（管理端用户管理 ADM-USR-01）

| 方法 | 路径 | 权限 | 说明 |
| --- | --- | --- | --- |
| GET | `/api/user/admin/users?role=&keyword=&status=&page=&pageSize=` | ADMIN | 分页列表（created_at DESC）：`PageResult<{id, phone, nickname, avatarUrl, role, status, createdAt}>`（**不含 password_hash**）；keyword 对 phone/nickname ILIKE；role/status 精确过滤；参数非法 10002 |
| POST | `/api/user/admin/users/{id}/status` | ADMIN | body `{status:"ACTIVE"|"DISABLED"}`；用户不存在 21001；目标 role=ADMIN → 20003（不可操作管理员账号）；更新并返回用户 DTO |

（登录接口已校验 `status != ACTIVE → 20005 ACCOUNT_DISABLED`，禁用后立即生效。）

---

## 5. AI 服务 M3（8200，真实 DeepSeek）

| 编号 | 方法/路径 | 请求 body | 响应 data |
| --- | --- | --- | --- |
| AI-QA-01/02 | POST `/api/ai/qa/chat` | `{messages: [{role:"user"|"assistant", content}], context?: {page?: string, resume?: object, job?: object}}`（messages 非空、最后一条 role=user、总条数 ≤ 20、单条 ≤ 2000 字，否则 422） | `{reply: string, suggestions?: [string]}`；求职助手多轮对话（简历优化/职位解读/面试准备/平台使用）；结合 context（可选简历/职位摘要）；**安全边界**：不输出违法/歧视内容，不承诺录用结果，不索要密码等敏感凭证；越界问题礼貌拒绝并引导；用 pydantic 校验返回 JSON |
| AI-ANL-01 | POST `/api/ai/analysis/insight` | `{scope: "HR"|"PLATFORM", stats: object}` | `{summary: string, highlights: [string], suggestions: [string]}`；中文、简洁可执行；基于 stats 中的真实数字（不得编造 stats 中没有的指标）；highlights 2–5 条、suggestions 2–5 条；pydantic 校验 |

- 提示词放 `app/prompts/qa.py`、`app/prompts/analysis.py`（v1）；沿用 `services/llm.py`（超时/重试/JSON 校验/脱敏日志/防注入）；错误 504/502/422 同 M1/M2。
- 原 `/api/ai/qa/chat` 的 501 占位替换为真实实现；`/api/ai/analysis/insight` 同理；其余未实现接口（`/api/ai/kg/*`、`/api/ai/matching/embed|recommend`、`/api/ai/voice/tts`）在 M3 时保持 501（后续进展：`kg/*` 于 M4 实现，`voice/tts` 于 D21 实现，仅 `matching/embed|recommend` 仍为 501）。
- `.env.example` / `ai-service/README.md` 同步（无新环境变量必需）。

---

## 6. 前端 M3 页面

全局：沿用已有 request/ApiError/状态映射/时间格式；不写死假数据；错误 toast；`server.open=false`；构建只跑自己 app：`pnpm --filter hr-web build` / `h5-web` / `admin-web`。

### 6.1 h5-web
1. **`/h5/assistant` 求职助手（替换占位）**：聊天 UI（顶部标题「求职助手」；消息气泡：user 右侧 / assistant 左侧；欢迎语 + 3 个快捷问题 chips 如「如何优化我的简历？」「帮我准备面试」「这个平台怎么投递？」）；输入框 + 发送（loading、空禁止、Enter 发送）；调用 `POST /api/ai/qa/chat`（`messages` 携带全部历史 user/assistant；`context:{page:'assistant'}`）；返回 `reply` 追加为 assistant 消息，若有 `suggestions` 作为快捷 chips 显示；错误（网络/504）在对话中提示并允许重试；「清空会话」按钮；会话消息持久化到 localStorage（key `zpy_qa_messages_v1`，刷新后恢复；最多保留最近 40 条）；会话中最多带最近 20 条到接口（与后端限制一致，超出截断最早的）；清理空态。
2. **招聘会**：新增路由 `/h5/fairs` 与 `/h5/fairs/:id`；在 `/h5` 首页增加「招聘会」入口（卡片/金刚区按钮，跳 `/h5/fairs`）。
   - `/h5/fairs`：`GET /api/fair/fairs?page=&pageSize=10` 列表（title、type 标签：CAMPUS 校园招聘会 / SOCIAL 社会招聘会、时间 startAt~endAt、location 或线上、companyCount 家参展企业、description 摘要）；分页加载更多；空态。
   - `/h5/fairs/:id`：`GET /api/fair/fairs/{id}`：招聘会信息（标题/类型/时间/地点或线上链接/简介）、参展企业（companies 标签）、招聘职位列表（jobs 用 JobCard 样式或复用组件，点击进 `/h5/jobs/:id`）；加载失败（42001）空态+返回。
3. **举报职位**：`/h5/jobs/:id` 详情页增加「举报」文字按钮（放在职位标题区/底部次要位置）：点击弹 dialog（van-dialog/弹层）：举报原因单选（如「虚假职位」「薪资不实」「涉嫌传销/诈骗」「歧视性内容」「其他」）+ 补充说明 textarea（可选）→ 提交 `POST /api/job/jobs/{id}/report {reason, detail}` → 成功 toast「举报已提交，平台将尽快核实」；未登录不显示（页面本身需登录）。

### 6.2 hr-web
1. **`/fairs` 招聘会（替换占位）**：Tab 1「招聘会」：`GET /api/fair/fairs?page=&pageSize=10` 卡片列表（标题、类型标签、时间、地点/线上、参展企业数）→ 点击查看详情（页内抽屉或路由内切换）：`GET /api/fair/fairs/{id}/my-fair` 展示招聘会信息 + 本企业报名状态：
   - participation 为 null → 「报名参展」按钮（`POST /api/fair/fairs/{id}/apply`；成功提示已提交，等待平台审核；错误 30001/40012 展示 message）；
   - participation.status=PENDING → 标签「报名审核中」；
   - REJECTED → 标签 + rejectReason + 「重新报名」（若后端允许：apply 在 REJECTED 时——契约中 apply 对已存在记录返回 42004；因此 REJECTED 不显示重试或提示联系平台；以契约 42004 为准：仅在 null 时显示报名按钮）；
   - APPROVED → 「关联职位」区域：列出已关联职位（participation.jobs：title+status 标签+解除按钮 `DELETE /api/fair/fairs/{fairId}/jobs/{jobId}`）；下拉/弹窗从 `GET /api/job/jobs/mine?status=PUBLISHED&pageSize=100` 选择未关联职位 → `POST /api/fair/fairs/{fairId}/jobs {jobId}` → 刷新。
   Tab 2「我的报名」：「`GET /api/fair/my-fairs?page=&pageSize=10`」表格：招聘会标题、类型、时间、报名状态（PENDING 审核中 / APPROVED 已通过 / REJECTED 已驳回）、驳回原因。
2. **`/analytics` 招聘数据（替换占位）**：`GET /api/analytics/hr/dashboard`：指标卡片（职位总数/招聘中、投递总数、平均匹配分、Offer 数、已入职 ACCEPTED 数、面试完成数）；投递状态分布（statusCounts 列表+占比条，纯 CSS）；近 7 天投递趋势（简单柱状/列表）；转化率（applyToInterviewRate、interviewToOfferRate）；「生成 AI 招聘分析」按钮 → `POST /api/analytics/hr/insight`（loading）→ 展示 summary、highlights、suggestions；加载/错误/空态；刷新按钮。可把 `/dashboard` 的简版指标保留不动。
3. `/dashboard`：可加一个「查看完整数据」链接到 `/analytics`（可选）。

### 6.3 admin-web
1. **`/admin/fairs` 招聘会管理（替换占位）**：两个 Tab：
   - Tab「招聘会」：`GET /api/fair/admin/fairs?status=&page=&pageSize=10` 表格（标题、类型、时间、状态标签 DRAFT 草稿/PUBLISHED 已发布/OFFLINE 已下线、参展企业数）；操作：编辑、发布（DRAFT→`/publish`）、下线（PUBLISHED→`/offline`）；「新建招聘会」按钮 → 弹窗表单（title*、type 下拉 CAMPUS 校园/SOCIAL 社会、startAt*/endAt* datetime、location、onlineUrl、description、coverUrl）→ `POST /api/fair/admin/fairs` / 编辑 `PUT .../{id}`；发布/下线后刷新。
   - Tab「参展报名审核」：`GET /api/fair/admin/participations?status=PENDING&page=&pageSize=10`（可切 全部/待审核/已通过/已驳回）表格：招聘会标题、企业名称、报名时间、状态；操作「通过」（confirm → `POST .../approve`）、「驳回」（弹窗 reason* → `POST .../reject`）；刷新。
2. **`/admin/reports` 举报处理（替换占位）**：`GET /api/job/admin/reports?status=PENDING&page=&pageSize=10`（Tab：待处理 PENDING / 已处理（RESOLVED/DISMISSED 分开展示或全部处理：后端按 status 参数过滤，传 PENDING/RESOLVED/DISMISSED））；表格：职位标题（jobTitle、jobId）、举报原因、补充说明、举报时间、状态；操作：「处置」弹窗：单选框（下架该职位并标记已处理 / 仅标记已处理 / 忽略举报）+ 处理备注 textarea → `POST /api/job/admin/reports/{id}/handle {action, offlineJob, note}`（下架/标记已处理 → action=RESOLVE；忽略 → action=DISMISS）→ 刷新并提示；已处理记录显示 handleNote/handledAt。
3. **`/admin/users` 用户管理（替换占位）**：`GET /api/user/admin/users?role=&keyword=&status=&page=&pageSize=10`：筛选（角色 全部/SEEKER/HR/ADMIN、状态 全部/ACTIVE/DISABLED、关键词）；表格：手机号、昵称、角色标签、状态标签、注册时间；操作：「禁用」（confirm → `POST /api/user/admin/users/{id}/status {status:"DISABLED"}`）/「启用」（→ ACTIVE）；role=ADMIN 行不显示操作按钮；错误（20003）toast；分页。
4. **`/admin/analytics` 数据分析（替换占位）与 `/admin/dashboard` 数据总览**：`GET /api/analytics/admin/dashboard`：总览卡片（用户数 seekers/hrs/admins、企业数 total/approved、职位 total/published、投递 total、面试完成、Offer accepted、中枢任务 done/failed/failRate）；状态分布与近 7 天趋势（CSS 条/表格即可）；「AI 运营分析」按钮 → `POST /api/analytics/admin/insight` 展示 summary/highlights/suggestions。`/admin/dashboard` 可用同一接口渲染精简版核心指标卡片（用户/企业/职位/投递/Offer）+ 快捷入口。
5. 保留 `/admin/logs`、`/admin/roles`、`/admin/settings` 占位（M4）。

---

## 7. 分工边界（文件归属）

| 代理 | 可改范围 |
| --- | --- |
| M3-FAIR | `backend/zpy-fair-service/**` |
| M3-ANA | `backend/zpy-analytics-service/**` |
| M3-JOB | `backend/zpy-job-service/**`（举报增量 + V3 迁移 + 新测试） |
| M3-USER | `backend/zpy-user-service/**`（admin 用户管理增量 + 新测试） |
| M3-AI | `ai-service/**`（qa/chat + analysis/insight） |
| M3-FA | `frontend/apps/hr-web/**`（招聘会 + 数据看板） |
| M3-FB | `frontend/apps/h5-web/**`（求职助手 + 招聘会 + 举报） |
| M3-FC | `frontend/apps/admin-web/**`（招聘会管理 + 举报处理 + 用户管理 + 数据分析/总览） |

- 都**不要 git add/commit**；不要改 docs/、其他模块；新错误码只用 §0.1 已登记编码。
- 后端只构建自己模块：`$MVN -q -pl <module> -DskipTests package` 与 `test`（别跑全量 reactor，多个后端代理并行）。
- 并行避让：backend 验证时各用各的服务端口即可（fair 8106、analytics 8108、job 8103、user 8101）；如需依赖服务请按契约 env URL 启动（company 8102、job 8103、AI 8200、gateway 18080 等——若被其他代理占用，用 `--server.port=` 换端口并通过 env 指向）。
- 验证后 `taskkill //PID <pid> //F` 清理进程。
