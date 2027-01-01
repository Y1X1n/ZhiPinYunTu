# 国金证券命题改造执行台账（STATUS）

> 当前状态：**开发与合并全部完成，进入交付验收与实测证据固化阶段**（最新状态与全部实测数字以 [docs/ACCEPTANCE_GUOJIN.md](../ACCEPTANCE_GUOJIN.md) 为准）。
>
> - 交付分支：`guojin`（已推送 `origin/guojin`；`main` 保持原招聘平台代码不变）
> - 用户授权：2026-12-22 明确「接着跑吧允许多子代理并行开发」「这个项目你可以单开一个guojin分支」「接着做 做到贴合题目要求」，全程持续自主推进。
> - 方案基线：`docs/PRD_GUOJIN_ADAPTATION.md`（T-01~T-18、D23–D34、25 张表、14 页面）+ `docs/TALENT_CONTRACTS.md` v1.0（D23–D34 同步并入 `docs/PRD.md` v2.0）。

## 1. 分支与并行合并总账（全部已合并进 `guojin`）

并行策略：由 leader 手工 `git worktree add -b <branch> <绝对路径> <明确基线commit>` 锁基线、严格文件边界、子代理只跑 Mockito 单测（禁 `@SpringBootTest` 起 Tomcat 抢端口/连共享库）、leader 合并后亲自复跑测试与真实全栈 E2E。全部工作树与临时分支在收尾时已清理（清理前校验分支已合并或树内容等价于基线 commit，脏工作树已先打包备份到本机 `%TEMP%`；含 `node_modules` 链接目录先安全摘除 1110 个 junction 再删目录，主仓库 `node_modules` 完好）。当前仅保留 `main`、`guojin` 两个本地分支与主工作树。

| 工作流 | 落地包 / 路径 | 合并与 leader 复验结果 |
| --- | --- | --- |
| G0 基线与契约（leader 直接编写） | `zpy-talent-service` 骨架、Flyway V1–V4（25 表 + `reject_append_only_mutation()` 函数 + 只追加触发器 + 表 19 正式评价触发器）、`TalentAccessGuard`（23 权限点）、`TalentErrorCode`、父 `pom.xml`、网关 `Path=/api/talent/**` 路由与 `InternalBoundaryFilter` | 提交 `70fc423`；25 表在真实 PG16 迁移通过；单测绿 |
| 盘点纯内核（leader 直接编写，commit `0f3b5f5`） | `inventory/core/`：XLSX/CSV 解析与敏感列丢弃、3 套受控测试包 `.xlsx` 生成、模板 zip、12 规则 `InventoryRuleEngine`、统计/九宫格/梯队/后备 `InventoryStatsCalculator` | 单测验证 `NORMAL_SEED` 0 BLOCKER 0 WARNING、问题包触发对应规则、比例分母 0 为 null |
| KB-ORG Java（知识/组织/权限/规则配置） | `orgmember/**`、`kb/**`、`rulecfg/**`、`KbOrgSeedContributor`、`controller/{orgmember,kb}` | 已合并；leader 全模块单测 345 项 0 失败 |
| 对练 Java 后端 | `coach/**`、`CoachSeedContributor`、`talent-seed/` JSON、`controller/coach/**` | 已合并；leader 补修 `requireSessionReadAccess`（非本人仅 `COMPLETED` 可看，封堵进行中会话与录音越权读取） |
| 发展 Java 后端 | `development/**`、`DevOfflineGenerator`、`controller/development/**` | 已合并；证据门禁、`aiDraft` 只读保护、revision diff、并发版本守卫、离线双分支 |
| 盘点导入与校准审批（INV-IMPORT / INV-APPROVAL） | `inventory/importing/**`、`inventory/approval/**` | 已合并；leader 联调抓出并修复：`insertStagingRows` 动态 SQL 补 `RETURNING id`（修「查询没有返回任何行」）、补 `GET /batches/{id}` 映射与 `getBatchDetail`、批次查询补 `submitSnapshotHash` |
| 4 个前端工作流（FE-KB / FE-COACH / FE-INV / FE-DEV） | `hr-web` 14 个 `views/talent/*.vue` 与 `components/talent/**`；leader 写 `api/talent*.ts`、`stores/talent.ts`、路由与守卫、`MainLayout` 动态菜单、`LoginView` 演示填充卡与默认跳转 | 四组全部合并；`vue-tsc --noEmit` 0 错误、`vite build` 成功；leader 精修界面代码字段文案与离线来源标签（含发展 `guardReport.model` 读取补全与「离线规则引擎生成（非大模型）」标签） |
| AI 7 端点与 4 张 LangGraph 图 | `graphs/{coach_turn,coach_eval,inventory_insight,dev_plan}_graph.py`、`services/{coach_talent,talent_kb,talent_milvus,talent_insight}.py`、3 个 router、prompts/schemas | 已合并；leader 统一用装饰器 `internal_guard` 保证 403 优先于 422，并补 `test_internal_auth_precedence.py`（7 端点） |
| Hub 三类异步任务 | `TalentHubClient`（每次请求 `freshClient()`、显式 `HTTP_1_1`）、`TalentHubException`、`TalentAiTaskProcessor`、3 个 Consumer、`TASK_TYPES` 注册 | 已合并；leader 复跑 Hub 模块单测 **148** 项全绿；联调期修 `Connection` 受限头问题与 `IOException` 堆栈日志 |
| 第 7 源审计聚合 | analytics `AnalyticsRepository` / `AuditLogService` / `TALENT_AUDIT` + admin-web 日志源文案 | 已合并；analytics 模块单测 **130** 项 0 失败；UI 截图 `ui_10_admin_talent_logs.png` |
| 文档与交付手册 | PRD/契约/错误码/README + `docs/guojin/` 实施方案、语音边界说明、规则数据字典手册、15 分钟演示逐字稿与 22 问答 QA | 已提交；方案与代码中 LangGraph 节点名、字段名交叉核对 |

## 2. 端到端联调与真运行修复记录（只写实际发生并已验证的）

1. **G1 权限与边界**：初跑 73/73 → 修 AI 鉴权顺序后 75/75（宿主机）；Docker 实测时发现 KB 向量同步全部 `FAILED`（`KbAiClient` 默认 JDK `HTTP_2` 发 h2c 头致 uvicorn 丢 body 422）→ 修 `KbAiClient`/`CompanyTenantResolver` 强制 `HTTP_1_1` 并给 G1 加 2 条硬 RAG 断言（`vector/rebuild` 全 `SYNCED`、Milvus `VECTOR` 检索 `items` 非空）→ **Docker 上 79/79 全过**，数据库 305 条知识条目全部 `SYNCED`。
2. **G2 对练**：初跑发现「非本人 HR 可读进行中会话详情并下载 WAV 录音」越权漏洞 → 修 `requireSessionReadAccess` → **37/37**（宿主机）。联调脚本对非 JSON 音频响应不再直接 `.json()` 防脚本崩溃。
3. **G3 盘点**：修 `insertStagingRows` 的 `RETURNING id`、补 `GET /batches/{id}` 与 `submitSnapshotHash`、修复测试脚本尾斜杠/非幂等问题 → **56/56**（宿主机与 Docker 均为 56/56）。
4. **G4 发展**：修测试环境 AI uvicorn 被连带杀掉的假「网络异常」后 **34/34**；将 D02 断言由「返回数等于全部 SQL 总数」改为「返回数 = min(SQL 总数, 3)（符合最近 3 期 PRD 口径）且返回 ID 均在正式评价表内」（加强而非放宽断言）→ **35/35**（宿主机）。
5. **显式离线规则模式（D34）**：`offline_mode_smoke.py` 初版把 `expectedVersion` 写死为 2 撞乐观锁、证据不足分支误读 `aiDraft.model`（实际在 `guardReport.model`）→ 改为实时读会话 `version` 与校验 `guardReport.model` → **20/20 全过**，切回在线后鉴权扫描依然全过。
6. **未登录/内部接口扫描**：`auth_sweep_guojin.py` 修 `clean_path` 尾斜杠 → 未登录 **89/89** 拦截（401/20001）、内部接口外部阻断 **6/6**（403），宿主机与 Docker 网关均通过。
7. **Docker 全栈真实构建与运行**：
   - 首次跑通 `deploy/docker-compose.yml` + `deploy/compose.app.yml`（23 容器），11 个 Java 全部以容器 IP 注册 Nacos 且健康，Nginx 5173/5174/5175 页面与 `/api/` 代理均通。
   - 抓出两个环境/交付缺陷并固化进代码与脚本：① PowerShell 5.1 `Get-Content` GBK 吞行导致 `DEEPSEEK_API_KEY` 未进容器（`AI_NOT_CONFIGURED`）→ 改用 `UTF8` 读取 + `compose.app.yml` `env_file` 直读 `ai-service/.env`（`environment` 不再用空默认值覆盖）；② `KbAiClient` 的 h2c 丢 body bug（见第 1 条）。另修 `backend/.dockerignore` 的 `*`/`!*/target/*.jar` 父目录排除重纳入隐患，并补齐 `start-docker-demo.ps1`/`stop-docker-demo.ps1`（纯 ASCII 防 PS 5.1 中文解析报错）。

## 3. 已固化的硬指标快照（实测）

- `zpy-talent-service` 单测：**345 / 345**（0 失败 0 错误；修 `KbAiClient` 后重跑确认）；`zpy-gateway` 39、`zpy-hub-service` 148、`zpy-analytics-service` 130 全绿。
- AI 服务 pytest：**81 passed**（`74` 业务图/守卫用例 + `7` 内部鉴权优先级用例，单次全量 `81 passed in 12.34s`）。
- 原 M0–M8 E2E（宿主机模式 `guojin`）：35 + 19 + 18 + 26 + 18 + 78 + 157 = **351/351**；原 UI 路由 **34/34**、M7 UI **10/10**。
- 国金宿主机模式 E2E：G1 75/75、G3 56/56、G4 35/35、G2 37/37；UI `ui_check_talent.mjs` 32/32（后续新增演示填充卡断言为 33 项，Docker Nginx 截图见 `ACCEPTANCE_GUOJIN.md`）。
- 离线模式 smoke：**20/20**；鉴权扫描：**89/89 + 6/6**。

## 4. 交付说明

- 一键脚本（`scripts/guojin/`，全部纯 ASCII）：`start-docker-demo.ps1` / `stop-docker-demo.ps1`（Docker 全栈 23 容器）、`start-local.ps1` / `stop-local.ps1`（宿主机进程联调），均支持离线规则模式开关。
- 演示 5 账号（密码 `Zpy@123456`）：王人力 `13988000001`、李投行 `13988000002`、张面试 `13988000003`、赵复核 `13988000004`、陈研究 `13988000005`；登录页默认显示一键填充卡（`VITE_DEMO_LOGIN_FILL=false` 可隐藏），所有账号仍走真实登录接口。
- 所有内置组织、岗位标准、简历、绩效、评价与发展数据均为程序生成的虚构模拟数据，非国金证券真实数据；AI 只作训练与分析参考，人事决策由人作出。

## 5. 2027-01-01 全项目评审修复（`guojin`）

- 6 个只读审查代理分域评审（对练/规则/知识库、盘点/发展/权限/迁移、中枢/网关/用户/通知/分析、职位/企业/简历/投递/公平、Python AI、前端/脚本/部署/文档），leader 逐条读码核实后修复：**9 个 High、16 个 Medium、3 个 Low**，明细见 [ACCEPTANCE_GUOJIN.md §11](../ACCEPTANCE_GUOJIN.md)。
- 修复后实测：Java 全后端 **2064/2064**（基线 2026，新增 38）、AI pytest **101/101**（基线 81，新增 20）、三端前端构建全部通过。容器态 E2E 未复跑（用户要求不启动 Docker），`e2e_m1_m2` 新增 K1b（36 项）、`e2e_talent_g3` I07 改为全公司范围复核人并发 + 部门越范围反例，待下次全栈运行复核。
- 评审中确认属架构级、本次未修：JWT 无撤销、事务内持锁做外部 HTTP、渠道回调防重放、人才搜索全量加载、统计降级无标记；部分前端体验项与 PR #1 重叠，待其合并后对齐。
