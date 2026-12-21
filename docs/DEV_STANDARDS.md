# 智聘云图 · 开发规范与约束（DEV_STANDARDS）

| 项目 | 内容 |
| --- | --- |
| 文档版本 | v0.1（初版，待批准） |
| 更新日期 | 2026-12-20 |
| 依据 | [docs/PRD.md](PRD.md) v0.6（决策 D1–D18） |
| 适用范围 | `backend/`、`ai-service/`、`frontend/`、`deploy/` 全部代码、配置与文档 |
| 生效条件 | 用户点头开工后生效；与 PRD 冲突时以 PRD 为准（PRD 定「做什么」，本文件定「怎么做」） |

**修订记录**

| 版本 | 日期 | 说明 |
| --- | --- | --- |
| v0.1 | 2026-12-20 | 初版：技术栈基线、仓库结构、编码/接口/数据/消息/前端/AI 规范、安全红线、质量门禁清单 |

---

## 1. 技术栈基线

### 1.1 已锁定（来自 PRD 架构图 + 决策）

| 层/项 | 技术 | 版本（基准） | 依据 |
| --- | --- | --- | --- |
| 运行时 | JDK | 17（本机 `E:\Develop\JDK17`；21 可用但统一 17） | D18 |
| 构建 | Maven | 3.9.9（项目内建议加 Maven Wrapper） | D18 |
| 后端框架 | Spring Boot | 3.5.x（当前 3.5.16） | D18 |
| 微服务体系 | Spring Cloud + Spring Cloud Alibaba | 2025.0.x + 2025.0.0.0 | D18 |
| API 网关 | Spring Cloud Gateway（WebFlux） | 随 Spring Cloud | 架构图 + D18 |
| 注册/配置中心 | Nacos | 2.4.x（server 镜像 `v2.4.3`） | 架构图 + D18 |
| 服务间调用 | OpenFeign / RestClient + Spring Cloud LoadBalancer（同步）；Kafka（异步） | — | D18 |
| AI 服务 | Python + FastAPI + uvicorn + pydantic-settings + openai SDK + neo4j driver | Python 3.13 | 架构图 |
| AI 编排 | LangChain / LangGraph、多智能体、工具调用 | 按需引入 | 架构图 |
| 大模型 | DeepSeek API（LLM 与全家桶工具 API 共用一套 Key） | `deepseek-chat`（可配） | D4 |
| 语音 | 工具 API：`{DEEPSEEK_BASE_URL}/v1/tools/asr`（multipart `file`）、`/v1/tools/tts`（JSON，音频流），复用 `DEEPSEEK_API_KEY`，**不自建模型** | 无独立模型名（D21） | D1 / D21 |
| 前端 | Vue3（PC：招聘端/管理端；H5：应聘端），Node 24 + pnpm 12 | — | 架构图 + D16 仅中文 |
| 关系型数据库 | PostgreSQL | 16 | D2 |
| 缓存/会话/任务 | Redis | 7 | 架构图 |
| 文档库 | MongoDB | 7 | 架构图 |
| 全文检索 | Elasticsearch | 8.15.x | 架构图 |
| 向量数据库 | Milvus | 2.4.x（+ etcd + S3 对象存储） | D3 |
| 图数据库 | Neo4j | 5.26 community | D17 |
| 对象存储 | S3 兼容对象存储（本地 RustFS 容器替代 MinIO——其官方社区镜像已不可拉取，S3 协议不变，生产可换 MinIO / OSS） | RustFS | 架构图 |
| 消息队列 | Kafka（KRaft 单节点开发）；RabbitMQ 备选暂不启用 | Kafka 3.8.0 | 架构图 + 流程图 |

### 1.2 实施建议（未锁定，开工时一并确认）

- 前端：Vite + TypeScript + Pinia + Vue Router；PC 端 UI = Element Plus，H5 端 UI = Vant。
- 后端：springdoc-openapi 生成接口文档；Flyway 管理迁移；spring-boot-starter-validation 做参数校验。
- 测试：JUnit 5 + Mockito（后端）、pytest（AI 服务）、Vitest（前端，可选）。

### 1.3 依赖与外部服务约束

- 新增第三方依赖须说明：用途、许可证（Apache-2.0 / MIT / BSD 等宽松许可）、维护活跃度、是否有体积/性能风险。
- **不引入任何额外计费服务或付费依赖**（用户红线）；只用已确认的 DeepSeek API Key 与本地/免费工具。
- 版本统一管理：后端进父 POM `dependencyManagement`；AI 服务 `requirements.txt` 锁定；前端在 workspace 内统一版本。
- 不做「框架套娃」：M0 阶段不提前引入 JPA/JDBC/MyBatis、消息中间件客户端等尚未使用的依赖。

---

## 2. 仓库与目录结构（开工后创建）

```text
ZhiPinYunTu/
├─ docs/
│  ├─ PRD.md                    产品需求文档（v0.6）
│  ├─ DEV_STANDARDS.md          本文件
│  └─ error-codes.md            错误码登记表（开工建立，见 §4.2）
├─ deploy/
│  ├─ docker-compose.yml        本地中间件编排（PG/Redis/Mongo/ES/对象存储/Milvus/Neo4j/Kafka/Nacos）
│  └─ .env.example              端口密码占位（.env 不入库）
├─ backend/                     Maven 多模块，groupId: com.zhipinyuntu
│  ├─ pom.xml                   父 POM（统一版本）
│  ├─ zpy-common/               统一 Result、ErrorCode、BizException、GlobalExceptionHandler
│  ├─ zpy-gateway/              Spring Cloud Gateway        :18080
│  ├─ zpy-user-service/         用户服务                    :8101
│  ├─ zpy-company-service/      企业服务                    :8102
│  ├─ zpy-job-service/          职位服务                    :8103
│  ├─ zpy-resume-service/       简历服务                    :8104
│  ├─ zpy-application-service/  投递服务                    :8105
│  ├─ zpy-fair-service/         招聘会服务                  :8106
│  ├─ zpy-notify-service/       通知服务                    :8107
│  ├─ zpy-analytics-service/    数据服务                    :8108
│  └─ zpy-hub-service/          智能调度中枢                :8109
├─ ai-service/                  Python FastAPI             :8200
│  ├─ app/{main.py, core/, routers/, schemas/, services/, prompts/}
│  ├─ tests/
│  ├─ requirements.txt / requirements.lock
│  └─ .env.example
└─ frontend/                    pnpm workspace（Node 24）
   ├─ apps/hr-web/              招聘端 PC   dev :5173
   ├─ apps/h5-web/              应聘端 H5   dev :5174
   ├─ apps/admin-web/           管理端 PC   dev :5175
   └─ packages/shared/          @zpy/shared：请求封装、公共类型
```

### 2.1 端口总表

| 类别 | 端口 |
| --- | --- |
| 中间件 | PostgreSQL 5432 · Redis 6379 · MongoDB 27017 · Elasticsearch 9200 · 对象存储 RustFS 9000（控制台 9001）· Milvus 19530（指标 9091）· Neo4j 7474（浏览器）/ 7687（Bolt）· Kafka 9092 · Nacos 8848（控制台）/ 9848 |
| 后端 | Gateway 18080 · 用户 8101 · 企业 8102 · 职位 8103 · 简历 8104 · 投递 8105 · 招聘会 8106 · 通知 8107 · 数据 8108 · 中枢 8109 |
| AI 服务 | 8200 |
| 前端 dev | 5173（hr-web）· 5174（h5-web）· 5175（admin-web）；`/api` 代理到 18080 |

> 网关默认端口定为 18080（非 8080）：本机 8080 常被 Steam webhelper 占用；可用 `SERVER_PORT` 覆盖。
> 端口被占用时先查明占用进程，禁止擅自改默认端口；必须改时同步更新本表与 README。

---

## 3. Git / 提交规范

1. **分支**：`main` 保持随时可构建；任务在 `feat/<scope>`、`fix/<scope>`、`chore/<scope>` 分支上做（scope 用模块 code 小写：`job`、`resume`、`ai`、`hub`、`hr-web`、`deploy` 等）。
2. **提交信息**：中文 Conventional Commits：`<type>(<scope>): <一句话说明>`。
   - 正确示例：`feat(job): AI 生成职位描述与岗位画像（HR-JOB-02）`
   - 正确示例：`fix(application): 修复并发接受 Offer 覆盖终态问题（D9）`
   - 错误示例：`update`、`修改一下`、`WIP`
   - type：feat / fix / refactor / docs / test / chore / build / style / perf
3. **小步提交**：一个子任务（能在本地验证）完成即提交；不把半成品提交进 `main`。
4. **提交前必须**：受影响模块本地构建通过（见 §10 清单）；涉及业务逻辑的改动带测试。
5. **严禁入库**：`.env`、真实 API Key、`target/`、`node_modules/`、`.venv/`、`dist/`、日志、本地数据卷、IDE 配置。
6. **add 方式**：按文件/目录显式 `git add`，不用 `git add -A`（防密钥/杂物混入）；提交前 `git status` 复核。
7. 不 force push、不改写已推送历史；不跳过钩子。
8. **阶段性提交并推送**：每个阶段性子任务（构建/测试绿）完成即 commit 并 push 到 `origin`（GitHub `Y1X1n/ZhiPinYunTu`，`main`）；不要长时间只改不推。

---

## 4. 后端（Java / Spring Cloud）规范

### 4.1 工程与分层

- 包根：`com.zhipinyuntu.<domain>`（`user`、`company`、`job`、`resume`、`application`、`fair`、`notify`、`analytics`、`hub`、`gateway`、`common`）。
- 分层：`controller`（参数校验 + 编排）→ `service`（业务逻辑 + 事务）→ `repository/mapper`（数据访问）；`domain`（实体/聚合）、`dto`（请求/响应）、`event`（Kafka 消息体）、`config`。
- DTO 与持久化实体分离，不直接返回实体；分页统一 `PageQuery { page, pageSize }` / `PageResult<T> { total, page, pageSize, items }`。
- 不写「空壳服务」冒充完成：未实现的接口返回已登记错误码或 501，不返回编造数据。

### 4.2 统一响应体与错误码

成功：

```json
{ "code": 0, "message": "ok", "data": { }, "traceId": "9f2a..." }
```

失败：

```json
{ "code": 40001, "message": "您已投递过该职位", "data": null, "traceId": "9f2a..." }
```

错误码分段（5 位整型，必须登记到 `docs/error-codes.md`，**禁止裸抛 Error 变成 500**）：

| 段 | 含义 | 示例 |
| --- | --- | --- |
| 0 | 成功 | 0 |
| 10xxx | 通用 / 参数校验 / 请求错误 | 10001 必填参数缺失；10002 参数格式错误 |
| 20xxx | 认证 / 鉴权 / 会话 | 20001 未登录或 Token 失效；20003 无权限访问 |
| 30xxx | 企业 / 入驻 / 审核 | 30001 企业未认证不可发布职位；30002 认证审核中不可重提 |
| 40xxx | 职位 / 投递 / 面试 / Offer / 状态机 | 40001 重复投递；40002 职位已下线；40003 非法状态流转；40004 并发冲突请重试 |
| 50xxx | AI 服务 / 外部模型 / 语音 | 50001 模型调用超时；50002 语音识别失败；50003 评分生成中 |
| 60xxx | 文件 / 存储 / 限流 / 系统 | 60001 文件类型不支持；60002 触发限流；60003 服务暂不可用 |
| 41xxx | 简历（P1 分段，M1 启用） | 41001 简历不存在；41003 简历诊断失败；41004 简历解析失败 |
| 21xxx | 用户管理（M3 启用） | 21001 用户不存在 |
| 42xxx | 招聘会（M3 启用） | 42001 招聘会不存在；42003 请先报名参展并通过审核 |

- 后端统一 `BizException(ErrorCode)` + `@RestControllerAdvice` 全局异常处理；未知异常映射 `60999 系统繁忙`，堆栈只进日志不进响应。
- 错误码/提示文案变更需同步更新 `docs/error-codes.md`。

### 4.3 API 设计约定

- 路径：`/api/<domain>/<资源复数>`；子资源/动作：`/api/application/applications/{id}/withdraw`。
- 方法语义：GET 查询、POST 创建或动作、PUT/PATCH 更新、DELETE 删除；查询接口不得产生副作用。
- 字段：JSON `camelCase`；时间 ISO-8601 带时区（`2026-12-20T10:00:00+08:00`，服务端生成）；薪资用整数（元/月，`salaryMin`/`salaryMax`）；枚举用大写英文常量（`PUBLISHED`）。
- 分页：`page` 从 1 起，`pageSize` 默认 20、最大 100。
- 鉴权：除注册/登录/公开搜索外全部需要 `Authorization: Bearer <JWT>`；网关统一校验 + 下游服务二次校验角色与资源归属（求职者=本人；HR=本企业；管理端=RBAC）。
- 幂等：投递、Offer 回应、面试作答提交、审核动作等写操作必须有幂等保护或状态机守卫，重复提交不得产生重复数据。
- 文档：接口用 springdoc-openapi 暴露；每个接口/控制器注释引用 PRD 需求编号（如 `HR-JOB-02`）。

### 4.4 数据库（PostgreSQL）规范

- 标识符 `snake_case`；主键 `id BIGSERIAL`；每张表含 `created_at`、`updated_at`（`timestamptz`）；需要软删时加 `deleted_at`。
- 结构变更只通过 Flyway 迁移脚本：`src/main/resources/db/migration/V<序号>__<描述>.sql`；已发布脚本只增不改；禁止运行期手改表。
- 状态字段用 `VARCHAR` + 枚举常量（禁止魔法数字）；唯一约束必须落库（如投递防重 `UNIQUE(job_id, resume_id)`）；按查询路径建索引。
- PII（手机号等）加密/脱敏存储与展示；日志不落明文。
- 事务在 `service` 层；跨服务一致性走「本地事务 + 事件」；异步结果回传不得覆盖人工终态。

### 4.5 状态机与并发（业务红线）

- 投递 / 面试邀约 / Offer 只能按 PRD 第 6 章状态机流转；非法流转返回 `40003` 并写日志，不得静默跳过。
- 状态更新用 `version` 乐观锁或 `WHERE status = :expected` CAS；并发冲突返回 `40004`。
- Kafka 消费幂等：以 `eventId` 去重（Redis SETNX 或去重表，TTL 覆盖业务窗口）。
- 所有关键状态变更追加写入时间线/操作日志（操作者、触发来源、前后值、时间）；审核日志只追加不可改。
- 异步回传必须带业务 id + 校验当前状态后再写入（迟到的评分不得覆盖终态）。

### 4.6 网关与服务通信

- 所有外部流量经网关（18080），业务服务端口不对外暴露（本地仅绑定 loopback / 内网）。
- 鉴权双层校验：网关对带 `Authorization` 的请求先验签（无效直接 401），无 `Authorization` 的请求透传给下游，由下游 `@PublicApi` / `AuthInterceptor` 做最终鉴权。
- 服务间内部接口：方法或类标注 `@InternalApi`，要求请求头 `X-Internal-Token` 等于 `${INTERNAL_TOKEN:zpy-internal-dev-token}`，否则 20003；此类接口不经网关对外暴露（仅内网/本地直连）。
- 服务间 HTTP（本地开发）：下游地址通过环境变量配置（如 `ZPY_COMPANY_SERVICE_URL`、`ZPY_JOB_SERVICE_URL`、`ZPY_RESUME_SERVICE_URL`、`ZPY_APPLICATION_SERVICE_URL`、`AI_SERVICE_URL`，默认 `http://127.0.0.1:<port>`），不硬编码进业务代码；集群部署时再切换为 Nacos 服务名。调用方需转发调用者 `Authorization` 时按各接口契约执行。
- 网关职责：路由、JWT 校验、限流（Redis RequestRateLimiter 或 Sentinel）、熔断、CORS 统一配置；下游二次鉴权。
- 服务间同步：OpenFeign（显式超时 + fallback）或 RestClient + LoadBalancer；**禁止硬编码 URL**，用 Nacos 注册名 `zpy-<domain>-service`。
- 异步：核心事件发 Kafka（见 §6.3）；**禁止同步串联多个 AI 调用**；交互式调用直连 AI 服务且必须有超时。
- Nacos：配置按环境（namespace/group）隔离；本地可 `NACOS_ENABLED=false` 启动；所有环境相关值通过环境变量注入，禁止硬编码 IP/密码/Key。

### 4.7 后端测试

- JUnit 5 + Mockito；以下逻辑必须有单测：状态机流转、越权归属校验、幂等/防重、错误码分支、AI 结果回写守卫。
- 核心业务模块行覆盖率目标 ≥ 60%（逐步提高，不为了数字写无断言测试）。
- **不弱化/删除断言凑绿**；单元测试可用 fixture，验收必须真实调用（不用 mock 充数）。

---

## 5. AI 服务（Python / FastAPI）规范

### 5.1 结构

```text
ai-service/app/
├─ main.py              FastAPI 装配、CORS（仅本地开发开启）、各 router 注册、GET /healthz
├─ core/config.py       pydantic-settings 读环境变量（DEEPSEEK_*、NEO4J_* 等）
├─ routers/             按能力拆分：resume / matching / kg / interview / voice / qa / analysis / compliance
├─ schemas/             pydantic 请求/响应模型（含结构化输出校验模型）
├─ services/            llm.py（DeepSeek 封装）、tools.py（ASR/TTS 适配）、embedding、milvus、neo4j、prompts
└─ prompts/             提示词模板（版本化）
```

### 5.2 接口约定

- 路由前缀 `/api/ai/...`，与 PRD 7.5 需求编号一一对应（AI-PRS / AI-MTC / AI-KG / AI-INT / AI-VOC / AI-QA / AI-ANL / AI-CRC）。
- 未实现接口返回 HTTP 501：`{"code":"NOT_IMPLEMENTED","message":"M1 待实现","requirement":"AI-MTC-02"}`；**绝不返回编造的解析/评分结果**。
- 错误体：`{"code":"AI_TIMEOUT","message":"...","requirement":"...","traceId":"..."}`；错误类别与后端 50xxx 错误码对齐（由中枢/业务服务映射）。
- 所有接口接受并回传 `traceId`，用于跨服务链路追踪。

### 5.3 外部依赖（DeepSeek）调用约定

- 所有 LLM 与 ASR/TTS 调用必须经 `services/` 统一封装；Key 只来自环境变量 `DEEPSEEK_API_KEY`（D4），不落库、不写日志。
- 统一实现：连接/读取超时、有限重试（指数退避）、熔断/降级、调用日志（traceId、模型、token 用量、耗时、结果状态）。
- 结构化输出（匹配评分/出题/评分/解析）必须用 pydantic 模型校验；校验失败重试后降级，不写入半成品。
- ASR/TTS 失败重试后提示改用文字作答，不中断面试（NFR-09）。
- 提示词模板集中管理、带版本号；AI 产物落库记录「模型 + 提示词版本 + 输入引用（简历快照/职位版本）」。
- 防提示词注入：用户文本只作为数据，不作为指令拼接；评估/出题不得含性别、民族、婚育等歧视性维度（NFR-10）。

### 5.4 数据与一致性

- AI 服务不直接改写业务终态；结果经中枢/业务服务校验状态机后回写（PRD 6.6）。
- Milvus / Neo4j 以业务库为唯一事实来源，可全量重建（PRD 9.3）；不把向量/图谱当主数据。
- pytest 单测 + 外部调用打桩；验收必须真实调用 DeepSeek API（如实标注是否因 Key 缺失未完成）。

---

## 6. 数据层与消息约定

### 6.1 存储分工（PRD 9.2 摘要）

| 存储 | 存什么 | 原则 |
| --- | --- | --- |
| PostgreSQL | 用户、企业、职位、投递、邀约、Offer、通知、审核、招聘会、任务 | 唯一事实来源；强一致业务数据 |
| Redis | 会话、热点缓存、未读数、热词、短任务状态、限流计数 | 全部设 TTL；可随时丢失重建 |
| MongoDB | 简历文档、诊断记录、面试问答与报告、JD/画像 JSON | 文档型自由结构，不做强事务 |
| Elasticsearch | 职位/简历全文检索 | 只读搜索副本，可重建 |
| Milvus | 简历向量、岗位画像向量 | 只读向量索引，可全量重建 |
| Neo4j | 技能/人才/职位关系图谱（P1） | 可全量重建 |
| 对象存储（RustFS，S3 兼容） | 企业资质、附件简历、头像、封面、面试录音 | 仅业务库存 key，访问用签名 URL |

### 6.2 Redis 规范

- Key：`zpy:<domain>:<type>:<id>`，如 `zpy:user:session:<userId>`、`zpy:job:hot`、`zpy:notify:unread:<userId>`、`zpy:limit:login:<phone>`。
- 所有 key 必须设 TTL（会话按登录策略、缓存按数据时效、限流按窗口）；禁止无 TTL 的裸 key（除明确文档化的持久指标）。

### 6.3 Kafka 规范

- Topic：`zpy.<domain>.<event>`（小写点分）。示例：`zpy.application.submitted`、`zpy.interview.confirmed`、`zpy.interview.answered`、`zpy.hub.task-dispatched`、`zpy.hub.task-result`、`zpy.notify.event`。
- M1/M2 实际使用：`zpy.application.submitted`（application→hub 匹配评估）、`zpy.notify.event`（各服务→notify 站内信）、`zpy.interview.confirmed`（application→hub 出题）、`zpy.interview.completed`（application→hub 评分/报告）；消费组 `zpy-hub`、`zpy-notify`；详见 docs/M1_CONTRACTS.md / docs/M2_CONTRACTS.md。
- 消息信封：`{ "eventId": "...", "eventType": "application.submitted", "occurredAt": "...", "traceId": "...", "payload": { } }`。
- 生产端保证 `eventId` 唯一；消费端以 `eventId` 幂等去重。
- 失败处理：有限重试（退避）+ 死信记录（`zpy.<topic>.dlq` 或 hub_task 表）+ 告警；`AI 异步任务` 重试超阈值标记失败，可人工/定时重跑。

### 6.4 Milvus / Neo4j 命名

- Milvus collections：`vec_resume`、`vec_job_profile`；字段：业务 id、向量、Embedding 模型与版本、标量过滤字段（status / city / category 等）、updatedAt。
- Neo4j：节点 `Candidate` / `Job` / `Skill` / `Company`；关系 `HAS_SKILL` / `REQUIRES_SKILL` / `RELATED_TO` / `POSTS`；属性带 `sourceId`、`updatedAt`；技能归一规则版本化。

### 6.5 同步与重建

- 发布/修改 → 业务库落库（事务内）→ 事件/任务异步同步 ES、Redis、Milvus、Neo4j；失败重试 + 定期对账 + 可重入的全量重建脚本。
- 禁止业务请求线程里同步写多个外部索引后才返回。

---

## 7. 前端规范

- 单仓：`frontend/`（pnpm workspace）；app 只从 `@zpy/shared` 取请求封装与公共类型，不跨 app 互相 import。
- 代码：Vue3 `<script setup lang="ts">` + Composition API；`tsconfig` 开 `strict`；组件文件 PascalCase；页面放 `src/views/`，通用组件 `src/components/`；状态用 Pinia；路由表与 PRD 第 8 章一一对应（路由路径不得改，要改先改 PRD）。
- 请求：统一走 `@zpy/shared/request`（baseURL `/api`；自动注入 token；统一处理错误码与 401 跳登录）；开发代理 `/api` → `http://localhost:18080`（网关）。
- UI：PC 端 Element Plus、H5 端 Vant；H5 按 375px 设计，兼容 iOS Safari / Android Chrome / 微信内置浏览器；文案仅中文（D16）。
- 禁止：把写死假数据/假成功带进可验收页面（占位页明确「建设中」+ 需求编号）；伪造登录；提交 `node_modules/`、`dist/`；`vite.config` 开 `server.open`（**不得自动弹出浏览器窗口**）。
- 验收：`pnpm -r build` 必须通过（类型错误零容忍）；关键流程以真实联调后的 E2E 为准（PRD 12.1）。

---

## 8. 安全与合规底线（红线）

1. **密钥**：只走环境变量或本地未入库 `.env`；`.env.example` 只放占位；不写日志、不入库、不进前端包。
2. **认证**：密码 bcrypt 加盐哈希；JWT 签发/校验/过期策略统一在网关 + 用户服务；登录失败有限流与锁定策略。
3. **越权**：每个按 id 的资源操作必须校验归属（求职者=本人；HR=本企业；管理端=RBAC）；列表查询强制带归属过滤条件。
4. **输入/输出**：参数校验（Bean Validation / pydantic）；SQL 参数化；前端输出转义；上传校验类型/大小；对象存储只经签名 URL 访问。
5. **日志**：不输出手机号、密码、Token、简历正文；关键操作审计日志追加式、不可篡改。
6. **AI 合规**：向求职者明示 AI 辅助评估；AI 内容可人工修改；不得基于性别/民族/婚育等歧视性字段评分（NFR-10）。
7. **成本**：不引入额外计费服务；DeepSeek 调用记录 token 用量并做限流/配额监控。
8. **桌面礼仪**：测试/子代理/开发服务不得打开可见 GUI 窗口或抢占用户前台焦点（浏览器自动化用 headless）。

---

## 9. 需求追溯与文档维护

- PRD 需求编号（`ACC / HR-* / JS-* / ADM-* / AI-* / HUB / NTF / CHN`）是唯一追溯锚点：commit、接口 docstring、测试名、页面占位注释均引用。
- 错误码表：`docs/error-codes.md`（开工时建立）；接口清单/事件 Topic 清单随代码维护。
- 新决策按 PRD 第 14 章追加 D 编号（D19 起）；规范变更记入本文件修订记录。
- 禁止：只改代码不改文档（接口/错误码/事件/表结构变更必须同步）；在 PRD 之外私自扩功能范围。

---

## 10. 质量门禁与检查清单

### 10.1 每次提交前

- [ ] 对应 PRD 需求编号已写入 commit / 接口 / 测试
- [ ] 本地构建通过：后端 `mvn -DskipTests package`；AI 服务可启动且 `/healthz` 200（有测试则 `pytest` 通过）；前端 `pnpm -r build`
- [ ] 新增/修改接口有请求响应示例或 OpenAPI 注解；新错误码已登记 `docs/error-codes.md`
- [ ] 涉及状态流转有单测 + 状态机校验；涉及异步有幂等；涉及并发有乐观锁/守卫
- [ ] 无密钥、无 `.env`、无构建产物入库；无调试输出、无死代码
- [ ] 未弱化断言、未用 mock 结果冒充真实验收
- [ ] 文档同步（PRD / DEV_STANDARDS / 错误码 / 事件 Topic / 接口清单）

### 10.2 每个里程碑验收前

- [ ] PRD 12.1 对应 E2E 场景实际跑通并留证据（命令输出 / 响应 / 截图）
- [ ] 未完成项如实列出原因，不粉饰、不把「接口占位」说成「已完成」
- [ ] 子任务按 PRD 第 11 章 M0→M3 逐项核对

---

## 11. 环境与本地运行约束

| 项 | 说明 |
| --- | --- |
| JDK | `E:\Develop\JDK17`（统一 JDK17；`E:\Develop\JDK21` 并存但不用） |
| Maven | 3.9.9 在 `~/.m2/wrapper/dists/apache-maven-3.9.9-bin/33b4b2b4/apache-maven-3.9.9/bin/mvn`（不在 PATH；建议项目加 Maven Wrapper） |
| Python | 3.13（`E:\Develop\Python`），项目内 `.venv` |
| Node / pnpm | Node v24.x；pnpm 12.x |
| Docker | Docker CLI 29.7 + Compose v5.3；**Docker Desktop 需用户手动启动**，不自动拉起 GUI；Docker Hub 直连不通，镜像统一用 compose 的 `*_IMAGE` 变量在本地 `deploy/.env` 覆盖（本机实测 `docker.m.daocloud.io` 可用）；`quay.io`（etcd）可直连 |
| 进程卫生 | 后台进程（java/uvicorn/dev server）验证完即 kill，不留占用端口；测试不得弹可见窗口 |
| 中间件 | `deploy/docker-compose.yml`（PostgreSQL、Redis、MongoDB、ES、对象存储 RustFS、Milvus+etcd、Neo4j、Kafka、Nacos）；端口见 §2.1 |

---

## 12. 交付与汇报约定

- 每个子任务完成即「构建绿 → 提交 → 汇报」；汇报包含：改了什么、怎么验证的（真实输出）、未完成/偏差、下一步。
- 遇到阻塞（缺 Key、Docker 未启动、依赖不可达）时停下来说明，不静默降级、不造假通过。
- 中文汇报与中文提交信息；结论先行，证据附后。
