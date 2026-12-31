# 国金证券人才域契约（TALENT_CONTRACTS）v1.0（G0 冻结版）

> V2 新增五维校验、重复组分页和逐项沟通。增量字段、权限、兼容方案和复验方法见 [V2 实施与验收](guojin/V2实施与验收.md)。下文保留 G0 原始契约。

本文档是 G1–G4 多子代理并行开发的**唯一接口与字段对齐依据**。详细业务逻辑见 [PRD_GUOJIN_ADAPTATION.md](PRD_GUOJIN_ADAPTATION.md)。本文与 PRD 冲突时，字段命名与跨进程协议以本文为准（业务语义仍遵守 PRD）。

## 0. 全局硬约束与共享设施（Leader 已在 main 落地，禁止各代理修改）

### 0.1 统一响应与异常规则（极其重要，防前端误登出）

- Java 业务接口（除二进制下载/导出流外）返回 `com.zhipinyuntu.common.result.Result<T>`：
  - 成功：HTTP 200，`{"code":0,"message":"ok","data":...,"traceId":"..."}`，Controller 直接 `return Result.ok(serviceXxx());`。
  - `BizException`：由 `GlobalExceptionHandler` 转为 **HTTP 200**，body `code` = 业务码（非 0），**`data` 永远为 `null`**，详细原因和动态计数只能拼进 `message`（如 `"存在 2 个阻断问题、3 个未说明提示，暂不能提交审批"`）。前端 `ApiError` 只有 `code/httpStatus/message`，**没有 `data`**，所以前端展示失败原因统一读 `err.message`，需要最新计数时重新拉接口！
  - 未登录/Token 无效：抛 `BizException(CommonErrorCode.UNAUTHENTICATED)`（20001）或直接 401。**业务无权限/越权/非本人**一律 `throw new BizException(CommonErrorCode.FORBIDDEN)` 或 `new BizException(CommonErrorCode.FORBIDDEN, "具体原因")`（`code=20003`），**绝不能用 20001 或 `TalentErrorCode` 里自造 401 码代替越权**（否则前端会清空登录态）。
  - 参数 Bean Validation 失败自动返回 HTTP 400 `code=10001/10002`；乐观锁/并发冲突抛 `CommonErrorCode.CONCURRENT_CONFLICT`（40004）。
- AI FastAPI 接口返回**裸 JSON 对象（不包 Result）**，成功 HTTP 200；失败非 2xx `{"code":"...","message":"...","requirement":"...","traceId":"..."}`。

### 0.2 已在 `zpy-talent-service` main 分支预置的共享类（直接注入/调用，禁止改源码）

1. `com.zhipinyuntu.talent.auth.TalentAccessGuard`（Spring Bean）：
   - `TalentContext require(String permission)`：校验 `UserContext` 为 `role=HR`、查 `company_id`、查 `talent_member_roles`，要求拥有 `permission`，并按授予该权限的角色行计算数据范围。
   - `TalentContext requireAny(String... permissions)`：要求任一权限并合并对应范围。
   - `TalentContext currentContext()`：不校验单一权限，返回所有启用角色的合并权限（**仅用于 `/me/context` 或已自行检查权限的聚合页**）。
   - `void requireOrg(TalentContext ctx, Long orgId)`：`orgId==null`（全公司口径数据）要求 `ctx.allCompanyScope()==true`，否则要求 `orgId ∈ ctx.orgIds()`，不符抛 `20003`。
   - `long requireSelfEmployee()`：校验本人绑定员工并返回 `employeeId`（内部已调 `require("dev:wish_self")`）。
   - `boolean isCompanyOwner()` / `boolean hasEnabledMemberRoles(long companyId)`。
2. `TalentContext` record 方法：`userId()`, `companyId()`, `roles()`, `permissions()`, `allCompanyScope()`, `orgIds()`, `employeeId()`, `hasPermission(p)`, `canAccessOrg(orgId)`, `dataScope()`。
   - **列表查询过滤写法**：`ctx.allCompanyScope()` 为 true → SQL 不限 `org_id`；否则 `org_id = ANY(:orgIds)`（若 `ctx.orgIds()` 为空直接返回空分页 `PageResult.of(0, page, pageSize, List.of())`，不要拼 `IN ()` 导致 SQL 语法错）。
3. `TalentPermissionCatalog`：23 个权限点常量（如 `INV_VIEW`、`INV_IMPORT`、`INV_CALIBRATE`、`INV_SUBMIT`、`INV_APPROVE`、`COACH_PRACTICE`、`COACH_VIEW_SELF`、`COACH_REVIEW_ORG`、`COACH_REVIEW_ALL`、`COACH_REVIEW_FEEDBACK`、`KB_VIEW`、`KB_MANAGE`、`KB_PUBLISH`、`DEV_VIEW`、`DEV_WISH_SELF`、`DEV_WISH_VIEW`、`DEV_DRAFT`、`DEV_CONFIRM`、`DEV_EXPORT`、`TALENT_MEMBER_MANAGE`、`TALENT_AUDIT_VIEW`、`COACH_DASHBOARD`）。
   - 默认映射：`HR_MANAGER` 默认**不含** `inv:approve`（种子会给王人力通过 `extra_permissions=["inv:approve"]` 显式加）；`BIZ_MANAGER` 默认无 `inv:approve`（陈研究通过 `extra_permissions` 加）；`REVIEWER` 有 `inv:view/inv:approve/inv:export/talent:audit_view`；4 角色都有 `coach:dashboard/coach:practice/coach:view_self/kb:view/dev:wish_self`。
4. `com.zhipinyuntu.talent.error.TalentErrorCode`：§PRD 7.5 全部 37 个错误码枚举已写好，直接 `TalentErrorCode.INV_BATCH_LOCKED` 等引用，**不要修改枚举文件**。
5. `com.zhipinyuntu.talent.audit.TalentAuditService`（Spring Bean）：
   - `record(long companyId, String action, String targetType, String targetId, String summary)`
   - `record(long companyId, Long actorUserId, String actorType, String action, String targetType, String targetId, String summary, Map<String,Object> beforeAfter)`
   - 在业务写操作**同一事务内**调用，summary 只写对象编号、计数、状态变化，不写绩效正文/对话原文。
6. `com.zhipinyuntu.talent.config.TalentProperties`（`@ConfigurationProperties("zpy.talent")`）：
   - `isOfflineRuleMode()`（env `TALENT_OFFLINE_RULE_MODE`）、`getSampleDir()`、`isSeedEnabled()`、`getMaxImportRows()`（20000）、`getMaxImportFileBytes()`（10MB）、`getMaxAudioBytes()`（5MB）。
7. `com.zhipinyuntu.talent.ruleapi.RuleTrialRunner`：
   ```java
   public interface RuleTrialRunner {
       String ruleSet(); // "INVENTORY" / "COACH_SCORE" / "DEV_GATE"
       Map<String, Object> trialRun(long companyId, long batchId, Map<String, Object> configJson);
   }
   ```
   - `KB-ORG` 代理实现 `COACH_SCORE` 与 `DEV_GATE` 两个 `RuleTrialRunner` Bean；`INVENTORY` 代理实现 `INVENTORY` 的 `RuleTrialRunner` Bean（放在 `inventory/rule/InventoryRuleTrialRunner.java`）。
   - `RuleConfigController` 的 `POST /api/talent/rules/{id}/trial-run`：读取草稿 `config_json`；`rule_set=INVENTORY` 时从 `List<RuleTrialRunner>` 找 `ruleSet()=="INVENTORY"` 的 Bean 调 `trialRun(companyId, batchId, configMap)`（找不到或 `batchId` 为空抛 `CommonErrorCode.PARAM_MISSING` 提示需要 batchId）；`COACH_SCORE`/`DEV_GATE` 同理（后两者允许 `batchId` 为空做参数试算）。**试跑绝不能写任何业务表**。
8. `com.zhipinyuntu.common.mq.EventPublisher`（`zpy-common` 自动装配）：
   - `publish(String topic, String eventType, Object payload)`：发送 Kafka 信封 `{eventId, eventType, occurredAt, traceId, payload}`（key=eventId，best-effort 异步发送不抛异常）。
   - `notifyUser(long userId, String type, String title, String content)`：发站内信到 `zpy.notify.event`（payload `{userId,type,title,content}`，type 用 `"SYSTEM"` 或 `"NOTICE"`——实现前 Grep `notify-service` 的 `type` 枚举选合法值）。**异步任务派发用 `afterCommit` 调用 `publish` 或在提交后调用**（避免事务未提交 Hub 就来拉快照读不到）。
9. 服务间 HTTP 调用约定：
   - Java 调 AI（`zpy.ai-service-url`，默认 `http://127.0.0.1:8200`）：**直连 AI 端口，不经网关**，必须带请求头 `X-Internal-Token: ${zpy.internal-token}`（`application.yml` 已配 `zpy.internal-token`），`Content-Type: application/json`，解析**裸 JSON**（非 `Result` 包装）。非 2xx 或网络异常映射为 `BizException(CommonErrorCode.AI_TIMEOUT)`（超时）或对应业务码。
   - Java 调本服务内部接口（Hub → `talent-service`）：走 `zpy.talent-service-url`（Hub `application.yml` 的 `zpy` 下加 `talent-service-url: ${ZPY_TALENT_SERVICE_URL:http://127.0.0.1:8110}`，Hub 代理自己改 Hub 的 `application.yml`），带 `X-Internal-Token`，响应为 **`Result` 包装**（取 `root.path("data")`）。

### 0.3 跨子域数据库读写纪律（同一服务 `talent_svc` schema）

- 表结构唯一依据：`src/main/resources/db/migration/V1~V4*.sql`（已在 main 提交）。所有 SQL 显式带 `talent_svc.` 前缀并参数化，禁止 `${}` 拼用户输入。
- 跨子域**只读 SELECT** 允许直接用各自的 `JdbcClient` 查 V1–V4 表（避免同 JVM 内 HTTP 自调）。**跨子域写入只能按下表归属执行**：

| 表 | 唯一写入方（INSERT/UPDATE 归属） | 其他方权限 |
| --- | --- | --- |
| `talent_orgs` / `talent_positions` / `talent_job_levels` | KB-ORG（种子贡献者） | 只读 SELECT |
| `talent_employees` | KB-ORG（种子建档、成员角色绑定时 `bound_user_id` 维护）、INVENTORY（仅审批通过事务内 `INSERT ... ON CONFLICT (company_id, employee_no) DO NOTHING` 建缺失新工号，不 UPDATE 已有员工主档字段） | 其他方只读 SELECT |
| `talent_employee_projects` | KB-ORG（种子项目）、INVENTORY（审批通过时 `INSERT ... ON CONFLICT DO NOTHING` 导入已审批项目）、DEVELOPMENT（`POST /dev/employees/{id}/projects` 管理者补录已核实项目） | 其他方只读 SELECT |
| `talent_member_roles` | KB-ORG（`/me/initialize-owner`、`/members/roles` 管理接口） | 其他方只读 SELECT（守卫已统一读） |
| `talent_kb_packages` / `talent_kb_items` / `talent_rule_configs` | KB-ORG（含种子知识包与默认规则） | 其他方只读 SELECT（按 `company_id`、`status='PUBLISHED'`、锁定 `id/package_id` 查） |
| `talent_coach_*`（表 10–13） | COACH 代理（场景/候选人种子由 Coach 贡献者写入） | 其他方禁止读写 |
| `talent_inventory_batches/files/staging_rows/issues/calibrations/approvals` 及 `talent_official_evaluations` | INVENTORY 代理（`official_evaluations` 只 INSERT） | DEVELOPMENT 只读 SELECT `talent_official_evaluations`（**严禁读 `inventory_calibrations` 作发展证据**） |
| `talent_dev_wishes` / `talent_dev_plans` / `talent_dev_plan_revisions` / `talent_dev_communications` | DEVELOPMENT 代理 | 其他方禁止写入 |
| `talent_audit_events` | 所有人通过共享 `TalentAuditService` 写 | 只读查询归 KB-ORG `/audit-events` 和 analytics `/admin/logs` |

### 0.4 内部接口与禁用 `@Transactional` 外部调用提醒

- 所有 `/api/talent/internal/**` Controller 类或方法必须加 `@InternalApi`（`com.zhipinyuntu.common.auth.InternalApi`），返回 `Result.ok(...)`。
- **禁止在持有数据库事务（`@Transactional`）的方法里做同步 HTTP 调 AI/Company 的外部调用**（防占满 Hikari 5 连接）：事务内只做校验与状态预占（如置 `GENERATING_REPORT` + `active_report_token`）并返回 token/ID，事务**提交后**再调 AI 或发 Kafka；AI 结果回来后在新的短事务里校验 CAS 写库。对练单轮 AI 调用（最长 45s）必须在事务外执行，轮次落库用短事务/Mongo CAS。

---

## 1. Java 子代理包边界（各自 worktree 分支内只允许在指定包建文件）

`zpy-talent-service` 基础包 `com.zhipinyuntu.talent`。下列标注为「禁改」的文件各代理**一律不得编辑**：`pom.xml`、`TalentServiceApplication.java`、`application.yml`、`src/main/resources/db/migration/**`、`auth/**`、`config/**`、`error/**`、`audit/**`、`ruleapi/**`、`seed/TenantSeed*.java`、`controller/HealthController.java`。测试文件放在各自包对应的 `src/test/java/com/zhipinyuntu/talent/<自己子包>/` 下，不建 `@SpringBootTest` 全容器共享库测试（单测用 Mockito；如需真实 PG 验证 SQL，用 `@JdbcTest` 指定独立测试库名 `zpy_test_<你的域>` 并自行建删 schema，或在脚本里用 docker psql 临时库验证后删除）。

### 1.1 `KB-ORG` 代理（分支 `feat/talent-kb-org`）

- Controller 只允许放：`controller/orgmember/**`、`controller/kb/**`（路径映射须严格等于 §7.2.1、§7.2.2、§7.2.5 的 `/me/*`、`/members/*`、`/orgs/*`、`/positions`、`/job-levels`、`/audit-events`、`/kb/*`、`/rules`、`/rules/*`）。
- 业务代码只允许放：`orgmember/**`、`kb/**`、`rulecfg/**`。
- 种子贡献者：`orgmember/seed/KbOrgSeedContributor.java` 实现 `TenantSeedContributor`（`order()=10`，`@Component`）。必须写入 `context.ids()` 以下 key：
  - `"kbPackageId"`（新建默认已发布知识包 `id`，`is_default=true, status='PUBLISHED'`）
  - `"inventoryRuleConfigId"`、`"coachRuleConfigId"`、`"devRuleConfigId"`（3 个 `PUBLISHED` 且 `is_active=true` 的规则配置 `id`）
- `POST /api/talent/me/context` 实为 `GET /api/talent/me/context`：
  - 未登录/非 HR → 守卫抛 `20003`/`20001`。
  - HR 有启用成员角色 → 返回 `{userId, companyId, orgIds, dataScope, roles, permissions, employeeId, canInitializeSelf:false}`（`orgIds` 为角色合并管辖部门树 id 列表，供前端展示范围用；单接口权限守卫仍按 `require(perm)` 计算）。
  - HR 无成员角色：`isCompanyOwner()` 为 true 时**不要直接抛错**，返回 `{userId, companyId, orgIds:[], dataScope:"NONE", roles:[], permissions:[], employeeId:null, canInitializeSelf:true}`（HTTP 200，方便前端提示企业主一键初始化演示种子）；非 owner 无角色 → 抛 `20003`（message `"未分配人才管理业务角色"`）；无企业 → 抛 `TalentErrorCode.TALENT_TENANT_REQUIRED`（43001）。注意：`TalentAccessGuard.currentContext()` 在无角色时会抛 20003，所以 `MeContextService` 里需自己用 `TenantCompanyResolver`/`TalentGuardRepository` 处理「无角色但可初始化」分支。
- `POST /api/talent/me/initialize-owner`：校验 HR + `isCompanyOwner()`；若 `hasEnabledMemberRoles(companyId)` 已有数据则幂等返回 `{initialized:false, alreadyInitialized:true, role:"HR_MANAGER"}`；否则事务内先插入 owner 的 `HR_MANAGER`（`scope_org_id=null`, `assigned_by=uid`）调用 `TenantSeedService.seedTenant(companyId, uid)`，再写审计。种子逻辑必须幂等（`ON CONFLICT DO NOTHING`），重复调用不产生重复部门/员工/知识条目。知识向量同步可在种子落库后用 `afterCommit` 异步调 AI `/talent-kb/embed`（失败只更新 `vector_status='FAILED'`，不影响种子事务）。
- `members/roles` 写入规则：
  - 校验目标 `userId` 是本企业 owner 或 `company_svc` 成员——**跨 schema 直写禁止，读成员关系可通过调 company `GET /api/company/members`（转发用户 Authorization）或 SQL `SELECT` `company_svc.company_members` 校验 userId 存在性（推荐 SQL 只读 `SELECT 1 FROM company_svc.company_members WHERE company_id=:cid AND user_id=:uid` + 查 owner 内部接口/直接校验 owner，本地单服务跨 schema 只读校验与 analytics 一致可接受）**。
  - `BIZ_MANAGER` 必须 `scopeOrgId != null`（否则 `43103`）；`scopeOrgId` 非空时必须属于本租户 `talent_orgs`。
  - `extraPermissions` 每个元素必须在 23 个目录内（否则 `10002`）。
  - 若指定 `employeeId`：校验该员工属于本 `company_id`；若 `talent_employees.bound_user_id` 非空且不等于该 `userId` → `43104`；否则同事务把 `talent_employees.bound_user_id` 更新为该 `userId`（若原为 null）。若把某 role 的 `employeeId` 改为 null，不主动清空 `bound_user_id`（保守保留）。
  - 停用/删除最后一条「企业 owner 的有效 `HR_MANAGER` 行」→ `43105`（软删 `enabled=false` 处理 DELETE）。
  - 所有成员角色写操作 `expectedVersion` 乐观锁 CAS（不匹配抛 `40004`）并写 `TalentAuditService`。
- `/kb/**` 与 `/rules/**`：实现 PRD §7.2.2 全部端点（除规则 `trial-run` 按 §0.2.7 调用 `RuleTrialRunner` 外）。AI 向量调用客户端写在自己包内 `kb/client/KbAiClient.java`：
  - 调 `/api/ai/talent-kb/embed`（请求 `{packageId, items:[{itemId, itemCode, kbType, jobFamily, title, text}]}`，text 用 `title + "\n" + content` 拼接并截断 ≤2000 字）
  - `/api/ai/talent-kb/remove`（`{itemIds:[...]}` 或 `{packageId}`）
  - `/api/ai/talent-kb/search`（`{companyId, packageId, queryText, kbTypes, jobFamily, topK}`）→ 若响应 `retrievalMode=="DB_FALLBACK_NEEDED"` 或调用失败，Java 在 `preview-search` 里直接用 PG 查该包草稿条目算 bigram/包含关系分数返回 `retrievalMode:"DB_FALLBACK"`（草稿包条目不走 AI Milvus 试检索；已发布包试检索可调 AI 向量搜索再合并或走同一 Java 内存打分——为简单统一，**`preview-search` 直接用本地文本相似度在 PG 条目上打分**（对草稿包全部 enabled 条目现场打分，或在包条目 ≤500 时实现）或调 AI 向量搜索：**统一方案：`preview-search` 调 AI `/talent-kb/search` 试 Milvus，但草稿条目未入 Milvus 检不到 → 因此草稿试检索固定走 Java PG 读取该包条目做关键词/二元组重合打分并标 `retrievalMode:"PG_LEXICAL_PREVIEW"`；已发布包额外展示 AI `/talent-kb/search` 的向量召回结果 `VECTOR` 合并去重展示来源标签**，让评委同时看到向量检索与草稿预览两种效果且如实标来源！）。简化到可执行：**P0 `preview-search` 调 AI `/talent-kb/search`（用于已发布包，标 `VECTOR` 或 `DB_FALLBACK`）；若请求带 `includeDraftItems=true` 或包为 `DRAFT` 时，同时返回草稿条目在 PG 的词匹配结果，标 `PG_DRAFT_LEXICAL`**。

### 1.2 `COACH` 代理（分支 `feat/talent-coach`）

- Controller 只允许放：`controller/coach/**`（对外 `/api/talent/coach/**`；内部 `@InternalApi` Controller 路径 `/api/talent/internal/coach-sessions/**`）。
- 业务代码只允许放：`coach/**`；AI HTTP 客户端放 `coach/client/CoachAiClient.java`；事件发送客户端封装放 `coach/event/`。
- 种子贡献者：`coach/seed/CoachSeedContributor.java`（`order()=20`，`@Component`）：
  - 从 `context.ids()` 取 `"kbPackageId"`、`"coachRuleConfigId"`（若缺失抛 IllegalStateException，由 KB 贡献者保证先写）。
  - 幂等插入 4 个对练情境到 `talent_coach_scenarios`（`code` 分别 `SC_STAR_IB`、`SC_PRO_RS`、`SC_ATTRACTION_WM`、`SC_FULL_MIXED`，覆盖投行/研究/财富管理/金融科技或综合场景，`expected_checkpoints` JSONB 带 `checkpointCode/dimensionCode/label/isRequired/itemCode` 完整数组，每个场景 6–10 个考察点）与 6 个候选人模板到 `talent_coach_candidates`（`code` `CAND_IB_01`..`CAND_FT_01` 等 6 个）。
  - 每个候选人模板必须有：`resume_snapshot`（脱敏教育/经历/项目/技能）、`public_facts`（3–5 条 `{factKey,text}`）、`hidden_layers`（**4 层 S/T/A/R**，每层的 `triggerTags` 用 `S_BACKGROUND`/`T_GOAL`/`A_PERSONAL_ACTION`/`R_QUANTIFIED_RESULT`，且 A、R 层 `layerText` 含**明确的量化数字**，如 `4.6%`、`42 家`、`提前 3 天`——供测试核对事实解锁和数字守卫！）、`attraction_concerns`（1–2 条顾虑脚本）。**严禁把完整隐藏层数值写进公开 `resume_snapshot`**。
- 触发解锁词典（Java 硬编码常量 + 可用知识 STAR `triggerKeywords` 合并，P0 用下列默认正则常量即可保证确定性）：
  - `S_BACKGROUND`：`背景|当时.*情况|项目概况|项目介绍|介绍一下|什么项目|基本情况`
  - `T_GOAL`：`目标|任务|指标|职责要求|要求你|难点|期限|时间要求`
  - `A_PERSONAL_ACTION`：`你具体|你本人|你做了|你负责|你的分工|独立负责|采取了什么|怎么处理|如何推进|个人贡献|怎么做的`
  - `R_QUANTIFIED_RESULT`：`结果|效果|提升|增长|多少|比例|占比|量化|最终.*怎样|指标|收益|周期.*缩短`
  - `TRADEOFF`：`为什么选|方案对比|取舍|权衡|备选|重来|风险怎么`
- `POST /turns` 时序（必须遵守）：
  1. 读 PG 会话、校验 `interviewer_user_id == ctx.userId()`、校验 `status IN ('READY','IN_PROGRESS')` 且 `turn_count < maxTurns`（状态不符抛 `44003`，超轮上限抛 `40003`）。幂等：查 Mongo 该 session `turns.clientTurnId == 传入clientTurnId`（或维护 Mongo 顶层 `clientTurnIds` 索引/数组），已存在 → 直接返回该轮已存响应（不重复调 AI、不重复加 `turn_count`）。
  2. 取本轮新解锁：`unlockedFactKeys` = 已存 Mongo `personaState.unlockedFactKeys` ∪ 本轮 `text` 正则命中的标签对应 `hidden_layers` 的 `factKey`。
  3. 准备 `unlockedLayers`（**只包含 `unlockedFactKeys` 对应的层对象 `{factKey, triggerTags, layerText}`**），未解锁层绝对不传 AI。同时调 KB 检索准备 `knowledgeSnippets`（直接调 AI `/api/ai/talent-kb/search` `kbTypes=["STAR_METHOD","COMPETENCY","ATTRACTION"]` `topK=4`；若返回 `DB_FALLBACK_NEEDED` 或异常则查 PG `talent_kb_items` 该 `package_id` 下 `kb_type` 匹配的条目截取前 4 条，`retrievalModeHint="DB_FALLBACK"`）。知识检索失败不能阻断对练（`knowledgeSnippets` 可空数组并标 `DB_FALLBACK`）。
  4. **在事务外**调 AI `POST /api/ai/coach/turn`（read timeout 45s）→ 得 `answerText/candidateQuestion/usedFactKeys/intentTags/guardReport`。
  5. 短事务/原子写 Mongo turn + 更新 `personaState.unlockedFactKeys/revealedFactKeys`，Mongo CAS `turnCount` 防并发；更新 PG `turn_count=turn_count+1`、`status='IN_PROGRESS'`（`READY→IN_PROGRESS` 同时写 `started_at`）、`version=version+1`；若达到 `maxTurns` 则同时置 `status='GENERATING_REPORT'`、`report_status='PENDING'`、生成新 `active_report_token` 并在提交后发 Kafka `zpy.talent.coach.completed`（payload `{sessionId, taskToken}`）。若 Mongo CAS 失败抛 `44004`（此时 Mongo turn 未写入，前端可重发同 `clientTurnId`）。
  6. 返回契约字段见 §2.2。
- 内部回调 `POST /api/talent/internal/coach-sessions/{id}/report-result`：
  - 校验 `@InternalApi`；读会话，若 `status != 'GENERATING_REPORT'` 或 `active_report_token != taskToken`：幂等忽略并返回 `{applied:false, reason:"STALE_OR_STATUS_MISMATCH"}`（HTTP 200 code=0）。
  - `dimensionScores` 中维度码须存在于本次配置且互异。原始分、调整分、权重均为 0–100 的数值，调整分不得超过原始分，权重合计必须大于零。权重缺失时取规则配置。缺少总分按复算结果落库并告警。
  - `status` 参数 `"DONE"`：校验 `report` 非空、重算 `overallScore`（公式：`dimensionScores` 数组各项 `adjustedScore * weight` 之和除以 `weight` 之和，`BigDecimal` 1 位小数 `HALF_UP`；若与传入 `overallScore` 差 >0.1 则用重算值覆盖并记 `guard_report` warning，保证数字一定对得上）→ 更新 `status='COMPLETED', report_status='DONE', overall_score, dimension_scores, report_json, guard_report, completed_at=now(), ai_model, prompt_version, trace_id`。
  - `"FAILED"`：更新 `status='REPORT_FAILED', report_status='FAILED', error_message`。
- 内部 `GET /api/talent/internal/coach-sessions/{id}/eval-input` 必带请求头 `X-Coach-Report-Task`，值为事件的 `taskToken`。仅当状态为生成中且当前任务匹配时返回 `Result.ok(data)`，`data` 为 §5 AI `/api/ai/coach/evaluate` 的**完整请求体 JSON**（见 §5.2），从 PG 锁定快照与 Mongo `turns` 组装。该请求只读，不初始化缺失文档。当前任务要求 PG 与 Mongo 的会话、企业、面试官、轮次一致，至少两轮连续且完整的问答，缺失或不符返回 44006，不得将空对话送评。取输入时已失效的旧任务返回 `data.applied=false`，Hub 结束旧任务，不申请配额、不调用模型、不回写。任务标识只用于内部核对，不能传给模型。拿到配额后、调用模型前，Hub 用同一请求头加 `?checkOnly=true` 再读一次 PG 状态，仅返回 `data.applied` 布尔值。若等待中已失效，归还名额并终止，不调模型、不回写。缺少明确布尔值时禁止继续调用模型。
- 对练单轮在 `TALENT_OFFLINE_RULE_MODE=true` 时：不调 AI `/coach/turn`，直接用刚解锁的新层 `layerText` 拼接成自然中文回答（无新层时从固定 4 条通用追问引导句按 `turnCount%4` 选），`candidateQuestion` 在 `turnCount==2` 且场景含吸引时给一条顾虑反问，返回字段照常且 Mongo 该轮 `channel="RULE_TEMPLATE"`；报告若离线模式被触发（可由本地规则同步生成报告而无需 Kafka/AI，或发 Kafka 由 Hub 调 AI——离线模式下在 `finish` 同步用 Java 规则生成简单报告落库更可靠：**离线模式 finish 直接本地生成规则报告置 `COMPLETED`**，报告内标 `model="OFFLINE_RULE_ENGINE"`）。

## 2. 对外 REST 响应 `data` 字段速查（前端页面与 E2E 统一按此字段名读写）

> 前端已预置 `src/api/{talentMember,coach,inventory,development,talentKb,talentShared}.ts` 封装了 HTTP 调用（见 §8）。页面开发者从返回的 `Record<string, unknown>` 中按下列字段名解析；后端各域 Controller 的 `Result.ok(data)` 的 `data` 必须包含下列字段（可多返回其它只读辅助字段，**不可少下列字段、不可改字段名**）。

### 2.1 成员/组织/知识/规则通用返回

- `GET /api/talent/me/context` `data`：`{userId, companyId, orgIds:number[], dataScope, roles:string[], permissions:string[], employeeId:number|null, canInitializeSelf:boolean}`。
- `GET /api/talent/orgs/tree` `data`：`[{id, orgCode, orgName, parentId, employeeCount, children:[...]}]`（根为部门数组）。
- `GET /api/talent/positions` / `job-levels` `data`：字段与 Flyway 列 camelCase 一致（`positionCode/positionName/jobFamily/isKeyPosition/minSuccessors`，`levelCode/levelName/levelRank`）。
- `GET /api/talent/members` `data`：`PageResult`，item 含 `{id, userId, phoneMasked, nickname, roleCode, scopeOrgId, scopeOrgName, employeeId, employeeNo, extraPermissions:string[], enabled, version}`（一人多角色则返回多行，前端按 userId 聚合或直接按行编辑）。
- `GET /api/talent/kb/packages` 返回 `PageResult`（`data.items`、`total`）；`GET /api/talent/kb/packages/{id}` `data`：`{package:{id, versionNo, name, status, isDefault, remark, version, publishedAt}, items:[KbEntry], validationErrors:string[]}`（`KbEntry` 字段与 `talent_kb_items` camelCase 一致：`id, packageId, itemCode, kbType, title, jobFamily, jobLevel, positionId, dimensionCode, content, structured(object), weight, enabled, vectorStatus`）。
- `preview-search` `data`：`{items:[{itemId, itemCode, kbType, title, snippet, score, source}], retrievalMode}`，`source` 用 `"VECTOR"`、`"PG_DRAFT_LEXICAL"` 或 `"DB_FALLBACK"`。
- `GET /api/talent/rules` `data`：规则配置数组 `[{id, ruleSet, versionNo, configJson(object 或 JSON 字符串均可——统一返回解析后的 object!), status, isActive, version, publishedAt}]`（**后端一律把 `configJson` 反序列化成 JSON 对象返回，不返回字符串**；同样所有 JSONB 快照字段如 `structured/statsSnapshot/currentDraft` 在 HTTP 响应中统一返回 JSON 对象/数组，不返回转义字符串）。

### 2.2 识人对练（`COACH`）

- `GET /coach/scenarios` `data`：场景数组（字段同 `CoachScenario` TS 接口）。
- `GET /coach/candidates` `data`：候选人卡片数组（字段同 `CoachCandidateCard`；**绝不返回 `hiddenLayers` 字段**！）。
- `POST /coach/sessions` `data`：`{id, status:"READY", mode, reportStatus:"NONE", turnCount:0, version, maxTurns}`。
- `POST /coach/sessions/{id}/start` 与 `GET /coach/sessions/{id}` `data`：
  `{id, scenarioId, scenarioName, candidateLabel, mode, status, reportStatus, turnCount, maxTurns, version, overallScore, kbPackageId, publicResume:object, positionTitle:string, expectedCompetencyBrief:string[], turns:[...], unlockedFactKeys:string[], releasedPlaybook?:[{factKey, layerText, unlocked:boolean, firstRevealedTurnNo:number|null}]}`。
  - `turns` 每项：`{turnNo, clientTurnId, channel, text(面试官确认文本), rawAsrText, asrCorrected, audioKey, audioOrigin, candidateText, candidateQuestion, ttsAvailable, usedFactKeys, ruleTags:string[], starStageHits:string[], complianceHits:string[], occurredAt, responseSource:"LLM"|"RULE_TEMPLATE"}`。
  - **`releasedPlaybook` 与任何隐藏 `layerText` 只有在 `status == 'COMPLETED'` 时才允许出现在响应中**；进行中/未结束一律不返回该字段（用于 `C01` 防剧透断言）。
- `POST /transcribe` `data`：`{audioKey, rawAsrText, durationMs}`。
- `POST /turns` `data`：`{turnNo, sessionStatus, reportStatus, turnCount, maxTurns, remainingTurns, ruleHint:string|null, turn:{同上方 turns 单项字段}}`。
- `POST /tts` 直接返回二进制 `audio/wav`（非 Result 包装；离线模式或失败抛 `BizException(CommonErrorCode.TTS_FAILED)`）。
- `POST /finish`、`/abort`、`/report/retry`、`/report/resume` `data`：至少含 `{id, status, reportStatus}`（可附 `version`）。
- `GET /coach/sessions/{id}/report` `data`：
  `{sessionId, status, reportStatus, overallScore, dimensionScores:[{dimensionCode, dimensionName, weight, rawScore, adjustedScore}], report:{checkpoints:[...], missedCheckpoints:[...], strengths:[...], improvementSuggestions:[...], attractionFeedback:{...}, summary:string}, ruleMetrics:object, guardReport:object|null, reviews:[{id, reviewScope, dimensionCode, originalScore, reviewScore, comment, reviewerUserId, createdAt}], revealedPlaybook:[{factKey, layerText, unlocked, firstRevealedTurnNo}], boundaryNotice:string（§3.2 固定边界文案全文）, model, promptVersion, traceId}`。未 `DONE` 时 `report` 为 `null` 并照常返回当前状态。
- `POST /reviews` `data`：新建复核记录对象（字段同 `reviews` item）。

### 2.3 人才盘点（`INVENTORY`）

- `GET /inventory/batches` `data`：`PageResult<InventoryBatch>`（字段同 `inventory.ts` 的 `InventoryBatch`，含 `version` 乐观锁值）。
- `GET /inventory/samples` `data`：`[{code:"NORMAL_SEED"|"HEADCOUNT_MISSING_ISSUES"|"RATIO_SUCCESSOR_ISSUES", name, description, expectedIssueHighlights:string[]}]`。
- 新增便利端点 `GET /api/talent/inventory/samples/{code}/file`（权限 `inv:import`）：直接下载该受控测试包对应的 `.xlsx` 文件（`Content-Disposition` 文件名 `code.xlsx`，便于 E2E 下载核对或手工上传）。
- `POST /imports` `data`：`{revision, batchStatus, version, totalRows, entityCounts:{"EMPLOYEE":120, "ESTABLISHMENT":...}, blockerCount, warningCount, infoCount, openWarningCount, ignoredSensitiveColumns:string[], ignoredSensitiveCellCount:number, message}`。multipart 同时支持单 `file` 参数与多 `files` 参数（两个参数名都兼容读取：`MultipartFile[]` 或 `@RequestParam Map` 收集 `file`/`files` 的 MultipartFile，确保前端 `fd.append('files', ...)` 与手工单文件 `fd.append('file', ...)` 都能传）。JSON body 传 `{samplePackageCode, expectedVersion}` 走同一导入函数（**内部生成确定性 XLSX 字节 → S3 保存 → 走同一个解析器与规则引擎**，保证与上传 Excel 路径 100% 一致）。
- `GET /reconcile` `data`：`{summary:{rosterRows, distinctEmployees, reportedTotal, authorizedTotal}, rows:[{orgCode, orgName, positionCode, positionName, rosterRowCount, distinctEmployeeCount, reportedHeadcount, authorizedHeadcount, diff, mismatch:boolean}]}`。
- `GET /staging-rows` 返回 `PageResult`，item `{id, entityType, sheetName, rowIndex, bizKey, rawJson:object, parsedJson:object, relatedIssueCount}`。
- `GET /issues` 返回 `PageResult<InventoryIssue>`（字段严格同前端 `inventory.ts` 的 `InventoryIssue` 接口）。
- `GET /stats` 接受 `RAW`（默认）、`DEDUP_PREVIEW`、`CALIBRATION_DRAFT` 与 `OFFICIAL`（只限已批准）。预览以暂存顺序保留每个非空工号首行，不改动原材料、审批和分布导出。预览与原始统计有相同 `dataHash`。
- `rawRowCount = distinctEmployeeCount + duplicateRowCount + missingEmployeeNoCount`。仅去重预览将 `headcount` 设为 `distinctEmployeeCount`。其他口径按本次输入记录计行。`OFFICIAL` 的输入为正式评价记录。九格合计等于 `nineBoxDenominator`，加 `nineBoxExcludedCount` 等于 `headcount`。每格分母为零时 `pct=null`。
- `OFFICIAL` 缺少岗位提名快照，返回 `succession={available:false,reason:"NO_NOMINATION_SNAPSHOT",rows:[]}`，不返回虚构的零覆盖率。原始材料的岗位提名可在 `RAW` 查询。
- `GET /stats` `data`：
  `{mode, headcount, rawRowCount, distinctEmployeeCount, missingEmployeeNoCount, duplicateRowCount, nineBoxDenominator, nineBoxExcludedCount, validPerfDenominator, perfDist:[{key, label, count, numerator, denominator, pct}], potentialDist:[同结构], nineBox:{cells:[{perfBand:"HIGH"|"MID"|"LOW", potentialBand:"HIGH"|"MEDIUM"|"LOW", perfLabel, potentialLabel, count, pct, numerator, denominator, employeeNos:string[]}]}, levelPyramid:[{jobFamily, levels:[{levelCode, levelName, levelRank, count, pct}]}], succession:{summary:{keyPositionCount, coveredCount, coveragePct, noSuccessorCount, readyNowGapCount}, rows:[{positionCode, positionName, orgName, authorizedHeadcount, incumbentCount, nomineeCount, readyNowCount, ready1YCount, ready2YCount, minSuccessors, gapStatus, nominees:[{employeeNo, displayName, jobLevel, readiness, levelTenureMonths, currentPositionName}]}]}, movedCount, ruleVersion, dataHash, scopeDescription}`（`pct` 保留 1 位小数 Double，分母 0 时为 `null`）。
- `GET /successors` `data`：`{summary:同 succession.summary, rows:同 succession.rows}`。
- `GET /calibrations` `data`：校准对象数组（字段同表 18 camelCase + `displayName`, `orgName`）。
- `PUT /calibrations/{employeeNo}` `data`：保存后的校准对象 + `{version, batchVersion}`。
- `submit/withdraw/approve/reject` `data`：至少 `{id, status, version}`（approve 另加 `officialCount`）。
- `GET /insights` `data`：`{insightStatus, dataFacts:{headcount, highPotentialPct, perfAboveAPct, keyPositionCount, noSuccessorCount, openIssueCount, ...}, factsSummaryText, summarySource, analysisClues:[{title, detail, inferenceBasis, factRefs:string[]}], pendingVerification:[{pendingItemId, label, questionToVerify, status}], guardReport:object|null, generatedAt, model}`。
- `GET /approvals` `data`：审批流水数组（`action/fromStatus/toStatus/operatorId/operatorName/comment/createdAt/revision`）。

### 2.4 员工发展（`DEVELOPMENT`）

- `GET /my/wish` `data`：`{currentWish:object|null, history:[...]}`；`POST /my/wish` 与 `/withdraw` `data`：新意愿版本对象（`id, employeeId, versionNo, status, targetPositionId, targetDirection, rotationScope, preferredActions, careerInterestText, concernsText, validUntil, sourceType, createdAt`）。
- `GET /dev/employees` 返回 `PageResult`，item：`{employeeId, employeeNo, displayName, orgId, orgName, positionId, positionName, jobFamily, jobLevel, officialEvalCount, latestPerf, latestPotential, latestPeriod, hasValidWish, wishDirection, evidenceLevel, missingCount, latestPlanId, latestPlanStatus}`。
- `GET /dev/employees/{employeeId}` `data`：`{employee:{employeeId, employeeNo, displayName, orgId, orgName, positionId, positionName, jobFamily, jobLevel}, officialEvaluations:[{id/evalId, periodLabel, performanceRating, potentialLevel, successorReadiness, approvedAt, batchId}], projects:[{id/projectId, projectCode, projectName, projectType, roleInProject, startDate, endDate, outcomeSummary, verificationStatus, sourceType}], wishes:[意愿对象...], competencyRequirements:[{itemCode, title, dimensionCode, content}], targetPositionId:number|null, evidenceAssessment:{level:"SUFFICIENT"|"PARTIAL"|"INSUFFICIENT", checks:{...}, missingItems:[{code, label, reason, actionHint, actionRoute}]}}`。
- `POST /dev/plans` `data`：`{id, planNo, employeeId, versionNo, status, generationStatus, evidenceLevel}`。
- `GET /dev/plans/{id}` 管理者视图 `data`：
  `{id, employeeId, employeeNo, displayName, planNo, versionNo, targetPositionId, targetPositionName, kbPackageId, wishId, status, generationStatus, evidenceLevel, missingEvidence:[...], aiDraft:object|null, currentDraft:object|null, discussionGuide:Array|null, guardReport:object|null, managerSummary, confirmedBy, confirmedAt, sharedWithEmployee, version, evidenceSnapshot:object, revisions:[{revision, editorId, editNote, diffSummary:object, createdAt}], communications:[{id, feedbackSource, authorUserId, managerSummary, employeeFeedback, nextReviewDate, createdAt}]}`。
  - 员工本人通过 `GET /dev/plans/{id}` 查询且 `shared_with_employee=true` 时返回 `EmployeeSharedPlanView`：`{id, employeeId, versionNo, status, currentDraft, sharedWithEmployee, confirmedAt, communications:[只含反馈及非内部说明的公开沟通字段], guardReport:null, managerSummary}`（**绝不含 `guardReport` 内部细节或他人内部备注——此处 `guardReport` 直接设 null**）。员工未共享访问抛 `46005`。
  - `currentDraft` JSON 结构：`{stages:[{stage:"SHORT_TERM"|"MID_TERM"|"LONG_TERM", stageLabel:"短期（0–3个月）"|"中期（3–12个月）"|"中长期（1–3年）", actions:[{actionKey, stage, actionType, measureId, isCustom, title, rationale, evidenceRefs:[{type, id, label}], actionDetail, expectedOutcome, prerequisites, durationHint, reviewMilestone, evidenceLevel, riskNote}]}]}`；`aiDraft` 同结构（另可附 `outcomeType/model`）。
- `PUT /draft` `data`：`{id, version, revision, diffSummary, warnings:string[]}`。
- `POST /confirm` `data`：`{id, status, version, sharedWithEmployee}`。
- `GET /dev/my/plans` `data`：员工可见计划数组（元素为上面的 `EmployeeSharedPlanView`）。
- `POST /communications` `data`：新沟通记录对象（表 24 字段 camelCase）。

---

## 3. `INVENTORY` 代理边界与规则约定（分支 `feat/talent-inv`）

- Controller 只允许放：`controller/inventory/**`（对外 `/api/talent/inventory/**`，内部 `@InternalApi` `/api/talent/internal/inventory-batches/**`）。
- 业务代码只允许放：`inventory/**`（含 `inventory/parser/**`、`inventory/rule/**`、`inventory/service/**`、`inventory/repository/**`、`inventory/dto/**`、`inventory/client/InventoryAiClient.java`）。测试放 `src/test/.../inventory/`。
- 必须实现：
  1. POI `.xlsx` 解析（`XSSFWorkbook` 在 ≤10MB 且先扫行数或用 `WorkbookFactory` 限制 ≤20000 行均可，为稳当直接流式或快速校验行数，单文件 ≤10MB，发现 >20000 行抛 `45006`）、`.csv`（Apache Commons CSV，UTF-8 BOM 剥离，失败回退 GB18030 记 `encoding`）。表头别名映射（`工号/员工编号/人员编号`→`employee_no`、`姓名/姓名或代号`→`display_name`、`部门编码`→`org_code`、`岗位编码`→`position_code`、`职级`→`job_level`、`绩效等级`→`performance_rating`、`潜力等级`→`potential_level` 等）。潜力等级映射 `高→HIGH, 中→MEDIUM, 低→LOW` 及英文大小写归一；准备度 `即战→READY_NOW` 等。敏感列黑名单（`身份证/手机号/手机/电话/银行卡/住址/婚育/婚姻/宗教/健康/照片` 关键字匹配表头）**值绝不写入 `raw_json`**。
  2. 4 个实体映射：`EMPLOYEE`（Sheet `员工底表`）、`ESTABLISHMENT`（`岗位编制与人数上报表`）、`SUCCESSOR`（`关键岗位后备推荐表`）、`PROJECT`（`项目经历与历练表`）、可选 `CONTROL_SUM`（`汇总控制表`）。多 CSV 文件按表头特征自动识别属于哪种实体（含 `performance_rating/绩效等级`→ROSTER；含 `reported_headcount/上报在岗人数`→ESTABLISHMENT；含 `readiness/上岗准备度` 与 `candidate_employee_no`→SUCCESSOR；含 `project_code/项目编码`→PROJECT；含 `control_headcount`→CONTROL_SUM）。
  3. 12 条规则独立类实现统一接口（建议在 `inventory/rule/InventoryRule.java` 自定义接口 `String ruleCode(); List<IssueDraft> evaluate(RuleContext ctx, RuleParam param);`），`RuleContext` 提供当前 revision 全部 staging 行、岗位/部门表缓存、员工范围等；生成 `fingerprint=SHA256(ruleCode|stagingRowId|fieldName|rawValue)` 并保留已有同 fingerprint 的 ACK；计算 `data_hash`（对全部 staging 行按 `entityType+sheetName+rowIndex` 排序序列化后 SHA-256 hex）。统计写 `stats_snapshot` 与 `rule_summary_json`（含 `blockerCount/warningCount/infoCount/openWarningCount`）。**注意 `BIZ_MANAGER` 数据范围**：导入与规则统计按批次完整数据计算存储，但读取接口（`issues`、`staging-rows`、`stats` 非全公司批次）按操作者数据范围过滤明细；对于全公司汇总类比例指标，`BIZ_MANAGER` 看部门批次时批次本身就是本部门的（`BIZ_MANAGER` 只能建本部门批次），所以批次级 `stats_snapshot` 在其范围内合法！全公司批次（`scope_org_id=null`）`BIZ_MANAGER` 本来就不能看，自然安全——按「批次 `scope_org_id` 或 `created_by` 归属校验」控制批次可见性更简单严密：
     - 批次可见条件（服务端强制）：`ctx.allCompanyScope()` 为 true（对该权限点范围全公司）→ 可见所有本租户批次；否则若 `batch.scope_org_id != null` 且 `ctx.canAccessOrg(batch.scope_org_id)` → 可见；或 `batch.created_by == ctx.userId()` 且批次内包含其管辖行 → 可见自己创建的批次，但明细行仍按 `ctx.orgIds()` 过滤（仅当明细行属于本部门时返回）。**为杜绝任何口径歧义，采用更简单严格的规则：非 `allCompanyScope` 的 `BIZ_MANAGER` 只能查看 `batch.scope_org_id` 非空且 `ctx.canAccessOrg(batch.scope_org_id)` 的部门批次，或者 `batch.created_by == ctx.userId()` 且 `batch.scope_org_id == null` 时也只可见本部门过滤后的明细（E2E 主链路用部门批次，不会触发歧义）。**
  4. 审批通过单事务：锁批次 `SELECT ... FOR UPDATE` → 校验 `status='PENDING_APPROVAL' AND version=expectedVersion`（不符 `40004` 或 `45025`）→ 校验 `uid != submitted_by`（`45022`）→ 若传 `submitSnapshotHash` 非空则与批次存值比较（不等 `45025`）→ 对每个 `EMPLOYEE` staging 行按工号查 `talent_employees`（不存在则 `INSERT` 建新员工，`display_name` 取 `parsed_json` 或 `'员工'+工号`），按 `(company_id, employee_id, batch_id)` 查询表 19 不存在才 `INSERT`（触发器只禁改删不禁插），算正式值（校准 `proposed` 非空优先否则 `base`），`supersedes_id` 取同员工表 19 中 `id` 最大且 `<` 当前新记录的旧记录 `id`（可在插入前查最新一条 `id` 作为 `supersedes_id`）→ 项目表审批导入（`ON CONFLICT (company_id, employee_id, project_code) DO NOTHING`）→ 更新批次 `status='APPROVED', approved_by, approved_at, version+1` → 插表 20 `APPROVE` → `TalentAuditService.record` → afterCommit `eventPublisher.notifyUser(submittedBy, "SYSTEM", "人才盘点审批通过", ...)`（站内信失败不影响）。
  5. 规则参数从批次 `active_rule_config_id` 对应的 `talent_rule_configs.config_json` 读取（`config_json` 顶层结构按 PRD §5.1.3，含 `inventory` 子对象——**兼容读取顶层 `inventory` 下的键，也兼容键直接在根下**）。
  6. AI 洞察：`POST /insights` 校验权限 `inv:calibrate`（或允许 `inv:view` 查看、`inv:calibrate` 触发生成），生成 `active_insight_token=UUID`、`insight_status='PENDING'` 提交后发 Kafka `zpy.talent.insight.requested`（payload `{batchId, taskToken, dataHash}`）；离线模式直接本地拼 `factsSummary`（`summarySource="RULE_TEMPLATE"`）、空 `analysisClues`（或基于规则的描述）与完整 `pendingVerification` 并置 `DONE`（标 `model="OFFLINE_RULE_ENGINE"`）。内部回调按 `active_insight_token` 与 `data_hash` 双校验防迟到。
  7. 导出 CSV：UTF-8 BOM + 公式中和 + `Content-Disposition` 中文文件名 UTF-8 编码 + 每分钟限流（简单 Redis `StringRedisTemplate` `opsForValue().increment` + expire 60s，>10 次抛 `60002`）+ 写审计。
  8. 受控测试包：用 Java 代码生成 3 个固定测试包的 `.xlsx` 字节（列名与模板一致，行号与附录 A.6 对应，生成后在代码里自算预期并用单测断言关键数字，保证 `docs` 与实际一致）→ 写临时/字节上传 S3 `talent/inventory/{batchId}/{revision}/sample-{code}.xlsx` → 调与上传文件完全相同的解析入库流程；`GET /samples/{code}/file` 也返回这同一份生成的 xlsx 字节。

## 4. `DEVELOPMENT` 代理边界与规则约定（分支 `feat/talent-dev`）

- Controller 只允许放：`controller/development/**`（对外 `/api/talent/dev/**`，内部 `@InternalApi` `/api/talent/internal/dev-plans/**`）。
- 业务代码只允许放：`development/**`（AI HTTP 客户端放 `development/client/DevAiClient.java`）。测试放 `src/test/.../development/`。
- 必须实现：
  1. 本人意愿 CRUD（`/my/wish*`）：用 `TalentAccessGuard.requireSelfEmployee()` 拿本人 `employeeId`，忽略请求体里任何 `employeeId`；`preferredActions` 非空且元素 ∈ 4 枚举、`rotationScope` 必填枚举、`validUntil` 在 `[today+7, today+730]` 内（默认 `today+180` 若前端未传）；`targetPositionId` 或 `targetDirection` 至少一个非空（`46002`）；PG 事务内 `pg_advisory_xact_lock(hashtext('dev-wish:'+employeeId))` 串行分配 `version_no = max+1`；撤回插一行 `status='WITHDRAWN'`（其余字段复制上一版本以满足 CHECK，或 `target_direction` 兜底 `'WITHDRAWN'`）。历史返回按 `version_no DESC`。
  - 等级上限适用于生成回写、编辑、恢复历史版本、确认定稿四条路径。计划与冻结评估不一致时按较低等级执行。`PARTIAL` 的生成措施强度仅允许 `LOW/MEDIUM`，显示待核实提示并保留冻结缺口。`INSUFFICIENT` 只允许补证清单与访谈提纲。人工确认时复核旧稿，保留原稿与历史修订。
  2. 证据门禁 `DevEvidenceGate`：构造证据包与调 `/plans` 生成前都调用；**SQL 只查 `talent_official_evaluations`（`WHERE company_id=:cid AND employee_id=:eid ORDER BY approved_at DESC, id DESC LIMIT 3`）**，绝不查 `inventory_calibrations` 或 `ai_insight_json`；项目查 `talent_employee_projects`（`verification_status='VERIFIED'` 或导入已审批来源）；意愿取最新 `version_no` 一行判 `SUBMITTED` 且未过期。阈值从 `DEV_GATE` active `config_json`（如 `minOfficialEvals` 默认 1、`minProjects` 默认 1）读取。`INSUFFICIENT` 规则严格按 PRD §5.4.2（缺已审批评价或缺有效意愿 → INSUFFICIENT；齐全 → SUFFICIENT；仅缺项目或仅缺胜任标准为 PARTIAL）。`missingItems` 每项 `{code, label, reason, actionHint, actionRoute}`（`actionRoute` 用前端真实路由如 `/talent/inventory`、`/talent/my-development`、当前员工 `/talent/development/{employeeId}`）。
  3. 生成发展计划 `POST /dev/plans`：锁定当前默认 `PUBLISHED` KB 包（优先员工目标岗位所属知识包或 `is_default=true` 的最新 `PUBLISHED` 包）、active `DEV_GATE` 规则、`kb` 下 `DEV_MEASURE` 候选措施（按目标维度与序列过滤或全量 ≤50 条传给 AI 让守卫校验 `measureId`）→ 插表 22 `status='GENERATING', generation_status='PENDING'`（新 `version_no`，新 `active_task_token=UUID`）→ 提交后发 Kafka `zpy.talent.devplan.requested`（payload `{planId, taskToken}`）。离线模式同步用本地措施匹配生成 `DRAFT` 或 `NEED_MORE_EVIDENCE`（标 `model="OFFLINE_RULE_ENGINE"`）。
  4. 内部 `GET /api/talent/internal/dev-plans/{planId}/ai-input` 返回 `Result.ok(data)`，`data` 严格等于 §6.5 AI `/development` 请求体（含 `evidenceRefs` 编码规则所需信息：每个 officialEvaluations 项带 `"refId":"EVAL:<id>"`，projects 项带 `"refId":"PROJECT:<id>"`，wish 带 `"refId":"WISH:<id>"`，competencyRequirements 项带 `"refId":"COMPETENCY:<itemCode>"`——AI 和 Java 守卫统一用这些 `refId` 字符串做校验，避免 `id` 类型歧义！）。
  5. 内部回调 `POST /api/talent/internal/dev-plans/{planId}/ai-result`（`{taskToken, status:"DONE"|"FAILED", planResult, guardReport, errorMessage}`）：校验 `active_task_token` 匹配且 `status='GENERATING'`（否则幂等 `{applied:false}`）。`DONE` 时 Java 二次守卫（`measureId` 在候选 `candidateMeasures` 内或为管理者后续自定义、`evidenceRefs[].id` 全部 ∈ 证据快照 `allowedRefIds` 集合、反标签正则过滤，剔除项记入 `guardReport`）→ 写 `ai_draft_json` 与 `current_draft_json`（初始相同）、`discussion_guide_json`（若有）、`status = (outcomeType=='NEED_MORE_EVIDENCE' ? 'NEED_MORE_EVIDENCE' : 'DRAFT')`、`generation_status='DONE'`，插表 23 `revision=1, editor_id=NULL, diff_summary={addedCount:0,...}`。`FAILED` 置 `status='GENERATE_FAILED', generation_status='FAILED'`。
  6. `PUT /draft`：仅 `status='DRAFT'` 可编辑（`46004`），乐观锁 `expectedVersion`；与上一版 `current_draft_json` 按 `actionKey` 对比计算 `diffSummary={addedCount, removedCount, modifiedCount, changes:[{actionKey, action:"ADD"|"REMOVE"|"MODIFY", fields:string[]}]}`；写表 23 新 `revision`（`max+1`）并更新 `current_draft_json`、`version+1`；返回 `warnings`（对绝对化标签词只警告不拒绝）。并发保存同一员工并发编辑 CAS 防覆盖。
  7. `POST /confirm`：允许 `DRAFT` 状态（若前端传了 `currentDraft` 先按 §2.4 保存逻辑落一个 revision）；`NEED_MORE_EVIDENCE` 不能直接定稿（`46004`，除非管理者传了 `discussionOnly=true` 或 `managerSummary` 非空且前端明确按「沟通纪要定稿」——**简化严格规则：`status` 必须是 `DRAFT`**，证据不足想定稿纪要请用 `/communications` 保存沟通记录，防止误把缺证据建议写成正式发展结论，E2E 按此断言）；检查至少 1 条 action 或 `managerSummary` 非空（否则 `46006`）；CAS 置 `CONFIRMED`、`confirmed_by/at`、`shared_with_employee`（默认 true）。
  8. 员工反馈 `/communications`：若调用者是该计划员工本人（`employee_id` 匹配且计划 `CONFIRMED/COMMUNICATED` 且 `shared_with_employee=true`）→ 只取 `employeeFeedback`（必填非空否则 `10001`）与可选 `nextReviewDate`？员工只传 `employeeFeedback`，插表 24 `feedback_source='EMPLOYEE_SELF'`；若管理者有 `dev:draft` 且在数据范围内 → 可取 `managerSummary`/`employeeFeedback`/`nextReviewDate`（至少一项非空），插表 24 `MANAGER_RECORDED`。同事务更新表 22 `manager_summary`（仅管理者传了非空值时）与 `status='COMMUNICATED'`（仅当已是 `CONFIRMED` 或 `COMMUNICATED`）。写审计。

## 5. `HUB` 中枢代理与异步任务协议（分支 `feat/talent-hub`）

- 只允许修改/新增 `backend/zpy-hub-service/**` 内文件（含 Hub `application.yml` 加 `zpy.talent-service-url: ${ZPY_TALENT_SERVICE_URL:http://127.0.0.1:8110}` 与确认 `zpy.internal-token`/`zpy.ai-service-url` 配置齐全）。不改其它任何 Maven 模块。
- 修改共享类仅限 Hub 模块内：`HubTaskRepository` 增加 3 个常量并给 `HubTaskAdminService.TASK_TYPES` 列表加上它们（使 `/admin` 任务观测接口支持按新 taskType 过滤）。

| Kafka Topic | eventType | Hub `task_type` 常量 | `payload` 字段 |
| --- | --- | --- | --- |
| `zpy.talent.coach.completed` | `talent.coach.completed` | `TASK_TYPE_TALENT_COACH_EVALUATE = "TALENT_COACH_EVALUATE"` | `{sessionId:number, taskToken:string}` |
| `zpy.talent.insight.requested` | `talent.insight.requested` | `TASK_TYPE_TALENT_INVENTORY_INSIGHT = "TALENT_INVENTORY_INSIGHT"` | `{batchId:number, taskToken:string, dataHash:string}` |
| `zpy.talent.devplan.requested` | `talent.devplan.requested` | `TASK_TYPE_TALENT_DEV_PLAN = "TALENT_DEV_PLAN"` | `{planId:number, taskToken:string}` |

- 消费方式：与现有 `InterviewCompletedConsumer` 一致，建 3 个薄 `@KafkaListener(topics=..., groupId="zpy-hub")` Consumer 类委托给统一处理器 `TalentAiTaskProcessor`（或分派方法）。所有异常在处理器内部捕获不外抛，防止 Kafka 无限重投。
- 幂等与并发：
  - 解析信封 `eventId` 缺失则忽略；`payload` 必须含对应 `sessionId/batchId/planId` 与 `taskToken`（缺则忽略并记 warn）。
  - `biz_id` 传 `String.valueOf(id)`（`hub_tasks.biz_id` 是 VARCHAR），`insertIfAbsent(taskType, bizId, eventId, inputJson, traceId)` 去重；已存在直接返回。
  - JVM 进程内防并发锁：`ConcurrentHashMap<String, Boolean>`（`putIfAbsent(key, TRUE)` 已存在则直接返回并记 info，在 `finally` 中 remove）。对练使用 `taskType:bizId:taskToken`，以便新一轮重试独立执行。其他任务沿用 `taskType:bizId`。
- 执行步骤（严格按此顺序，HTTP 客户端可写在 `hub/client/TalentHubClient.java`）：
  1. 更新 `hub_tasks` 状态 `RUNNING`（复用 `HubTaskRepository` 现有状态更新方法，先读该类方法签名，不重复造 SQL 表结构）。
  2. GET 拉输入快照：`{baseUrl}/api/talent/internal/...`（见下表 URL），请求头 `X-Internal-Token`，超时 connect 3s / read 15s，校验 HTTP 2xx 且 JSON `code == 0`，取 `data` 作为发给 AI 的请求 JSON 对象；若为 null 视为失败。对练每次尝试（含退避后）均带上前述任务头重新获取输入，过期时按 前述约定终止。若 `data` 里没有 `traceId` 或 `traceId` 为空，Hub 把信封 `traceId` 填入 `data.traceId` 后发给 AI。
  3. 经 `AiQuotaGate` 配额闸（先读 `AiQuotaGate` 源码按其公开方法签名调用，别猜参数；用高优先级/批量语义参照现有 Processor 用法）调 AI 接口（POST 裸 JSON，带 `X-Internal-Token` 与 `Content-Type: application/json`，connect timeout 3s，read timeout：`coach/evaluate` 150s、`talent-insight/*` 120s）。**失败重试**：对网络异常/超时/5xx（含 AI 502/504）最多共尝试 3 次（退避 2s、4s）；对 403（Token 配错）不重试直接失败。
  4. 成功（AI 2xx 且返回合法 JSON 对象）→ 组装回写 body POST 到回调 URL（超时 15s），回写 HTTP 2xx 且 body `code==0` → 更新 `hub_tasks` `DONE`（output 存摘要如 `{overallScore}` 或 `{outcomeType}`，非大段正文）。
  5. 任何终失败 → 尽最大努力向对应回调 URL 发一次 `status="FAILED"` 回调（`taskToken` 原样、`errorMessage` 截断 ≤300 字），并更新 `hub_tasks` `FAILED` 记录 `error_msg`；**业务回调若返回 `code!=0` 只记 warn，不反复重发轰炸**。
- 内部 URL 与回写 body 对照表（`Result` 响应只检查 `code==0`，不读取其它业务含义）：

| 类型 | 拉输入 GET 路径（`data` = AI 请求体） | 发给 AI 的路径 | 回写 POST 路径与 body |
| --- | --- | --- | --- |
| 对练报告 | `/api/talent/internal/coach-sessions/{sessionId}/eval-input` | `POST {aiBaseUrl}/api/ai/coach/evaluate` | `POST {baseUrl}/api/talent/internal/coach-sessions/{sessionId}/report-result` body：`{taskToken, status:"DONE", report:<AI完整返回对象>, overallScore:<AI返回overallScore>, dimensionScores:<AI返回dimensionScores>, guardReport:<AI返回guardReport>, promptVersion:<AI返回promptVersion>, model:<AI返回model>, traceId:<traceId>}`；失败 body `{taskToken, status:"FAILED", errorMessage}` |
| 盘点洞察 | `/api/talent/internal/inventory-batches/{batchId}/insight-input` | `POST {aiBaseUrl}/api/ai/talent-insight/inventory` | `POST {baseUrl}/api/talent/internal/inventory-batches/{batchId}/insight-result` body：`{taskToken, dataHash:<payload里的dataHash>, status:"DONE", aiInsight:<AI完整返回对象>, guardReport:<AI返回guardReport>}`；失败 body `{taskToken, dataHash, status:"FAILED", errorMessage}` |
| 发展建议 | `/api/talent/internal/dev-plans/{planId}/ai-input` | `POST {aiBaseUrl}/api/ai/talent-insight/development` | `POST {baseUrl}/api/talent/internal/dev-plans/{planId}/ai-result` body：`{taskToken, status:"DONE", planResult:<AI完整返回对象>, guardReport:<AI返回guardReport>}`；失败 body `{taskToken, status:"FAILED", errorMessage}` |

- 单测要求（不依赖真实 Kafka/DB/DeepSeek）：Mock `HubTaskRepository`/`HubTaskAdminService` 与 mock HTTP/AI 客户端（把 HTTP 拉输入与 POST AI 封装成可 Mock 的 `TalentHubClient` 接口/类，便于单测注入），覆盖：合法信封→拉输入→调 AI→DONE 回写；同 `eventId` 第二次不执行；同 biz 并发第二次跳过；AI 503 重试 3 次后触发 FAILED 回调且更新 hub_task FAILED；迟到回写由下游业务幂等忽略时 Hub 正常完成。

---

## 6. AI FastAPI 接口精确 JSON 契约（分支 `feat/talent-ai`）

- 只允许修改/创建以下文件（**禁止改 `main.py`、`app/core/config.py`、`app/core/errors.py`、`app/core/internal_auth.py` 及任何现有 M0–M8 文件**，Leader 已在 main 把路由和 `_PATH_REQUIREMENTS` 配好）：
  - 可编辑这 3 个已存在的空路由文件：`app/routers/coach.py`、`app/routers/talent_kb.py`、`app/routers/talent_insight.py`（保持文件里的 `router = APIRouter(prefix=...)` 前缀不变，往里加 `@router.post(...)`）。
  - 新建自有文件：`app/schemas/coach_talent.py`、`app/schemas/talent_kb.py`、`app/schemas/talent_insight.py`；`app/prompts/coach_talent.py`、`app/prompts/talent_insight.py`；`app/services/coach_talent.py`、`app/services/talent_kb.py`、`app/services/talent_insight.py`；`app/graphs/__init__.py`、`app/graphs/coach_turn_graph.py`、`app/graphs/coach_eval_graph.py`、`app/graphs/inventory_insight_graph.py`、`app/graphs/dev_plan_graph.py`；`app/services/talent_milvus.py`；以及测试 `ai-service/tests/test_coach_talent.py`、`test_talent_kb.py`、`test_talent_insight.py`、`test_talent_graphs.py`（建 `ai-service/tests/__init__.py` 可不加）。
- 所有端点**必须在函数首行做内部 Token 鉴权**：参数 `x_internal_token: str | None = Header(default=None, alias="X-Internal-Token")`，调用 `app.core.internal_auth.verify_internal_token(x_internal_token, "<本端点 requirement>")`（requirement 分别为 `AI-CCH-01`、`AI-CCH-02`、`AI-KNB-01`、`AI-KNB-02`、`AI-KNB-03`、`AI-INV-01`、`AI-DVP-01`）。成功返回裸 JSON（FastAPI 默认 dict / response_model 直接输出，**不包 Result**）。
- Pydantic 模型风格参照 `app/schemas/interview.py`：字段名直接用 camelCase（如 `traceId`、`packageId`），`ConfigDict(extra="ignore")`，非法枚举/缺必填字段返回 422（`ValueError` 或 Pydantic 校验走现有 `validation_error_handler`）。
- LLM 调用统一走 `from app.services.llm import get_llm_client`，`await get_llm_client().chat_json(messages, response_schema=..., trace_id=..., requirement=..., prompt_version=..., temperature=..., max_tokens=...)`（先用 Read 确认 `llm.py` 中 `chat_json` 参数名与返回类型）。返回 `LLMError` 时用 `to_ai_error(exc, requirement=..., trace_id=...)` 映射为 `AIError` 抛出。
- 真实 LangGraph 要求：必须 `from langgraph.graph import StateGraph, START, END` 构建并 `.compile()` 4 个真实编译图（在模块级或惰性单例编译一次，不要每次请求重复编译），图内节点是普通 Python async 函数（可用纯 Python 函数计算守卫节点，LLM 节点内 `await` LLM 调用），在 async 服务函数里 `await graph.ainvoke(initial_state)` 执行，图里至少有 1 条 `add_conditional_edges` 条件边（`coach_turn_graph` 守卫失败→repair 分支、`coach_eval_graph` 证据剔除/降级分支、`inventory_insight_graph` 数字守卫重试/规则模板降级分支、`dev_plan_graph` 的 `evidence_gate` → `INSUFFICIENT` vs 生成措施分支——4 个图每个都必须有 `add_conditional_edges`！）。每张图执行时收集 `visitedNodes: list[str]` 写进 `guardReport.visitedNodes` 返回给 Java，验收时可证明图节点真实跑过。

### 6.1 `POST /api/ai/coach/turn`（`AI-CCH-01`，图 `coach_turn_graph`）

请求 JSON：
```json
{
  "traceId": "string|null", "sessionId": 1001, "jobFamily": "投行", "positionTitle": "投行承做岗",
  "kbPackageId": 12, "sanitizedResume": {}, "persona": "表达简洁保守...",
  "publicFacts": [{"factKey": "F_P1", "text": "..."}],
  "unlockedLayers": [{"factKey": "F_IPO_S", "triggerTags": ["S_BACKGROUND"], "layerText": "..."}],
  "unlockedFactKeys": ["F_IPO_S"], "revealedFactKeys": [],
  "history": [{"role": "INTERVIEWER", "text": "..."}],
  "currentQuestion": "请介绍一下这个项目背景",
  "candidateConcerns": [{"concernCode": "C1", "questionHint": "..."}],
  "knowledgeSnippets": [{"itemCode": "...", "kbType": "STAR_METHOD", "title": "...", "content": "..."}],
  "retrievalModeHint": "VECTOR"
}
```
- `coach_turn_graph` 节点：`prepare_context`（拼 prompt 上下文，把 `knowledgeSnippets` 作为参考方法资料放入）→ `generate_candidate_turn`（LLM 1 次）→ `fact_boundary_guard`（代码）→ 条件边（`passed` → `END`；`retry` → `repair_candidate_turn`（带失败原因再调 1 次 LLM）→ `fact_boundary_guard` 二次；若第二次仍失败 → `raise` 失败节点/直接抛 `AIError(code="AI_CANDIDATE_GUARD_REJECTED", status_code=422, requirement="AI-CCH-01")`，HTTP 422）。
- `fact_boundary_guard` 规则：
  - `usedFactKeys` 非空且 ⊆ (`unlockedFactKeys` ∪ `publicFacts` 的 `factKey`)；不在的越界 key 若只是幻觉标签且 `answerText` 不含未解锁内容可记 warning 并剔除非法 key，但若 `unlockedLayers` 只有 0 层却返回非公开 `usedFactKeys` 或数值守卫失败 → 判失败重试。
  - **数字指标守卫（精确定义，防误杀普通措辞）**：用正则 `r"\d+(?:\.\d+)?\s*(?:%|％|万|亿|千|元|人|家|天|个月|倍)"` 以及无单位小数 `r"\d+\.\d+"` 在 `answerText` 中提取「量化指标 token」；白名单数字集合 = 从 `json.dumps(sanitizedResume, ensure_ascii=False)` + 全部 `publicFacts.text` + 全部 `unlockedLayers.layerText` + `currentQuestion` 文本中用 `r"\d+(?:\.\d+)?"` 提取的全部数字字符串（去首尾空白、如 `"4.60"` 规范化去尾零为 `"4.6"`）。任一指标 token 的数值部分不在白名单数字集合 → 判守卫失败（防模型编造未解锁的 `4.6%`）。整数无单位（如「第一」「2 个方向」不含单位词）不纳入强校验，减少误杀。
  - `answerText` 非空、长度 ≤1200 字；禁止出现手机号（`1[3-9]\d{9}`）。
- 成功响应 JSON：
  `{answerText, candidateQuestion (string|null), usedFactKeys: string[], intentTags: string[], retrievalMode: retrievalModeHint或"VECTOR", guardReport: {totalItems, droppedItems:0, retryCount, warnings:[], visitedNodes:[...]}, model, promptVersion:"AI-CCH-01:v1", tokenUsage:{promptTokens, completionTokens, totalTokens}（无法取精确 token 时给估算值，不能缺字段）}`。
  注意：模型返回 `candidateQuestion` 时，外层接口仍返回独立的 `candidateQuestion` 字段；`answerText` 只放回答正文（不要让 prompt 让模型把反问混进 answerText 导致重复，prompt 明确分工）。

### 6.2 `POST /api/ai/coach/evaluate`（`AI-CCH-02`，图 `coach_eval_graph`）

请求 JSON（由 Java `eval-input` `data` 传入）：
```json
{
  "traceId": "...", "sessionId": 1001, "kbPackageId": 12,
  "turns": [{"turnNo": 1, "interviewerText": "面试官确认后的话", "candidateText": "候选人答", "candidateQuestion": "候选人反问|null", "ruleTags": ["S_BACKGROUND"]}],
  "scenarioSnapshot": {"scenarioName": "...", "jobFamily": "投行"},
  "rubricItems": [{"checkpointCode": "CP_1", "dimensionCode": "STAR_PROBE", "label": "个人行动深挖", "itemCode": "ANCHOR-A", "content": "锚点说明", "anchorLevels": {"1":"...","2":"...","3":"...","4":"...","5":"..."}, "weight": 1}],
  "ruleConfigSnapshot": {
    "weights": {"COVERAGE": 25, "STAR_PROBE": 30, "QUESTION_QUALITY": 15, "ANCHOR_FEEDBACK": 15, "ATTRACTION_COMPLIANCE": 15},
    "dimensionNames": {"COVERAGE": "岗位考察覆盖与规划"},
    "anchorLevelScores": {"1": 20, "2": 40, "3": 60, "4": 80, "5": 100},
    "dimensionDeductions": {"ATTRACTION_COMPLIANCE": 10},
    "forbiddenLabelPhrases": []
  }
}
```
- 流程：`retrieve_rubrics`（整理输入 rubricItems 分组）→ `assess_dimensions`（LLM `temperature=0.1`，结构化输出每个 `checkpointCode` 的 `coverageStatus` ∈ `MISSING|MENTIONED|PROBED|EVIDENCED`、`anchorLevel` 1..5、`strengths`、`gaps`、`evidence:[{turnNo, quote}]`、`suggestedFollowUp`；以及整体 `strengths[]`（字符串列表）、`improvementSuggestions`（数组 `{title, detail, evidence:[{turnNo,quote}]}`）、`attractionFeedback`（对象 `{summary, answeredConcerns:[], unansweredConcerns:[]}`）、`summary` 文本）→ `evidence_guard`（代码）→ 条件边（有 invalid 且 `retryCount==0` → `repair_assessment` 重试 LLM 一次后再次 `evidence_guard`；否则 → `compute_scores`）→ `compute_scores`（代码算分）→ `END`。
- `evidence_guard` 代码规则：
  - 只接受输入 `rubricItems` 中存在的 `checkpointCode`，缺失的考察点由代码补齐默认 `MISSING, anchorLevel=1, insufficientEvidence=true, evidence=[]`。
  - 非 `MISSING` 项：逐条校验 `evidence` 里每个 `quote`（去首尾空白）长度 ≥4 且 `quote in turnMap[turnNo].interviewerText`（严格 `in` 子串匹配）；过滤掉不合法的 quote；若过滤后 `evidence` 为空 → 强制把该项改为 `coverageStatus="MISSING"`、`insufficientEvidence=true`（且 `anchorLevel` 保持但得分按 MISSING 规则算 0）。
  - `MISSING` 项：`evidence` 强制设 `[]`。
- `compute_scores` 代码规则（**必须确定性、Java 复算能对上**）：
  - 对每个出现在 `ruleConfigSnapshot.weights` 的 `dimensionCode`：取该维度下所有考察点，逐项得分 = `0`（若 `coverageStatus=="MISSING"`）否则 `anchorLevelScores[str(anchorLevel)]`；维度 `rawScore` = 各项简单平均（四舍五入保留 1 位小数，`Decimal` `ROUND_HALF_UP`）；维度 `weight` = `weights[dim]`（float/int）；`adjustedScore` = `max(0.0, rawScore - float(dimensionDeductions.get(dim, 0)))` 保留 1 位小数；`dimensionName` 取 `dimensionNames.get(dim)` 或默认 5 维名映射（`COVERAGE`→岗位考察覆盖与规划，`STAR_PROBE`→STAR 追问与证据深挖，`QUESTION_QUALITY`→提问质量与节奏把控，`ANCHOR_FEEDBACK`→基于锚点的归纳与校准意识，`ATTRACTION_COMPLIANCE`→人才吸引沟通与职业合规）。
  - `overallScore` = `Σ(adjustedScore * weight) / Σ(weight)`（若权重全 0 则为 0），`ROUND_HALF_UP` 保留 1 位小数。
  - `missedCheckpoints`：从 `MISSING` 与 `MENTIONED` 的考察点生成数组，每项 `{checkpointCode, dimensionCode, label, reasonType:"MISSING"|"SHALLOW", reason, suggestedQuestion: suggestedFollowUp 或默认按 label 生成的追问, itemCode}`（未在 LLM 返回中的缺失项用知识条目 `content` 兜底 `suggestedQuestion`）。
- 响应 JSON：
  `{overallScore, dimensionScores:[{dimensionCode, dimensionName, weight, rawScore, adjustedScore}], report:{checkpoints:[{checkpointCode, dimensionCode, label, coverageStatus, anchorLevel, anchorScore, insufficientEvidence, strengths, gaps, evidence:[{turnNo,quote}], suggestedFollowUp}], missedCheckpoints:[...], strengths:[...], improvementSuggestions:[...], attractionFeedback:{...}, summary}, guardReport:{totalItems, droppedItems, retryCount, warnings:[], visitedNodes:[...]}, model, promptVersion:"AI-CCH-02:v1"}`。
  **注意**：Hub 回写时会同时传 `report`（这里约定为上面整个 AI 返回对象还是内层 report 对象？统一锁定：**AI `/evaluate` 返回的外层 JSON 就包含 `overallScore/dimensionScores/checkpoints/missedCheckpoints/strengths/improvementSuggestions/attractionFeedback/summary/guardReport/model/promptVersion`（平铺不嵌套 `report`）**，Hub 回写 body 里把外层 AI 对象放进 `report` 字段并同时传 `overallScore/dimensionScores/guardReport`；Java `report-result` 把 `body.report` 存进 `report_json`（这样 `report_json` 里也有 `checkpoints/missedCheckpoints/...`），同时 `GET /coach/sessions/{id}/report` 返回 `data.report = report_json`！完美闭环无歧义。**据此本节 AI `/evaluate` 响应格式定为外层平铺**：
  `{overallScore, dimensionScores, checkpoints, missedCheckpoints, strengths, improvementSuggestions, attractionFeedback, summary, guardReport, model, promptVersion}`。)

### 6.3 `talent_kb` 3 个端点（`AI-KNB-01/02/03`）

- Milvus collection：`talent_kb_vec`，字段：`item_pk`（INT64 主键，值 = `itemId`）、`vector`（FLOAT_VECTOR(512)）、`company_id`（INT64）、`package_id`（INT64）、`kb_type`（VARCHAR(32)）、`item_code`（VARCHAR(64)）、`job_family`（VARCHAR(64)，null 存 `""`）、`title`（VARCHAR(256)）、`snippet`（VARCHAR(1024)，存 text 前 900 字）。索引向量 `AUTOINDEX` / `COSINE`（参照 `milvus_store.py` 现有写法与 `pymilvus==2.5.18` API），创建后 `load_collection`；读写前加模块级 `threading.RLock` 并确保 collection loaded（参考 `milvus_store.py` 已加固模式）。本地向量直接复用 `app/services/embedding.py` 里已有的编码函数（先 Read 确认函数名，512 维 CLS+L2 归一化）。`company_id` 字段在 `embed` 请求条目里若未传，需要支持！——**`embed` 请求每个 item 里 Java 必须带 `companyId`（见下方请求格式补充 `companyId`）**，以便 collection 存 `company_id`。
- `POST /api/ai/talent-kb/embed`（`AI-KNB-01`）：
  - 请求：`{packageId:int, items:[{itemId:int, companyId:int, itemCode, kbType, jobFamily:string|null, title, text}]}`（`companyId` 必填在每个 item 内；Java 发送时必须填 `ctx.companyId()`）。
  - 行为：本地 ONNX encode 批量算向量 → upsert Milvus `talent_kb_vec`（`item_pk=itemId` 幂等覆盖）。响应 `{upsertedCount, collection:"talent_kb_vec"}`。若 Milvus 不可用抛 `AIError(code="MILVUS_UNAVAILABLE", status_code=503, requirement="AI-KNB-01")`（Java 会把 `vector_status` 标 FAILED 可重试，不谎报已同步）。
- `POST /api/ai/talent-kb/remove`（`AI-KNB-02`）：请求 `{itemIds?:int[], packageId?:int}`（至少传一个，否则 422）；按 `item_pk in [...]` 或 `package_id == ...` 删除，返回 `{removedCount}`。Milvus 异常抛 503。
- `POST /api/ai/talent-kb/search`（`AI-KNB-03`）：
  - 请求 `{companyId:int, packageId:int, queryText:string(非空), kbTypes?:string[], jobFamily?:string|null, topK?:int=5(钳制1..20)}`。
  - 行为：encode `queryText` → Milvus 向量搜索 filter `package_id == {packageId} && company_id == {companyId}` 拼 `kb_type in [...]`（字符串字面量只许安全白名单字符 `[A-Z_]`，防表达式注入）与 `jobFamily`（若传非空拼 `(job_family == "" || job_family == "<escaped>")`，转义双引号与反斜杠）。成功返回 `{items:[{itemId:int(item_pk), itemCode, kbType?:(可不加), title, snippet, score:float(0..1相似度原值)}], retrievalMode:"VECTOR"}`。
  - **Milvus 连接/查询异常时不抛 500，而是返回 HTTP 200 `{items:[], retrievalMode:"DB_FALLBACK_NEEDED"}`**（由 Java 端降级 PG 检索，如实标 `DB_FALLBACK`）。本地 ONNX 未配置除外（抛 503 `EMBEDDING_NOT_CONFIGURED`）。

### 6.4 `POST /api/ai/talent-insight/inventory`（`AI-INV-01`，图 `inventory_insight_graph`）

请求 JSON（来自 Java `insight-input` 的 `data`）：
```json
{
  "traceId": "...", "batchId": 100, "dataHash": "hex", "ruleConfigVersion": 1,
  "factsSnapshot": {
    "factCatalog": [{"factId": "f_high_potential_pct", "label": "高潜占比", "valueText": "30.0% (36/120)", "numericValue": 30.0}],
    "summaryText": "Java 预生成的确定性事实摘要文本"
  },
  "baselinePendingItems": [{"pendingItemId": "p_123", "label": "...", "bizKey": "...", "detail": "..."}]
}
```
- Java 的 `insight-input` 必须构造 `factsSnapshot.factCatalog`（把核心统计指标逐一列成 `{factId, label, valueText, numericValue}`，至少包含总人数、高潜占比、S+A 占比、关键岗位数、无后备关键岗位数、OPEN 问题数等）和 `baselinePendingItems`（从规则 `issues` 生成基线待核实条目，每个 issue 或汇总问题一个稳定 `pendingItemId` 如 `"issue_<id>"` 或 `"rule_R05"`，条数 ≤50 条优先 BLOCKER/WARNING）。
- 图节点：`verify_snapshot`（收集白名单数字 token 集合：从 `factsSnapshot` 整个 JSON 文本里出现的所有 `\d+(?:\.\d+)?` 数值 + 0/100/整数常见容差不用，只用 JSON 中出现的字面数字规范化）→ `draft_insights`（LLM 1 次，输出 `{factsSummary, analysisClues:[{title, detail, inferenceBasis, factRefs:[]}], pendingQuestions:[{pendingItemId, questionToVerify}]}`）→ `three_way_guard`（代码：① `factsSummary` 中匹配 `r"\d+(?:\.\d+)?\s*(?:%|％|万|亿|人|个|家)"` 的数字部分必须在白名单数字集合内；② 每条 `analysisClues.factRefs` 非空且全部 ∈ `factCatalog.factId` 集合，否则剔除该条 clue 并计 `droppedClues`；③ `pendingVerification` 以 Java `baselinePendingItems` 为基准：按 `pendingItemId` 找 LLM 给的 `questionToVerify`（找不到就用 `baselinePendingItems[i].detail` 或 label 默认生成一句核实问题），输出集合与基线**严格相等**）→ 条件边（事实摘要数字违规且 `retryCount==0` → `repair_facts_summary` 重试 LLM 一次回到 `three_way_guard`；否则若仍数字违规 → 代码分支将 `factsSummary` 替换为 `factsSnapshot.summaryText` 且 `summarySource="RULE_TEMPLATE"`，正常有效则 `summarySource="AI"`）→ `END`。
- 响应 JSON：`{factsSummary, summarySource:"AI"|"RULE_TEMPLATE", analysisClues:[{title, detail, inferenceBasis, factRefs:[]}], pendingVerification:[{pendingItemId, questionToVerify}], guardReport:{droppedClues, retried, warnings:[], visitedNodes:[]}, model, promptVersion:"AI-INV-01:v1"}`。

### 6.5 `POST /api/ai/talent-insight/development`（`AI-DVP-01/02`，图 `dev_plan_graph`）

请求 JSON（来自 Java `ai-input` 的 `data`）：
```json
{
  "traceId": "...", "planId": 300, "employeeRef": "GJ0003",
  "currentJob": {"jobFamily": "投行", "jobLevel": "VP", "positionName": "投行承做岗"},
  "targetPosition": {"positionId": 1, "positionName": "投行项目负责人岗", "jobFamily": "投行"} ,
  "officialEvaluations": [{"refId": "EVAL:10", "evalId": 10, "periodLabel": "2026H1", "performanceRating": "A", "potentialLevel": "HIGH", "successorReadiness": "READY_1Y"}],
  "projects": [{"refId": "PROJECT:5", "projectId": 5, "projectCode": "P1", "projectName": "...", "roleInProject": "核心成员", "outcomeSummary": "..."}],
  "wish": {"refId": "WISH:3", "wishId": 3, "targetDirection": "...", "rotationScope": "LOCAL_ONLY", "preferredActions": ["TRAINING","PROJECT_STRETCH"], "careerInterestText": "...", "concernsText": "..."},
  "competencyRequirements": [{"refId": "COMPETENCY:IT1", "itemCode": "IT1", "title": "...", "dimensionCode": "IB_FIN", "content": "..."}],
  "candidateMeasures": [{"measureId": "MS-TRN-IBDD", "actionType": "TRAINING", "title": "...", "content": "...", "targetDimensions": ["IB_FIN"], "prerequisites": [], "suggestedDuration": "4周", "reviewCadence": "双周复盘"}],
  "evidenceAssessment": {"level": "SUFFICIENT", "checks": {}, "missingItems": [{"code": "...", "label": "...", "reason": "...", "actionHint": "...", "actionRoute": "..."}]},
  "ruleConfigSnapshot": {"forbiddenLabelPhrases": ["不适合做管理", "只能做", "必然晋升"]}
}
```
- 图条件边：`START → evidence_gate`（代码节点读取 `state["evidenceAssessment"]["level"]`）→ **`add_conditional_edges`**：当 `level == "INSUFFICIENT"` → `build_supplement_guide`（**纯代码节点，不调 LLM**，输出 `discussionGuide` 数组 `[{question, purpose}]`，根据 `missingItems` 生成针对性开放式问题与兜底通用问题）→ `END`；否则 → `draft_actions`（LLM 一次）→ `action_guard`（代码）→ 条件边（有非法引用或命中禁词且 `retryCount==0` → `repair_actions` 重试 1 次回到 `action_guard`；否则 → `finalize_actions`）→ `END`。
- `action_guard` 规则：
  - 合法 `measureIds` = `candidateMeasures` 的 `measureId` 集合；`action.measureId` 不在集合内（或为 null）→ 剔除该条。
  - 合法证据 `refIds` = 输入中所有非空 `refId` 集合（`officialEvaluations[].refId`、`projects[].refId`、`wish.refId`、`competencyRequirements[].refId`）；`action.evidenceRefs` 必须非空数组且每个元素 `e.id ∈ refIds`（规范化统一成 `{type: e.type, id: e.id, label: e.label 或对应默认名}`）；剔除不在 `refIds` 的元素后若 `evidenceRefs` 为空 → 剔除整条 action。
  - `actionType` 必须是 4 个合法枚举之一；`stage` 必须是 `SHORT_TERM/MID_TERM/LONG_TERM` 之一（不合法剔除）；若 `wish.rotationScope == "NO_ROTATION"` 且 `action.actionType == "ROTATION"` → 剔除（不强行推员工拒绝的异地轮岗）。
  - 文本（`title + rationale + actionDetail`）命中 `ruleConfigSnapshot.forbiddenLabelPhrases` 任意子串 → 判违规（触发条件边重试 1 次，仍命中该条剔除并记 `guardReport.droppedItems`）。
- `finalize_actions`（代码）：按 3 阶段固定顺序 `SHORT_TERM`（label `短期（0–3个月）`）、`MID_TERM`（`中期（3–12个月）`）、`LONG_TERM`（`中长期（1–3年）`）分组输出 `stages`（3 个 stage 对象都返回，某阶段没措施则 `actions:[]`，不硬凑），为缺失 `actionKey` 的条目补稳定字符串（如 `"act-" + planId + "-" + 序号`）；默认 `isCustom=false`、`evidenceLevel` 默认按整体 `evidenceAssessment.level`（SUFFICIENT→HIGH/MEDIUM 原值保留，PARTIAL→MEDIUM/LOW）。`discussionGuide` 非 `INSUFFICIENT` 时可返回空数组 `[]` 或 LLM 补充的沟通问题。
- 响应 JSON：
  `{outcomeType:"DRAFT"|"NEED_MORE_EVIDENCE", stages:[{stage, stageLabel, actions:[...]}], missingEvidence: <请求原样 missingItems 数组>, discussionGuide:[{question, purpose}]（注意 Java 存表 22 时把该数组包成 {"items": [...]} 或前端兼容数组——**统一 Java 直接存 `discussionGuide` 为对象 `{"items":[...]}` 或直接存数组？契约统一：Java 原样存 AI 返回的数组进 `discussion_guide_json`，`GET /dev/plans/{id}` 的 `data.discussionGuide` 就是数组 `[{question, purpose}]`；E2E 断言 `isinstance(discussionGuide, list)`！**）, guardReport:{totalItems, droppedItems, retryCount, warnings:[], visitedNodes:[]}, model, promptVersion:"AI-DVP-01:v1"}`。

## 7. 内部回写请求体权威清单与 `AI-INV` 洞察存取（覆盖前文任何简写，严格以此为准）

### 7.1 Hub 回写 body 与 Java 内部 Controller 解析

1. `POST /api/talent/internal/coach-sessions/{id}/report-result`（Java 参数用 `JsonNode` 或 `Map<String,Object>` 接收后手工取值，最稳）：
   - 公共：`taskToken`（必填字符串）、`status`（`"DONE"` 或 `"FAILED"`）、`errorMessage`（失败时字符串）。
   - `status=="DONE"` 时：`report`（**AI `/coach/evaluate` 返回的完整扁平 JSON 对象**，含 `checkpoints/missedCheckpoints/strengths/improvementSuggestions/attractionFeedback/summary`）、`overallScore`（number）、`dimensionScores`（数组）、`guardReport`（对象）、`promptVersion`（string）、`model`（string）、`traceId`（string）。
   - Java 落库：`report_json` 列存整个 `report` 对象（序列化为 JSON 字符串写 `::jsonb`）；`GET /coach/sessions/{id}/report` 的 `data.report` 直接返回该对象，并在 `data` 顶层也放 `overallScore` 与 `dimensionScores`（这样前端既可以 `data.dimensionScores` 也可以 `data.report.missedCheckpoints` 取数）。

2. `POST /api/talent/internal/inventory-batches/{id}/insight-result`：
   - 公共：`taskToken`、`status`、`dataHash`、`errorMessage`。
   - `status=="DONE"` 时：`aiInsight` = AI `/talent-insight/inventory` 完整返回对象（`{factsSummary, summarySource, analysisClues, pendingVerification, guardReport, model, promptVersion}`）。
   - Java 落库：把完整 `aiInsight` 对象存入 `ai_insight_json`，`ai_guard_report` 存 `guardReport`（或 `aiInsight.guardReport`）。
   - `GET /inventory/batches/{id}/insights` 的 `data`：`{insightStatus, dataFacts:<从当前 stats_snapshot 提取的摘要对象，始终 Java 生成>, factsSummaryText: aiInsight?.factsSummary ?? null, summarySource: aiInsight?.summarySource ?? "RULE_TEMPLATE", analysisClues: aiInsight?.analysisClues ?? [], pendingVerification: <把 aiInsight.pendingVerification 与当前批次 issues 状态合并后的数组，每项 {pendingItemId, label, questionToVerify, status}>（若无 AI 结果则用规则基线默认问题文案生成）, guardReport: aiGuardReport, generatedAt, model: aiInsight?.model ?? null}`。

3. `POST /api/talent/internal/dev-plans/{id}/ai-result`：
   - 公共：`taskToken`、`status`、`errorMessage`。
   - `status=="DONE"` 时：`planResult` = AI `/talent-insight/development` 完整返回对象（`outcomeType` `"DRAFT"|"NEED_MORE_EVIDENCE"`、`stages` 数组、`missingEvidence` 数组、`discussionGuide` **数组**、`guardReport`、`model`、`promptVersion`），外层另有 `guardReport`。
   - Java 落库：
     - 若 `planResult.outcomeType == "NEED_MORE_EVIDENCE"`：更新 `status='NEED_MORE_EVIDENCE'`、`generation_status='DONE'`，`missing_evidence` 存 `planResult.missingEvidence` 数组（非空，若空用本地 `evidence_snapshot` 里的缺失项补齐），`discussion_guide_json` 存 **`planResult.discussionGuide` 数组本身**（JSON 数组直接写 `::jsonb`），`ai_draft_json` 与 `current_draft_json` 可存 `null`（或空 stages 对象，统一存 `{"stages":[]}` 方便前端防御）。
     - 否则（`DRAFT`）：Java 做二次守卫（见 §4 第 5 点、§6.5 与 §7.1 规则一致）过滤 `planResult.stages` 内非法 action 后得到 `validStages`；构造 `draftObj = {"outcomeType":"DRAFT", "stages": validStages}` 同时存入 `ai_draft_json` 和 `current_draft_json`（两列初始完全相同，后续人工编辑只改 `current_draft_json`），插表 23 `revision=1` 的 `draft_snapshot` 也存 `draftObj`。`status='DRAFT'`、`generation_status='DONE'`、`missing_evidence` 存 `planResult.missingEvidence` 数组。
   - `GET /dev/plans/{id}` 的 `data.aiDraft` 与 `data.currentDraft` 因此都是 `{outcomeType?, stages:[...]}` 结构，前端遍历 `draft?.stages` 即可；`data.discussionGuide` 是数组 `[{question, purpose}]`（或 null）。

### 7.2 `AI-KNB-03 search` 响应 item 补充字段

`POST /api/ai/talent-kb/search` 返回的每个 `items` 元素统一为：
`{"itemId": <int>, "itemCode": "<str>", "kbType": "<str>", "title": "<str>", "snippet": "<str>", "score": <float>}`（Milvus `query/search` 的 `output_fields` 必须包含 `["item_code", "kb_type", "title", "snippet"]`）。

---

## 8. `AUDIT-LOG` 代理边界（分支 `feat/talent-audit-log`）

- **只允许修改以下范围内的文件**（先 Grep 确认再改）：
  1. `backend/zpy-analytics-service/` 内所有包含 `"ADMIN_OP"` 或 `AUDIT_LOG_TYPES` 或日志类型提示的 `.java` 文件（典型：`AuditLogService.java`、`AnalyticsRepository.java`，以及若 `AnalyticsExportService.java` / Controller 校验枚举有引用也一并改）和它们在 `src/test/` 下对应的测试文件。
  2. `frontend/apps/admin-web/` 内 Grep `ADMIN_OP` 命中的 `.ts` / `.vue` 文件（典型：`src/views/LogsView.vue`、`src/api/analytics.ts` 或常量映射文件）及 `meta.ts` 若含该类型枚举。
- **不得修改其它任何模块/文件**（不改 `pom.xml`、不改 `application.yml`）。
- 功能要求：把第 7 个日志类型 `TALENT_AUDIT`（中文标签「人才管理操作」）完整接入现有审计日志聚合：
  - `talent_svc.talent_audit_events` 列：`id, company_id, actor_user_id, actor_type, action, target_type, target_id, summary, before_after, trace_id, created_at`。映射到现有 `AuditLogRow` / `AuditLogItem` 字段时先读现有 `AuditLogRow` record 定义与现有 6 个来源 SQL 的列对齐方式（如 `operatorId=actor_user_id`、`action/decision` 列、targetType 用表里的 `target_type`、`targetId` 用 `target_id`、`detail/reason` 用 `summary`、`createdAt` 用 `created_at`），保证 `type=TALENT_AUDIT` 单独查询和 `type` 不传（全部类型合并）时 `UNION ALL` 列数、类型、顺序完全一致，`ORDER BY created_at DESC` 全局分页正确。
  - 单源查询与异常降级 `auditLogRowsBySource` 路径都必须支持 `TALENT_AUDIT`；`TYPE_HINT` 文案加入 `TALENT_AUDIT`；导出 CSV（若 export 对 `type` 有白名单校验）同步放行 `TALENT_AUDIT` 并保持公式中和；`targetType` 在前端标签映射里对人才域对象类型显示友好中文（缺映射时回退原值即可，不崩）。
  - 单测：仿照 `AuditLogService` 现有测试补 `TALENT_AUDIT` 合法类型、非法类型仍 `10002`、聚合与降级查询包含第 7 源的测试用例。
- 自测构建命令（在独立 worktree 根目录执行，只构建本模块，不 `install` 不 `-am`，不占用运行中的 8108 端口）：
  - `export JAVA_HOME=/e/Develop/JDK17 && /c/Users/yixin/.m2/wrapper/dists/apache-maven-3.9.9-bin/33b4b2b4/apache-maven-3.9.9/bin/mvn -q -pl zpy-analytics-service test`（cwd 在 `<worktree>/backend`）。
  - 前端若改了 `admin-web`：在 `<worktree>/frontend` 先 `pnpm install --frozen-lockfile`，再 `pnpm --filter admin-web build`。

---

## 9. 前端 4 个页面代理边界与交互规格（各在独立 worktree 分支）

**所有前端代理共同红线**：
- **只允许编辑分给你的 `.vue` 页面文件**，以及在你专属目录 `src/components/talent/<你的专属子目录>/` 或 `src/composables/talent/<你的专属子目录>/` 下新建 `.vue`/`.ts` 文件。
- **禁止修改**：`src/router/**`、`src/layouts/**`、`src/stores/**`、`src/api/**`、`src/main.ts`、`src/App.vue`、`package.json`、`vite.config.ts`、其它不属于你的 `views/*.vue` 或 `views/talent/*.vue`、公共 `theme.css`（如需自定义样式直接写在你 `.vue` 的 `<style scoped>` 里）。
- 接口调用**必须用已预置的 `src/api/*.ts` 导出函数**（先 Read 这些文件看参数/返回类型和 `fetchBinary/saveBlob`）。类型不匹配时用局部类型断言转换，不去改 API 文件。
- 所有页面真实调后端接口，**严禁在前端写死假员工/假报告数组冒充真实数据**。必须有：`loading` 骨架或 loading 状态、接口失败时的 `el-alert`（展示 `err.message`）+ 重试按钮、无数据时的 `el-empty`（中文文案具体，如「暂无盘点批次，点击右上角新建批次」）。页面中不得出现「页面建设中」字样，不使用 emoji。
- 视觉沿用「云图与坐标纸」设计系统 CSS 变量（`var(--zpy-paper)`、`var(--zpy-surface)`、`var(--zpy-ink)`、`var(--zpy-ink-2, ...)`、`var(--zpy-accent)`、`var(--zpy-line)`，文字 `.zpy-display`、数字 `.zpy-num`、小标 `.zpy-eyebrow`）+ Element Plus 组件；桌面宽屏 1280–1600px 美观、留白与对齐讲究、层次清晰，证据来源标签与徽标有明确视觉区分。注意 Element Plus `el-select` 在自动化测试时要点 `.el-select__wrapper`，尽量给关键按钮/区域加语义化 class 或 `data-testid` 属性（方便后续 CDP 测试）。
- 构建自测：在 worktree 的 `frontend/` 目录先跑一次 `pnpm install --frozen-lockfile`，再运行 `pnpm --filter hr-web build`（内部为 `vue-tsc --noEmit && vite build`，写自己 worktree 的 dist 无冲突），0 TS 错误方可提交。
- 页面间跳转统一用 `useRouter().push(...)`，路径与路由表严格一致（参数名 `:id`、`:employeeId`）。

### 9.1 `FE-COACH` 代理（分支 `feat/talent-fe-coach`，组件子目录 `components/talent/coach/`）
负责 4 个页面文件：`src/views/talent/TalentDashboardView.vue`、`CoachHallView.vue`、`CoachSessionView.vue`、`CoachReportView.vue`（路径 `/talent/dashboard`、`/talent/coach`、`/talent/coach/:id/session`、`/talent/coach/:id/report`）。交互按 `PRD_GUOJIN_ADAPTATION.md` P01–P04 与契约 §2.2 字段实现，特别落实：
- P03 对练室只调 `getCoachSession` 拿会话（若返回非本人/状态不可进入显示错误提示与返回大厅按钮），顶部常驻语音/情绪/非语言边界横幅；语音用浏览器 `MediaRecorder` 或 WebAudio 录制 WAV（项目无外部音频库，纯 Web Audio API `AudioContext` + `ScriptProcessor`/Analyser 简单 PCM 采集或 MediaRecorder 录制后转 16k WAV —— **注意现有 `h5-web/src/utils/wav.ts` 已实现 16kHz WAV 编码逻辑，可读它作为参考在 `components/talent/coach/` 下写自己的 WAV 编码器**，浏览器兼容性优先：用 `AudioContext` 采集 Float32 转 Int16 写 44 字节 RIFF WAV 头最稳，不依赖 MediaRecorder mimetype 编码 Ogg/WebM）；录音停止后调 `transcribeCoachAudio` 把返回 `rawAsrText` 填入文本输入框展示并保留原始文本对照，用户点发送才调 `submitCoachTurn`。
- P03 发送时生成 `crypto.randomUUID()` 作为 `clientTurnId`（网络失败重试同一个输入草稿保持同一个 `clientTurnId`，成功后清空草稿并生成下一个 UUID）。`turns` 直接以会话接口返回为准渲染（提交成功后可把返回的 `turn` 追加到本地数组避免立即多一次拉取）。`tts` 播报开关默认关，`fetchCoachTts` 拿 Blob 播放并处理 `URL.revokeObjectURL`。
- P04 报告页证据 quote 点击后滚动到 `turn-${turnNo}` DOM id 卡片并加高亮 CSS class；展示 `revealedPlaybook`（全部隐藏层标注本场是否解锁、哪一轮释放）；人工复核表单调 `addCoachReportReview`；报告未就绪时轮询 `getCoachReport`（间隔 2.5s，最多 40 次，超时提示可刷新），失败状态给「重新生成报告」「返回继续对练」按钮调对应接口。

### 9.2 `FE-INV` 代理（分支 `feat/talent-fe-inv`，组件子目录 `components/talent/inventory/`）
负责 4 个页面文件：`InventoryListView.vue`、`InventoryImportView.vue`、`InventoryAnalysisView.vue`、`InventoryCalibrationView.vue`（路径 `/talent/inventory` 及 `/:id/import|analysis|calibration`）。按 PRD P05–P08 与契约 §2.3 字段实现，特别落实：
- 4 个盘点页顶部共享本批次导航条（4 个 Tab 或按钮跳转 `import / analysis / calibration` + 批次标题/状态徽标/当前 revision），批次 ID 从 `route.params.id` 取 `Number(...)`；每次写操作取最新 `batch.version` 作 `expectedVersion`（写成功后更新本地 `batch.version = resp.version` 或重拉批次）。
- 导入页支持 `samplePackageCode` 按钮一键载入（调 `importInventorySample`）和真实 Excel/CSV 上传（调 `uploadInventoryFiles`）；上传返回 `ignoredSensitiveColumns` 非空时用醒目的 `el-alert` 展示「已按最小化原则忽略 N 个敏感列（列出列名），未写入数据库」；人数对账表用 `getInventoryReconcile` 渲染；异常列表按类别 Tab 或筛选调 `getInventoryIssues`（`ruleCode`/`severity`/`status` 参数），原始行抽屉调 `getInventoryStagingRows` 展示 `rawJson`；ACK 弹窗调 `ackInventoryIssue`。
- 分析页九宫格用纯 CSS Grid 画 3×3 矩阵卡片（不要引新 npm 包），`perfDist/potentialDist` 用横向条形 CSS 条（宽度 = pct%），职级金字塔用分组横条，后备表用 `el-table`；`CALIBRATION_DRAFT` 模式加醒目的「校准草案 · 未生效」水印横幅；三栏 AI 解读严格调 `getInventoryInsights` 分 3 张卡渲染（数据事实卡同时直接引用 `getInventoryStats` 的数字保证无 AI 也完整）。
- 校准页改 `proposedPerf/proposedPotential/proposedReadiness` 时前端预检：有改动则 `reasonCode/reasonDetail/evidenceNote` 必填（`reasonDetail`、`evidenceNote` 长度 <10 给出提示并禁提交）；保存成功更新 `batchVersion`；提交/撤回/批准/驳回按钮按权限（从 `useTalentStore()` `hasPerm(...)`）和 `status` 显示；若 `inv:approve` 权限存在且当前用户 ID 等于 `batch.submittedBy`，显示「您是本批次提交人，禁止自审」禁用提示；`APPROVED` 显示绿色正式生效横幅；侧边/抽屉展示 `getInventoryApprovals` 审批时间线。

### 9.3 `FE-DEV` 代理（分支 `feat/talent-fe-dev`，组件子目录 `components/talent/dev/`）
负责 3 个页面文件：`DevelopmentListView.vue`、`DevelopmentDetailView.vue`、`MyDevelopmentView.vue`（路径 `/talent/development`、`/talent/development/:employeeId`、`/talent/my-development`）。按 PRD P09–P11 与契约 §2.4 字段实现，特别落实：
- 详情页用 `getDevEmployeeDetail` 渲染 4 张证据卡与 `evidenceAssessment` 完备度徽标、`missingItems` 卡片（含跳转到 `item.actionRoute` 的补充按钮）及「补充已核实项目经历」弹窗（`addDevEmployeeProject`）。
- 生成计划调 `createDevPlan` 后用 `getDevPlan` 每 2.5s 轮询直到 `status` 不在 `GENERATING`（最多 50 次）；`NEED_MORE_EVIDENCE` 时展示 `missingEvidence` 与 `discussionGuide` 数组（`[{question, purpose}]`）且不渲染空措施编辑区硬凑；`DRAFT` 时左栏渲染 `aiDraft.stages` 只读、右栏渲染深拷贝到本地响应式对象编辑 `currentDraft.stages`（支持改文本、删措施、从 `listKbPackages`/`getKbPackage` 拉已发布包的 `DEV_MEASURE` 条目作为下拉新增措施模板——也可提供「从措施库添加」对话框调知识包接口取 `DEV_MEASURE` 条目；若嫌跨接口复杂，允许「添加自定义措施」表单填标题/类型/做法，`measureId` 填措施库已有项或自定义 `isCustom=true`（后端编辑保存允许 `isCustom=true` 的自定义条目不强制 `measureId`——此处给 DEVELOPMENT 后端补充明确：**人工编辑保存 `PUT /draft` 时，对于 `isCustom===true` 且 `title/actionDetail` 非空的自定义条目，允许 `measureId` 为 null 通过保存校验，但 AI 生成回调里的条目仍必须来自 `candidateMeasures`**，防 AI 瞎编课程编号但尊重人工编辑自由））。
- 每条建议的证据角标点击打开 `el-drawer` 展示 `evidenceRefs` 与 `evidenceSnapshot` 中匹配的内容摘要；保存修改调 `saveDevPlanDraft` 展示 `diffSummary` 与 `warnings`；「修订历史」抽屉调 `getDevPlanRevisions` 支持恢复某版本；「确认定稿」弹窗确认后调 `confirmDevPlan`；沟通流水与导出用 `addDevPlanCommunication`/`exportDevPlan`。
- `MyDevelopmentView` 用 `getMyWish/submitMyWish/withdrawMyWish` 与 `getMySharedPlans`（也可对列表中每项调 `getDevPlan(id)` 获取员工裁剪视图，因 `/dev/my/plans` 返回数组元素就是共享视图）；表单严格做有效期与必填校验，历史意愿版本折叠展示，员工反馈调 `addDevPlanCommunication(planId, {employeeFeedback})`。

### 9.4 `FE-KB` 代理（分支 `feat/talent-fe-kb`，组件子目录 `components/talent/kb/`）
负责 3 个页面文件：`KnowledgeBaseView.vue`、`RulesConfigView.vue`、`TalentAccessView.vue`（路径 `/talent/knowledge`、`/talent/rules`、`/talent/access`）。按 PRD P12–P14 与契约 §2.1 实现，特别落实：
- 知识页五类 Tab（`COMPETENCY`/`STAR_METHOD`/`ANCHOR`/`ATTRACTION`/`DEV_MEASURE`）用 `el-tabs`；包版本下拉只读用户看 `PUBLISHED`（`hasPerm('kb:manage')` 才显示草稿）；条目编辑抽屉按 `kbType` 用表单控件编辑 `structured` 子字段（锚点 `levels` 5 级循环 5 个输入框；STAR `triggerKeywords` 用逗号分隔输入转字符串数组或 `el-select multiple allow-create`；`DEV_MEASURE` 的 `targetDimensions/applicableJobFamilies` 多选），保存时把 `structured` 作为对象传给 `createKbItem`/`updateKbItem`（契约要求后端接收/返回 JSON 对象）。
- 「试检索」弹窗输入 queryText 调 `previewKbSearch` 展示返回 `items` 的 `title/snippet/score/source`；发布弹窗展示 `validationErrors`（若接口详情给了预检错误或后端 `publish` 返回 `43011` 直接 `ElMessage.error(err.message)` 并展示 `validationErrors`）；「版本对比」选另一个包 ID 调 `getKbPackageDiff` 展示新增/删除/修改列表。
- 规则页三大 Tab：`INVENTORY`（12 条规则参数表单：为保持通用且不丢字段，常用数值参数用数字输入框绑定到 `configJson.inventory[ruleCode].params[key]`，严重级 `severity` 下拉、开关 `enabled` switch，同时提供折叠「查看完整 JSON 参数」只读 `<pre>` 展示保证透明）、`COACH_SCORE`（5 个维度权重数字输入，实时计算总和显示，非 100% 红字提示且禁用发布按钮；锚点 1–5 映射分输入）、`DEV_GATE`（`minOfficialEvals`/`minProjects` 数字输入）。试跑按钮对 `INVENTORY` 弹窗输入已有 `batchId` 调 `trialRunRuleConfig(id, batchId)`，其余直接调 `trialRunRuleConfig(id)` 展示返回 JSON 结果。新建草稿基于当前 active 配置复制（`createRuleConfig({ruleSet, fromConfigId})`）。
- 权限页用 `listTalentMembers`（注意后端按行返回 memberRole，前端可以按行直接展示与编辑，简单准确）+ `getOrgTree` 拍平成带缩进名称的部门下拉 + `getKbPackage` 不需要；编辑弹窗调 `createTalentMemberRole` / `updateTalentMemberRole` / `deleteTalentMemberRole`；权限点多选用 23 个权限常量硬编码中文 label 列表放在你的组件文件里（只读静态文案，非业务假数据）；员工 ID `employeeId` 允许输入数字或先展示已绑定值（页面上同时提示「绑定员工档案后，该用户可在『我的发展意愿』以本人身份填报」）。

---

## 10. 演示账号与种子绑定规则（KB-ORG 种子与测试脚本统一依据）

演示 5 账号（由部署引导脚本 `scripts/e2e/bootstrap_guojin_demo.py` 通过真实公开 API 创建：注册 HR 用户 → 王人力建公司并提交认证 → admin 账号 `13800000000` 登录审批企业通过（若 admin 默认密码不匹配用本地种子密码）→ 王人力 `POST /api/company/members` 邀请另外 4 个手机号 → 王人力调 `/api/talent/me/initialize-owner` 初始化种子 → 王人力调 `POST /api/talent/members/roles` 指派下表角色）：

统一密码：`Zpy@123456`

| 手机号 | 昵称 | `role_code` | `scopeOrgId` | `extraPermissions` | 绑定员工档案 `employee_no`（部门要求） |
| --- | --- | --- | --- | --- | --- |
| `13988000001` | 王人力（演示） | `HR_MANAGER` | null（全公司） | `["inv:approve"]` | `GJ0001`（必须在 `HRD` 人力资源部） |
| `13988000002` | 李投行（演示） | `BIZ_MANAGER` | `org_code='IB'` 的 id | `[]` | `GJ0002`（在 `IB` 投行部） |
| `13988000003` | 张面试（演示） | `INTERVIEWER` | null | `[]` | `GJ0003`（必须在 `IB` 投行部，职级 `VP`、岗位 `IB-EXEC`） |
| `13988000004` | 赵复核（演示） | `REVIEWER` | null | `[]` | `GJ0004`（在 `RC` 风控合规部） |
| `13988000005` | 陈研究（演示） | `BIZ_MANAGER` | `org_code='RS'` 的 id | `["inv:approve"]` | `GJ0005`（在 `RS` 研究部） |

**对 `KbOrgSeedContributor` 的硬性种子要求**：
1. 部门编码必须含：`IB`（投行部）、`IB-MA`（并购组，parent=`IB`）、`RS`（研究部）、`WM`（财富管理部）、`FT`（金融科技部）、`RC`（风控合规部）、`HRD`（人力资源部）。
2. 岗位编码必须含 `IB-EXEC`（投行承做岗，关键岗位，minSuccessors=2）、`IB-PM`（投行项目负责人岗，关键岗位，minSuccessors=2）、`RS-LEAD`（资深研究负责人岗，关键岗位，minSuccessors=2）、`RS-ANALYST`（行业研究岗）、`WM-ADVISOR`（财富管理投顾岗，普通或关键按种子注明）、`FT-DEV`（金融科技研发岗）、`RC-COMPLY`（合规管理岗）等，覆盖 120 名员工所在岗位。
3. `GJ0001`–`GJ0120` 共 120 名虚构员工（`display_name` 用虚构中文姓名如「林晓川」或「模拟员工001」，不用真实名人）；其中 `GJ0003` 为投行部 `IB-EXEC`、`job_level='VP'`、`performance_rating='A'`、`potential_level='HIGH'`；全员底表（供测试包生成的基准数据）中 `GJ0003` 的绩效为 `A`、潜力 `HIGH`（正常包数据里保留）。
4. 为 `GJ0001`–`GJ0020`（含 `GJ0003`）各插入至少 1–2 条已核实项目经历到 `talent_employee_projects`（`project_code` 如 `PRJ-GJ0003-1`，`source_type='IMPORT'`，`verification_status='VERIFIED'`，`role_in_project` 非空，`outcome_summary` 有具体业务描述与合理量化成果），这样发展门禁在项目维度已具备，差异只体现在「是否已审批正式评价」与「是否填了有效意愿」，便于演示证据门禁精确触发。
5. 默认已发布知识包必须包含 5 类知识条目，且：
   - 5 个识人反馈维度编码固定为 `COVERAGE`、`STAR_PROBE`、`QUESTION_QUALITY`、`ANCHOR_FEEDBACK`、`ATTRACTION_COMPLIANCE`（中文名按契约 §6.2 默认映射），每个维度都要有对应 `ANCHOR` 条目（`structured.levels` 含 level 1–5 完整 5 档）和 `COMPETENCY`/`focus` 考察点；`ANCHOR` 条目的 `dimensionCode` 填上述 5 个之一。
   - `COACH_SCORE` active 配置的 `config_json`（**直接平铺键**，不要嵌套在 `coachScore` 子对象里，方便 Java 与 Python 直接读取）：`{"weights":{"COVERAGE":25,"STAR_PROBE":30,"QUESTION_QUALITY":15,"ANCHOR_FEEDBACK":15,"ATTRACTION_COMPLIANCE":15}, "dimensionNames":{"COVERAGE":"岗位考察覆盖与规划","STAR_PROBE":"STAR 追问与证据深挖","QUESTION_QUALITY":"提问质量与节奏把控","ANCHOR_FEEDBACK":"基于锚点的归纳与校准意识","ATTRACTION_COMPLIANCE":"人才吸引沟通与职业合规"}, "anchorLevelScores":{"1":20,"2":40,"3":60,"4":80,"5":100}, "dimensionDeductions":{"COVERAGE":0,"STAR_PROBE":0,"QUESTION_QUALITY":0,"ANCHOR_FEEDBACK":0,"ATTRACTION_COMPLIANCE":0}, "forbiddenLabelPhrases":["不适合做管理","只能做","必然晋升","直接淘汰"]}`（`ruleConfigSnapshot` 可直接把 `COACH_SCORE.config_json` 传给 AI）。
   - `INVENTORY` active 配置的 `config_json`（平铺 `R01...` 键到顶层或放 `inventory` 子对象，INVENTORY 代理两者兼容读，种子建议平铺放顶层，键名为 `R01_REQUIRED_MISSING` … `R12_SCOPE_VIOLATION`）：参数按 PRD §5.1.3 与 §5.3.3（含 `R07_RATIO_OUT_OF_RANGE` 的 `highPotentialMaxPct:20.0, perfAboveAMaxPct:30.0`；`R09_KEY_POSITION_SUCCESSOR_GAP` 的 `minSuccessorsPerKeyPosition:2, minReadyNowPerKeyPosition:0`；`R10_PIPELINE_STRUCTURE_GAP` 的 `inversionMaxRatio:2.0, minAdjacentLevelRatio:0.3`）。
   - `DEV_GATE` active 配置的 `config_json`：`{"minOfficialEvals":1, "minProjects":1, "forbiddenLabelPhrases":["不适合做管理","只能做","必然晋升","直接淘汰","永远无法","定型为"]}`。

---

## 11. Leader 集成与验收命令速查

- JDK17：`export JAVA_HOME=/e/Develop/JDK17`；Maven：`/c/Users/yixin/.m2/wrapper/dists/apache-maven-3.9.9-bin/33b4b2b4/apache-maven-3.9.9/bin/mvn`。
- 全量后端安装/单测：在 `backend/` 运行 `$MVN -q install`（只有 leader 在 main 跑）。
- 单模块测试（worktree 内）：`$MVN -q -pl zpy-talent-service test`（不加 `install` 不碰 `~/.m2`）。
- 前端构建：worktree `frontend/` 下先 `pnpm install --frozen-lockfile`，再 `pnpm --filter hr-web build`（或 admin-web）。
- AI 本地测试：worktree `ai-service/` 下用主仓 venv：`/e/My_project/ZhiPinYunTu/ai-service/.venv/Scripts/python.exe`；加载 Key 用 `set -a; source /e/My_project/ZhiPinYunTu/ai-service/.env; set +a`（绝不打印 Key）；模型目录若 worktree 无 `models/`，先 `cp -r /e/My_project/ZhiPinYunTu/ai-service/models ./models`（`models/` 在 `.gitignore` 中不会提交）；测试 uvicorn 用端口 `18300`，测完按 PID 杀干净，不留后台进程、不弹可见窗口。

